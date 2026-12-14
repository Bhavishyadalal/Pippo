package com.mochyy.mochymusic.core.updater

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.mochyy.mochymusic.BuildConfig
import kotlinx.coroutines.Dispatchers
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

const val GithubOwner = "Bhavishyadalal"
const val GithubRepo = "Pippo"

const val GithubProfileUrl = "https://github.com/$GithubOwner"
const val GithubRepoUrl = "$GithubProfileUrl/$GithubRepo"
const val InstagramUrl = ""
// Threads names follow the Instagram one
const val ThreadsUrl = ""
// dev spaces hides the discord row while this is blank
const val DiscordUrl = ""

data class GithubRelease(
    val title: String,
    val tag: String,
    val version: String,
    val body: String,
    val htmlUrl: String,
    val apkUrl: String?,
    val apkName: String?,
    val apkSizeBytes: Long,
    val publishedAt: String,
    // marked as a prerelease on github, which is what makes it a nightly
    val isNightly: Boolean = false,
    val apkSha256: String? = null,
    val assetId: Long = 0L,
    val assetCreatedAtMillis: Long = 0L,
) {
    // Re-uploading identical bytes can change the asset ID. Keep reminders tied to the content.
    val updateKey: String
        get() = apkSha256?.let { "$tag:$it" } ?: tag.ifBlank { version }

    val isReplacement: Boolean
        get() = orderedVersion(BuildConfig.VERSION_NAME)?.let { installed ->
            orderedVersion(tag, isNightly) == installed && orderedVersion(version) == installed
        } == true
}

sealed interface UpdateState {
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: GithubRelease) : UpdateState
    data class Failed(val message: String) : UpdateState
}

// a release is x.y.z, a nightly adds a fourth number counting up from the release it was built on (8.3.2.1, 8.3.2.2, then 8.3.3)
data class FullVersion(
    val major: Int = 0,
    val minor: Int = 0,
    val patch: Int = 0,
    val buildNumber: Int = 0,
    val nightly: Int = 0,
) : Comparable<FullVersion> {
    override fun compareTo(other: FullVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (nightly != other.nightly) return nightly.compareTo(other.nightly)
        return buildNumber.compareTo(other.buildNumber)
    }

    // what people read: 8.3.2, 8.3.2.4 for a nightly
    val name: String get() = if (nightly > 0) "$major.$minor.$patch.$nightly" else "$major.$minor.$patch"
}

private val VersionRegex = Regex("""(\d+)\.(\d+)(?:\.(\d+))?(?:\.(\d+))?""")
private val BuildNumberRegex = Regex("""(?:build#|\(#|#|\()(\d+)\)?""", RegexOption.IGNORE_CASE)

fun parseFullVersion(text: String): FullVersion {
    val version = VersionRegex.find(text)?.groupValues
    val buildNumber = BuildNumberRegex.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    return FullVersion(
        major = version?.get(1)?.toIntOrNull() ?: 0,
        minor = version?.get(2)?.toIntOrNull() ?: 0,
        patch = version?.getOrNull(3)?.toIntOrNull() ?: 0,
        buildNumber = buildNumber,
        nightly = version?.getOrNull(4)?.toIntOrNull() ?: 0,
    )
}

