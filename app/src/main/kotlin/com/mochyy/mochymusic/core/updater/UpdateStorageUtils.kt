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

fun clearDownloadedApks(context: Context): Boolean {
    if (UpdateTransfer.state.value.running || UpdateTransfer.installationInProgress || !downloadLock.tryLock()) return false
    return try {
        updateFiles(context).map { it.delete() }.all { it }.also { UpdateTransfer.filesCleared() }
    }
    finally { downloadLock.unlock() }
}

fun autoClearOldApks(context: Context) {
    if (UpdateTransfer.state.value.running || UpdateTransfer.installationInProgress || !downloadLock.tryLock()) return
    try {
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        updateFiles(context).filter { it.lastModified() < cutoff }.forEach { it.delete() }
        getDownloadedApksDir(context).listFiles { file -> file.isFile && file.name.startsWith("download-") }
            ?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    } finally { downloadLock.unlock() }
}
