package code.name.monkey.retromusic.streaming.jam

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.MainActivity
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.service.MusicService
import code.name.monkey.retromusic.streaming.StreamingLibraryLimits
import code.name.monkey.retromusic.streaming.StreamingPlaybackService
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingUrls
import code.name.monkey.retromusic.streaming.STREAMING_QUEUE_ENTRY_ID
import code.name.monkey.retromusic.streaming.toMediaItem
import code.name.monkey.retromusic.streaming.toLibraryTrack
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.android.ext.android.inject
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One explicitly started LAN session. No network work survives this foreground service. */
class JamService : Service() {
    private val repository: JamRepository by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val clientMutex = Mutex()
    private val sockets = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    private val clients = Semaphore(4)
    private val access = JamHostAccess()
    private val members get() = access.members
    private val queueLedger = JamQueueLedger()
    private var mutatingQueue = false
    private var queuePositions = emptyList<Int>()
    private val handled = LinkedHashMap<String, String>()
    @Volatile private var server: ServerSocket? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var invite: JamInvite? = null
    private var wifi: Network? = null
    private var member = jamToken(16)
    private var started = false
    private var finishing = false
    private var snapshot = JamSnapshot()
    private var revision = 0L
    private var knownRevision = -1L
    private var localProfile = JamProfile("", byteArrayOf())
    private val discoveryId = jamToken()
    private var advertiser: JamAdvertiser? = null
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (repository.state.value.role == JamRole.HOST && !mutatingQueue) publishHost()
            else if (repository.state.value.role == JamRole.GUEST && player.playWhenReady) leaveForLocalPlayback()
        }
    }
    private val localPlayback = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (repository.state.value.active && MusicPlayerRemote.isPlaying) leaveForLocalPlayback()
        }
    }

    override fun onCreate() {
        super.onCreate()
        LocalBroadcastManager.getInstance(this).registerReceiver(localPlayback, IntentFilter(MusicService.PLAY_STATE_CHANGED))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "host", "join", "connect" -> if (!started) {
                started = true
                showNotification()
                scope.launch {
                    try {
                        val link = wifiLink() ?: return@launch fail(R.string.jam_wifi_required)
                        wifi = link.first
                        localProfile = loadJamProfile(this@JamService)
                        controller = withTimeout(10_000) { connectPlayer() }.also { it.addListener(listener) }
                        if (intent.action == "host") host(link.second) else join(intent.getStringExtra("invitation").orEmpty(),
                            discovered = intent.action == "connect")
                    } catch (_: TimeoutCancellationException) { fail(R.string.jam_connect_failed) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { fail(R.string.jam_connect_failed) }
                }
            }
            "stop" -> if (!finishing) {
                finishing = true
                val guest = repository.state.value.role == JamRole.GUEST
                repository.mutableState.value = JamState(connecting = true)
                scope.launch {
                    if (guest) runCatching { request(JamCommand.LEAVE) }
                    stopSelf()
                }
            }
            "defaults", "permissions", "admission", "remove_member", "remove_all" ->
                if (repository.state.value.role == JamRole.HOST) {
                    when (intent.action) {
                        "defaults" -> {
                            val permissions = intentPermissions(intent)
                            // The visible switches apply to everyone; individual menus can override afterward.
                            access.defaults(permissions)
                            snapshot = snapshot.copy(defaultPermissions = permissions, allowControls = permissions.playback)
                        }
                        "permissions" -> members[intent.getStringExtra("member")]?.permissions = intentPermissions(intent)
                        "admission" -> {
                            snapshot = snapshot.copy(acceptingGuests = intent.getBooleanExtra("enabled", true))
                            if (snapshot.acceptingGuests) advertise() else { advertiser?.close(); advertiser = null }
                        }
                        "remove_member" -> intent.getStringExtra("member")?.let(access::remove)
                        "remove_all" -> access.removeAll()
                    }
                    revision++
                    publishHost()
                }
            else -> if (repository.state.value.active) {
                val command = when (intent?.action) {
                    "add" -> JamCommand.ADD
                    "play" -> JamCommand.PLAY
                    "pause" -> JamCommand.PAUSE
                    "next" -> JamCommand.NEXT
                    "previous" -> JamCommand.PREVIOUS
                    "remove" -> JamCommand.REMOVE
                    "move" -> JamCommand.MOVE
                    "select" -> JamCommand.SELECT
                    "seek" -> JamCommand.SEEK
                    else -> null
                }
                if (command != null) scope.launch {
                    val track = if (command == JamCommand.ADD) StreamingTrack(
                        intent?.getStringExtra("id").orEmpty(), intent?.getStringExtra("title").orEmpty(),
                        intent?.getStringExtra("artist").orEmpty(), intent?.getLongExtra("duration", 0L) ?: 0L, null
                    ) else null
                    try {
                        val reply = if (repository.state.value.role == JamRole.HOST) {
                            JamReply(applyCommand(command, track, member, localProfile.name,
                                intent?.getStringExtra("entry").orEmpty(), intent?.getStringExtra("before").orEmpty(),
                                intent?.getLongExtra("queueRevision", -1) ?: -1,
                                intent?.getLongExtra("position", 0) ?: 0))
                        } else requestAction(command, track, intent?.getStringExtra("entry").orEmpty(),
                            intent?.getStringExtra("before").orEmpty(), intent?.getLongExtra("queueRevision", -1) ?: -1,
                            intent?.getLongExtra("position", 0) ?: 0).also(::publishGuest)
                        val error = reply.error.takeIf { it.isNotEmpty() }?.let(::errorString)
                        repository.mutableState.value = repository.state.value.copy(error = error,
                            message = if (error != null) null else when (command) {
                                JamCommand.ADD -> R.string.jam_added
                                JamCommand.SEEK -> R.string.jam_position_updated
                                else -> null
                            })
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        repository.mutableState.value = repository.state.value.copy(error = R.string.jam_action_failed)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun intentPermissions(intent: Intent) = JamPermissions(intent.getBooleanExtra("add", true),
        intent.getBooleanExtra("edit", false), intent.getBooleanExtra("playback", false))

    private suspend fun connectPlayer(): MediaController = suspendCancellableCoroutine { continuation ->
        val future = MediaController.Builder(this,
            SessionToken(this, ComponentName(this, StreamingPlaybackService::class.java)))
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (!finishing) fail(R.string.jam_ended)
                }
            }).buildAsync()
        controllerFuture = future
        future.addListener({
            if (continuation.isActive) {
                try { continuation.resume(future.get()) }
                catch (error: Exception) { continuation.resumeWithException(error) }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private suspend fun host(address: Inet4Address) {
        val socket = withContext(Dispatchers.IO) {
            val listenerSocket = ServerSocket()
            server = listenerSocket
            listenerSocket.reuseAddress = true
            listenerSocket.bind(InetSocketAddress(address, 0), 8)
            listenerSocket.soTimeout = 1_000
            listenerSocket
        }
        invite = JamInvite(address.hostAddress!!, socket.localPort, jamToken())
        repository.mutableState.value = JamState(role = JamRole.HOST, invitation = invite.toString(), memberId = member,
            permissions = JamPermissions.HOST)
        publishHost()
        advertise()
        scope.launch(Dispatchers.IO) {
            try {
                while (isActive && !socket.isClosed) {
                    val client = try { socket.accept() } catch (_: SocketTimeoutException) { continue }
                    if (!isPrivateIpv4(client.inetAddress.hostAddress.orEmpty())) { client.close(); continue }
                    if (!clients.tryAcquire()) { client.close(); continue }
                    sockets.add(client)
                    launch {
                        val deadline = launch { delay(7_000); runCatching { client.close() } }
                        try {
                            client.use {
                                it.soTimeout = 3_000
                                val request = JamProtocol.readRequest(it.getInputStream())
                                require(request.profile?.avatar?.let(::validJamAvatar) != false)
                                val reply = withContext(Dispatchers.Main.immediate) { handle(request) }
                                JamProtocol.writeReply(it.getOutputStream(), reply)
                            }
                        } catch (_: Exception) { /* Bad/closed peers cannot end the host session. */ }
                        finally { deadline.cancel(); sockets.remove(client); clients.release() }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { withContext(Dispatchers.Main) { fail(R.string.jam_connect_failed) } }
        }
        scope.launch {
            var heartbeat = 0
            var disconnectedAt: Long? = null
            while (isActive && !finishing) {
                delay(1_000)
                val position = controller?.currentPosition?.coerceAtLeast(0) ?: 0
                if (position != repository.state.value.positionMs)
                    repository.mutableState.value = repository.state.value.copy(positionMs = position)
                if (++heartbeat % 3 == 0) {
                    val link = wifiLink()
                    if (link == null) {
                        val now = SystemClock.elapsedRealtime()
                        if (disconnectedAt == null) disconnectedAt = now
                        if (now - requireNotNull(disconnectedAt) >= JamHostAccess.LEASE_MS) {
                            fail(R.string.jam_wifi_lost)
                            break
                        }
                        repository.mutableState.value = repository.state.value.copy(error = R.string.jam_reconnecting)
                    } else {
                        if (link.first != wifi || link.second != address) {
                            fail(R.string.jam_wifi_lost)
                            break
                        }
                        disconnectedAt = null
                        if (repository.state.value.error == R.string.jam_reconnecting)
                            repository.mutableState.value = repository.state.value.copy(error = null)
                    }
                    expireMembers()
                }
            }
        }
    }

    private fun advertise() {
        if (advertiser != null) return
        val target = invite ?: return
        advertiser = JamAdvertiser(this, requireNotNull(wifi), target.port, discoveryId, localProfile.name) {
            if (!finishing) repository.mutableState.value = repository.state.value.copy(message = R.string.jam_advertise_failed)
        }
    }

    private suspend fun join(value: String, discovered: Boolean = false) {
        invite = JamInvite.parse(value) ?: return fail(R.string.jam_invalid_invitation)
        val reply = request(if (discovered) JamCommand.CONNECT else JamCommand.JOIN)
        if (reply.error.isNotEmpty()) return fail(errorString(reply.error))
        if (!reply.sessionSecret.matches(Regex("[a-f0-9]{64}"))) return fail(R.string.jam_connect_failed)
        // Each guest receives its own credential. Knowing the invitation cannot impersonate another guest.
        invite = invite?.copy(secret = reply.sessionSecret)
        // Only the host produces sound. Connecting guests keep their existing queue intact.
        controller?.pause()
        MusicPlayerRemote.pauseSong()
        repository.mutableState.value = JamState(role = JamRole.GUEST, memberId = member)
        publishGuest(reply)
        scope.launch {
            var disconnectedAt: Long? = null
            while (isActive && !finishing) {
                delay(2_000)
                try {
                    val available = wifiLink()?.first
                    if (available != null && available != wifi) return@launch fail(R.string.jam_wifi_lost)
                    if (available == null) throw IllegalStateException("Wi-Fi reconnecting")
                    var update = request(JamCommand.STATE)
                    if (update.error == "sleeping") update = request(JamCommand.JOIN)
                    if (update.error.isNotEmpty()) return@launch fail(errorString(update.error))
                    publishGuest(update)
                    disconnectedAt = null
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    val now = SystemClock.elapsedRealtime()
                    if (disconnectedAt == null) disconnectedAt = now
                    if (now - requireNotNull(disconnectedAt) >= JamHostAccess.LEASE_MS) return@launch fail(R.string.jam_ended)
                    repository.mutableState.value = repository.state.value.copy(error = R.string.jam_reconnecting)
                }
            }
        }
    }

    private suspend fun request(command: JamCommand, track: StreamingTrack? = null, entry: String = "",
                                before: String = "", queueRevision: Long = -1, positionMs: Long = 0): JamReply = clientMutex.withLock {
        val target = requireNotNull(invite)
        val network = requireNotNull(wifi)
        withContext(Dispatchers.IO) {
            val socket = Socket()
            sockets.add(socket)
            val deadline = scope.launch { delay(7_000); runCatching { socket.close() } }
            try {
                socket.use {
                    network.bindSocket(it)
                    it.connect(InetSocketAddress(target.address, target.port), 3_000)
                    it.soTimeout = 3_000
                    JamProtocol.writeRequest(it.getOutputStream(), JamRequest(command, target.secret, member, jamToken(16), track,
                        knownRevision, if (command == JamCommand.JOIN || command == JamCommand.CONNECT) localProfile else null,
                        queueRevision, entry, before, positionMs))
                    JamProtocol.readReply(it.getInputStream()).also { reply ->
                        require(reply.snapshot.members.all { profile -> validJamAvatar(profile.avatar) })
                        if (reply.error.isEmpty()) knownRevision = reply.revision
                    }
                }
            } finally { deadline.cancel(); sockets.remove(socket) }
        }
    }

    private suspend fun requestAction(command: JamCommand, track: StreamingTrack?, entry: String,
                                      before: String, queueRevision: Long, positionMs: Long): JamReply {
        val reply = request(command, track, entry, before, queueRevision, positionMs)
        if (reply.error != "sleeping") return reply
        // The rejected action was never applied. Resume with this member's credential, then try once.
        val resumed = request(JamCommand.JOIN)
        if (resumed.error.isNotEmpty()) return resumed
        publishGuest(resumed)
        return request(command, track, entry, before, queueRevision, positionMs)
    }

    /** Main-thread serialization protects the player, membership and command replay cache together. */
    private fun handle(request: JamRequest): JamReply {
        val discoveryJoin = request.command == JamCommand.CONNECT
        if (finishing) return JamReply("ended")
        expireMembers()
        if (request.command == JamCommand.JOIN || discoveryJoin) {
            if (request.member == member) return JamReply("invalid")
            val profile = request.profile ?: return JamReply("invalid")
            val name = profile.name.filterNot(Char::isISOControl).trim().ifEmpty { getString(R.string.jam_member_default) }
            val (error, guest) = access.join(request.member, profile.copy(name = name), request.secret,
                invite?.secret.orEmpty(), discoveryId, discoveryJoin, snapshot.acceptingGuests,
                snapshot.defaultPermissions, SystemClock.elapsedRealtime())
            if (error.isNotEmpty()) return JamReply(error)
            publishHost()
            return JamReply(snapshot = snapshot.copy(positionMs = controller?.currentPosition?.coerceAtLeast(0) ?: 0), revision = revision,
                sessionSecret = requireNotNull(guest).credential)
        }
        val guest = access.authenticate(request.member, request.secret, SystemClock.elapsedRealtime())
            ?: return JamReply(when {
                access.wasRemoved(request.member) -> "removed"
                access.canResume(request.member, request.secret) -> "sleeping"
                else -> "ended"
            })
        if (request.command == JamCommand.LEAVE) {
            access.remove(request.member)
            publishHost()
            return replyFor(request)
        }
        if (request.command == JamCommand.STATE) return replyFor(request)
        val key = request.member + request.requestId
        val error = handled[key] ?: if (!guest.permissions.allows(request.command)) when (request.command) {
            JamCommand.ADD -> "add_disabled"
            JamCommand.MOVE, JamCommand.REMOVE -> "edit_disabled"
            else -> "controls"
        } else applyCommand(request.command, request.track, request.member, guest.profile.name,
            request.entry, request.before, request.queueRevision, request.positionMs)
        handled[key] = error
        while (handled.size > 128) handled.remove(handled.keys.first())
        publishHost()
        return replyFor(request, error)
    }

    private fun replyFor(request: JamRequest, error: String = ""): JamReply {
        val unchanged = error.isEmpty() && request.knownRevision == revision
        val position = controller?.currentPosition?.coerceAtLeast(0) ?: 0
        return JamReply(error, if (unchanged) JamSnapshot(positionMs = position) else snapshot.copy(positionMs = position), revision, unchanged)
    }

    private fun applyCommand(command: JamCommand, track: StreamingTrack?, author: String, name: String,
                             entry: String = "", before: String = "", queueRevision: Long = -1,
                             positionMs: Long = 0): String {
        val player = controller ?: return "unavailable"
        publishHost()
        val conflict = JamQueuePolicy.validate(command, snapshot.entries, snapshot.queueRevision, queueRevision, entry, before)
        if (conflict.isNotEmpty()) return conflict
        if (command == JamCommand.SEEK && entry != snapshot.entries.getOrNull(snapshot.index)?.key) return "queue_changed"
        mutatingQueue = true
        try {
        when (command) {
            JamCommand.ADD -> {
                if (track == null || !StreamingUrls.isVideoId(track.id)) return "invalid"
                if (player.mediaItemCount >= StreamingLibraryLimits.QUEUE) return "queue_full"
                val item = track.toMediaItem()
                queueLedger.add(track, author, name, item.mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID))
                player.addMediaItem(item)
            }
            JamCommand.PLAY -> {
                if (player.mediaItemCount == 0) return "empty"
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                player.play()
            }
            JamCommand.PAUSE -> player.pause()
            JamCommand.NEXT -> if (player.hasNextMediaItem()) player.seekToNextMediaItem()
            JamCommand.PREVIOUS -> player.seekToPrevious()
            JamCommand.REMOVE -> {
                val index = snapshot.entries.indexOfFirst { it.key == entry }
                queueLedger.remove(index)
                player.removeMediaItem(queuePositions[index])
            }
            JamCommand.MOVE -> {
                val from = snapshot.entries.indexOfFirst { it.key == entry }
                val target = if (before.isEmpty()) snapshot.entries.size
                    else snapshot.entries.indexOfFirst { it.key == before }
                val to = if (from < target) target - 1 else target
                queueLedger.move(from, to)
                val rawFrom = queuePositions[from]
                val rawBefore = queuePositions.getOrNull(target) ?: player.mediaItemCount
                player.moveMediaItem(rawFrom, if (rawFrom < rawBefore) rawBefore - 1 else rawBefore)
            }
            JamCommand.SELECT -> {
                player.seekToDefaultPosition(queuePositions[snapshot.entries.indexOfFirst { it.key == entry }])
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
            JamCommand.SEEK -> player.seekTo(positionMs.coerceIn(0, snapshot.tracks.getOrNull(snapshot.index)?.durationMs
                ?.takeIf { it > 0 } ?: 86_400_000L))
            else -> return "invalid"
        }
        } finally { mutatingQueue = false }
        publishHost()
        return ""
    }

    private fun expireMembers() {
        val expired = access.expire(SystemClock.elapsedRealtime())
        if (expired) publishHost()
    }

    private fun publishHost() {
        if (finishing || repository.state.value.role != JamRole.HOST) return
        val player = controller ?: return
        var index = -1
        val positions = mutableListOf<Int>()
        val actualIds = mutableListOf<String?>()
        val tracks = buildList {
            for (position in 0 until minOf(player.mediaItemCount, JamProtocol.MAX_QUEUE)) {
                player.getMediaItemAt(position).toLibraryTrack()?.let {
                    if (position == player.currentMediaItemIndex) index = size
                    positions.add(position)
                    actualIds.add(player.getMediaItemAt(position).mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID))
                    add(it)
                }
            }
        }
        val roster = listOf(JamMember(member, localProfile.name, localProfile.avatar, true)) +
            members.map { (id, guest) -> JamMember(id, guest.profile.name, guest.profile.avatar, false, guest.permissions) }
        val entries = queueLedger.reconcile(tracks, member, localProfile.name, actualIds)
        val queueChanged = tracks != snapshot.tracks || entries != snapshot.entries || positions != queuePositions
        queuePositions = positions
        val next = snapshot.copy(tracks = tracks, index = index,
            playing = player.isPlaying, buffering = player.playbackState == Player.STATE_BUFFERING,
            playWhenReady = player.playWhenReady, guests = members.size, members = roster, entries = entries,
            queueRevision = snapshot.queueRevision + if (queueChanged) 1 else 0)
        if (next != snapshot) revision++
        snapshot = next
        repository.mutableState.value = repository.state.value.copy(tracks = tracks, index = index,
            playing = snapshot.playing, buffering = snapshot.buffering, playWhenReady = snapshot.playWhenReady,
            guests = members.size, allowControls = snapshot.allowControls, members = roster,
            defaultPermissions = snapshot.defaultPermissions, acceptingGuests = snapshot.acceptingGuests,
            entries = entries, queueRevision = snapshot.queueRevision, positionMs = player.currentPosition.coerceAtLeast(0))
    }

    private fun publishGuest(reply: JamReply) {
        if (finishing) return
        if (reply.error == "sleeping") {
            repository.mutableState.value = repository.state.value.copy(error = R.string.jam_reconnecting)
            return
        }
        if (reply.error in listOf("removed", "ended", "denied")) { fail(errorString(reply.error)); return }
        if (reply.unchanged) {
            repository.mutableState.value = repository.state.value.copy(positionMs = reply.snapshot.positionMs, error =
                reply.error.takeIf { it.isNotEmpty() }?.let(::errorString))
            return
        }
        val value = reply.snapshot
        val permissions = value.members.firstOrNull { it.id == member }?.permissions ?: JamPermissions(false)
        repository.mutableState.value = repository.state.value.copy(tracks = value.tracks, index = value.index,
            playing = value.playing, buffering = value.buffering, playWhenReady = value.playWhenReady,
            guests = value.guests, allowControls = permissions.playback, permissions = permissions,
            members = value.members, defaultPermissions = value.defaultPermissions, acceptingGuests = value.acceptingGuests,
            queueRevision = value.queueRevision, entries = value.entries, positionMs = value.positionMs,
            error = reply.error.takeIf { it.isNotEmpty() }?.let(::errorString))
    }

    private fun wifiLink(): Pair<Network, Inet4Address>? = jamWifiLink(this)

    private fun errorString(error: String): Int = when (error) {
        "denied" -> R.string.jam_invalid_invitation
        "full" -> R.string.jam_full
        "queue_full" -> R.string.streaming_queue_full
        "controls" -> R.string.jam_controls_disabled
        "add_disabled" -> R.string.jam_add_disabled
        "edit_disabled" -> R.string.jam_edit_disabled
        "queue_changed" -> R.string.jam_queue_changed
        "locked" -> R.string.jam_locked
        "removed" -> R.string.jam_removed
        "empty" -> R.string.jam_empty
        "ended" -> R.string.jam_ended
        else -> R.string.jam_action_failed
    }

    private fun fail(message: Int) {
        if (finishing) return
        finishing = true
        repository.mutableState.value = JamState(error = message)
        stopSelf()
    }

    private fun leaveForLocalPlayback() {
        if (finishing) return
        val guest = repository.state.value.role == JamRole.GUEST
        finishing = true
        repository.mutableState.value = JamState(connecting = true, error = R.string.jam_left_for_local)
        scope.launch {
            if (guest) runCatching { request(JamCommand.LEAVE) }
            stopSelf()
        }
    }

    private fun showNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.jam_title), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, JamService::class.java).setAction("stop"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        startForeground(8301, NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_jam)
            .setContentTitle(getString(R.string.jam_title)).setContentText(getString(R.string.jam_notification))
            .setContentIntent(open).setOngoing(true).setSilent(true)
            .addAction(R.drawable.ic_close, getString(R.string.jam_stop), stop).build())
    }

    override fun onDestroy() {
        finishing = true
        LocalBroadcastManager.getInstance(this).unregisterReceiver(localPlayback)
        advertiser?.close()
        advertiser = null
        runCatching { server?.close() }
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
        scope.cancel()
        controller?.removeListener(listener)
        controllerFuture?.let(MediaController::releaseFuture)
        controller = null
        repository.mutableState.value = JamState(error = repository.state.value.error)
        super.onDestroy()
    }

    companion object { private const val CHANNEL = "retroyt_jam" }
}
