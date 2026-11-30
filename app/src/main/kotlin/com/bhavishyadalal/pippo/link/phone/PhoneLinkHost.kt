// PhoneLinkHost.kt

package com.bhavishyadalal.pippo.link.phone

import android.content.Context
import androidx.core.content.edit
import com.bhavishyadalal.pippo.BuildConfig
import com.bhavishyadalal.pippo.constants.ProfilePicUriKey
import com.bhavishyadalal.pippo.constants.UsernameKey
import com.bhavishyadalal.pippo.db.InternalDatabase
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.bhavishyadalal.pippo.db.MusicDatabaseVersion
import com.bhavishyadalal.pippo.di.ApplicationScope
import com.bhavishyadalal.pippo.link.DeviceKind
import com.bhavishyadalal.pippo.link.LinkAdvert
import com.bhavishyadalal.pippo.link.LinkAuth
import com.bhavishyadalal.pippo.link.LinkCredentials
import com.bhavishyadalal.pippo.link.LinkControlRoutes
import com.bhavishyadalal.pippo.link.LinkHttpServer
import com.bhavishyadalal.pippo.link.LinkIdentity
import com.bhavishyadalal.pippo.link.LinkPeer
import com.bhavishyadalal.pippo.link.LinkPlayer
import com.bhavishyadalal.pippo.link.LinkRequest
import com.bhavishyadalal.pippo.link.LinkResponse
import com.bhavishyadalal.pippo.link.LinkWire
import com.bhavishyadalal.pippo.playback.DownloadUtil
import com.bhavishyadalal.pippo.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

