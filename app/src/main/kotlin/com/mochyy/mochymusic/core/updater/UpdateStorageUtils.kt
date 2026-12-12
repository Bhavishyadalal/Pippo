package com.mochyy.mochymusic.core.updater

import android.content.Context
import android.os.Environment
import java.io.File

fun getDownloadedApksDir(context: Context): File = File(context.cacheDir, "pippo_updates")

private fun updateFiles(context: Context): List<File> = buildList {
    val dirs = listOfNotNull(getDownloadedApksDir(context),
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "mochy_updates") })
    for (dir in dirs) {
        addAll(dir.listFiles { file ->
            file.isFile && file.name.endsWith(".apk", ignoreCase = true) &&
                !file.name.startsWith("download-")
        }.orEmpty())
    }
}

fun getDownloadedApkCount(context: Context): Int = updateFiles(context).size

private fun cleanupBlocked(context: Context): Boolean =
    UpdateTransfer.state.value.running || UpdateTransfer.hasInstallerHandoff(context)

fun clearDownloadedApks(context: Context): Boolean {
    if (cleanupBlocked(context) || !downloadLock.tryLock()) return false
    return try {
        if (cleanupBlocked(context)) return false
        updateFiles(context).map { it.delete() || !it.exists() }.all { it }.also { UpdateTransfer.filesCleared(context) }
    }
    finally { downloadLock.unlock() }
}

fun autoClearOldApks(context: Context) {
    if (cleanupBlocked(context) || !downloadLock.tryLock()) return
    try {
        if (cleanupBlocked(context)) return
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        updateFiles(context).filter { it.lastModified() < cutoff }.forEach { it.delete() }
        getDownloadedApksDir(context).listFiles { file -> file.isFile && file.name.startsWith("download-") }
            ?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        UpdateTransfer.filesCleared(context)
    } finally { downloadLock.unlock() }
}

/** A partial file cannot be reused. Remove abandoned partials on a cold launch only. */
fun clearAbandonedUpdatePartials(context: Context) {
    if (!downloadLock.tryLock()) return
    try {
        if (cleanupBlocked(context)) return
        getDownloadedApksDir(context).listFiles { file -> file.isFile && file.name.startsWith("download-") }
            ?.forEach { it.delete() }
    } finally { downloadLock.unlock() }
}