private const val ReleaseApi = "https://api.github.com/repos/$GithubOwner/$GithubRepo/releases?per_page=50"
private const val MaxUpdateBytes = 512L * 1024 * 1024
private const val CacheTtlMillis = 5L * 60 * 1000
private val releaseLock = Mutex()
private val installedDigestLock = Mutex()
internal val downloadLock = Mutex()
private var cachedAt = 0L
private var cachedReleases: List<GithubRelease>? = null
private val tagPattern = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:\.(\d+))?(?:-(beta|rc)(?:[.-]?(\d+))?)?$""", RegexOption.IGNORE_CASE)
private val digestPattern = Regex("^[a-f0-9]{64}$")
private val assetPattern = Regex("""^Pippo-(arm64|armeabi|x86_64|x86|universal)-(gms|foss)-release\.apk$""", RegexOption.IGNORE_CASE)

private data class OrderedVersion(val base: FullVersion, val stage: Int, val sequence: Int) : Comparable<OrderedVersion> {
    override fun compareTo(other: OrderedVersion): Int =
        compareValuesBy(this, other, { it.base }, { it.stage }, { it.sequence })
}

private fun orderedVersion(text: String, prerelease: Boolean = false): OrderedVersion? {
    val match = tagPattern.matchEntire(text.trim()) ?: return null
    val groups = match.groupValues
    val base = FullVersion(
        major = groups[1].toIntOrNull() ?: return null,
        minor = groups[2].toIntOrNull() ?: return null,
        patch = groups[3].toIntOrNull() ?: return null,
    )
    val suffix = groups[5].lowercase(Locale.ROOT)
    val stage = when {
        suffix == "rc" -> 1
        suffix == "beta" || groups[4].isNotEmpty() || prerelease -> 0
        else -> 2
    }
    return OrderedVersion(base, stage, groups[6].toIntOrNull() ?: groups[4].toIntOrNull() ?: 0)
}

fun isNewerVersionName(candidate: String, installed: String): Boolean {
    val next = orderedVersion(candidate) ?: return false
    val current = orderedVersion(installed) ?: return false
    return next > current
}

fun isNewerThanInstalled(candidateVersionText: String): Boolean =
    isNewerVersionName(candidateVersionText, BuildConfig.VERSION_NAME)

private fun isNewerRelease(release: GithubRelease): Boolean {
    val next = orderedVersion(release.tag, release.isNightly) ?: return false
    val current = orderedVersion(BuildConfig.VERSION_NAME) ?: return false
    return next > current
}

private fun assetCreatedAt(value: String): Long = try {
    Instant.parse(value).toEpochMilli()
} catch (_: DateTimeParseException) {
    0L
} catch (_: ArithmeticException) {
    0L
}

private fun supportedBuild(): Boolean =
    BuildConfig.APPLICATION_ID == "com.bhavishyadalal.pippo" &&
        !BuildConfig.FLAVOR.contains("fdroid", ignoreCase = true) &&
        BuildConfig.BUILD_TYPE == "release"

private fun assetRank(name: String): Int? {
    val match = assetPattern.matchEntire(name) ?: return null
    val variant = if (BuildConfig.CAST_AVAILABLE) "gms" else "foss"
    if (match.groupValues[2].lowercase(Locale.ROOT) != variant) return null
    val arch = match.groupValues[1].lowercase(Locale.ROOT)
    return when {
        arch == BuildConfig.ARCHITECTURE -> 0
        arch == "universal" -> 1
        else -> null
    }
}

private fun officialAssetUrl(value: String): Boolean = runCatching {
    val url = URL(value)
    url.protocol == "https" && url.host.equals("github.com", true) &&
        url.port == -1 && url.userInfo == null && url.query == null && url.ref == null &&
        url.path.startsWith("/$GithubOwner/$GithubRepo/releases/download/", ignoreCase = true)
}.getOrDefault(false)

private fun officialReleaseUrl(value: String): Boolean = runCatching {
    val url = URL(value)
    url.protocol == "https" && url.host.equals("github.com", true) &&
        url.port == -1 && url.userInfo == null &&
        url.path.startsWith("/$GithubOwner/$GithubRepo/releases/tag/", ignoreCase = true)
}.getOrDefault(false)

private fun downloadHost(url: URL): Boolean =
    url.protocol == "https" && url.port == -1 && url.userInfo == null &&
        (url.host.equals("github.com", true) ||
            url.host.equals("release-assets.githubusercontent.com", true) ||
            url.host.equals("objects.githubusercontent.com", true))

private suspend fun getReleases(force: Boolean): Result<List<GithubRelease>> {
    val requestedAt = SystemClock.elapsedRealtime()
    return releaseLock.withLock {
        val age = SystemClock.elapsedRealtime() - cachedAt
        cachedReleases?.takeIf { age < CacheTtlMillis && (!force || cachedAt >= requestedAt) }?.let {
            return@withLock Result.success(it)
        }
        fetchReleases().onSuccess {
            cachedAt = SystemClock.elapsedRealtime()
            cachedReleases = it
        }
    }
}

private suspend fun fetchReleases(): Result<List<GithubRelease>> = withContext(Dispatchers.IO) {
    var connection: HttpURLConnection? = null
    try {
        val http = (URL(ReleaseApi).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Pippo-Android")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        }
        connection = http
        if (http.responseCode != 200) throw IOException("GitHub update check failed (HTTP " + http.responseCode + ")")
        val payload = http.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val result = StringBuilder()
            val buffer = CharArray(8192)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = reader.read(buffer)
                if (count < 0) break
                if (result.length + count > 4_000_000) throw IOException("Release response too large")
                result.append(buffer, 0, count)
            }
            result.toString()
        }
        val releases = JSONArray(payload)
        val parsed = buildList {
            for (i in 0 until releases.length()) {
                val row = releases.optJSONObject(i) ?: continue
                if (row.optBoolean("draft")) continue
                val tag = row.optString("tag_name")
                val prerelease = row.optBoolean("prerelease")
                if (orderedVersion(tag, prerelease) == null) continue
                val html = row.optString("html_url")
                if (!officialReleaseUrl(html)) continue
                val assets = row.optJSONArray("assets") ?: JSONArray()
                var best: org.json.JSONObject? = null
                var bestRank = Int.MAX_VALUE
                for (j in 0 until assets.length()) {
                    val asset = assets.optJSONObject(j) ?: continue
                    val rank = assetRank(asset.optString("name")) ?: continue
                    val size = asset.optLong("size")
                    val digest = asset.optString("digest").removePrefix("sha256:").lowercase(Locale.ROOT)
                    if (!officialAssetUrl(asset.optString("browser_download_url")) ||
                        size !in 1L..MaxUpdateBytes || !digestPattern.matches(digest) ||
                        asset.optLong("id") <= 0L || asset.optString("state") != "uploaded") continue
                    if (rank < bestRank || (rank == bestRank &&
                            asset.optLong("id") > (best?.optLong("id") ?: 0L))) {
                        best = asset
                        bestRank = rank
                    }
                }
                add(GithubRelease(
                    title = row.optString("name").ifBlank { tag },
                    tag = tag,
                    version = tag.removePrefix("v").removePrefix("V"),
                    body = row.optString("body").take(100_000),
                    htmlUrl = html,
                    apkUrl = best?.optString("browser_download_url")?.takeIf { supportedBuild() },
                    apkName = best?.optString("name"),
                    apkSizeBytes = best?.optLong("size") ?: 0,
                    publishedAt = row.optString("published_at"),
                    isNightly = prerelease || orderedVersion(tag)?.stage != 2,
                    apkSha256 = best?.optString("digest")?.removePrefix("sha256:")?.lowercase(Locale.ROOT),
                    assetId = best?.optLong("id") ?: 0,
                    assetCreatedAtMillis = best?.let { assetCreatedAt(it.optString("created_at")) } ?: 0L,
                ))
            }
        }
        Result.success(parsed)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    } finally {
        connection?.disconnect()
    }
}

private data class ReleaseChoices(
    val latest: GithubRelease?,
    val upgrade: GithubRelease?,
    val replacement: GithubRelease?,
)

private suspend fun releaseChoices(channel: UpdateChannel, force: Boolean): Result<ReleaseChoices> =
    getReleases(force).map { releases ->
        val eligible = releases.filter { channel == UpdateChannel.Nightly || !it.isNightly }
        val order = compareBy<GithubRelease> { orderedVersion(it.tag, it.isNightly)!! }
            .thenBy { it.apkUrl != null }
            .thenBy { it.assetCreatedAtMillis }
            .thenBy { it.assetId }
        val upgrade = eligible.filter { it.apkUrl != null && isNewerRelease(it) }.maxWithOrNull(order)
        // A newer tag with no APK for this device must not hide a hotfix for its current version.
        val replacement = if (upgrade == null) eligible.filter {
            it.apkUrl != null && it.apkName?.let(::assetRank) == 0 && it.isReplacement
        }.maxWithOrNull(order) else null
        ReleaseChoices(eligible.maxWithOrNull(order), upgrade, replacement)
    }

suspend fun getLatestRelease(channel: UpdateChannel, force: Boolean = false): Result<GithubRelease?> =
    releaseChoices(channel, force).map { it.upgrade ?: it.latest }

@Suppress("UNUSED_PARAMETER")
suspend fun getPreviousRelease(channel: UpdateChannel, force: Boolean = false): Result<GithubRelease?> =
    Result.success(null)

private val sharedUpdateState = MutableStateFlow<UpdateState>(UpdateState.Checking)
val appUpdateState = sharedUpdateState.asStateFlow()
private val checkLock = Mutex()
private var checkedChannel: UpdateChannel? = null
private var checkedAt = -1L

suspend fun refreshAppUpdate(context: Context, force: Boolean = false): UpdateState {
    val requestedAt = SystemClock.elapsedRealtime()
    return checkLock.withLock {
        val channel = updateChannel(context)
        if (checkedChannel == channel && checkedAt >= 0L &&
            SystemClock.elapsedRealtime() - checkedAt < CacheTtlMillis &&
            (!force || checkedAt >= requestedAt) && sharedUpdateState.value !is UpdateState.Failed) {
            return@withLock sharedUpdateState.value
        }
        val result = releaseChoices(channel, force).fold(
            onSuccess = { choices ->
                try {
                    val release = choices.upgrade
                        ?: choices.replacement?.takeIf { isApplicableUpdate(context, it) }
                        ?: choices.latest?.takeIf(::isNewerRelease)
                    if (release == null) UpdateState.UpToDate else UpdateState.Available(release)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    UpdateState.Failed(error.message ?: "Could not compare installed APK")
                }
            },
            onFailure = { UpdateState.Failed(it.message ?: "Couldn't reach GitHub") },
        )
        // Notification and download workers also consume the return value directly.
        if (updateChannel(context) != channel) return@withLock UpdateState.Checking
        sharedUpdateState.value = result
        checkedChannel = channel
        checkedAt = SystemClock.elapsedRealtime()
        if (result !is UpdateState.Failed) saveUpdateAvailableState(context, result is UpdateState.Available)
        result
    }
}

private fun updateDirectory(context: Context): File = File(context.cacheDir, "pippo_updates")

fun apkFileFor(context: Context, release: GithubRelease): File {
    val digest = release.apkSha256?.takeIf { digestPattern.matches(it) } ?: "unverified"
    return File(updateDirectory(context), "pippo-" + release.assetId + "-$digest.apk")
}

private suspend fun digestOf(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val bytes = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(bytes)
            if (n < 0) break
            digest.update(bytes, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

// Android replaces the immutable base APK on installation. Cache only the installed digest,
// never the digest of a download or an installer handoff (which the user can cancel).
@Suppress("DEPRECATION")
private suspend fun differsFromInstalled(context: Context, release: GithubRelease): Boolean =
    withContext(Dispatchers.IO) {
        installedDigestLock.withLock {
            val installed = context.packageManager.getPackageInfo(context.packageName, 0)
            val app = context.applicationInfo
            if (!app.splitSourceDirs.isNullOrEmpty()) return@withLock false
            val file = File(app.sourceDir)
            val size = file.length()
            if (!file.isFile || size <= 0L) throw IOException("Installed APK is unavailable")
            if (size != release.apkSizeBytes) return@withLock true

            val stamp = "${file.path}:${installed.lastUpdateTime}:${file.lastModified()}:$size"
            val prefs = context.getSharedPreferences("pippo_installed_apk", Context.MODE_PRIVATE)
            val cached = prefs.getString("sha256", null)?.takeIf {
                prefs.getString("stamp", null) == stamp && digestPattern.matches(it)
            }
            val digest = cached ?: digestOf(file).also {
                prefs.edit().putString("stamp", stamp).putString("sha256", it).apply()
            }
            digest != release.apkSha256
        }
    }

private suspend fun isApplicableUpdate(context: Context, release: GithubRelease): Boolean {
    if (isNewerRelease(release)) return true
    // A different ABI (including the universal fallback) naturally has different bytes.
    // Compare only the exact build. A local build may also be ahead of the published asset.
    if (!release.isReplacement || !supportedBuild() || release.apkUrl == null ||
        release.assetId <= 0 || release.apkName?.let(::assetRank) != 0 ||
        release.apkSizeBytes !in 1L..MaxUpdateBytes ||
        release.apkSha256?.let { digestPattern.matches(it) } != true ||
        release.assetCreatedAtMillis <= 0L || release.assetCreatedAtMillis < BuildConfig.BUILD_TIME_MILLIS
    ) return false
    return differsFromInstalled(context, release)
}

// Presence check only; full verification runs on IO before install.
fun isDownloaded(context: Context, release: GithubRelease): Boolean {
    val file = apkFileFor(context, release)
    return release.apkSha256 != null && release.apkSizeBytes > 0L &&
        file.isFile && file.length() == release.apkSizeBytes
}

@Suppress("DEPRECATION")
private fun signingCertificates(info: PackageInfo): Set<String> {
    val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners
        else info.signatures
    return signatures.orEmpty().map { it.toCharsString() }.toSet()
}

@Suppress("DEPRECATION")
private fun versionCodeOf(info: PackageInfo): Long =
    if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

@Suppress("DEPRECATION")
private suspend fun verifyApk(context: Context, release: GithubRelease, file: File) {
    require(file.isFile && file.length() == release.apkSizeBytes) { "Incomplete update APK" }
    require(release.apkSha256 != null && digestOf(file) == release.apkSha256) { "APK checksum mismatch" }
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val archive = pm.getPackageArchiveInfo(file.absolutePath, flags or PackageManager.GET_META_DATA)
        ?: throw IOException("Invalid APK")
    val installed = pm.getPackageInfo(context.packageName, flags)
    require(archive.packageName == context.packageName) { "Update belongs to another app" }
    val actualVersion = archive.versionName ?: throw IOException("APK version missing")
    val candidate = orderedVersion(actualVersion) ?: throw IOException("Invalid APK version")
    val current = orderedVersion(installed.versionName.orEmpty()) ?: throw IOException("Invalid installed version")
    require(candidate == orderedVersion(release.version) && candidate >= current) { "APK version does not match an eligible update" }
    require(versionCodeOf(archive) >= versionCodeOf(installed)) { "Android version code would downgrade the app" }
    val signer = signingCertificates(installed)
    require(signer.isNotEmpty() && signer == signingCertificates(archive)) { "APK signing certificate does not match the installed app" }
    if (candidate == current) {
        require(release.isReplacement && isApplicableUpdate(context, release)) { "APK is not a replacement build" }
        // An old, correctly signed APK can be uploaded today. Compare the source timestamps
        // inside the signed packages as well as the public upload time and version code.
        val sourceTime = archive.applicationInfo?.metaData
            ?.getString("com.bhavishyadalal.pippo.UPDATE_SOURCE")
            ?.takeIf { it.startsWith("git-") }?.removePrefix("git-")?.toLongOrNull()
        require(sourceTime != null && sourceTime > 0L && sourceTime >= BuildConfig.BUILD_TIME_MILLIS) {
            "This APK has an older or unknown source revision"
        }
    }
}

private fun openAssetConnection(url: String): HttpURLConnection {
    require(officialAssetUrl(url)) { "Untrusted update URL" }
    var current = URL(url)
    repeat(6) {
        require(downloadHost(current)) { "Untrusted update redirect" }
        val http = (current.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "Pippo-Android")
            setRequestProperty("Accept-Encoding", "identity")
        }
        try {
            val status = http.responseCode
            if (status == 200) return http
            if (status !in setOf(301, 302, 303, 307, 308)) throw IOException("APK download failed (HTTP $status)")
            val location = http.getHeaderField("Location") ?: throw IOException("Update redirect missing")
            current = URL(current, location)
        } catch (error: Exception) {
            http.disconnect()
            throw error
        }
        http.disconnect()
    }
    throw IOException("Too many update redirects")
}

suspend fun downloadApk(context: Context, release: GithubRelease, onProgress: (Float) -> Unit): Result<File> =
    downloadLock.withLock {
        withContext(Dispatchers.IO) {
            var temp: File? = null
            var connection: HttpURLConnection? = null
            try {
                require(supportedBuild() && isApplicableUpdate(context, release)) { "No compatible update" }
                val url = release.apkUrl ?: throw IOException("No compatible verified APK in this release")
                require(release.apkSizeBytes in 1L..MaxUpdateBytes &&
                    release.apkSha256?.let { digestPattern.matches(it) } == true &&
                    release.apkName?.let { assetRank(it) } != null && officialAssetUrl(url)) { "Invalid release metadata" }
                val target = apkFileFor(context, release)
                if (target.exists()) {
                    try {
                        verifyApk(context, release, target)
                        withContext(Dispatchers.Main.immediate) { onProgress(1f) }
                        return@withContext Result.success(target)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { target.delete() }
                }
                val dir = updateDirectory(context)
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create update directory")
                dir.listFiles { file -> file.isFile && file.name.startsWith("download-") }
                    ?.forEach { it.delete() }
                val partial = File.createTempFile("download-", ".apk", dir)
                temp = partial
                val http = openAssetConnection(url)
                connection = http
                val length = http.getHeaderField("Content-Length")?.toLongOrNull()
                if (length != null && length != release.apkSizeBytes) throw IOException("APK length mismatch")
                var bytes = 0L
                var lastPercent = -1
                http.inputStream.buffered().use { input ->
                    partial.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            if (bytes > release.apkSizeBytes) throw IOException("APK exceeds expected size")
                            output.write(buffer, 0, count)
                            val percent = (bytes * 100 / release.apkSizeBytes).toInt().coerceIn(0, 99)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                withContext(Dispatchers.Main.immediate) { onProgress(percent / 100f) }
                            }
                        }
                    }
                }
                verifyApk(context, release, partial)
                currentCoroutineContext().ensureActive()
                if (!partial.renameTo(target)) throw IOException("Cannot finalize update APK")
                withContext(Dispatchers.Main.immediate) { onProgress(1f) }
                Result.success(target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                connection?.disconnect()
                temp?.delete()
            }
        }
    }

fun canInstallPackages(context: Context): Boolean =
    android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O ||
        context.packageManager.canRequestPackageInstalls()

fun requestInstallPermission(context: Context) {
    // many tv boxes have no page for one app, so it falls back to the whole list, then security, then settings
    val pages = listOf(
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:" + context.packageName)),
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
        Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS),
        Intent(android.provider.Settings.ACTION_SETTINGS),
    )
    pages.firstOrNull { page ->
        runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
}

// All active callers verify the release via downloadApk before invoking the installer.
fun installApk(context: Context, apk: File): Boolean {
    if (!canInstallPackages(context)) {
        requestInstallPermission(context)
        return false
    }
    return runCatching {
        require(apk.isFile && apk.canonicalFile.parentFile == updateDirectory(context).canonicalFile)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "unknown size"
    bytes >= 1_000_000 -> String.format("%.1f MB", bytes / 1_000_000f)
    else -> String.format("%.0f KB", bytes / 1000f)
}
