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
    @Volatile private var handoffUntil = 0L
    val installationInProgress: Boolean
        get() = android.os.SystemClock.elapsedRealtime() < handoffUntil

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
        if (job?.isActive == true || release.apkUrl == null) return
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
                            if (permitted) handoffUntil = android.os.SystemClock.elapsedRealtime() + 10 * 60_000L
                            if (installApk(activity, file)) null
                            else {
                                if (permitted) handoffUntil = 0L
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

    internal fun filesCleared() {
        mutable.value = mutable.value.copy(ready = false, progress = 0f)
    }
}
