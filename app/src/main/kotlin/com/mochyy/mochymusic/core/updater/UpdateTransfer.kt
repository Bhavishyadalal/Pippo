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
)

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

    private suspend fun recordHandoff(context: Context, active: Boolean) = withContext(Dispatchers.IO) {
        val until = if (active) System.currentTimeMillis() + HandoffDurationMs else 0L
        handoffPreferences(context).edit().putLong("until", until).commit()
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
                        if (foregroundActivity(activity) == null || !file.isFile) {
                            app.getString(com.mochyy.mochymusic.R.string.pippo_update_return_to_app)
                        } else {
                            val permitted = canInstallPackages(app)
                            if (permitted) {
                                handoffUntil = android.os.SystemClock.elapsedRealtime() + HandoffDurationMs
                                if (!recordHandoff(app, true)) {
                                    handoffUntil = 0L
                                    return@withLock app.getString(com.mochyy.mochymusic.R.string.pippo_update_installer_failed)
                                }
                            }
                            if (foregroundActivity(activity) == null) {
                                if (permitted) { handoffUntil = 0L; recordHandoff(app, false) }
                                app.getString(com.mochyy.mochymusic.R.string.pippo_update_return_to_app)
                            } else if (installApk(activity, file)) null
                            else {
                                if (permitted) { handoffUntil = 0L; recordHandoff(app, false) }
                                if (!canInstallPackages(app)) app.getString(com.mochyy.mochymusic.R.string.pippo_update_permission)
                                else app.getString(com.mochyy.mochymusic.R.string.pippo_update_installer_failed)
                            }
                        }
                    }
                } else null
                mutable.value = UpdateTransferState(release, progress = 1f, ready = true, error = error)
            } catch (cancelled: CancellationException) {
                mutable.value = UpdateTransferState(release, error = app.getString(com.mochyy.mochymusic.R.string.pippo_update_cancelled))
                throw cancelled
            } catch (error: Exception) {
                mutable.value = UpdateTransferState(release, error = error.message ?: app.getString(com.mochyy.mochymusic.R.string.pippo_update_failed))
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
