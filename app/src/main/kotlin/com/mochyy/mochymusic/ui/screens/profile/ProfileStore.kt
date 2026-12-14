// ProfileStore.kt
//
// Saving the profile's name and picture. The picture is copied into the app's own files, because
// the one the picker hands over can vanish (a cropped copy in the cache, a deleted gallery photo).

package com.mochyy.mochymusic.ui.screens.profile

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import com.mochyy.mochymusic.constants.ProfilePicUriKey
import com.mochyy.mochymusic.constants.ProfileCardNumberKey
import com.mochyy.mochymusic.constants.ProfileJoinedEpochDayKey
import com.mochyy.mochymusic.constants.SetupCompletedKey
import com.mochyy.mochymusic.markOnboardedOnThisInstall
import java.time.LocalDate
import com.mochyy.mochymusic.constants.UsernameKey
import com.mochyy.mochymusic.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException

object ProfileStore {

    private const val PhotoPrefix = "profile_pic_"

    /** Copies [uri] into the app's files and returns the new file's path, or null if it couldn't be read. */
    private fun copyPhoto(context: Context, uri: Uri): String? {
        val preset = ProfileAvatars.resourceIndex(context, uri)
        var copy: File? = null
        return try {
            // A fresh file keeps image caches in sync with the current picture.
            val prefix = preset?.let { "${PhotoPrefix}avatar_${it}_" } ?: PhotoPrefix
            val file = File.createTempFile(prefix, ".jpg", context.filesDir)
            copy = file
            val stream = if (preset != null) context.resources.openRawResource(ProfileAvatars.pictures[preset])
                else requireNotNull(context.contentResolver.openInputStream(uri))
            stream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > 32 * 1024 * 1024) throw IOException("Profile picture is too large")
                        output.write(buffer, 0, count)
                    }
                    if (total == 0) throw IOException("The profile picture was empty")
                }
            }
            file.absolutePath
        } catch (error: Exception) {
            copy?.delete()
            if (error is CancellationException) throw error
            Timber.w("Couldn't copy the profile picture (%s)", error.javaClass.simpleName)
            null
        }
    }

    /**
     * Saves [name], and [photo] if a new one was picked. It finishes even if the screen that asked
     * goes away halfway, so a closed sheet never leaves a picture copied but not saved.
     */
    suspend fun save(context: Context, name: String, photo: Uri?, setupCard: String? = null): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        val app = context.applicationContext
        val newPath = photo?.let { copyPhoto(app, it) ?: return@withContext false }
        var oldPath: String? = null
        try {
            app.dataStore.edit { prefs ->
                prefs[UsernameKey] = name
                if (setupCard != null) {
                    prefs[ProfileCardNumberKey] = setupCard
                    prefs[ProfileJoinedEpochDayKey] = LocalDate.now().toEpochDay()
                    prefs[SetupCompletedKey] = true
                }
                if (newPath != null) {
                    oldPath = prefs[ProfilePicUriKey]
                    prefs[ProfilePicUriKey] = newPath
                }
            }
        } catch (error: Exception) {
            newPath?.let { deleteOldPhoto(app, it) }
            if (error is CancellationException) throw error
            Timber.w("Couldn't save the profile (%s)", error.javaClass.simpleName)
            return@withContext false
        }
        if (setupCard != null) markOnboardedOnThisInstall(app)
        oldPath?.let { deleteOldPhoto(app, it) }
        true
    }

    /** Removes a picture this class copied earlier; anything else (a content uri, someone else's file) stays. */
    private fun deleteOldPhoto(context: Context, path: String) {
        val file = File(path)
        if (file.parentFile == context.filesDir && file.name.startsWith(PhotoPrefix)) file.delete()
    }
}
