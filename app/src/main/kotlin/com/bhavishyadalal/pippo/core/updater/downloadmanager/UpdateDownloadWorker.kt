package com.bhavishyadalal.pippo.core.updater.downloadmanager

import android.content.Context
import android.os.Environment
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.bhavishyadalal.pippo.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

class UpdateDownloadWorker(context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val apkUrl = inputData.getString("apk_url") ?: return@withContext Result.failure()
        val version = inputData.getString("version") ?: "unknown"
        val fileSize = inputData.getString("file_size").orEmpty()
        var connection: HttpURLConnection? = null
        var downloaded: File? = null
        var extracted: File? = null
        var published: File? = null
        var success = false
        try {
            runCatching {
                DownloadNotificationManager.initialize(context)
                DownloadNotificationManager.showDownloadStarting(version, fileSize)
            }
            val url = URL(apkUrl)
            require(url.protocol == "https" || url.protocol == "http") { "Unsupported update URL" }
            val http = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 15000
            }
            connection = http
            http.connect()
            if (http.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException(context.getString(R.string.server_error, http.responseCode))
            }
            val expected = http.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            if (expected > MaxUpdateBytes) throw IOException("Update exceeds download limit")
            val root = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: throw IOException("Update storage is unavailable")
            val dir = File(root, "mochy_updates")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't create update directory")
            val temp = File.createTempFile("pippo-update-", ".partial", dir)
            downloaded = temp
            var bytes = 0L
            var lastPercent = -1
            http.inputStream.use { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (isStopped) throw CancellationException("Update stopped")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        bytes += count
                        if (bytes > MaxUpdateBytes) throw IOException("Update exceeds download limit")
                        if (expected >= 0 && bytes > expected) throw IOException("Update exceeded declared length")
                        output.write(buffer, 0, count)
                        if (expected > 0) {
                            val percent = (bytes * 100.0 / expected).toInt().coerceIn(0, 99)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                runCatching { DownloadNotificationManager.updateDownloadProgress(percent, version) }
                                setProgress(workDataOf("progress" to percent / 100f))
                            }
                        }
                    }
                }
            }
            if (bytes <= 0 || (expected >= 0 && bytes != expected)) throw IOException("Incomplete update download")
            val isZip = url.host.equals("nightly.link", ignoreCase = true) || url.path.endsWith(".zip", ignoreCase = true)
            val candidate = if (isZip) {
                val apk = File.createTempFile("pippo-extract-", ".partial", dir)
                extracted = apk
                var found = false
                ZipInputStream(temp.inputStream().buffered()).use { zip ->
                    val buffer = ByteArray(64 * 1024)
                    var expanded = 0L
                    var entries = 0
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (isStopped) throw CancellationException("Update stopped")
                        val entry = zip.nextEntry ?: break
                        if (++entries > MaxArchiveEntries) throw IOException("Too many update archive entries")
                        val isApk = !entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)
                        val output = if (isApk) apk.outputStream().buffered() else null
                        output.use { file ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                if (isStopped) throw CancellationException("Update stopped")
                                val count = zip.read(buffer)
                                if (count < 0) break
                                expanded += count
                                if (expanded > MaxUpdateBytes) throw IOException("Update archive exceeds extraction limit")
                                file?.write(buffer, 0, count)
                            }
                        }
                        if (isApk) {
                            found = true
                            break
                        }
                        zip.closeEntry()
                    }
                }
                if (!found) throw IOException("Could not find APK in zip")
                apk
            } else temp
            currentCoroutineContext().ensureActive()
            if (isStopped) throw CancellationException("Update stopped")
            // Use an APK-suffixed path for package parsing, but do not announce it until validated.
            // Each worker owns a distinct file so cancelled workers cannot delete another one's APK.
            val finalFile = File(dir, "pippo-${java.util.UUID.randomUUID()}.apk")
            if (!candidate.renameTo(finalFile)) throw IOException("Couldn't stage downloaded APK")
            published = finalFile
            @Suppress("DEPRECATION")
            val archive = context.packageManager.getPackageArchiveInfo(finalFile.absolutePath, 0)
            if (finalFile.length() <= 0L || archive?.packageName != context.packageName) {
                throw IOException("Downloaded file is not an APK for this app")
            }
            currentCoroutineContext().ensureActive()
            if (isStopped) throw CancellationException("Update stopped")
            // Downloading is not installation. Android's package installer still verifies signing.
            runCatching { DownloadNotificationManager.showDownloadComplete(version, finalFile.absolutePath) }
            success = true
            Result.success(workDataOf("file_path" to finalFile.absolutePath))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runCatching {
                DownloadNotificationManager.showDownloadFailed(version, error.message ?: context.getString(R.string.download_failed))
            }
            Result.failure()
        } finally {
            runCatching { connection?.disconnect() }
            downloaded?.delete()
            extracted?.delete()
            if (!success) published?.delete()
        }
    }
    private companion object {
        const val MaxUpdateBytes = 1024L * 1024 * 1024
        const val MaxArchiveEntries = 4096
    }
}
