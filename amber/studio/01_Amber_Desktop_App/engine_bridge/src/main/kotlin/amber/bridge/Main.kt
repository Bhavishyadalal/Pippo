// SPDX-License-Identifier: GPL-3.0-only
// Amber desktop adapter for the published InnerTubeX API, v0.11.6.
package amber.bridge

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.models.YouTubeClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.net.URI

private val jsonCodec = Json { ignoreUnknownKeys = true }
private val idPattern = Regex("[A-Za-z0-9_-]{11}")
private fun audioHost(url: String): Boolean = runCatching {
    val u = URI(url)
    val host = u.host?.lowercase() ?: ""
    u.scheme == "https" && u.userInfo == null && u.port in listOf(-1, 443) &&
        (host == "googlevideo.com" || host.endsWith(".googlevideo.com"))
}.getOrDefault(false)
private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun result(engine: String, id: String, url: String, mime: String, codec: String,
                   bitrate: Int, duration: Long, headers: Map<String, String>): JsonObject? {
    val ext = when (mime.substringBefore(';')) { "audio/mp4" -> "m4a"; "audio/webm" -> "webm"; else -> return null }
    if (!audioHost(url)) return null
    return buildJsonObject {
        put("engine", engine); put("video_id", id); put("url", url); put("ext", ext)
        put("acodec", codec); put("abr", bitrate.coerceAtLeast(0) / 1000)
        put("duration", duration.coerceAtLeast(0))
        put("http_headers", buildJsonObject { headers.forEach { (k, v) -> put(k, v) } })
    }
}
private suspend fun inner(client: InnerTube, id: String, quality: String): JsonObject? {
    val config = RemotePlayerConfigStore(httpClient = client.httpClient, repository = PlayerConfigRepository.disabled())
    val cipher = YouTubeCipherService(client.httpClient, config)
    val extractor = InnerTubeExtractor(
        configParser = YtConfigParserImpl(client.httpClient, client, config, cipherService = cipher),
        cipherService = cipher, innerTube = client,
    )
    val q = when (quality) { "low" -> AudioQuality.LOW; "medium" -> AudioQuality.MP4; else -> AudioQuality.HIGH }
    val stream = extractor.extract(videoId = id,
        hints = ContentHints(wantVideo = false).withStreamCapabilities(allowHls = false, allowSabr = false, allowBoundedRange = false),
        audioQuality = q) ?: return null
    if (stream.videoId != id || stream.sabrBootstrap != null || stream.requireBoundedRange || stream.useRangeChunks) return null
    return result("innertubex", id, stream.audioUrl, stream.mimeType.orEmpty(), stream.codecs.orEmpty(),
        stream.bitrate ?: 0, stream.mediaMetadata?.durationSeconds ?: 0L, stream.headers)
}
// Intentionally conservative desktop adaptation of the Classic concept:
// accept only an ordinary direct audio URL in an OK player response. No token
// fabrication, authentication workarounds, cipher reimplementation or segmented transport.
private suspend fun classic(client: InnerTube, id: String, quality: String): JsonObject? {
    val profile = YouTubeClient.WEB_REMIX
    val response = client.player(profile, id)
    if (response.status.value != 200) return null
    val obj = jsonCodec.parseToJsonElement(response.bodyAsText()) as? JsonObject ?: return null
    if ((obj["playabilityStatus"] as? JsonObject)?.str("status") != "OK") return null
    val details = obj["videoDetails"] as? JsonObject ?: return null
    if (details.str("videoId") != id || details.str("isLiveContent") == "true") return null
    val formats = ((obj["streamingData"] as? JsonObject)?.get("adaptiveFormats") as? JsonArray).orEmpty()
        .mapNotNull { it as? JsonObject }
        .filter { it.str("mimeType").startsWith("audio/") && audioHost(it.str("url")) }
    if (formats.isEmpty()) return null
    fun bitrate(f: JsonObject) = f.str("averageBitrate").toIntOrNull() ?: f.str("bitrate").toIntOrNull() ?: 0
    val best = when (quality) {
        "low" -> formats.filter { bitrate(it) in 1..105000 }.maxByOrNull(::bitrate) ?: formats.minByOrNull(::bitrate)
        "medium" -> formats.filter { bitrate(it) in 1..170000 }.maxByOrNull(::bitrate) ?: formats.minByOrNull(::bitrate)
        else -> formats.maxByOrNull(::bitrate)
    } ?: return null
    val mime = best.str("mimeType")
    val codec = if (mime.contains("opus", true)) "opus" else if (mime.contains("mp4a", true)) "mp4a" else ""
    return result("classic", id, best.str("url"), mime, codec, bitrate(best), details.str("lengthSeconds").toLongOrNull() ?: 0L,
        mapOf("User-Agent" to profile.userAgent))
}
fun main(args: Array<String>) = runBlocking {
    if (args.size != 3 || args[0] !in listOf("innertubex", "classic") || !idPattern.matches(args[1]) || args[2] !in listOf("high", "medium", "low")) {
        println("{}"); return@runBlocking
    }
    val http = HttpClient(OkHttp) { install(ContentNegotiation) { json(jsonCodec) } }
    val client = InnerTube(httpClient = http)
    try {
        val value = withTimeoutOrNull(if (args[0] == "innertubex") 10000L else 5000L) {
            if (args[0] == "innertubex") inner(client, args[1], args[2]) else classic(client, args[1], args[2])
        }
        println(value?.toString() ?: "{}")
    } catch (_: Exception) { println("{}") }
    finally { client.close(); http.close() }
}
