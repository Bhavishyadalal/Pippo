package com.mochyy.mochymusic.playback.audio

import android.media.AudioTrack
import android.media.AudioRouting
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference

/** The active Media3 platform sink, sampled on the player's application thread. */
internal class PlatformOutputMonitor(onRouteChanged: (PlatformOutputMonitor) -> Unit) {
    @Volatile private var current = WeakReference<AudioTrack>(null)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var registered = WeakReference<AudioTrack>(null)
    private var retryAt = 0L
    private var released = false
    private val routeListener = AudioRouting.OnRoutingChangedListener { output ->
        if (output === current.get()) onRouteChanged(this)
    }

    data class Sample(val track: AudioTrack, val frames: Int, val deviceId: Int?, val playState: Int, val deviceType: Int?)

    @Synchronized
    fun attach(track: AudioTrack) {
        if (released) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (current.get() !== track) retryAt = 0L
        if (registered.get() === track || now < retryAt) return
        detach()
        current = WeakReference(track)
        runCatching { track.addOnRoutingChangedListener(routeListener, mainHandler) }
            .onSuccess { registered = WeakReference(track) }
            .onFailure {
                retryAt = now + 2_000L
                timber.log.Timber.w(it, "Could not register audio route listener")
            }
    }

    @Synchronized
    fun release() {
        released = true
        current = WeakReference<AudioTrack>(null)
        detach()
    }

    private fun detach() {
        val old = registered.get()
        registered.clear()
        runCatching { old?.removeOnRoutingChangedListener(routeListener) }
            .onFailure { timber.log.Timber.w(it, "Could not remove audio route listener") }
    }

    // Serialize the read and registration retry with attach(). Otherwise a sample
    // of the retiring track can replace the newly attached track and its listener.
    @Synchronized
    fun sample(): Sample? {
        val track = current.get() ?: return null
        attach(track)
        return runCatching {
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                val device = track.routedDevice
                Sample(track, track.playbackHeadPosition, device?.id, track.playState, device?.type)
            } else null
        }.getOrNull()
    }
}
