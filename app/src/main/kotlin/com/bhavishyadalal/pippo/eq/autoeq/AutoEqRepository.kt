package com.bhavishyadalal.pippo.eq.autoeq

import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import android.content.Context
import android.net.Uri
import com.bhavishyadalal.pippo.eq.data.ParametricEQ
import com.bhavishyadalal.pippo.eq.data.ParametricEQParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class HeadphoneForm { OverEar, InEar, Earbud }

/** one measured result: a headphone as one reviewer measured it on one rig */
data class AutoEqEntry(
    val name: String,
    val source: String,
    val rig: String?,
    /** the result's folder under autoeq's results/, decoded */
    val path: String,
    val form: HeadphoneForm,
) {
    val sourceLabel: String get() = if (rig != null) "$source · $rig" else source
}

/** every result for one headphone name, the unit the list shows */
data class AutoEqModel(
    val name: String,
    val entries: List<AutoEqEntry>,
) {
    internal val searchKey: String = normalize(name)
    internal val compactKey: String = searchKey.replace(" ", "")
    val form: HeadphoneForm get() = entries.first().form
}

/** a result's measured curve, the target autoeq fitted it to, and autoeq's own 10-band fit */
class AutoEqMeasurement(
    val entry: AutoEqEntry,
    val frequencies: DoubleArray,
    val raw: DoubleArray,
    val target: DoubleArray,
    val preset: ParametricEQ,
)

