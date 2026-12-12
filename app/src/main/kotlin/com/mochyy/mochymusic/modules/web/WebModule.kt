// a module added from a link: a service that answers search, stream, lyrics and song facts over plain http, no code of its own runs in mochy

package com.mochyy.mochymusic.modules.web

import android.content.res.Resources
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.LookModule
import com.mochyy.mochymusic.module.LyricsModule
import com.mochyy.mochymusic.module.MatchedTrack
import com.mochyy.mochymusic.module.MetadataModule
import com.mochyy.mochymusic.module.ModuleArt
import com.mochyy.mochymusic.module.ModuleChoice
import com.mochyy.mochymusic.module.ModuleField
import com.mochyy.mochymusic.module.ModuleFields
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleInfo
import com.mochyy.mochymusic.module.NO_ACCOUNT_LABEL
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.SourceStream
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.StreamOption
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackMetadata
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.modules.DeviceDecoders
import com.mochyy.mochymusic.modules.WebModuleHost
import com.mochyy.mochymusic.modules.validStreamAddress
import com.mochyy.mochymusic.modules.skin.ModuleSkin
import com.mochyy.mochymusic.modules.skin.SkinGlass
import com.mochyy.mochymusic.modules.skin.SkinParser
import com.mochyy.mochymusic.modules.skin.SkinSource
import com.mochyy.mochymusic.modules.skin.appliedLook
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.io.File
import java.net.URI
import java.net.URLEncoder

