package com.bhavishyadalal.pippo.eq

import android.content.Context
import androidx.core.content.edit
import com.bhavishyadalal.pippo.eq.audio.Biquad
import com.bhavishyadalal.pippo.eq.audio.LoudnessParams
import com.bhavishyadalal.pippo.eq.audio.PeakLimiter
import com.bhavishyadalal.pippo.eq.audio.ReplayGainMode
import com.bhavishyadalal.pippo.eq.audio.ReplayGainParams
import com.bhavishyadalal.pippo.eq.audio.ResponseCurve
import com.bhavishyadalal.pippo.eq.audio.SpatialMode
import com.bhavishyadalal.pippo.eq.audio.SpatialParams
import com.bhavishyadalal.pippo.eq.audio.VolumeCurve
import com.bhavishyadalal.pippo.eq.autoeq.AutoEqTuning
import com.bhavishyadalal.pippo.eq.autoeq.HeadphoneForm
import com.bhavishyadalal.pippo.eq.data.EQProfileRepository
import com.bhavishyadalal.pippo.eq.data.FilterType
import com.bhavishyadalal.pippo.eq.data.ParametricEQ
import com.bhavishyadalal.pippo.eq.data.ParametricEQBand
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.pow

/** what sonic, the player's speed stage, can do */
const val MinSpeed = 0.1f
const val MaxSpeed = 8f

internal fun Float.safeAudio(default: Float, min: Float, max: Float): Float = if (isFinite()) coerceIn(min, max) else default
private fun ParametricEQBand.isValidAudioBand(): Boolean = frequency.isFinite() && frequency > 0.0 && gain.isFinite() && q.isFinite() && q > 0.0

/** a headphone correction picked from the autoeq database, with the filters it came to */
@Serializable
data class AutoEqCorrection(
    val model: String,
    val source: String,
    val rig: String? = null,
    val path: String,
    val form: HeadphoneForm = HeadphoneForm.OverEar,
    val tuning: AutoEqTuning = AutoEqTuning(),
    val filters: List<ParametricEQBand>,
    val preamp: Double,
)

@Serializable
data class EqPreset(
    val id: String,
    val name: String,
    val nodes: List<ParametricEQBand>,
    val preamp: Double = 0.0,
)

@Serializable
data class EqSettings(
    val enabled: Boolean = false,
    /** the user's own curve: the graph's nodes and the bands' sliders are the same list */
    val nodes: List<ParametricEQBand> = EqPresets.flatNodes(),
    val preamp: Double = 0.0,
    /** pulls the level down by the part of the boost the limiter can't catch, so nothing clips */
    val autoPreamp: Boolean = true,
    /** the preset the curve still matches; null once it's been edited */
    val presetId: String? = EqPresets.FlatId,
    val correction: AutoEqCorrection? = null,
    val correctionEnabled: Boolean = true,
)

@Serializable
data class LoudnessSettings(
    val enabled: Boolean = false,
    val boostDb: Float = 4f,
    val compression: Float = 0.3f,
) {
    fun toParams() = LoudnessParams(enabled, boostDb.safeAudio(4f, 0f, 12f), compression.safeAudio(0.3f, 0f, 1f))
}

@Serializable
data class SpatialSettings(
    val enabled: Boolean = false,
    val mode: SpatialMode = SpatialMode.Crossfeed,
    val cutoffHz: Float = 700f,
    val feedDb: Float = 4.5f,
    val speakerAngle: Float = 30f,
    val amount: Float = 1f,
    /** dolby atmos / surround rendered binaurally by mochy rather than by the device */
    val surround: Boolean = false,
    /** both ears hear the whole mix */
    val mono: Boolean = false,
) {
    fun toParams() = SpatialParams(enabled, mode, cutoffHz.safeAudio(700f, 300f, 2000f), feedDb.safeAudio(4.5f, 1f, 15f), speakerAngle.safeAudio(30f, 5f, 90f), amount.safeAudio(1f, 0f, 1f), surround, mono)
}

/** "even out songs" for files that carry replaygain (monochrome's flacs, many local files) */
@Serializable
data class NormalizeSettings(
    val replayGainMode: ReplayGainMode = ReplayGainMode.Track,
    val preampDb: Float = 3f,
) {
    fun toParams() = ReplayGainParams(replayGainMode, preampDb.safeAudio(3f, -24f, 24f))
}