/** the autoeq database: the index is kept on disk for a week so search works offline after the first visit, a headphone's own files are fetched when picked and kept for good */
@Singleton
class AutoEqRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val dir: File get() = File(context.filesDir, "autoeq").apply { mkdirs() }
    private val indexMutex = Mutex()
    private val measurementMutex = Mutex()

    @Volatile private var models: List<AutoEqModel>? = null

    /** Use a valid saved index when offline; never publish a malformed or partial download. */
    suspend fun models(refresh: Boolean = false): List<AutoEqModel> = indexMutex.withLock {
        if (!refresh) models?.let { return it }
        withContext(Dispatchers.IO) {
            val file = File(dir, "INDEX.md")
            val stale = !file.exists() || System.currentTimeMillis() - file.lastModified() > IndexMaxAgeMs
            val existing = try {
                readAtomic(file)?.let(::parseIndex)?.takeIf { it.isNotEmpty() }
            } catch (error: Exception) {
                Timber.tag(Tag).w(error, "AutoEq cached index is invalid")
                null
            }
            val result = if (refresh || stale || existing == null) {
                try {
                    val text = download("$ResultsBase/INDEX.md")
                    val parsed = parseIndex(text)
                    if (parsed.isEmpty()) throw IOException("Empty AutoEq index")
                    currentCoroutineContext().ensureActive()
                    writeAtomic(file, text)
                    parsed
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Timber.tag(Tag).w(error, "AutoEq index fetch failed")
                    existing ?: models ?: throw error
                }
            } else existing
            currentCoroutineContext().ensureActive()
            result.also { models = it }
        }
    }

    suspend fun measurement(entry: AutoEqEntry): AutoEqMeasurement = measurementMutex.withLock {
        withContext(Dispatchers.IO) {
            val folder = entry.path.substringAfterLast('/')
            val base = "$ResultsBase/" + entry.path.split('/').joinToString("/") { Uri.encode(it) }
            // Preserve existing cache filenames and offline compatibility.
            val cacheKey = entry.path.hashCode().toUInt().toString(16)
            val csvFile = File(dir, "$cacheKey.csv")
            val txtFile = File(dir, "$cacheKey.txt")
            try {
                val csv = readAtomic(csvFile)
                val txt = readAtomic(txtFile)
                if (csv != null && txt != null) return@withContext parseMeasurement(entry, csv, txt)
            } catch (error: Exception) {
                Timber.tag(Tag).w(error, "AutoEq cached measurement is invalid")
            }
            val csv = download("$base/${Uri.encode("$folder.csv")}")
            val txt = download("$base/${Uri.encode("$folder ParametricEQ.txt")}")
            val parsed = parseMeasurement(entry, csv, txt)
            currentCoroutineContext().ensureActive()
            writeAtomic(csvFile, csv)
            writeAtomic(txtFile, txt)
            parsed
        }
    }

    private fun readAtomic(file: File): String? =
        try {
            AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }.takeIf { it.isNotBlank() }
        } catch (_: java.io.FileNotFoundException) {
            null
        }

    private fun writeAtomic(file: File, text: String) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    private suspend fun download(url: String): String = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).header("User-Agent", "Pippo").build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        if (!it.isSuccessful) throw IOException("AutoEq ${it.code} for $url")
                        it.body.string()
                    }
                    if (continuation.isActive) continuation.resume(text)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    companion object {
        private const val Tag = "AutoEq"
        private const val ResultsBase = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"
        private const val IndexMaxAgeMs = 7L * 24 * 60 * 60 * 1000

        /** results whose name contains every word typed, best first: names that start with it lead */
        fun search(all: List<AutoEqModel>, query: String): List<AutoEqModel> {
            val q = normalize(query)
            if (q.isBlank()) return all
            val words = q.split(' ').filter { it.isNotEmpty() }
            // "wh1000" finds "wh-1000xm5" too: punctuation and spaces don't have to be typed
            val compact = q.replace(" ", "")
            return all.filter { model ->
                words.all { model.searchKey.contains(it) } || model.compactKey.contains(compact)
            }.sortedBy { if (it.searchKey.startsWith(q) || it.compactKey.startsWith(compact)) 0 else 1 }
        }

        /** one index line per result: a markdown link to ./source/rig/name, then by source on rig; the name and path can hold brackets */
        internal fun parseIndex(text: String): List<AutoEqModel> {
            val entries = ArrayList<AutoEqEntry>(9000)
            text.lineSequence().forEach { line ->
                if (!line.startsWith("- [")) return@forEach
                val nameEnd = line.indexOf("](./")
                if (nameEnd < 0) return@forEach
                val pathEnd = line.indexOf(") by ", nameEnd)
                if (pathEnd < 0) return@forEach
                val name = line.substring(3, nameEnd)
                val path = percentDecode(line.substring(nameEnd + 4, pathEnd))
                val by = line.substring(pathEnd + 5).trim()
                val on = by.indexOf(" on ")
                val source = if (on >= 0) by.substring(0, on) else by
                val rig = if (on >= 0) by.substring(on + 4) else null
                val rigFolder = path.split('/').getOrNull(1).orEmpty().lowercase()
                val form = when {
                    "earbud" in rigFolder -> HeadphoneForm.Earbud
                    "in-ear" in rigFolder -> HeadphoneForm.InEar
                    else -> HeadphoneForm.OverEar
                }
                entries += AutoEqEntry(name, source, rig, path, form)
            }
            return entries
                .groupBy { it.name }
                .map { (name, list) -> AutoEqModel(name, list) }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }

        internal fun parseMeasurement(entry: AutoEqEntry, csv: String, txt: String): AutoEqMeasurement {
            val lines = csv.lineSequence().filter { it.isNotBlank() }.toList()
            val header = (lines.firstOrNull() ?: throw IOException("Empty AutoEq measurement")).split(',').map { it.trim().lowercase() }
            val fi = header.indexOf("frequency")
            val ri = header.indexOf("raw")
            val ti = header.indexOf("target")
            if (fi < 0 || ri < 0) throw IOException("Unreadable AutoEq measurement")
            val rows = lines.drop(1).mapNotNull { row ->
                val cells = row.split(',')
                val f = cells.getOrNull(fi)?.toDoubleOrNull() ?: return@mapNotNull null
                val r = cells.getOrNull(ri)?.toDoubleOrNull() ?: return@mapNotNull null
                val t = if (ti >= 0) cells.getOrNull(ti)?.toDoubleOrNull() ?: 0.0 else 0.0
                if (!f.isFinite() || f <= 0 || !r.isFinite() || !t.isFinite()) return@mapNotNull null
                Triple(f, r, t)
            }
            if (rows.size < 2 || rows.zipWithNext().any { (a, b) -> a.first >= b.first }) throw IOException("Invalid AutoEq frequency data")
            return AutoEqMeasurement(
                entry = entry,
                frequencies = DoubleArray(rows.size) { rows[it].first },
                raw = DoubleArray(rows.size) { rows[it].second },
                target = DoubleArray(rows.size) { rows[it].third },
                preset = ParametricEQParser.parseText(txt),
            )
        }
    }
}

/** percent escapes back to utf-8 text; a literal plus stays a plus (unlike urldecoder) */
internal fun percentDecode(text: String): String {
    if ('%' !in text) return text
    val bytes = java.io.ByteArrayOutputStream(text.length)
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == '%' && i + 2 <= text.lastIndex) {
            val hex = text.substring(i + 1, i + 3).toIntOrNull(16)
            if (hex != null) {
                bytes.write(hex)
                i += 3
                continue
            }
        }
        bytes.write(ch.toString().toByteArray(Charsets.UTF_8))
        i++
    }
    return bytes.toString(Charsets.UTF_8.name())
}

/** lowercase letters and digits, runs of anything else folded into one space */
internal fun normalize(text: String): String {
    val out = StringBuilder(text.length)
    var space = true
    for (ch in text) {
        if (ch.isLetterOrDigit()) {
            out.append(ch.lowercaseChar())
            space = false
        } else if (!space) {
            out.append(' ')
            space = true
        }
    }
    return out.trimEnd().toString()
}
