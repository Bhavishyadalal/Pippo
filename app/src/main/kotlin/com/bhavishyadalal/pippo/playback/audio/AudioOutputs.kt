// AudioOutputs.kt

package com.bhavishyadalal.pippo.playback.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import com.bhavishyadalal.pippo.playback.permitsRouteFloat

/** where the music comes out: picked device, usb dac first, the dac's own mixer on android 14+ (why: docs/notes/audio-output.md) */
class AudioOutputs(private val context: Context) {

    enum class Kind { PHONE, WIRED, USB, BLUETOOTH, HDMI }

    data class Device(
        val id: Int,
        val type: Int,
        /** blank for the phone and wired headphones: the ui names those itself */
        val name: String,
        val kind: Kind,
        val isActive: Boolean,
        val isChosen: Boolean,
        /** the highest rate it says it takes, null when it takes whatever it's given */
        val maxSampleRate: Int? = null,
        val bitDepths: List<Int> = emptyList(),
    )

    /** what the usb dac's own mixer was set to for the song playing */
    data class Mixer(
        val deviceName: String,
        val sampleRate: Int,
        val encoding: Int,
        val bitPerfect: Boolean,
    )

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _mixer = MutableStateFlow<Mixer?>(null)
    val mixer: StateFlow<Mixer?> = _mixer.asStateFlow()

    // an AudioDeviceInfo id only lives as long as the connection, so the pick isn't saved: unplugged, it's gone
    @Volatile
    private var chosenId: Int? = null

