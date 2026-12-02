// AccountSettingsViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bhavishyadalal.pippo.App
import com.bhavishyadalal.pippo.constants.AccountChannelHandleKey
import com.bhavishyadalal.pippo.constants.AccountEmailKey
import com.bhavishyadalal.pippo.constants.AccountNameKey
import com.bhavishyadalal.pippo.constants.DataSyncIdKey
import com.bhavishyadalal.pippo.constants.InnerTubeCookieKey
import com.bhavishyadalal.pippo.constants.VisitorDataKey
import com.bhavishyadalal.pippo.utils.SyncUtils
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.SecretStorageException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import androidx.datastore.preferences.core.edit

@HiltViewModel
class AccountSettingsViewModel @Inject constructor(
    private val syncUtils: SyncUtils,
) : ViewModel() {

    fun logoutAndClearSyncedContent(context: Context, onCookieChange: (String) -> Unit) {
        val revision = App.beginAccountChange()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val applied = syncUtils.withAccountCleanup { clear ->
                    App.forgetAccount(context, revision = revision, beforeClear = clear)
                }
                withContext(Dispatchers.Main) { if (applied && App.ownsAccountChange(revision)) onCookieChange("") }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { com.bhavishyadalal.pippo.utils.reportException(error) }
        }
    }

    fun logoutKeepData(context: Context, onCookieChange: (String) -> Unit) {
        val revision = App.beginAccountChange()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val applied = syncUtils.withAccountCleanup { App.forgetAccount(context, revision = revision) }
                withContext(Dispatchers.Main) { if (applied && App.ownsAccountChange(revision)) onCookieChange("") }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { com.bhavishyadalal.pippo.utils.reportException(error) }
        }
    }

    fun saveTokenAndRestart(
        context: Context,
        cookie: String,
        visitorData: String,
        dataSyncId: String,
        accountName: String,
        accountEmail: String,
        accountChannelHandle: String,
    ) {
        val revision = App.beginAccountChange()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!App.commitAccountChange(revision) { context.dataStore.edit { settings ->
                    settings[InnerTubeCookieKey] = cookie
                    settings[VisitorDataKey] = visitorData
                    settings[DataSyncIdKey] = dataSyncId
                    settings[AccountNameKey] = accountName
                    settings[AccountEmailKey] = accountEmail
                    settings[AccountChannelHandleKey] = accountChannelHandle
                } }) return@launch
            } catch (_: SecretStorageException) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(context, "Couldn't securely save your login. Please try again.", android.widget.Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (!App.ownsAccountChange(revision)) return@withContext
                val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return@withContext
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                context.startActivity(intent)
                Runtime.getRuntime().exit(0)
            }
        }
    }
}
