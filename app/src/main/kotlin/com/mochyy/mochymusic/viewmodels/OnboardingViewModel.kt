// OnboardingViewModel.kt

package com.mochyy.mochymusic.viewmodels

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mochyy.mochymusic.App
import com.mochyy.mochymusic.ui.screens.profile.ProfileStore
import com.mochyy.mochymusic.constants.SelectedYtmPlaylistsKey
import com.mochyy.mochymusic.constants.YtPullHistoryKey
import com.mochyy.mochymusic.constants.YtReportPlaysKey
import com.mochyy.mochymusic.constants.YtSyncLikedSongsKey
import com.mochyy.mochymusic.constants.YtSyncNewPlaylistsKey
import com.mochyy.mochymusic.constants.YtmSyncKey
import com.mochyy.mochymusic.importer.MusicImportService
import com.mochyy.mochymusic.importer.ParsedImport
import com.mochyy.mochymusic.importer.YouTubeSyncManager
import com.mochyy.mochymusic.importer.account.AccountImportSession
import com.mochyy.mochymusic.importer.account.AccountService
import com.mochyy.mochymusic.importer.CsvTooLarge
import com.mochyy.mochymusic.importer.readImportCsv
import com.mochyy.mochymusic.ui.screens.setup.onboarding.BlurCapability
import com.mochyy.mochymusic.utils.dataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlin.random.Random

/** What the "Import & sync" options page sets. */
data class YouTubeSyncChoices(
    val syncOnLaunch: Boolean = true,
    val newPlaylistsToYouTube: Boolean = true,
    val reportPlays: Boolean = true,
    val copyHistory: Boolean = true,
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importService: MusicImportService,
    private val youTubeSync: YouTubeSyncManager,
) : ViewModel() {

    var session by mutableStateOf<AccountImportSession?>(null)
        private set

    /** Set on the Hello page from its frame timings. */
    var blur by mutableStateOf<BlurCapability.Result?>(null)
        private set

    val cardNumber: String = (10_000_000_000L + Random.nextLong(89_999_999_999L)).toString()
    val joinedText: String = "joined at " + LocalDate.now().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

    /** Onboarding can be run again from Settings; start each run clean. */
    fun reset() {
        session?.cancel()
        session = null
        blur = null
    }

    // ---- providers ----

    fun startProvider(service: AccountService) {
        session?.cancel()
        session = AccountImportSession(service, context, viewModelScope).also { it.start() }
    }

    fun closeProvider() {
        session?.cancel()
        session = null
    }

    /** Whatever was read from the account goes to the background importer; onboarding moves on. */
    fun startImport(parsed: ParsedImport): Boolean = importService.startImport(parsed)

    private val savingSync = Mutex()

    /** "Import & sync": remember what to sync and how, then run the first sync in the background. */
    suspend fun startYouTubeSync(selectedIds: Set<String>, likedId: String, choices: YouTubeSyncChoices): Boolean {
        if (!savingSync.tryLock()) return false
        val revision = App.currentAccountRevision()
        val owner = session
        try {
            var started = false
            val applied = App.commitAccountChange(revision) {
                if (owner == null || session !== owner || owner.service != AccountService.YOUTUBE_MUSIC ||
                    !owner.ownsYouTubeAccount(revision) || youTubeSync.state.value.running) {
                    return@commitAccountChange
                }
                context.dataStore.edit { prefs ->
                    // Empty means all playlists in SyncUtils. Keep LM for a likes-only selection.
                    prefs[SelectedYtmPlaylistsKey] = selectedIds.joinToString(",")
                    prefs[YtSyncLikedSongsKey] = selectedIds.isEmpty() || likedId in selectedIds
                    prefs[YtmSyncKey] = choices.syncOnLaunch
                    prefs[YtSyncNewPlaylistsKey] = choices.newPlaylistsToYouTube
                    prefs[YtReportPlaysKey] = choices.reportPlays
                    prefs[YtPullHistoryKey] = choices.copyHistory
                }
                currentCoroutineContext().ensureActive()
                if (session === owner && App.ownsAccountChange(revision)) started = youTubeSync.trySyncNow()
            }
            return applied && started
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.w("Couldn't save YouTube sync preferences (%s)", error.javaClass.simpleName)
            return false
        } finally {
            savingSync.unlock()
        }
    }

    /** A Mochy (or any playlist) CSV; null on success, otherwise what went wrong. */
    suspend fun importBackup(uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val parsed = context.contentResolver.openInputStream(uri)?.use { readImportCsv(it) }
                ?: return@withContext "Couldn't open that file."
            currentCoroutineContext().ensureActive()
            if (parsed.totalSongs == 0 && parsed.totalPlaylists == 0) return@withContext "No songs in that file."
            if (!importService.startImport(parsed)) return@withContext "Another import is still running."
            null
        } catch (e: CsvTooLarge) {
            "That playlist is too large. Split the CSV into smaller files."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Backup import failed")
            "Couldn't read that file. Make sure it's a .csv backup."
        }
    }

    // ---- profile ----

    /** The signed-in account's name, to start the profile from. */
    fun accountName(): String? = session?.library?.accountName?.takeIf { it.isNotBlank() }

    /** Downloads the account's picture to a local file the profile can keep. */
    suspend fun accountPhoto(): Uri? {
        val owner = session ?: return null
        val library = owner.library ?: return null
        val url = library.accountPhotoUrl ?: return null
        val sized = url.replace(Regex("=s\\d+(-[^&]*)?$"), "=s512").toHttpUrlOrNull() ?: return null
        if (!sized.isHttps || sized.username.isNotEmpty() || sized.password.isNotEmpty()) return null
        var temporary: File? = null
        var keep = false
        try {
            val result = withContext(Dispatchers.IO) {
                val call = photoClient.newCall(Request.Builder().url(sized).build())
                call.execute().use { response ->
                    if (!response.isSuccessful || response.body.contentLength() > MAX_PHOTO_BYTES) return@withContext null
                    val file = File.createTempFile("account_photo_", ".jpg", context.cacheDir)
                    temporary = file
                    val input = response.body.byteStream()
                    file.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count == -1) break
                            total += count
                            if (total > MAX_PHOTO_BYTES) return@withContext null
                            output.write(buffer, 0, count)
                        }
                    }
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(file.path, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                    Uri.fromFile(file)
                }
            }
            if (session !== owner || owner.library !== library || result == null) return null
            keep = true
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.w("Account photo download failed (%s)", error.javaClass.simpleName)
            return null
        } finally {
            if (!keep) temporary?.delete()
        }
    }

    suspend fun finishSetup(name: String, photo: Uri?): Boolean {
        val saved = ProfileStore.save(context, name, photo, setupCard = cardNumber)
        if (saved && photo?.scheme == "file") {
            withContext(Dispatchers.IO) {
                photo.path?.let { path ->
                    val file = File(path)
                    if (file.parentFile == context.cacheDir && file.name.startsWith("account_photo_")) {
                        if (!file.delete() && file.exists()) Timber.w("Could not discard temporary account picture")
                    }
                }
            }
        }
        return saved
    }

    private companion object {
        const val MAX_PHOTO_BYTES = 8 * 1024 * 1024
        val photoClient by lazy {
            OkHttpClient.Builder()
                .followSslRedirects(false)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }

    // ---- blur ----

    fun onBlurProbe(probe: BlurCapability.Probe) {
        blur = BlurCapability.decide(context, probe)
    }

    override fun onCleared() {
        session?.cancel()
    }
}