    @Volatile
    var preferUsb: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            routeChanged()
        }

    @Volatile
    var passthrough: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) clearMixer()
            routeChanged()
        }

    // the service works this out from every effect and transition; the sink reads it on the playback thread
    @Volatile private var requestedFloat = false
    @Volatile private var routeAllowsFloat = true
    @Volatile private var outputId: Int? = null
    @Volatile private var floatFailureOutputId: Int? = null

    var floatAllowed: Boolean
        get() = requestedFloat && routeAllowsFloat && outputId != floatFailureOutputId
        set(value) { requestedFloat = value }

    internal fun fallBackToPcm16(): Boolean {
        if (!floatAllowed) return false
        floatFailureOutputId = outputId
        return true
    }

    /** the hi-fi resampler switch: songs are brought to the output's own rate here instead of in android's mixer */
    @Volatile
    var resampler: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            routeChanged()
        }

    /** the mixer's rate where it's known for sure with the resampler on: speaker and headphone jack, not bluetooth or usb */
    @Volatile
    var fixedOutputRate: Int? = null
        private set

    private val systemMixerRate: Int? by lazy {
        runCatching { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() }.getOrNull()?.takeIf { it > 0 }
    }

    /** told whenever the device every player should play to changes; called on the main thread */
    internal var onRouteChanged: (Route, Boolean) -> Unit = { _, _ -> }

    @Volatile
    private var mixedDevice: AudioDeviceInfo? = null

    @Volatile private var released = false
    private val settleRoute = Runnable { routeChanged() }
    private fun deviceChanged() {
        if (released) return
        routeChanged()
        mainHandler.removeCallbacks(settleRoute)
        mainHandler.postDelayed(settleRoute, 500L)
    }

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = deviceChanged()

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (released) return
            val removedChoice = removedDevices.firstOrNull { it.id == chosenId }
            if (removedChoice != null) {
                chosenId = outputs().firstOrNull { candidate ->
                    removedDevices.none { it.id == candidate.id } && sameBluetoothDevice(removedChoice, candidate)
                }?.id
            }
            if (removedDevices.any { it.id == mixedDevice?.id }) {
                mixedDevice = null
                _mixer.value = null
            }
            deviceChanged()
        }
    }

    fun start() {
        released = false
        runCatching { audioManager.registerAudioDeviceCallback(callback, mainHandler) }
        routeChanged()
    }

    fun release() {
        released = true
        mainHandler.removeCallbacks(settleRoute)
        runCatching { audioManager.unregisterAudioDeviceCallback(callback) }
        clearMixer()
    }

    /** null goes back to wherever android would send it */
    fun select(id: Int?) {
        chosenId = id
        routeChanged(explicitSelection = id != null)
    }

    /** the device every player is pointed at, or null to leave it to android */
    fun preferredDevice(): AudioDeviceInfo? = currentRoute().preferred

    /** The expected music output, which may still be negotiating a route. */
    fun activeDevice(): AudioDeviceInfo? = currentRoute().expected

    internal data class Route(
        val preferred: AudioDeviceInfo?,
        val expected: AudioDeviceInfo?,
        val confirmedByPolicy: Boolean = false,
    )

    internal fun currentRoute(): Route = resolveRoute(outputs())

    private fun resolveRoute(connected: List<AudioDeviceInfo>): Route {
        val chosen = connected.firstOrNull { it.id == chosenId }
        val requested = chosen ?: connected.firstOrNull { (preferUsb || passthrough) && kindOf(it.type) == Kind.USB }
        val reported = reportedMediaDevice()?.let { device -> connected.firstOrNull { it.id == device.id } }
        if (requested != null) {
            // Android can switch an earbud between classic and LE media endpoints.
            // Leave its media policy in charge when it already routes to those buds.
            if (reported != null && sameBluetoothDevice(requested, reported)) return Route(null, reported, confirmedByPolicy = true)
            return Route(requested, requested)
        }
        return Route(null, reported ?: defaultDevice(connected), confirmedByPolicy = reported != null)
    }

    private fun reportedMediaDevice(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return runCatching {
            audioManager.getAudioDevicesForAttributes(MediaAttributes)
                .firstOrNull { it.isSink && kindOf(it.type) != null }
        }.getOrNull()
    }

    fun matchesOutput(expected: AudioDeviceInfo, actualId: Int): Boolean =
        actualId == expected.id || outputs().any { it.id == actualId && sameBluetoothDevice(expected, it) }

    // On older Android releases this is a connected-device estimate.
    private fun defaultDevice(outputs: List<AudioDeviceInfo>): AudioDeviceInfo? =
        outputs.firstOrNull { kindOf(it.type) == Kind.BLUETOOTH }
            ?: outputs.firstOrNull { kindOf(it.type) == Kind.WIRED }
            ?: outputs.firstOrNull { kindOf(it.type) == Kind.USB }
            ?: outputs.firstOrNull { kindOf(it.type) == Kind.HDMI }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    /** sets the usb dac's mixer to the song's rate (bit-perfect when it takes exactly our format) just before a track opens */
    @Synchronized
    fun prepareMixer(sampleRate: Int, channelMask: Int, encoding: Int) {
        if (!passthrough || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val device = activeDevice()?.takeIf { kindOf(it.type) == Kind.USB }
        if (device == null) {
            clearMixer()
            return
        }
        if (mixedDevice != null && mixedDevice?.id != device.id) clearMixer()
        val set = runCatching { UsbMixer.apply(audioManager, device, sampleRate, channelMask, encoding) }
            .onFailure { Timber.tag(Tag).w(it, "couldn't set the dac's mixer") }
            .getOrNull()
        mixedDevice = device.takeIf { set != null }
        _mixer.value = set?.copy(deviceName = device.productName?.toString().orEmpty().ifBlank { "USB DAC" })
    }

    /** audio pass's bit-perfect output is about to set the dac's mixer itself, so ours steps out of the way first */
    fun releaseMixer() = clearMixer()

    @Synchronized
    private fun clearMixer() {
        val device = mixedDevice ?: return
        mixedDevice = null
        _mixer.value = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { UsbMixer.clear(audioManager, device) }
        }
    }

    private fun routeChanged(explicitSelection: Boolean = false) {
        if (released) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { routeChanged(explicitSelection) }
            return
        }
        val route = refreshMediaRoute()
        onRouteChanged(route, explicitSelection && route.expected?.let { kindOf(it.type) } == Kind.BLUETOOTH)
    }

    internal fun refreshMediaRoute(): Route {
        val connected = outputs()
        val route = resolveRoute(connected)
        val active = route.expected
        val activeKind = active?.let { kindOf(it.type) }
        outputId = active?.id
        // BitChord's route-aware PCM policy highlights that advertised output support
        // matters independently of the source codec. Preserve USB/wired Hi-Fi behavior.
        routeAllowsFloat = permitsRouteFloat(activeKind == Kind.PHONE, activeKind == Kind.BLUETOOTH,
            active?.encodings?.contains(AudioFormat.ENCODING_PCM_FLOAT) == true, active != null)
        fixedOutputRate = systemMixerRate.takeIf { resampler && (activeKind == Kind.PHONE || activeKind == Kind.WIRED) }
        _devices.value = connected
            .mapNotNull { info -> kindOf(info.type)?.let { info to it } }
            .map { (info, kind) ->
                val name = if (kind == Kind.PHONE || kind == Kind.WIRED) "" else info.productName?.toString()?.trim().orEmpty()
                val key = kind to (bluetoothAddress(info) ?: name)
                key to Device(
                    id = info.id,
                    type = info.type,
                    name = name,
                    kind = kind,
                    isActive = info.id == active?.id,
                    isChosen = info.id == chosenId,
                    maxSampleRate = info.sampleRates.maxOrNull(),
                    bitDepths = info.encodings.toList().mapNotNull(::bitDepthOf).distinct().sorted(),
                )
            }
            .groupBy({ it.first }, { it.second })
            .map { (_, same) ->
                val representative = same.minBy { preferenceWithin(it.type) }
                val activeDevice = same.firstOrNull { it.isActive }
                val chosenDevice = same.firstOrNull { it.isChosen }
                (activeDevice ?: chosenDevice ?: representative).copy(isChosen = chosenDevice != null)
            }
            .sortedBy { it.kind.ordinal }
        return route
    }

    private fun outputs(): List<AudioDeviceInfo> =
        runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink && kindOf(it.type) != null } }
            .getOrDefault(emptyList())

    companion object {
        private const val Tag = "AudioOutputs"

        val MediaAttributes: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        // sco is the phone-call side of a headset: pointing music at it plays from the speaker at the headset's volume
        fun kindOf(type: Int): Kind? = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> Kind.PHONE
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE,
            -> Kind.WIRED
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            -> Kind.USB
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID,
            -> Kind.BLUETOOTH
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC,
            -> Kind.HDMI
            else -> null
        }

        private fun sameBluetoothDevice(first: AudioDeviceInfo, second: AudioDeviceInfo): Boolean {
            if (kindOf(first.type) != Kind.BLUETOOTH || kindOf(second.type) != Kind.BLUETOOTH) return false
            if (first.id == second.id) return true
            val address = bluetoothAddress(first) ?: return false
            return address == bluetoothAddress(second)
        }

        private fun bluetoothAddress(device: AudioDeviceInfo): String? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || kindOf(device.type) != Kind.BLUETOOTH) return null
            return device.address.takeIf {
                it.isNotBlank() && it != "02:00:00:00:00:00" && it != "00:00:00:00:00:00"
            }?.uppercase()
        }

        private fun preferenceWithin(type: Int): Int = when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 0
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> 1
            else -> 2
        }

        fun bitDepthOf(encoding: Int): Int? = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 16
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
            else -> null
        }
    }
}