@Serializable
data class PlaybackSettings(
    val speed: Float = 1f,
    /** off: pitch follows speed, like a record played fast or slow */
    val preservePitch: Boolean = true,
    /** semitones, while pitch is preserved */
    val pitchSemitones: Float = 0f,
) {
    val pitch: Float
        get() = if (preservePitch) 2f.pow(pitchSemitones / 12f) else speed

    val isNormal: Boolean get() = speed == 1f && pitch == 1f

    fun normalized(): PlaybackSettings = copy(
        speed = if (speed.isFinite()) speed.coerceIn(MinSpeed, MaxSpeed) else 1f,
        pitchSemitones = if (pitchSemitones.isFinite()) pitchSemitones.coerceIn(-12f, 12f) else 0f,
    )
}

@Serializable
data class VolumeSettings(
    val enabled: Boolean = false,
    val exponent: Float = 2f,
    val limit: Float = 1f,
) {
    fun toCurve() = VolumeCurve(enabled, exponent.takeIf { it.isFinite() && it > 0f } ?: 2f, limit.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f)
}

/** Audio Lab settings are applied live and each changed preference is submitted for persistence. */
@Singleton
class AudioLabStore @Inject constructor(
    @ApplicationContext context: Context,
    private val equalizerService: EqualizerService,
    private val audioFx: AudioFxService,
    private val legacyProfiles: EQProfileRepository,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("audio_lab", Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val saveLock = Any()
    private val pendingWrites = linkedMapOf<String, () -> Boolean>()
    private val wakeWriter = Channel<Unit>(Channel.CONFLATED)
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastSaveNotice = -10_000L
    private val headroomCurve = ResponseCurve(ResponseCurve.logSpaced(160))
    private val boostRoom = headroomCurve.frequencies.map(PeakLimiter::boostRoomDb).toDoubleArray()

    private val _eq = MutableStateFlow(load("eq") ?: EqSettings())
    val eq: StateFlow<EqSettings> = _eq.asStateFlow()

    // the playing song's own preset from its edit sheet, heard instead of the curve above; never saved, the service sets it per song
    private val _songPreset = MutableStateFlow<EqPreset?>(null)
    val songPreset: StateFlow<EqPreset?> = _songPreset.asStateFlow()

    private val _reverb = MutableStateFlow(load("reverb") ?: ReverbSettings())
    val reverb: StateFlow<ReverbSettings> = _reverb.asStateFlow()

    private val _presets = MutableStateFlow(load<List<EqPreset>>("presets") ?: emptyList())
    val presets: StateFlow<List<EqPreset>> = _presets.asStateFlow()

    private val _loudness = MutableStateFlow(load("loudness") ?: LoudnessSettings())
    val loudness: StateFlow<LoudnessSettings> = _loudness.asStateFlow()

    private val _spatial = MutableStateFlow(load("spatial") ?: SpatialSettings())
    val spatial: StateFlow<SpatialSettings> = _spatial.asStateFlow()

    /** MusicService applies this to whichever player is playing */
    private val _playback = MutableStateFlow((load<PlaybackSettings>("playback") ?: PlaybackSettings()).normalized())
    val playback: StateFlow<PlaybackSettings> = _playback.asStateFlow()

    private val _volume = MutableStateFlow(load("volume") ?: VolumeSettings())
    val volume: StateFlow<VolumeSettings> = _volume.asStateFlow()

    private val _normalize = MutableStateFlow(load("normalize") ?: NormalizeSettings())
    val normalize: StateFlow<NormalizeSettings> = _normalize.asStateFlow()

    /** whether anything here changes the sound: offloaded playback skips every effect, so it has to stay off while this is true */
    val shapesSound: Flow<Boolean> = combine(eq, reverb, loudness, spatial, songPreset) { eq, reverb, loudness, spatial, songPreset ->
        eq.enabled || songPreset != null || reverb.enabled || loudness.enabled || spatial.enabled || spatial.mono || spatial.surround
    }.distinctUntilChanged()

    init {
        migrateLegacyEqualizer()
        saveScope.launch {
            for (signal in wakeWriter) {
                delay(50)
                val batch = synchronized(saveLock) { pendingWrites.toMap().also { pendingWrites.clear() } }
                for ((key, write) in batch) {
                    try {
                        if (!write()) throw java.io.IOException("Audio settings commit failed")
                    } catch (error: Exception) {
                        Timber.tag("AudioLab").e(error, "Couldn't save %s", key)
                        reportSaveFailure()
                    }
                }
            }
        }
        pushEq()
        pushFx()
    }

    fun updateReverb(transform: (ReverbSettings) -> ReverbSettings) {
        _reverb.update(transform)
        pushFx()
        persist("reverb", ReverbSettings.serializer(), _reverb)
    }

    fun updateLoudness(transform: (LoudnessSettings) -> LoudnessSettings) {
        _loudness.update(transform)
        pushFx()
        persist("loudness", LoudnessSettings.serializer(), _loudness)
    }

    fun updateSpatial(transform: (SpatialSettings) -> SpatialSettings) {
        _spatial.update(transform)
        pushFx()
        persist("spatial", SpatialSettings.serializer(), _spatial)
    }

    fun updatePlayback(transform: (PlaybackSettings) -> PlaybackSettings) {
        _playback.update { transform(it).normalized() }
        persist("playback", PlaybackSettings.serializer(), _playback)
    }

    fun updateNormalize(transform: (NormalizeSettings) -> NormalizeSettings) {
        _normalize.update(transform)
        pushFx()
        persist("normalize", NormalizeSettings.serializer(), _normalize)
    }

    fun updateVolume(transform: (VolumeSettings) -> VolumeSettings) {
        _volume.update(transform)
        pushFx()
        persist("volume", VolumeSettings.serializer(), _volume)
    }

    fun updateEq(transform: (EqSettings) -> EqSettings) {
        _eq.update(transform)
        pushEq()
        persist("eq", EqSettings.serializer(), _eq)
    }

    fun savePreset(name: String) {
        val current = _eq.value
        if (name.isBlank()) return
        val preset = EqPreset("user_${java.util.UUID.randomUUID()}", name.trim(), current.nodes, current.preamp)
        _presets.update { it + preset }
        _eq.update { it.copy(presetId = preset.id) }
        pushEq()
        persistEqAndPresets()
    }

    // a song's own preset while it plays, null to go back to the user's curve; the headphone correction stays on either way
    fun useSongPreset(preset: EqPreset?) {
        if (_songPreset.value == preset) return
        _songPreset.value = preset
        pushEq()
    }

    // a built in or saved preset by its id, as the song edit sheet stores it
    fun presetById(id: String): EqPreset? =
        _presets.value.firstOrNull { it.id == id }
            ?: EqPresets.BuiltIn.firstOrNull { it.id == id }?.let { EqPreset(it.id, it.name, it.nodes) }

    fun deletePreset(id: String) {
        _presets.update { list -> list.filterNot { it.id == id } }
        if (_eq.value.presetId == id) {
            _eq.update { it.copy(presetId = null) }
            pushEq()
        }
        persistEqAndPresets()
    }

    /** the db the auto preamp takes off for settings (0 or less): only the boost the limiter can't catch, taking off all of it left a bass boost no louder than no eq */
    fun autoHeadroom(settings: EqSettings = _eq.value): Double = synchronized(headroomCurve) {
        val response = headroomCurve.response(audibleBands(settings))
        var over = 0.0
        for (i in response.indices) if (response[i].isFinite()) over = max(over, response[i] - boostRoom[i])
        -over
    }

    /** what the processors play for settings; null is a straight wire */
    fun design(settings: EqSettings): ParametricEQ? {
        if (!settings.enabled) return null
        val bands = audibleBands(settings)
        val correctionOn = settings.correctionEnabled && settings.correction != null
        val headroom = when {
            settings.autoPreamp -> autoHeadroom(settings)
            correctionOn -> settings.correction.preamp
            else -> 0.0
        }
        val preamp = ((settings.preamp.takeIf { it.isFinite() } ?: 0.0).coerceIn(-60.0, 24.0) +
            (headroom.takeIf { it.isFinite() } ?: 0.0).coerceIn(-120.0, 24.0)).coerceIn(-120.0, 24.0)
        if (bands.isEmpty() && preamp == 0.0) return null
        return ParametricEQ(preamp = preamp, bands = bands)
    }

    private fun audibleBands(settings: EqSettings): List<ParametricEQBand> {
        val own = settings.nodes.filter { it.isValidAudioBand() && Biquad.isAudible(it) }
        val correction = if (settings.correctionEnabled) settings.correction?.filters.orEmpty() else emptyList()
        return (own + correction.filter { it.isValidAudioBand() && Biquad.isAudible(it) }).map {
            it.copy(frequency = it.frequency.coerceIn(10.0, 96_000.0), gain = it.gain.coerceIn(-30.0, 30.0), q = it.q.coerceIn(0.05, 30.0))
        }
    }

    private fun pushEq() {
        val song = _songPreset.value
        val playing = if (song == null) _eq.value else _eq.value.copy(enabled = true, nodes = song.nodes, preamp = song.preamp, presetId = song.id)
        equalizerService.apply(design(playing))
    }

    private fun pushFx() {
        audioFx.reverb = _reverb.value.toParams()
        audioFx.loudness = _loudness.value.toParams()
        audioFx.spatial = _spatial.value.toParams()
        audioFx.replayGain = _normalize.value.toParams()
        val curve = _volume.value.toCurve()
        if (curve != audioFx.volumeCurve) audioFx.volumeCurve = curve
    }

    // Apply DSP live, serialize and durably commit on one IO worker. Latest state per key wins.
    private fun enqueueSave(key: String, write: () -> Boolean) {
        synchronized(saveLock) { pendingWrites[key] = write }
        wakeWriter.trySend(Unit)
    }

    private fun <T> persist(key: String, serializer: kotlinx.serialization.KSerializer<T>, state: StateFlow<T>) {
        if (key == "eq") { persistEqAndPresets(); return }
        enqueueSave(key) { prefs.edit().putString(key, json.encodeToString(serializer, state.value)).commit() }
    }

    private fun persistEqAndPresets() {
        enqueueSave("eq") {
            prefs.edit()
                .putString("eq", json.encodeToString(EqSettings.serializer(), _eq.value))
                .putString("presets", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(EqPreset.serializer()), _presets.value))
                .commit()
        }
    }

    private fun reportSaveFailure() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSaveNotice < 3_000L) return
        lastSaveNotice = now
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(appContext, com.bhavishyadalal.pippo.R.string.pippo_settings_save_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private inline fun <reified T> load(key: String): T? = runCatching {
        prefs.getString(key, null)?.let { json.decodeFromString<T>(it) }
    }.onFailure { e -> Timber.tag("AudioLab").w(e, "Couldn't read saved $key") }.getOrNull()

    /** brings over the old 10-band screen's curve and any profiles saved with it, once */
    private fun migrateLegacyEqualizer() {
        if (prefs.getBoolean("migrated_legacy_eq", false)) return
        runCatching {
            val legacyActive = legacyProfiles.getActiveProfile()
            if (prefs.getString("eq", null) == null && legacyActive != null && legacyActive.bands.isNotEmpty()) {
                _eq.value = EqSettings(
                    enabled = true,
                    nodes = legacyActive.bands,
                    preamp = legacyActive.preamp,
                    presetId = null,
                )
            }
            val saved = legacyProfiles.getSortedProfiles().filter { it.id != "musicfy_custom_eq" && it.bands.isNotEmpty() }
            if (saved.isNotEmpty()) {
                _presets.update { existing ->
                    (existing + saved.map { p -> EqPreset("legacy_${p.id}", p.name, p.bands, p.preamp) }).distinctBy { it.id }
                }
            }
            // Persist the completion marker and migrated data together.
            val committed = prefs.edit()
                .putString("eq", json.encodeToString(EqSettings.serializer(), _eq.value))
                .putString("presets", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(EqPreset.serializer()), _presets.value))
                .putBoolean("migrated_legacy_eq", true)
                .commit()
            if (!committed) {
                prefs.edit().remove("migrated_legacy_eq").apply()
                throw java.io.IOException("Couldn't persist legacy equalizer migration")
            }
        }.onFailure { Timber.tag("AudioLab").w(it, "Legacy equalizer migration failed") }
    }
}