internal class WebModule(
    val base: String,
    private val manifest: WebModuleManifest,
    private val resources: Resources,
    // the pictures and fonts a zip brought, when it came as one
    files: File? = null,
) : SourceModule, LyricsModule, LookModule, MetadataModule, ModuleArt, ModuleFields, SkinSource {

    private val siteName = runCatching { URI(base).host }.getOrNull().orEmpty()

    override val info = ModuleInfo(
        id = WebModuleManifest.idFor(base, manifest),
        name = manifest.name.ifBlank { siteName },
        version = manifest.version.ifBlank { "1" },
        description = manifest.description.ifBlank { "Added from $siteName" },
        author = manifest.author,
    )

    override val skin: ModuleSkin? = SkinParser.parse(info.id, info.name, manifest.player, manifest.font, manifest.pages, files, base, manifest.actions, manifest.glass)

    override val icon: String? = resolveModuleArt(manifest.icon, files, base)

    override val banner: String? = resolveModuleArt(manifest.banner, files, base)

    override val adds: Set<ModuleFeature> = buildSet {
        if (manifest.playsSongs) add(ModuleFeature.AudioSource)
        if (manifest.hasLyrics) add(ModuleFeature.Lyrics)
        if (manifest.hasMetadata) add(ModuleFeature.Metadata)
        if (manifest.look.isNotEmpty() || skin != null || manifest.settings.any { it.changesLook }) add(ModuleFeature.Look)
    }

    // quality and atmos are the stream and mix choices for a module that plays songs, everything else is a field on its page
    private val settings = ManifestSettings(manifest, skip = if (manifest.playsSongs) setOf(QualityKey, AtmosKey) else emptySet())

    override val fields: List<ModuleField> get() = settings.fields

    override fun onFields(values: Map<String, String>) {
        settings.values = values
    }

    // the base look with whatever the picked settings lay over it, worked out again each time since a pick can change it
    override val look: Map<String, String> get() = appliedLook(settings.look(manifest.lookValues), skin)

    override val glass: SkinGlass? get() = settings.glass(skin?.glass)

    // read from resources each time so the chips follow the app's language
    override val choices: List<ModuleChoice>
        get() = if (ModuleFeature.AudioSource !in adds) emptyList() else listOf(
            ModuleChoice(
                ChoiceQuality, resources.getString(R.string.quality_module_stream),
                listOf(
                    option(OptionLossless, R.string.web_quality_lossless, R.string.web_quality_lossless_detail),
                    option(OptionHiRes, R.string.web_quality_hires, R.string.web_quality_hires_detail),
                    option(OptionHigh, R.string.web_quality_high, R.string.web_quality_high_detail),
                    option(OptionLow, R.string.web_quality_low, R.string.web_quality_low_detail),
                ),
            ),
            ModuleChoice(
                ChoiceMix, resources.getString(R.string.web_mix),
                listOf(
                    option(OptionStereo, R.string.web_mix_stereo, R.string.web_mix_stereo_detail),
                    option(OptionAtmos, R.string.web_mix_atmos, R.string.web_mix_atmos_detail),
                ),
            ),
        )

    private fun option(id: String, label: Int, detail: Int) = StreamOption(id, resources.getString(label), resources.getString(detail))

    private lateinit var host: ModuleHost
    // Scope the checked policy to this endpoint and installed manifest revision.
    private val downloadPolicyKey = "downloads_allowed:${base.hashCode()}:${manifest.version}:${manifest.downloadsAllowed}"
    @Volatile
    var downloadsAllowed: Boolean = manifest.downloadsAllowed
        private set

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private data class LookupKey(val track: TrackQuery, val tier: String, val atmos: Boolean)
    private data class DirectStream(val stream: SourceStream, val fetchedAt: Long)

    // Relay resolves a catalog match before the phone actually opens its audio.
    // A rejection applies only to this module, recording, tier and mix.
    private data class RelayRoute(val key: String, val token: String)
    private data class Rejection(val token: String, val url: String, val until: Long)
    private val relayRoutes = android.util.LruCache<String, RelayRoute>(32)
    private val rejections = android.util.LruCache<String, Rejection>(32)

    internal fun rejectWebStream(url: String): Boolean {
        // Search-only providers have no relay token. Forget just the matching
        // short-lived links so the next resolve asks for a fresh search result.
        val removed = synchronized(matches) {
            val keys = matches.snapshot().filterValues { it.direct?.stream?.url == url }.keys
            keys.forEach { matches.remove(it) }
            keys.isNotEmpty()
        }
        val route = relayRoutes.get(url) ?: return removed
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(rejections) {
            val previous = rejections.get(route.key)
            if (previous != null && previous.until > now) return false
            rejections.put(route.key, Rejection(route.token, url, now + 60_000L))
        }
        return true
    }

    // Keep only selected recordings. Mix flags and search-provided links belong to
    // that exact query and tier, never to an unrelated search with the same song ID.
    private data class Recording(val track: CatalogTrack, val immersive: Boolean, val direct: DirectStream?)
    private val matches = android.util.LruCache<LookupKey, Recording>(128)
    private val misses = android.util.LruCache<LookupKey, Long>(128)

    override fun attach(host: ModuleHost) {
        this.host = host
        downloadsAllowed = host.storage.get(downloadPolicyKey)?.toBooleanStrictOrNull() ?: manifest.downloadsAllowed
    }

    internal fun useInstalledDownloadPolicy() {
        host.storage.set(downloadPolicyKey, null)
        downloadsAllowed = manifest.downloadsAllowed
    }

    override fun accountState(): AccountState {
        val reason = host.storage.get("unreachable") ?: return AccountState.SignedIn(NO_ACCOUNT_LABEL)
        val markedAt = host.storage.get("unreachable_at")?.toLongOrNull() ?: 0L
        return if (System.currentTimeMillis() - markedAt < UnreachableRetryMs) AccountState.Expired(reason) else AccountState.SignedIn(NO_ACCOUNT_LABEL)
    }

    override suspend fun verifyAccount(): AccountState {
        val response = request("manifest.json")
        return if (response?.ok == true) {
            val checked = WebModuleManifest.parse(response.text)
            if (checked == null || WebModuleManifest.idFor(base, checked) != info.id) {
                val reason = "$siteName returned an invalid or mismatched module manifest"
                markUnreachable(reason)
                return AccountState.Expired(reason)
            }
            host.storage.set(downloadPolicyKey, checked.downloadsAllowed.toString())
            downloadsAllowed = checked.downloadsAllowed
            host.storage.set("unreachable", null)
            AccountState.SignedIn("$NO_ACCOUNT_LABEL · $siteName answers")
        } else {
            val reason = "$siteName didn't answer (${response?.code ?: "offline"})"
            markUnreachable(reason)
            AccountState.Expired(reason)
        }
    }

    override fun signOut() {
        matches.evictAll()
        misses.evictAll()
        relayRoutes.evictAll()
        rejections.evictAll()
    }

    // ---- songs ----------------------------------------------------------------------------------

    internal fun wantsPlayableAtmos(picks: Map<String, String>): Boolean =
        picks[ChoiceMix] == OptionAtmos && DeviceDecoders.canPlay(AtmosCodec)

    private suspend fun request(path: String): HttpResponse? = try {
        val request = HttpRequest("$base/$path", headers = headers)
        val webHost = host as? WebModuleHost
        if (webHost != null) webHost.request(request) else host.http(request)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    override suspend fun resolve(track: TrackQuery, picks: Map<String, String>): ResolveResult = diagnose(track, picks) {}

    override suspend fun diagnose(track: TrackQuery, picks: Map<String, String>, report: (DiagnosticStep) -> Unit): ResolveResult {
        if (ModuleFeature.AudioSource !in adds) return ResolveResult.Unavailable("${info.name} doesn't play songs")
        val tier = picks[ChoiceQuality]?.takeIf { it in TidalNames } ?: OptionLossless
        // the atmos mix only when this phone can decode it, otherwise the stereo one plays instead of silence
        val atmos = wantsPlayableAtmos(picks)
        val key = LookupKey(track, tier, atmos)
        val missedAt = misses.get(key)
        if (missedAt != null && android.os.SystemClock.elapsedRealtime() - missedAt < MissMemoryMs) {
            report(DiagnosticStep("Find the song", false, "Not on ${info.name}"))
            return ResolveResult.NotFound("Not on ${info.name}")
        }

        report(DiagnosticStep("Find the song", null, "Searching ${info.name}…"))
        val recording = matches.get(key)?.takeUnless { cached ->
            cached.direct?.let { android.os.SystemClock.elapsedRealtime() - it.fetchedAt >= DirectStreamMemoryMs } == true
        } ?: run {
            val query = "${track.artists.firstOrNull().orEmpty()} ${TrackMatcher.core(track.title)}".trim()
            val response = request("search?q=${enc(query)}&${paramsFor(tier, atmos)}") ?: run {
                report(DiagnosticStep("Find the song", false, "$siteName didn't answer"))
                markUnreachable("$siteName didn't answer")
                return ResolveResult.Unavailable("$siteName didn't answer")
            }
            if (!response.ok) {
                report(DiagnosticStep("Find the song", false, "$siteName answered ${response.code}"))
                return ResolveResult.Unavailable("$siteName answered ${response.code}")
            }
            host.storage.set("unreachable", null)
            val tracks = tracksIn(response.text)
            if (tracks == null) {
                val reason = "$siteName returned an unreadable search response"
                report(DiagnosticStep("Find the song", false, reason))
                return ResolveResult.Unavailable(reason)
            }
            val rows = tracks.associateBy { it.track }
            val ranked = TrackMatcher.ranked(track, tracks.map { it.track }).mapNotNull { rows[it.track] }
            val best = ranked.firstOrNull { it.immersive == atmos } ?: ranked.firstOrNull()
            if (best == null) {
                misses.put(key, android.os.SystemClock.elapsedRealtime())
                report(DiagnosticStep("Find the song", false, "No matching recording of “${track.title}”"))
                return ResolveResult.NotFound("No matching recording on ${info.name}")
            }
            misses.remove(key)
            matches.put(key, best)
            best
        }
        val found = recording.track
        report(DiagnosticStep("Find the song", true, "${found.title} · ${found.artist}"))

        report(DiagnosticStep("Stream", null, "Asking for the stream…"))
        val asTiered = streamFor(recording, tier, atmos, allowDirect = true)
        // Some tracks lack a Hi-Res stream, and some phones cannot decode the one offered.
        // Try the same recording in standard lossless before giving up on this provider.
        val needsLosslessFallback = tier == OptionHiRes &&
            (asTiered == null || !DeviceDecoders.canPlay(asTiered)) &&
            qualityValue(tier) != qualityValue(OptionLossless)
        val stream = if (needsLosslessFallback) {
            val lossless = streamFor(recording, OptionLossless, atmos, allowDirect = false)
            lossless?.takeIf { DeviceDecoders.canPlay(it) } ?: asTiered ?: lossless
        } else asTiered
        if (stream == null) {
            synchronized(matches) { if (matches.get(key) === recording) matches.remove(key) }
            report(DiagnosticStep("Stream", false, "$siteName gave no stream Pippo can play"))
            return ResolveResult.Unavailable("$siteName gave no stream Pippo can play")
        }
        report(DiagnosticStep("Stream", true, stream.qualityLabel))
        return ResolveResult.Found(
            stream.copy(
                matched = MatchedTrack(
                    id = found.id,
                    title = found.title,
                    artist = found.artist,
                    album = found.album,
                    durationMs = found.durationMs,
                    confidence = TrackMatcher.score(track, found),
                ),
            ),
        )
    }

    // the service's own settings as people set them (or their defaults), then the picked quality and mix in the words the service declared for them
    private fun paramsFor(tier: String, atmos: Boolean): String {
        val params = LinkedHashMap<String, String>()
        manifest.settings.forEach { setting -> setting.defaultValue?.takeIf { setting.key.isNotBlank() }?.let { params[setting.key] = it } }
        params.putAll(settings.current().filterValues { it.isNotEmpty() })
        params[manifest.setting(QualityKey)?.key ?: QualityKey] = qualityValue(tier)
        val atmosKey = manifest.setting(AtmosKey)?.key ?: AtmosKey
        val mix = atmosValue(atmos)
        if (mix != null) params[atmosKey] = mix else params.remove(atmosKey)
        return params.entries.joinToString("&") { (key, value) -> "${enc(key)}=${enc(value)}" }
    }

    // the declared option nearest the picked quality; a service that declares none gets tidal's names, which most of them use
    private fun qualityValue(tier: String): String {
        val setting = manifest.setting(QualityKey)
        val offered = setting?.values.orEmpty()
        if (offered.isEmpty()) return TidalNames.getValue(tier)
        val hiRes = offered.filter { HiResWords.containsMatchIn(it) }
        val lossless = offered.filter { LosslessWords.containsMatchIn(it) && it !in hiRes }
        val lossy = offered.filter { it !in hiRes && it !in lossless }
        val high = lossy.firstOrNull { HighWords.containsMatchIn(it) }
        return when (tier) {
            OptionHiRes -> hiRes.firstOrNull() ?: lossless.firstOrNull()
            OptionLossless -> lossless.firstOrNull() ?: hiRes.firstOrNull()
            OptionLow -> lossy.firstOrNull { LowWords.containsMatchIn(it) } ?: high
            else -> high ?: lossy.firstOrNull()
        } ?: setting?.defaultValue ?: offered.first()
    }

    // the atmos switch in the service's own words; a service with no such switch only hears about atmos when it's wanted
    private fun atmosValue(atmos: Boolean): String? {
        val setting = manifest.setting(AtmosKey)
        val offered = setting?.values.orEmpty()
        return when {
            atmos -> offered.firstOrNull { AtmosOnWords.matches(it) } ?: "auto"
            setting != null -> offered.firstOrNull { AtmosOffWords.matches(it) } ?: "0"
            else -> null
        }
    }

    private fun tracksIn(text: String): List<Recording>? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val tracks = root["tracks"] as? JsonArray ?: return null
        return tracks.mapNotNull { element ->
            val t = element as? JsonObject ?: return@mapNotNull null
            val id = t.string("id") ?: return@mapNotNull null
            // seconds, though a few services send milliseconds
            val duration = (t["duration"] as? JsonPrimitive)?.doubleOrNull?.let { if (it > 10_000) it.toLong() else (it * 1000).toLong() }
            val track = CatalogTrack(
                id = id,
                title = t.string("title") ?: return@mapNotNull null,
                artist = t.string("artist").orEmpty(),
                album = t.string("album"),
                durationMs = duration,
                isrc = t.string("isrc"),
            )
            val immersive = t.marksAtmos()
            val direct = t.string("streamURL")?.takeIf { !t.isEncrypted() && validStreamAddress(it) }?.let {
                DirectStream(streamOf(it, t, immersive), android.os.SystemClock.elapsedRealtime())
            }
            Recording(track, immersive, direct)
        }
    }

    private suspend fun streamFor(recording: Recording, tier: String, atmos: Boolean, allowDirect: Boolean): SourceStream? {
        val track = recording.track
        val rowIsAtmos = recording.immersive
        val key = "$tier|$atmos|${track.id}"
        val rejection = rejections.get(key)?.takeIf { it.until > android.os.SystemClock.elapsedRealtime() }
        val direct = recording.direct
        if (allowDirect && direct != null && rejection == null &&
            android.os.SystemClock.elapsedRealtime() - direct.fetchedAt < DirectStreamMemoryMs) {
            return direct.stream
        }
        val exclude = rejection?.let { "&rejectedRoute=${it.token}" }.orEmpty()
        val response = request("stream/${enc(track.id)}?${paramsFor(tier, atmos)}$exclude")
        if (response == null || !response.ok) return null
        val answer = runCatching { json.parseToJsonElement(response.text) as? JsonObject }.getOrNull() ?: return null
        // a locked stream would need keys mochy doesn't have
        if (answer.isEncrypted()) return null
        val url = answer.string("url")?.takeIf(::validStreamAddress) ?: return null
        if (siteName == "flac-relay.onrender.com") {
            val route = answer.string("relayRoute")?.takeIf { RelayRoutePattern.matches(it) }
            if (rejection != null && (url == rejection.url || route == rejection.token)) return null
            if (route != null) relayRoutes.put(url, RelayRoute(key, route))
        }
        return streamOf(url, answer, rowIsAtmos)
    }

    private fun JsonObject.isEncrypted(): Boolean {
        val flag = this["encrypted"] ?: return false
        return flag !is JsonPrimitive || flag.contentOrNull.orEmpty().trim().lowercase() !in setOf("", "false", "none", "0")
    }

    private fun streamOf(url: String, answer: JsonObject, rowIsAtmos: Boolean): SourceStream {
        val stated = listOfNotNull(answer.string("manifest"), answer.string("mediaType"), answer.string("format")).joinToString(" ").lowercase()
        val path = java.net.URI(url).path.orEmpty().lowercase()
        val format = when {
            "hls" in stated || "m3u8" in stated || path.endsWith(".m3u8") -> StreamFormat.Hls
            "dash" in stated || "mpd" in stated || path.endsWith(".mpd") -> StreamFormat.Dash
            else -> StreamFormat.Progressive
        }
        val named = listOfNotNull(
            answer.string("codec"), answer.string("fileCodec"), answer.string("format"), path.substringAfterLast('.', "")
        ).firstNotNullOfOrNull(::codecName)
        // an atmos dash stream often names no codec at all, only its mix says what it is
        val codec = if ((rowIsAtmos || answer.marksAtmos()) && (named == null || named == "E-AC-3")) AtmosCodec else named
        // some services only write "24-bit 96 kHz" in their quality text, and the decoder check needs the rate
        val qualityText = listOfNotNull(answer.string("quality"), answer.string("streamQuality"), answer.string("audioQuality")).joinToString(" ")
        val rate = (answer["sampleRate"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it > 0 }?.let { if (it < 1000) (it * 1000).toInt() else it.toInt() }
            ?: KhzLabel.find(qualityText)?.groupValues?.get(1)?.toDoubleOrNull()?.let { (it * 1000).toInt() }
        val bits = (answer["bitDepth"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 1.0..64.0 }?.toInt()
            ?: BitsLabel.find(qualityText)?.groupValues?.get(1)?.toIntOrNull()
        val quality = listOfNotNull(answer.string("quality"), answer.string("audioQuality")).firstOrNull { it.isNotBlank() }
        val label = quality ?: listOfNotNull(codec, bits?.let { "$it-bit" }, rate?.let { "${it / 1000.0} kHz".replace(".0 ", " ") }).joinToString(" · ").ifEmpty { "Stream" }
        return SourceStream(
            url = url,
            format = format,
            sourceLabel = info.name,
            qualityLabel = label,
            codec = codec,
            sampleRateHz = rate,
            matched = MatchedTrack("", "", "", null, null, 0f),
        )
    }

    private fun codecName(raw: String): String? = when (raw.lowercase().trim()) {
        "flac" -> "FLAC"
        "alac" -> "ALAC"
        "aac", "mp4a", "m4a", "mp4" -> "AAC"
        "opus", "webm" -> "Opus"
        "mp3", "mpeg" -> "MP3"
        // the player's badge names, so the decoder check and the badge read the same word
        "eac3-joc", "eac3_joc", "ec3-joc", "ec+3", "atmos" -> AtmosCodec
        "eac3", "ec-3", "e-ac-3" -> "E-AC-3"
        "ac3", "ac-3" -> "AC-3"
        else -> null
    }

    // atmos shows up in a flag, a mix list, or a quality name, depending on the service and on row or stream
    private fun JsonObject.marksAtmos(): Boolean {
        if ((this["atmos"] as? JsonPrimitive)?.booleanOrNull == true) return true
        val modes = (this["audioModes"] as? JsonArray)?.joinToString(" ") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
        val text = listOfNotNull(string("audioMode"), modes, string("audioQuality"), string("quality"), string("streamQuality"), string("codec"), string("format"))
        return AtmosWords.containsMatchIn(text.joinToString(" "))
    }

    // ---- lyrics ---------------------------------------------------------------------------------

    override suspend fun lyrics(track: TrackQuery): String? {
        if (ModuleFeature.Lyrics !in adds) return null
        val response = request("lyrics?${songParams(track)}")
        if (response == null || !response.ok) return null
        val answer = runCatching { json.parseToJsonElement(response.text) as? JsonObject }.getOrNull()
            ?: return response.text.takeIf { it.isNotBlank() && !it.trimStart().startsWith("{") }
        // timed lyrics first, plain ones when that's all there is
        return listOf("syncedLyrics", "lrc", "lyrics", "plainLyrics").firstNotNullOfOrNull { answer.string(it)?.takeIf(String::isNotBlank) }
    }

    // ---- song facts -----------------------------------------------------------------------------

    override suspend fun metadata(track: TrackQuery): TrackMetadata? {
        if (ModuleFeature.Metadata !in adds) return null
        val response = request("metadata?${songParams(track)}")
        if (response == null || !response.ok) return null
        val o = runCatching { json.parseToJsonElement(response.text) as? JsonObject }.getOrNull() ?: return null
        val found = TrackMetadata(
            album = o.string("album"),
            releaseDate = o.string("releaseDate") ?: o.string("released") ?: o.string("year"),
            genres = o.list("genres").ifEmpty { listOfNotNull(o.string("genre")) },
            writers = o.list("writers"),
            producers = o.list("producers"),
            label = o.string("label"),
            about = o.string("about") ?: o.string("description"),
            coverUrl = (o.string("coverUrl") ?: o.string("cover") ?: o.string("artwork"))?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
            isrc = o.string("isrc"),
        )
        // an answer with nothing in it is the same as not knowing the song
        return found.takeIf { it != TrackMetadata() }
    }

    // what the song is, the way the lyrics and facts calls send it, followed by the module's own settings
    private fun songParams(track: TrackQuery): String = buildList {
        add("title=${enc(track.title)}")
        add("artist=${enc(track.artists.joinToString(", "))}")
        track.album?.let { add("album=${enc(it)}") }
        track.durationMs?.let { add("duration=${it / 1000}") }
        track.isrc?.let { add("isrc=${enc(it)}") }
        settings.current().forEach { (key, value) -> if (value.isNotEmpty()) add("${enc(key)}=${enc(value)}") }
    }.joinToString("&")

    // a list of names, or one string with commas in it, the way services write them
    private fun JsonObject.list(name: String): List<String> = when (val value = this[name]) {
        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
        is JsonPrimitive -> value.contentOrNull?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        else -> emptyList()
    }

    private fun markUnreachable(reason: String) {
        host.storage.set("unreachable", reason)
        host.storage.set("unreachable_at", System.currentTimeMillis().toString())
    }

    private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun enc(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    private companion object {
        private val RelayRoutePattern = Regex("[a-f0-9]{32}")
        const val DirectStreamMemoryMs = 60_000L
        const val MissMemoryMs = 30L * 60 * 1000
        const val UnreachableRetryMs = 10L * 60 * 1000
        val headers = mapOf("Accept" to "application/json", "User-Agent" to "Pippo")

        // the id the audio quality page looks for to list a module's qualities
        const val ChoiceQuality = "quality"
        const val OptionLossless = "lossless"
        const val OptionHiRes = "hires"
        const val OptionHigh = "high"
        const val OptionLow = "low"
        const val ChoiceMix = "mix"
        const val OptionStereo = "stereo"
        const val OptionAtmos = "atmos"

        const val QualityKey = "quality"
        const val AtmosKey = "atmos"
        const val AtmosCodec = "DOLBY ATMOS"

        val TidalNames = mapOf(OptionLossless to "LOSSLESS", OptionHiRes to "HI_RES_LOSSLESS", OptionHigh to "HIGH", OptionLow to "LOW")
        val HiResWords = Regex("""hi[-_ ]?res|24[-_ ]?bit|max""", RegexOption.IGNORE_CASE)
        val LosslessWords = Regex("""lossless|flac|alac|hi[-_ ]?fi|\bcd\b|16[-_ ]?bit""", RegexOption.IGNORE_CASE)
        val HighWords = Regex("""high|320|256|normal|standard""", RegexOption.IGNORE_CASE)
        val LowWords = Regex("""low|96|128|min""", RegexOption.IGNORE_CASE)
        val AtmosOnWords = Regex("""auto|on|1|true|yes|always""", RegexOption.IGNORE_CASE)
        val AtmosOffWords = Regex("""off|0|false|no|none|never|stereo""", RegexOption.IGNORE_CASE)
        val AtmosWords = Regex("""atmos|joc|ec\+3""", RegexOption.IGNORE_CASE)
        val KhzLabel = Regex("""([\d.]+)\s*kHz""", RegexOption.IGNORE_CASE)
        val BitsLabel = Regex("""(\d{2})\s*-?\s*bit""", RegexOption.IGNORE_CASE)
    }
}