// android 14's per-device mixer, kept apart so older phones never load AudioMixerAttributes
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private object UsbMixer {
    fun apply(audioManager: AudioManager, device: AudioDeviceInfo, sampleRate: Int, channelMask: Int, encoding: Int): AudioOutputs.Mixer? {
        val atRate = audioManager.getSupportedMixerAttributes(device)
            .filter { it.format.sampleRate == sampleRate && it.format.channelMask == channelMask }
        val bitPerfect = atRate.firstOrNull {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT && it.format.encoding == encoding
        }
        // no bit-perfect match: the song's own rate still spares it the resample to 48 khz
        val pick = bitPerfect ?: atRate
            .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT }
            .maxByOrNull { AudioOutputs.bitDepthOf(it.format.encoding) ?: 0 }
        if (pick == null) {
            clear(audioManager, device)
            return null
        }
        val current = audioManager.getPreferredMixerAttributes(AudioOutputs.MediaAttributes, device)
        if (current != pick && !audioManager.setPreferredMixerAttributes(AudioOutputs.MediaAttributes, device, pick)) return null
        return AudioOutputs.Mixer(
            deviceName = "",
            sampleRate = pick.format.sampleRate,
            encoding = pick.format.encoding,
            bitPerfect = pick.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,
        )
    }

    fun clear(audioManager: AudioManager, device: AudioDeviceInfo) {
        audioManager.clearPreferredMixerAttributes(AudioOutputs.MediaAttributes, device)
    }
}