/** the built-in curves, as gains for the ten classic bands */
object EqPresets {
    const val FlatId = "flat"

    val Frequencies = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    private const val OctaveQ = 1.41

    class Preset(val id: String, val name: String, val gains: DoubleArray) {
        val nodes: List<ParametricEQBand> get() = nodesFor(gains)
    }

    fun nodesFor(gains: DoubleArray): List<ParametricEQBand> = Frequencies.mapIndexed { i, f ->
        ParametricEQBand(frequency = f, gain = gains.getOrElse(i) { 0.0 }, q = OctaveQ, filterType = FilterType.PK)
    }

    fun flatNodes(): List<ParametricEQBand> = nodesFor(DoubleArray(Frequencies.size))

    val BuiltIn = listOf(
        Preset(FlatId, "Flat", doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
        Preset("acoustic", "Acoustic", doubleArrayOf(4.5, 4.5, 3.5, 1.0, 1.5, 1.5, 3.0, 3.5, 3.0, 1.5)),
        Preset("bass_boost", "Bass Booster", doubleArrayOf(5.5, 4.5, 3.5, 2.5, 1.2, 0.0, 0.0, 0.0, 0.0, 0.0)),
        Preset("bass_cut", "Bass Reducer", doubleArrayOf(-5.5, -4.5, -3.5, -2.5, -1.2, 0.0, 0.0, 0.0, 0.0, 0.0)),
        Preset("classical", "Classical", doubleArrayOf(4.5, 3.5, 3.0, 2.5, -1.5, -1.5, 0.0, 2.0, 3.0, 3.5)),
        Preset("dance", "Dance", doubleArrayOf(3.5, 6.5, 5.0, 0.0, 2.0, 3.5, 5.0, 4.5, 3.5, 0.0)),
        Preset("deep", "Deep", doubleArrayOf(5.0, 3.5, 1.5, 1.0, 3.0, 2.5, 1.5, -2.0, -3.5, -4.5)),
        Preset("electronic", "Electronic", doubleArrayOf(4.5, 4.0, 1.5, 0.0, -2.0, 2.0, 1.0, 1.5, 4.5, 5.0)),
        Preset("hiphop", "Hip-Hop", doubleArrayOf(5.0, 4.0, 1.5, 3.0, -1.0, -1.0, 1.5, -0.5, 2.0, 3.0)),
        Preset("jazz", "Jazz", doubleArrayOf(4.0, 3.0, 1.5, 2.0, -1.5, -1.5, 0.0, 1.5, 3.0, 3.5)),
        Preset("loudness", "Loudness", doubleArrayOf(6.0, 4.0, 0.0, 0.0, -2.0, 0.0, -1.0, -5.0, 5.0, 1.0)),
        Preset("lounge", "Lounge", doubleArrayOf(-3.0, -1.5, -0.5, 1.5, 4.0, 2.5, 0.0, -1.5, 2.0, 1.0)),
        Preset("piano", "Piano", doubleArrayOf(3.0, 2.0, 0.0, 2.5, 3.0, 1.5, 3.5, 4.5, 3.0, 3.5)),
        Preset("pop", "Pop", doubleArrayOf(-1.5, -1.0, 0.0, 2.0, 4.0, 4.0, 2.0, 0.0, -1.0, -1.5)),
        Preset("rnb", "R&B", doubleArrayOf(2.5, 7.0, 5.5, 1.5, -2.5, -1.5, 2.5, 3.0, 3.0, 3.5)),
        Preset("rock", "Rock", doubleArrayOf(5.0, 4.0, 3.0, 1.5, -0.5, -1.0, 0.5, 2.5, 3.5, 4.5)),
        Preset("small_speakers", "Small Speakers", doubleArrayOf(5.5, 4.0, 3.5, 2.5, 1.0, 0.0, -1.0, -2.0, -3.5, -4.0)),
        Preset("spoken", "Spoken Word", doubleArrayOf(-3.5, -0.5, 0.0, 0.5, 3.5, 4.5, 5.0, 4.0, 2.5, 0.0)),
        Preset("treble_boost", "Treble Booster", doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 2.5, 3.5, 4.5, 5.5)),
        Preset("treble_cut", "Treble Reducer", doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, -1.0, -2.5, -3.5, -4.5, -5.5)),
        Preset("vocal", "Vocal Booster", doubleArrayOf(-1.5, -3.0, -3.0, 1.5, 3.5, 3.5, 3.0, 1.5, 0.0, -1.5)),
    )
}