// the phone's half of the link: remembers paired devices and keeps a small server up so they can sync, stream and steer each other
@Singleton
class PhoneLinkHost @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    private val internalDatabase: InternalDatabase,
    downloadUtil: DownloadUtil,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences(PairedDeviceStore.Prefs, Context.MODE_PRIVATE)
    private val lock = Any()
    private var pairingRecovery: Job? = null
    private val _devices = MutableStateFlow(PairedDeviceStore.read(prefs))
    val devices: StateFlow<List<PairedDevice>> = _devices.asStateFlow()

    private val server = LinkHttpServer("PhoneLink", ::route)
    private var advert: LinkAdvert? = null
    private var advertPort = -1

    // devices that said hello lately; a tv with mochy open says it every 20 seconds, a phone as long as it's on screen
    private val _live = MutableStateFlow<Map<String, LiveDevice>>(emptyMap())
    val live: StateFlow<Map<String, LiveDevice>> = _live.asStateFlow()

    // a device that wasn't around a moment ago and just turned up, for "take control when it connects"
    private val _arrivals = MutableSharedFlow<LiveDevice>(extraBufferCapacity = 4)
    val arrivals: SharedFlow<LiveDevice> = _arrivals.asSharedFlow()

    // when each tv last streamed a song from this phone, for the notification's "streaming" line
    private val _lastStream = MutableStateFlow<Map<String, Long>>(emptyMap())
    val lastStream: StateFlow<Map<String, Long>> = _lastStream.asStateFlow()

    private val _foreground = MutableStateFlow(false)

    // mochy is on screen here: other phones are checked on and a steered device is asked what it plays
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    private val _notifyShown = MutableStateFlow(prefs.getBoolean(NotifyKey, true))
    val notifyShown: StateFlow<Boolean> = _notifyShown.asStateFlow()

    // the "tell me when the tv syncs" switch
    var notifySync: Boolean
        get() = _notifyShown.value
        set(value) {
            prefs.edit { putBoolean(NotifyKey, value) }
            _notifyShown.value = value
        }

    private val _menuShown = MutableStateFlow(prefs.getBoolean(PlayerMenuKey, true))
    val menuShown: StateFlow<Boolean> = _menuShown.asStateFlow()

    // the "show my devices in the player menu" switch
    var showInPlayerMenu: Boolean
        get() = _menuShown.value
        set(value) {
            prefs.edit { putBoolean(PlayerMenuKey, value) }
            _menuShown.value = value
        }

    // the background switch lives here too, so the boot receiver can read it without the settings store
    var staysReachable: Boolean
        get() = prefs.getBoolean(StayKey, true)
        set(value) {
            prefs.edit { putBoolean(StayKey, value) }
            if (value) PhoneLinkService.start(context) else PhoneLinkService.stop(context)
        }

    // goes up whenever the library changes, so a tv only pulls a fresh copy when there is one
    private val revision = AtomicLong(System.currentTimeMillis())
    private var watchingLibrary = false
    @Volatile private var mark: Pair<Long, String>? = null

    // the library sum each tv was last told "in step" about, so the notice only shows when it got something new
    private val toldLibrary = ConcurrentHashMap<String, String>()

    private val library = PhoneLibraryRoutes(context, database, internalDatabase, downloadUtil)
    private val verifier = LinkAuth.Verifier()
    private val control = LinkControlRoutes(context)
    private val peers = PhonePeers(context, this, scope)

    // where the link server listens, -1 while it's down
    val port: Int get() = if (server.isRunning) server.port else -1

    fun liveDevices(now: Long = System.currentTimeMillis()): List<LiveDevice> = _live.value.values.filter { now - it.seenAt < LiveForMs }

    fun liveDevice(id: String, now: Long = System.currentTimeMillis()): LiveDevice? = _live.value[id]?.takeIf { now - it.seenAt < LiveForMs }

    // keeps the server, its advert and the library watch up while any device is paired, quiet otherwise
    @Synchronized
    fun refresh() {
        synchronized(lock) {
            val known = _devices.value
            val knownIds = known.map { it.id }.toSet()
            if (PairedDeviceStore.deviceIds(prefs).orEmpty().any { it !in knownIds }) {
                _devices.value = known + PairedDeviceStore.read(prefs).filterNot { it.id in knownIds }
            }
        }
        if (_devices.value.isEmpty()) {
            stop()
            return
        }
        watchLibrary()
        val port = server.start(LinkWire.PhonePort)
        // a phone paired while mochy is on screen is checked on straight away, not from the next launch
        if (_foreground.value) peers.start()
        // pairing opens the server before anything is saved, so the advert can't hang on the server being down
        if (advert != null && advertPort == port) return
        advert?.close()
        advertPort = port
        advert = LinkAdvert(
            context,
            LinkWire.PhoneServiceType,
            "Pippo ${LinkIdentity.name(context)}",
            port,
            mapOf(
                LinkWire.AttrId to LinkIdentity.id(context),
                LinkWire.AttrName to LinkIdentity.name(context),
                LinkWire.AttrKind to DeviceKind.of(context).wire,
            ),
        )
    }

    // the advert made before android 17 let us on the wi-fi never went out, so it's made again
    fun advertiseAgain() {
        scope.launch(Dispatchers.IO) {
            synchronized(this@PhoneLinkHost) {
                advert?.close()
                advert = null
                advertPort = -1
                refresh()
            }
        }
    }

    @Synchronized
    fun stop() {
        peers.stop()
        advert?.close()
        advert = null
        advertPort = -1
        server.stop()
    }

    fun appShown() {
        _foreground.value = true
        pairingRecovery?.cancel()
        if (!PairedDeviceStore.hasAny(prefs)) return
        pairingRecovery = scope.launch(Dispatchers.IO) {
            repeat(4) { attempt ->
                if (attempt > 0) delay(30_000L)
                val hadDevices = _devices.value.isNotEmpty()
                refresh()
                if (!hadDevices && _devices.value.isNotEmpty()) PhoneLinkService.start(context)
                val knownIds = _devices.value.map { it.id }.toSet()
                if (PairedDeviceStore.deviceIds(prefs).orEmpty().all { it in knownIds }) return@launch
            }
        }
    }

    fun appHidden() {
        _foreground.value = false
        pairingRecovery?.cancel()
        peers.stop()
    }

    // asks a device in pairing mode to take this phone, with the code its screen shows; the key made here is shared by both from now on
    suspend fun pair(peer: LinkPeer, code: String): Result<PairedDevice> = withContext(Dispatchers.IO) {
        runCatching {
            synchronized(lock) { checkPairCapacity(peer.id) }
            val port = server.start(LinkWire.PhonePort)
            // only this phone's public half goes over; the key both sides use is worked out from the two halves and the code, never sent
            val keyPair = LinkAuth.newKeyPair()
            val profile = context.dataStore.data.first()
            val body = JSONObject()
                .put("code", code.trim())
                .put("phoneId", LinkIdentity.id(context))
                .put("phoneName", LinkIdentity.name(context))
                .put("kind", DeviceKind.of(context).wire)
                .put("userName", profile[UsernameKey].orEmpty())
                .put("hasAvatar", !profile[ProfilePicUriKey].isNullOrBlank())
                .put("avatar", avatarStamp(profile))
                .put("port", port)
                .put("pub", LinkAuth.publicText(keyPair))
                .put("protocol", LinkWire.ProtocolVersion)
            LinkWire.postJson("${LinkWire.baseUrl(peer.host, peer.port)}/pair", null, body.toString()).use { response ->
                val text = response.body.string()
                when {
                    response.code == 200 -> Unit
                    response.code == 403 -> throw PairException(PairException.Reason.WrongCode)
                    response.code == 426 -> throw PairException(PairException.Reason.Outdated)
                    response.code == 409 && text == FullReply -> throw PairException(PairException.Reason.Full)
                    else -> throw PairException(PairException.Reason.Failed)
                }
                val reply = JSONObject(text)
                val now = System.currentTimeMillis()
                val kind = DeviceKind.fromWire(reply.optString("kind").ifBlank { null }, peer.kind)
                val id = reply.optString("tvId").ifBlank { peer.id }
                // a device on the old protocol sends no public half; it has to update before it can pair
                val otherPublic = reply.optString("pub").ifBlank { throw PairException(PairException.Reason.Outdated) }
                val key = LinkAuth.sharedKey(keyPair, otherPublic, code, listOf(LinkIdentity.id(context), id))
                    ?: throw PairException(PairException.Reason.Failed)
                val fresh = PairedDevice(id = id, name = "", key = "", kind = kind, pairedAt = now, lastSeenAt = now)
                // pairing again keeps the switches set for it before
                storePairing(fresh) { existing ->
                    existing.copy(
                        name = reply.optString("tvName").ifBlank { peer.name },
                        key = key,
                        kind = kind,
                        pairedAt = now,
                        lastSeenAt = now,
                        host = if (kind.isTv) null else peer.host,
                        port = if (kind.isTv) 0 else reply.optInt("port", LinkWire.PhonePort),
                    )
                }
            }
        }.onSuccess { paired ->
            refresh()
            if (!paired.kind.isTv && paired.host != null) markLive(paired, paired.host, paired.port)
            PhoneLinkService.start(context)
        }.onFailure {
            if (_devices.value.isEmpty()) stop()
            Timber.tag("Link").w(it, "pairing with ${peer.name} failed")
        }
    }

    // another phone typed the code this one shows: the key is worked out from its public half and ours, and ours goes back in the reply
    internal fun acceptPairing(body: JSONObject, remoteHost: String, code: String): Result<Accepted> {
        val id = body.optString("phoneId").ifBlank { return Result.failure(PairException(PairException.Reason.Failed)) }
        // a phone on the old protocol sends the key itself instead of a public half; it has to update first
        val otherPublic = body.optString("pub").ifBlank { return Result.failure(PairException(PairException.Reason.Outdated)) }
        val keyPair = LinkAuth.newKeyPair()
        val key = LinkAuth.sharedKey(keyPair, otherPublic, code, listOf(id, LinkIdentity.id(context)))
            ?: return Result.failure(PairException(PairException.Reason.Failed))
        val now = System.currentTimeMillis()
        // only phones and tablets pair from this side, a tv always shows the code itself
        val kind = DeviceKind.fromWire(body.optString("kind").ifBlank { null }, DeviceKind.Phone)
        val port = body.optInt("port", LinkWire.PhonePort)
        val fresh = PairedDevice(id = id, name = "", key = "", kind = kind, pairedAt = now, lastSeenAt = now)
        val device = try {
            storePairing(fresh) { existing ->
                existing.copy(
                    name = body.optString("phoneName").ifBlank { "Phone" },
                    key = key,
                    kind = kind,
                    pairedAt = now,
                    lastSeenAt = now,
                    host = remoteHost,
                    port = port,
                )
            }
        } catch (e: PairException) {
            return Result.failure(e)
        }
        refresh()
        markLive(device, remoteHost, port, now)
        PhoneLinkService.start(context)
        return Result.success(Accepted(device, LinkAuth.publicText(keyPair)))
    }

    private fun checkPairCapacity(id: String) {
        val ids = PairedDeviceStore.deviceIds(prefs) ?: throw PairException(PairException.Reason.Failed)
        if (id !in ids && ids.size >= MaxDevices) throw PairException(PairException.Reason.Full)
    }

    private fun storePairing(fresh: PairedDevice, transform: (PairedDevice) -> PairedDevice): PairedDevice =
        synchronized(lock) {
            checkPairCapacity(fresh.id)
            val before = _devices.value
            val existing = before.firstOrNull { it.id == fresh.id }
                ?: PairedDeviceStore.read(prefs).firstOrNull { it.id == fresh.id }
            val device = transform(existing ?: fresh)
            if (!change { list -> list.filterNot { it.id == device.id } + device }) {
                throw PairException(PairException.Reason.Failed)
            }
            _live.update { it - device.id }
            device
        }

    // this phone's id and the key it shares with one device, for signing a call to it
    private fun credentials(key: String) = LinkCredentials(LinkIdentity.id(context), key)

    // sends one call to a device that's around: a get without a body, a post with one; null when it couldn't be reached or said no
    suspend fun tell(device: LiveDevice, path: String, body: JSONObject? = null): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${LinkWire.baseUrl(device.host, device.port)}$path"
            val response = if (body == null) LinkWire.get(url, credentials(device.key)) else LinkWire.postJson(url, credentials(device.key), body.toString())
            response.use { if (it.isSuccessful) JSONObject(it.body.string().ifBlank { "{}" }) else null }
        }.getOrNull()
    }

    // a phone hears about it straight away, a tv at its next hello
    fun unlink(id: String) {
        val live = liveDevice(id)
        if (!forget(id)) return
        if (live != null && !live.kind.isTv) {
            scope.launch(Dispatchers.IO) {
                runCatching { LinkWire.postJson("${LinkWire.baseUrl(live.host, live.port)}/unlink", credentials(live.key), "{}").close() }
            }
        }
    }

    // drops a device on this side only, when it unlinked this phone or the person unlinked it here
    internal fun forget(id: String, expectedKey: String? = null): Boolean {
        synchronized(lock) {
            if (expectedKey != null && !ownsPairing(id, expectedKey)) return false
            if (!change(removedId = id) { list -> list.filterNot { it.id == id } }) return false
            _live.update { it - id }
        }
        refresh()
        if (_devices.value.isEmpty()) PhoneLinkService.stop(context)
        return true
    }

    fun update(id: String, transform: (PairedDevice) -> PairedDevice) = change { list -> list.map { if (it.id == id) transform(it) else it } }

    private fun ownsPairing(id: String, key: String): Boolean =
        _devices.value.any { it.id == id && it.key == key }

    private fun updateCurrent(device: PairedDevice, transform: (PairedDevice) -> PairedDevice): Boolean =
        synchronized(lock) {
            ownsPairing(device.id, device.key) && update(device.id, transform)
        }

    // the device is around at this address: told by its hello, or by answering ours
    internal fun markLive(device: PairedDevice, host: String, port: Int, now: Long = System.currentTimeMillis()) {
        val live = LiveDevice(device.id, device.name, device.kind, host, port, device.key, now)
        val wasAround = synchronized(lock) {
            if (!ownsPairing(device.id, device.key)) return
            val alreadyLive = liveDevice(device.id, now) != null
            _live.update { it + (device.id to live) }
            if (!device.kind.isTv && (device.host != host || device.port != port)) {
                updateCurrent(device) { it.copy(host = host, port = port) }
            }
            alreadyLive
        }
        if (wasAround) return
        _arrivals.tryEmit(live)
        if (device.kind.isTv && notifySync) PhoneLinkNotices.connected(context, device.name)
    }

    // a phone that just paired with this one hears back at once instead of on the next heartbeat
    fun checkPeersNow() = peers.poke()

    private fun change(removedId: String? = null, transform: (List<PairedDevice>) -> List<PairedDevice>): Boolean =
        synchronized(lock) {
            val before = _devices.value
            val after = transform(before)
            if (after == before && removedId == null) return@synchronized true
            if (!PairedDeviceStore.write(prefs, before, after, removedId)) return@synchronized false
            _devices.value = after
            true
        }

    private fun route(request: LinkRequest): LinkResponse {
        // a device still on the old protocol sends its key in a header; told to update rather than turned away as unpaired, which made it forget this phone
        if (request.header(LinkWire.OldKeyHeader) != null) return LinkResponse.status(426, "update Pippo on that device")
        // the call must be signed by a paired device's key; the key itself is never in the call
        val paired = _devices.value
        val from = verifier.verify(request) { id -> paired.firstOrNull { it.id == id }?.key }
        val device = from?.let { id -> paired.firstOrNull { it.id == id } }
            ?: return LinkResponse.status(401, "not paired")
        seen(device)
        return when {
            request.path == "/hello" -> hello(request, device)
            request.path == "/avatar" -> avatar()
            request.path == "/library" -> {
                if (!device.mirrorLibrary) return LinkResponse.status(403, "library sharing is off")
                val sent = libraryMark()
                val snapshot = library.snapshot()
                // told once the whole library has gone over, not when the tv only asked for it
                LinkResponse.stream(snapshot.contentType) { out ->
                    snapshot.writer(out)
                    synced(device, sent)
                }
            }
            request.path == "/files" -> LinkResponse.json(if (device.streamLocal) library.files().toString() else "[]")
            request.path.startsWith("/file/") -> {
                if (!device.streamLocal) return LinkResponse.status(403, "streaming is off")
                _lastStream.update { it + (device.id to System.currentTimeMillis()) }
                library.file(request, request.path.removePrefix("/file/"))
            }
            request.path == "/changes" && request.method == "POST" -> {
                val changes = JSONObject(request.bodyText())
                synchronized(lock) {
                    val current = _devices.value.firstOrNull { it.id == device.id && it.key == device.key }
                        ?: return LinkResponse.status(401, "not paired")
                    if (current.mirrorLibrary) {
                        library.applyChanges(changes)
                        revision.incrementAndGet()
                    }
                }
                LinkResponse.json("{}")
            }
            request.path == "/unlink" && request.method == "POST" -> {
                if (!forget(device.id, device.key)) return LinkResponse.status(503, "Could not save pairing change")
                LinkResponse.json("{}")
            }
            else -> controlled(request, device)
        }
    }

    // a tv says where its remote control listens, a phone where its own link server is
    private fun hello(request: LinkRequest, device: PairedDevice): LinkResponse {
        val port = (request.query["tvPort"] ?: request.query["port"])?.toIntOrNull()?.takeIf { it > 0 }
        if (port != null) markLive(device, request.remoteHost, port)
        val profile = runBlocking { context.dataStore.data.first() }
        val json = JSONObject()
            .put("id", LinkIdentity.id(context))
            .put("name", LinkIdentity.name(context))
            .put("kind", DeviceKind.of(context).wire)
            .put("user", profile[UsernameKey].orEmpty())
            .put("avatar", avatarStamp(profile))
            .put("protocol", LinkWire.ProtocolVersion)
            .put("dbVersion", MusicDatabaseVersion)
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("rev", revision.get())
            .put("mirror", device.mirrorLibrary)
            .put("stream", device.streamLocal)
            .put("port", this.port)
        if (device.kind.isTv && device.mirrorLibrary) json.put("lib", libraryMark())
        return LinkResponse.json(json.toString())
    }

    // another phone steering this one: only while both allow it, and only while mochy has a screen up here or android auto is open
    private fun controlled(request: LinkRequest, device: PairedDevice): LinkResponse {
        if (device.kind.isTv) return LinkResponse.status(404)
        if (!device.remoteControl) return LinkResponse.status(403, "remote control is off on this phone")
        val connection = LinkPlayer.current() ?: return LinkResponse.status(409, "Pippo isn't open on this phone")
        return control.handle(request, connection)
    }

    // likes, library songs and playlists summed up; worked out again only after the library changed
    private fun libraryMark(): String {
        val now = revision.get()
        mark?.takeIf { it.first == now }?.let { return it.second }
        val fresh = runCatching { library.mark() }.getOrElse { now.toString() }
        mark = now to fresh
        return fresh
    }

    // which picture the phone has right now, so a tv fetches it again only when it changed; empty with no picture
    private fun avatarStamp(profile: androidx.datastore.preferences.core.Preferences): String {
        val path = profile[ProfilePicUriKey].orEmpty()
        val file = File(path.removePrefix("file://")).takeIf { path.isNotBlank() && it.isFile } ?: return ""
        return "${file.length()}:${file.lastModified()}"
    }

    private fun avatar(): LinkResponse {
        val path = runBlocking { context.dataStore.data.first()[ProfilePicUriKey] }.orEmpty()
        val file = File(path.removePrefix("file://")).takeIf { path.isNotBlank() && it.isFile }
            ?: return LinkResponse.status(404)
        return LinkResponse.bytes(file.readBytes(), "image/jpeg")
    }

    // only the tables a tv shows count, a new lyric or format alone isn't worth a whole sync
    private fun watchLibrary() {
        if (watchingLibrary) return
        watchingLibrary = true
        internalDatabase.invalidationTracker.addObserver(
            object : androidx.room.InvalidationTracker.Observer(
                arrayOf("song", "artist", "album", "playlist", "playlist_song_map", "event"),
            ) {
                override fun onInvalidated(tables: Set<String>) {
                    revision.incrementAndGet()
                }
            },
        )
    }

    private fun synced(device: PairedDevice, library: String) {
        if (!updateCurrent(device) { it.copy(lastSyncAt = System.currentTimeMillis()) }) return
        // a refresh for plays or a retry sends the same library, and the notice used to come back after every one of them
        if (toldLibrary.put(device.id, library) == library) return
        if (notifySync) PhoneLinkNotices.synced(context, device.name)
    }

    // written at most once a minute, a tv calls every few seconds while it's open
    private fun seen(device: PairedDevice) {
        val now = System.currentTimeMillis()
        if (now - device.lastSeenAt < 60_000) return
        updateCurrent(device) { it.copy(lastSeenAt = now) }
    }

    companion object {
        private const val StayKey = "stay_reachable"
        private const val PlayerMenuKey = "player_menu"
        private const val NotifyKey = "notify_sync"

        // how many devices one phone keeps; past this the list is a chore and the wi-fi gets chatty
        const val MaxDevices = 10

        // what a phone in pairing mode answers when it already has all the devices it takes
        internal const val FullReply = "full"

        // a device that hasn't said hello for this long is closed or gone
        const val LiveForMs = 70_000L

        // read without hilt by the boot receiver
        fun hasPairedDevices(context: Context): Boolean =
            PairedDeviceStore.hasAny(context.getSharedPreferences(PairedDeviceStore.Prefs, Context.MODE_PRIVATE))

        fun staysReachable(context: Context): Boolean =
            context.getSharedPreferences(PairedDeviceStore.Prefs, Context.MODE_PRIVATE).getBoolean(StayKey, true)
    }
}

// a pairing this phone accepted: the device, and this phone's public half for the reply
internal class Accepted(val device: PairedDevice, val publicKey: String)

// why a pairing didn't go through, so the phone can say the right thing
class PairException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { WrongCode, Full, Failed, Outdated }
}
