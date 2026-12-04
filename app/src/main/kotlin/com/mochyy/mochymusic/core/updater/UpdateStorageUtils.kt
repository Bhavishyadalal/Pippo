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

fun clearDownloadedApks(context: Context): Boolean =
    updateFiles(context).map { it.delete() }.all { it }

fun autoClearOldApks(context: Context) {
    val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
    updateFiles(context).filter { it.lastModified() < cutoff }.forEach { it.delete() }
}
