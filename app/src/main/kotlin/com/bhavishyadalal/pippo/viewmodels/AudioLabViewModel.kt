// AudioLabViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import android.content.Context
import com.bhavishyadalal.pippo.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bhavishyadalal.pippo.eq.AudioLabStore
import com.bhavishyadalal.pippo.eq.AutoEqCorrection
import com.bhavishyadalal.pippo.eq.EqPresets
import com.bhavishyadalal.pippo.eq.EqSettings
import com.bhavishyadalal.pippo.eq.audio.Biquad
import com.bhavishyadalal.pippo.eq.autoeq.AutoEqEntry
import com.bhavishyadalal.pippo.eq.autoeq.AutoEqFitter
import com.bhavishyadalal.pippo.eq.autoeq.AutoEqMeasurement
import com.bhavishyadalal.pippo.eq.autoeq.AutoEqModel
import com.bhavishyadalal.pippo.eq.autoeq.AutoEqRepository
import com.bhavishyadalal.pippo.eq.autoeq.AutoEqTuning
import com.bhavishyadalal.pippo.eq.data.FilterType
import com.bhavishyadalal.pippo.eq.data.ParametricEQBand
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.abs

sealed interface AutoEqIndex {
    data object Loading : AutoEqIndex
    data class Failed(val message: String) : AutoEqIndex
    data class Ready(val models: List<AutoEqModel>) : AutoEqIndex
}

