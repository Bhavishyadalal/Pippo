package com.mochyy.mochymusic.core.updater

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock

/** Process-owned transfer. A sheet observes rather than owns the network work. */
data class UpdateTransferState(
    val release: GithubRelease? = null,
    val running: Boolean = false,
    val progress: Float = 0f,
    val ready: Boolean = false,
    val error: String? = null,
) {
    fun owns(candidate: GithubRelease): Boolean =
        release != null && release.assetId == candidate.assetId && release.updateKey == candidate.updateKey
}

object UpdateTransfer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(UpdateTransferState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private const val HandoffDurationMs = 10 * 60_000L
    @Volatile private var handoffUntil = 0L
    val installationInProgress: Boolean
        get() = android.os.SystemClock.elapsedRealtime() < handoffUntil

    // Keep the conservative cleanup lease across process recreation. A wall-clock
    // discontinuity must not leave an indefinitely blocked storage action.
    private fun handoffPreferences(context: Context) =
        context.getSharedPreferences("pippo_update_handoff", Context.MODE_PRIVATE)

    internal fun hasInstallerHandoff(context: Context): Boolean =
        installationInProgress || (handoffPreferences(context).getLong("until", 0L) -
            System.currentTimeMillis()) in 1L..HandoffDurationMs

    // Called on Main while holding downloadLock. A cancelled, backgrounded
    // or failed launch must not leave a new ten-minute cleanup block behind.
    private suspend fun handOff(activity: android.app.Activity, file: java.io.File): String? {
        val app = activity.applicationContext
        if (!canInstallPackages(app)) {
            requestInstallPermission(activity)
            return app.getString(com.mochyy.mochymusic.R.string.pippo_update_permission)
        }
        val prefs = handoffPreferences(app)
        val previous = withContext(Dispatchers.IO) { prefs.getLong("until", 0L) }
        val previousElapsed = handoffUntil
        var launched = false
        try {
            val recorded = withContext(Dispatchers.IO) {
                prefs.edit().putLong("until", System.currentTimeMillis() + HandoffDurationMs).commit()
            }
            currentCoroutineContext().ensureActive()
            if (!recorded) return app.getString(com.mochyy.mochymusic.R.string.pippo_update_installer_failed)
            if (foregroundActivity(activity) == null || !file.isFile) {
                return app.getString(com.mochyy.mochymusic.R.string.pippo_update_return_to_app)
            }
            handoffUntil = android.os.SystemClock.elapsedRealtime() + HandoffDurationMs
            launched = installApk(activity, file)
            return when {
                launched -> null
                !canInstallPackages(app) -> app.getString(com.mochyy.mochymusic.R.string.pippo_update_permission)
                else -> app.getString(com.mochyy.mochymusic.R.string.pippo_update_installer_failed)
            }
        } finally {
            if (!launched) {
                handoffUntil = previousElapsed
                withContext(NonCancellable + Dispatchers.IO) {
                    prefs.edit().putLong("until", previous).commit()
                }
            }
        }
    }

    private fun foregroundActivity(context: Context): android.app.Activity? {
        var current: Context = context
        while (current is android.content.ContextWrapper) {
            val wrapper = current
            if (wrapper is android.app.Activity) return wrapper.takeIf {
                !it.isFinishing && !it.isDestroyed &&
                    (it as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState
                        ?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true
            }
            val base = wrapper.baseContext
            if (base === current) return null
            current = base
        }
        return null
    }

    // Main-thread UI actions only. Reverify even a previously completed file.
    fun start(context: Context, release: GithubRelease, install: Boolean = false) {
        // A cancelling job still owns its progress and terminal state until it completes.
        if (job?.isCompleted == false || mutable.value.running || release.apkUrl == null) return
        val app = context.applicationContext
        val owner = java.lang.ref.WeakReference(context)
        mutable.value = UpdateTransferState(release, running = true)
        job = scope.launch {
            try {
                // A sheet can stay open while its GitHub asset is replaced. The URL and tag
                // may stay identical, so confirm the selected bytes before installer handoff.
                if (install && release.isReplacement) {
                    val latest = refreshAppUpdate(app, force = true)
                    if (latest is UpdateState.Failed) throw java.io.IOException(latest.message)
                    require(latest is UpdateState.Available && latest.release.updateKey == release.updateKey) {
                        app.getString(com.mochyy.mochymusic.R.string.pippo_update_superseded)
                    }
                }
                val file = downloadApk(app, release) { fraction ->
                    mutable.value = mutable.value.copy(progress = fraction)
                }.getOrThrow()
                ensureActive()
                // Only an explicit install action may launch Android's installer.
                val error = if (install) {
                    val activity = owner.get()?.let(::foregroundActivity)
                    if (activity == null) app.getString(com.mochyy.mochymusic.R.string.pippo_update_return_to_app)
                    else downloadLock.withLock {
                        ensureActive()
                        val latest = appUpdateState.value
                        if (latest is UpdateState.Available && latest.release.tag == release.tag &&
                            latest.release.updateKey != release.updateKey) {
                            app.getString(com.mochyy.mochymusic.R.string.pippo_update_superseded)
                        } else if (foregroundActivity(activity) == null || !file.isFile) {
                            app.getString(com.mochyy.mochymusic.R.string.pippo_update_return_to_app)
                        } else handOff(activity, file)
                    }
                } else null
                val ready = isDownloaded(app, release)
                mutable.value = UpdateTransferState(release, progress = if (ready) 1f else 0f, ready = ready, error = error)
            } catch (cancelled: CancellationException) {
                mutable.value = UpdateTransferState(release, error = app.getString(com.mochyy.mochymusic.R.string.pippo_update_cancelled))
                throw cancelled
            } catch (error: Exception) {
                // A failed metadata refresh leaves the already downloaded APK available for retry.
                mutable.value = UpdateTransferState(
                    release = release,
                    ready = install && isDownloaded(app, release),
                    error = error.message ?: app.getString(com.mochyy.mochymusic.R.string.pippo_update_failed),
                )
            }
        }
    }

    fun cancel() { job?.cancel() }

    internal fun filesCleared(context: Context) {
        val previous = mutable.value
        val release = previous.release ?: return
        if (!previous.running && previous.ready && !isDownloaded(context, release)) {
            mutable.compareAndSet(previous, previous.copy(ready = false, progress = 0f))
        }
    }
}
