// PairedDevices.kt

package com.bhavishyadalal.pippo.link.phone

import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import com.bhavishyadalal.pippo.link.DeviceKind
import com.bhavishyadalal.pippo.utils.SecretVault
import org.json.JSONArray
import org.json.JSONObject

// a device this phone is paired with; the key is what both sides show on every call
@Immutable
data class PairedDevice(
    val id: String,
    val name: String,
    val key: String,
    val kind: DeviceKind,
    val pairedAt: Long,
    val lastSeenAt: Long,
    val lastSyncAt: Long = 0L,
    // where a phone or tablet's own link server was last found; a tv says where it is on every hello instead
    val host: String? = null,
    val port: Int = 0,
    // this phone may play, skip and change settings there, and for another phone the other way round too
    val remoteControl: Boolean = true,
    // steering starts by itself as soon as the device turns up
    val autoControl: Boolean = false,
    // a tv may stream this phone's downloads and song files
    val streamLocal: Boolean = true,
    // a tv's library is replaced by this phone's and kept in step
    val mirrorLibrary: Boolean = true,
)

// a paired device that's around right now, with where it listens for this phone
@Immutable
data class LiveDevice(
    val id: String,
    val name: String,
    val kind: DeviceKind,
    val host: String,
    val port: Int,
    val key: String,
    val seenAt: Long,
)

// paired devices as json in shared preferences (the keys sealed), so the boot receiver can read them without hilt
internal object PairedDeviceStore {
    // the names are from when only tvs could pair, kept so nobody has to pair again
    const val Prefs = "mochy_link_tvs"
    private const val ListKey = "tvs"

    fun read(prefs: SharedPreferences): List<PairedDevice> {
        val array = runCatching { JSONArray(prefs.getString(ListKey, null) ?: return emptyList()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val json = array.optJSONObject(index) ?: return@mapNotNull null
            PairedDevice(
                id = json.optString("id"),
                name = json.optString("name"),
                // sealed by this phone's vault; one from another phone's backup can't be opened, so that device pairs again
                key = SecretVault.open(json.optString("key"))?.ifBlank { null } ?: return@mapNotNull null,
                // saved before kinds existed, so it can only be a tv
                kind = DeviceKind.fromWire(json.optString("kind").ifBlank { null }, DeviceKind.Tv),
                pairedAt = json.optLong("pairedAt"),
                lastSeenAt = json.optLong("lastSeenAt"),
                lastSyncAt = json.optLong("lastSyncAt"),
                host = json.optString("host").ifBlank { null },
                port = json.optInt("port"),
                remoteControl = json.optBoolean("remoteControl", true),
                autoControl = json.optBoolean("autoControl", false),
                streamLocal = json.optBoolean("streamLocal", true),
                mirrorLibrary = json.optBoolean("mirrorLibrary", true),
            )
        }
    }

    fun write(prefs: SharedPreferences, before: List<PairedDevice>, after: List<PairedDevice>, removedId: String?): Boolean {
        val records = runCatching { JSONArray(prefs.getString(ListKey, null) ?: "[]") }.getOrNull() ?: return false
        val removed = before.map { it.id }.toSet() - after.map { it.id }.toSet()
        val updated = after.map { it.id }.toSet()
        val existing = (0 until records.length()).mapNotNull { records.optJSONObject(it) }
        val byId = existing.associateBy { it.optString("id") }
        val array = JSONArray()
        // A record missing from the decoded list may still be valid when the vault recovers.
        existing.filter { record ->
            val id = record.optString("id")
            id != removedId && id !in removed && id !in updated
        }.forEach { array.put(it) }

        for (device in after) {
            val stored = byId[device.id]?.optString("key").orEmpty()
            val sealed = SecretVault.sealForLink(device.key, stored) ?: return false
            array.put(JSONObject()
                .put("id", device.id)
                .put("name", device.name)
                .put("key", sealed)
                .put("kind", device.kind.wire)
                .put("pairedAt", device.pairedAt)
                .put("lastSeenAt", device.lastSeenAt)
                .put("lastSyncAt", device.lastSyncAt)
                .put("host", device.host.orEmpty())
                .put("port", device.port)
                .put("remoteControl", device.remoteControl)
                .put("autoControl", device.autoControl)
                .put("streamLocal", device.streamLocal)
                .put("mirrorLibrary", device.mirrorLibrary))
        }
        return prefs.edit().putString(ListKey, array.toString()).commit()
    }

    fun deviceIds(prefs: SharedPreferences): Set<String>? {
        val records = runCatching { JSONArray(prefs.getString(ListKey, null) ?: "[]") }.getOrNull() ?: return null
        return (0 until records.length()).mapNotNull { index ->
            records.optJSONObject(index)?.optString("id")?.takeIf { it.isNotBlank() }
        }.toSet()
    }

    fun hasAny(prefs: SharedPreferences): Boolean {
        val saved = prefs.getString(ListKey, null)
        return !saved.isNullOrBlank() && saved != "[]"
    }
}