/** Every Audio Lab page: the equalizer's editing, its presets, the AutoEq database and Audio FX. */
@HiltViewModel
class AudioLabViewModel @Inject constructor(
    val store: AudioLabStore,
    private val autoEq: AutoEqRepository,
    @ApplicationContext private val context: Context,
    /** what the effects are doing right now, for the pictures' meters */
    val fx: com.bhavishyadalal.pippo.eq.AudioFxService,
    /** the providers and their order, for the hub's quality tile */
    val sources: com.bhavishyadalal.pippo.modules.SourceModules,
) : ViewModel() {

    val eq = store.eq
    val presets = store.presets
    val reverb = store.reverb
    val loudness = store.loudness
    val spatial = store.spatial
    val playback = store.playback
    val volume = store.volume
    val normalize = store.normalize

    // ---- the user's curve -------------------------------------------------------------------

    fun setEnabled(enabled: Boolean) {
        if (!enabled) cancelPendingCorrection()
        store.updateEq { it.copy(enabled = enabled) }
    }

    fun updateNode(index: Int, transform: (ParametricEQBand) -> ParametricEQBand) = store.updateEq { s ->
        if (index !in s.nodes.indices) s
        else s.copy(nodes = s.nodes.toMutableList().also { it[index] = transform(it[index]) }, presetId = null)
    }

    /** adds a band at [frequency], returning where it went */
    fun addNode(frequency: Double, gain: Double = 0.0): Int {
        var index = -1
        store.updateEq { s ->
            if (s.nodes.size >= MaxNodes) return@updateEq s
            val node = ParametricEQBand(frequency = frequency.coerceIn(20.0, 20_000.0), gain = gain, q = 1.0, filterType = FilterType.PK)
            index = s.nodes.size
            s.copy(nodes = s.nodes + node, presetId = null)
        }
        return index
    }

    fun removeNode(index: Int) = store.updateEq { s ->
        if (s.nodes.size <= 1 || index !in s.nodes.indices) s
        else s.copy(nodes = s.nodes.filterIndexed { i, _ -> i != index }, presetId = null)
    }

    fun applyPreset(id: String) {
        val builtIn = EqPresets.BuiltIn.firstOrNull { it.id == id }
        val user = presets.value.firstOrNull { it.id == id }
        store.updateEq { s ->
            when {
                builtIn != null -> s.copy(nodes = builtIn.nodes, presetId = id)
                user != null -> s.copy(nodes = user.nodes, preamp = user.preamp, presetId = id)
                else -> s
            }
        }
    }

    fun reset() = store.updateEq { it.copy(nodes = EqPresets.flatNodes(), preamp = 0.0, presetId = EqPresets.FlatId) }

    fun savePreset(name: String) {
        if (name.isNotBlank()) store.savePreset(name)
    }

    fun deletePreset(id: String) = store.deletePreset(id)

    fun setPreamp(db: Double) = store.updateEq { it.copy(preamp = db) }

    fun setAutoPreamp(on: Boolean) = store.updateEq { it.copy(autoPreamp = on) }

    fun autoHeadroom(settings: EqSettings): Double = store.autoHeadroom(settings)

    // ---- AutoEq -----------------------------------------------------------------------------

    private val _index = MutableStateFlow<AutoEqIndex>(AutoEqIndex.Loading)
    val index: StateFlow<AutoEqIndex> = _index.asStateFlow()

    val query = MutableStateFlow("")

    @OptIn(FlowPreview::class)
    val results: StateFlow<List<AutoEqModel>> = combine(_index, query.debounce(120)) { idx, q ->
        if (idx is AutoEqIndex.Ready) AutoEqRepository.search(idx.models, q) else emptyList()
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** the picked headphone's measurement, for the graph */
    private val _measurement = MutableStateFlow<AutoEqMeasurement?>(null)
    val measurement: StateFlow<AutoEqMeasurement?> = _measurement.asStateFlow()

    /** an entry being fetched or a fit being worked out */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var indexJob: Job? = null
    private var fitJob: Job? = null
    private var measurementJob: Job? = null
    private var indexRevision = 0L
    private var fitRevision = 0L

    /** Load only a measurement that still belongs to the active correction. */
    fun openAutoEq() {
        if (_index.value !is AutoEqIndex.Ready && indexJob?.isActive != true) loadIndex(refresh = false)
        val current = eq.value.correction ?: return
        if (_measurement.value?.entry?.path == current.path || fitJob?.isActive == true || measurementJob?.isActive == true) return
        val revision = fitRevision
        measurementJob = viewModelScope.launch {
            try {
                val measurement = autoEq.measurement(current.toEntry())
                currentCoroutineContext().ensureActive()
                if (revision == fitRevision && eq.value.correction?.path == current.path) {
                    _measurement.value = measurement
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                timber.log.Timber.w(error, "AutoEq measurement restore failed")
                if (revision == fitRevision) _error.value = context.getString(R.string.pippo_autoeq_profile_failed, current.model)
            }
        }
    }

    fun loadIndex(refresh: Boolean) {
        val revision = ++indexRevision
        indexJob?.cancel()
        indexJob = viewModelScope.launch {
            val previous = _index.value as? AutoEqIndex.Ready
            if (previous == null) _index.value = AutoEqIndex.Loading
            try {
                val models = autoEq.models(refresh)
                currentCoroutineContext().ensureActive()
                if (revision == indexRevision) _index.value = AutoEqIndex.Ready(models)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                timber.log.Timber.w(error, "AutoEq index load failed")
                if (revision == indexRevision) {
                    _index.value = previous ?: AutoEqIndex.Failed(context.getString(R.string.pippo_autoeq_index_failed))
                }
            }
        }
    }

    private fun replaceFit(): Long {
        val revision = ++fitRevision
        fitJob?.cancel()
        measurementJob?.cancel()
        measurementJob = null
        return revision
    }

    fun select(entry: AutoEqEntry) {
        val revision = replaceFit()
        _tuningPreview.value = null
        _busy.value = entry.path
        _error.value = null
        fitJob = viewModelScope.launch {
            try {
                val m = autoEq.measurement(entry)
                val tuning = AutoEqTuning()
                val fit = withContext(Dispatchers.Default) { AutoEqFitter.correction(m, tuning) }
                currentCoroutineContext().ensureActive()
                if (revision != fitRevision) return@launch
                val correction = AutoEqCorrection(
                    model = entry.name,
                    source = entry.source,
                    rig = entry.rig,
                    path = entry.path,
                    form = entry.form,
                    tuning = tuning,
                    filters = fit.bands,
                    preamp = fit.preamp,
                )
                store.updateEq { it.copy(enabled = true, correctionEnabled = true, correction = correction) }
                _measurement.value = m
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                timber.log.Timber.w(error, "AutoEq profile load failed")
                if (revision == fitRevision) _error.value = context.getString(R.string.pippo_autoeq_profile_failed, entry.name)
            } finally {
                if (revision == fitRevision) _busy.value = null
            }
        }
    }

    // Keep requested slider values separate from the applied DSP correction until the
    // corresponding fit succeeds. A rapid drag still accumulates the newest values.
    private val _tuningPreview = MutableStateFlow<Pair<String, AutoEqTuning>?>(null)
    val tuningPreview: StateFlow<Pair<String, AutoEqTuning>?> = _tuningPreview.asStateFlow()

    fun tune(transform: (AutoEqTuning) -> AutoEqTuning) {
        val current = eq.value.correction ?: return
        val m = _measurement.value?.takeIf { it.entry.path == current.path } ?: return
        val tuning = transform(_tuningPreview.value?.takeIf { it.first == current.path }?.second ?: current.tuning)
        val revision = replaceFit()
        _tuningPreview.value = current.path to tuning
        _error.value = null
        _busy.value = "fit"
        fitJob = viewModelScope.launch {
            try {
                kotlinx.coroutines.delay(140)
                val fit = withContext(Dispatchers.Default) { AutoEqFitter.correction(m, tuning) }
                currentCoroutineContext().ensureActive()
                if (revision != fitRevision) return@launch
                store.updateEq { s ->
                    val correction = s.correction
                    if (correction?.path != current.path) s
                    else s.copy(correction = correction.copy(tuning = tuning, filters = fit.bands, preamp = fit.preamp))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                timber.log.Timber.w(error, "AutoEq fitting failed")
                if (revision == fitRevision) _error.value = context.getString(R.string.pippo_autoeq_fit_failed)
            } finally {
                if (revision == fitRevision) {
                    _tuningPreview.value = null
                    _busy.value = null
                }
            }
        }
    }

    private fun cancelPendingCorrection() {
        replaceFit()
        fitJob = null
        _tuningPreview.value = null
        _busy.value = null
    }

    fun setCorrectionEnabled(on: Boolean) {
        if (!on) cancelPendingCorrection()
        store.updateEq { it.copy(correctionEnabled = on, enabled = it.enabled || on) }
        if (on) openAutoEq()
    }

    fun clearCorrection() {
        cancelPendingCorrection()
        _error.value = null
        _measurement.value = null
        store.updateEq { it.copy(correction = null) }
    }

    // ---- Audio FX ---------------------------------------------------------------------------

    fun updateReverb(transform: (com.bhavishyadalal.pippo.eq.ReverbSettings) -> com.bhavishyadalal.pippo.eq.ReverbSettings) =
        store.updateReverb(transform)

    fun updateLoudness(transform: (com.bhavishyadalal.pippo.eq.LoudnessSettings) -> com.bhavishyadalal.pippo.eq.LoudnessSettings) =
        store.updateLoudness(transform)

    fun updateSpatial(transform: (com.bhavishyadalal.pippo.eq.SpatialSettings) -> com.bhavishyadalal.pippo.eq.SpatialSettings) =
        store.updateSpatial(transform)

    fun updatePlayback(transform: (com.bhavishyadalal.pippo.eq.PlaybackSettings) -> com.bhavishyadalal.pippo.eq.PlaybackSettings) =
        store.updatePlayback(transform)

    fun updateVolume(transform: (com.bhavishyadalal.pippo.eq.VolumeSettings) -> com.bhavishyadalal.pippo.eq.VolumeSettings) =
        store.updateVolume(transform)

    fun updateNormalize(transform: (com.bhavishyadalal.pippo.eq.NormalizeSettings) -> com.bhavishyadalal.pippo.eq.NormalizeSettings) =
        store.updateNormalize(transform)

    companion object {
        const val MaxNodes = 16
    }
}

private fun AutoEqCorrection.toEntry() = AutoEqEntry(model, source, rig, path, form)

/** how a node's frequency reads on a chip: 31Hz, 120Hz, 1.0k, 16k */
fun frequencyLabel(hz: Double): String = when {
    hz >= 10_000 -> "${(hz / 1000).toInt()}k"
    hz >= 1000 -> String.format("%.1fk", hz / 1000)
    else -> "${hz.toInt()}Hz"
}

fun gainLabel(db: Double): String = (if (db > 0.04) "+" else if (db < -0.04) "−" else "") + String.format("%.1f dB", abs(db))

fun filterTypeLabel(type: FilterType): String = when (type) {
    FilterType.PK -> "Peak"
    FilterType.LSC -> "Low shelf"
    FilterType.HSC -> "High shelf"
    FilterType.LPQ -> "Low pass"
    FilterType.HPQ -> "High pass"
}

/** whether a band is doing anything, for the "On · Custom" line */
fun EqSettings.isFlat(): Boolean = nodes.none(Biquad::isAudible) && preamp == 0.0 &&
    (!correctionEnabled || correction == null)
