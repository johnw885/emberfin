package com.johnw.emberfin.syncplay

import android.util.Log
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.data.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.api.client.extensions.syncPlayApi
import org.jellyfin.sdk.api.client.extensions.systemApi
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BufferRequestDto
import org.jellyfin.sdk.model.api.GroupInfoDto
import org.jellyfin.sdk.model.api.GroupUpdate
import org.jellyfin.sdk.model.api.JoinGroupRequestDto
import org.jellyfin.sdk.model.api.NewGroupRequestDto
import org.jellyfin.sdk.model.api.PingRequestDto
import org.jellyfin.sdk.model.api.PlayQueueUpdateReason
import org.jellyfin.sdk.model.api.PlayRequestDto
import org.jellyfin.sdk.model.api.ReadyRequestDto
import org.jellyfin.sdk.model.api.SeekRequestDto
import org.jellyfin.sdk.model.api.SendCommand
import org.jellyfin.sdk.model.api.SyncPlayCommandMessage
import org.jellyfin.sdk.model.api.SyncPlayGroupDoesNotExistUpdate
import org.jellyfin.sdk.model.api.SyncPlayGroupJoinedUpdate
import org.jellyfin.sdk.model.api.SyncPlayGroupLeftUpdate
import org.jellyfin.sdk.model.api.SyncPlayGroupUpdateMessage
import org.jellyfin.sdk.model.api.SyncPlayLibraryAccessDeniedUpdate
import org.jellyfin.sdk.model.api.SyncPlayNotInGroupUpdate
import org.jellyfin.sdk.model.api.SyncPlayPlayQueueUpdate
import org.jellyfin.sdk.model.api.SyncPlayUserJoinedUpdate
import org.jellyfin.sdk.model.api.SyncPlayUserLeftUpdate

data class SyncGroup(val id: UUID, val name: String, val participants: List<String>)

/** The group switched to [itemId]: everyone opens it at [startMs], paused until the group is ready. */
data class SyncQueueStart(val itemId: String, val startMs: Long)

/**
 * Jellyfin SyncPlay ("Watch together"): join, create and leave groups, follow the group's
 * play/pause/seek ([commands], applied by [SyncPlayBridge] in the player) and its queue
 * ([queue], opened by the navigation host), and send ours. Uses the SDK's SyncPlay API and the
 * server's WebSocket, which stays subscribed only while in a group. The group is left when the
 * app goes to the background or the profile changes, so it never waits for a TV nobody watches.
 */
class SyncPlay(private val sessions: SessionManager, private val library: LibraryRepository, private val scope: CoroutineScope) {
    private val _group = MutableStateFlow<SyncGroup?>(null)
    val group: StateFlow<SyncGroup?> = _group.asStateFlow()
    val inGroup: Boolean get() = _group.value != null

    private val _queue = MutableSharedFlow<SyncQueueStart>(extraBufferCapacity = 4)
    val queue: SharedFlow<SyncQueueStart> = _queue.asSharedFlow()

    private val _commands = MutableSharedFlow<SendCommand>(extraBufferCapacity = 16)
    val commands: SharedFlow<SendCommand> = _commands.asSharedFlow()

    /** The group's current queue entry; Ready and Buffering name it. */
    @Volatile var playlistItemId: UUID? = null
        private set
    /** Server clock minus ours. */
    @Volatile var offsetMs: Long = 0
        private set

    /** Set by the navigation host while a group queue change replaces an open player, so that player doesn't leave the group. */
    @Volatile var handingOver = false

    private var groupSession: ActiveSession? = null
    private var listenJob: Job? = null
    /** The socket [listenJob] reads, so a stale listener's failure can't end a newer group. */
    @Volatile private var listenSocket: SyncPlaySocket? = null

    init {
        scope.launch {
            sessions.current.collect { s -> if (groupSession != null && s?.account?.key != groupSession?.account?.key) leaveQuietly() }
        }
    }

    suspend fun groups(): List<GroupInfoDto> {
        val s = sessions.current.value ?: return emptyList()
        return io { s.api.syncPlayApi.syncPlayGetGroups().content }
    }

    suspend fun join(groupId: UUID) = enter(match = { it.groupId == groupId }) { s ->
        s.api.syncPlayApi.syncPlayJoinGroup(JoinGroupRequestDto(groupId))
    }

    suspend fun create(name: String) = enter(match = { it.groupName == name }) { s ->
        s.api.syncPlayApi.syncPlayCreateGroup(NewGroupRequestDto(name))
    }

    suspend fun leave() {
        val s = groupSession ?: sessions.current.value
        clear()
        if (s != null) io { s.api.syncPlayApi.syncPlayLeaveGroup() }
    }

    fun leaveQuietly() {
        if (!inGroup && groupSession == null) return
        scope.launch { runCatchingCancellable { leave() }.onFailure { Log.w(TAG, "Leave failed", it) } }
    }

    /** Play from Details while in a group: the group plays it (resume point when [startMs] < 0). */
    fun setQueue(itemId: String, startMs: Long) = send { s ->
        val id = UUID.fromString(itemId.toDashedUuid())
        val start = if (startMs >= 0) startMs else ((library.item(s, id).userData?.playbackPositionTicks ?: 0L) / TICKS_PER_MS)
        s.api.syncPlayApi.syncPlaySetNewQueue(PlayRequestDto(playingQueue = listOf(id), playingItemPosition = 0, startPositionTicks = start * TICKS_PER_MS))
    }

    fun requestPause() = send { it.api.syncPlayApi.syncPlayPause() }
    fun requestUnpause() = send { it.api.syncPlayApi.syncPlayUnpause() }
    fun requestSeek(positionMs: Long) = send { it.api.syncPlayApi.syncPlaySeek(SeekRequestDto(positionMs * TICKS_PER_MS)) }

    fun buffering(positionMs: Long, playing: Boolean) = send { s ->
        val item = playlistItemId ?: return@send
        s.api.syncPlayApi.syncPlayBuffering(BufferRequestDto(SyncClock.sdkTime(serverNow()), positionMs * TICKS_PER_MS, playing, item))
    }

    fun ready(positionMs: Long, playing: Boolean) = send { s ->
        val item = playlistItemId ?: return@send
        s.api.syncPlayApi.syncPlayReady(ReadyRequestDto(SyncClock.sdkTime(serverNow()), positionMs * TICKS_PER_MS, playing, item))
    }

    fun serverNow(): Long = System.currentTimeMillis() + offsetMs

    /**
     * The group normally arrives as a GroupJoined update; if that's missed, [match] picks it from
     * the server's group list (newest first), so the button still says we're in it. A join that
     * fails (or is cancelled) part way drops the listener and the half-set group session again.
     */
    private suspend fun enter(match: (GroupInfoDto) -> Boolean, call: suspend (ActiveSession) -> Unit) {
        val s = sessions.current.value ?: error("No active profile")
        if (inGroup) leave()
        groupSession = s
        try {
            listen(s)
            syncClock(s)
            io { call(s) }
            if (withTimeoutOrNull(JOIN_WAIT_MS) { group.first { it != null } } == null) {
                val found = io { s.api.syncPlayApi.syncPlayGetGroups().content }
                    .filter { match(it) && s.account.userName in it.participants }
                    .maxByOrNull { it.lastUpdatedAt }
                    ?: error("The server didn't confirm the group")
                Log.w(TAG, "No GroupJoined update; took the group from the server's list")
                _group.value = SyncGroup(found.groupId, found.groupName, found.participants)
            }
        } catch (e: Throwable) {
            clear()
            throw e
        }
    }

    /** Subscribes to the group's messages; waits (briefly) for the socket so the join's answer isn't missed. */
    private suspend fun listen(s: ActiveSession) {
        listenJob?.cancel()
        val socket = SyncPlaySocket()
        listenSocket = socket
        val baseUrl = s.api.baseUrl ?: error("No server address")
        listenJob = scope.launch {
            coroutineScope {
                launch {
                    try {
                        socket.messages(baseUrl, sessions.authorizationHeader()).collect { m ->
                            when (m) {
                                is SyncPlayGroupUpdateMessage -> m.data?.let(::onUpdate)
                                is SyncPlayCommandMessage -> m.data?.let { Log.i(TAG, "Command ${it.command}"); _commands.emit(it) }
                                else -> Unit
                            }
                        }
                    } catch (e: SocketRejected) {
                        // Without the socket the group's commands never arrive: end the group rather than
                        // stay in it deaf (the others would wait for a Ready that never comes).
                        Log.w(TAG, "Server refused the SyncPlay socket (HTTP ${e.code}); ending the group")
                        if (listenSocket === socket) onSocketRejected()
                    }
                }
                launch {
                    while (true) {
                        delay(CLOCK_SYNC_MS)
                        runCatchingCancellable { syncClock(s) }
                    }
                }
            }
        }
        withTimeoutOrNull(SOCKET_WAIT_MS) { socket.opened.await() }
    }

    private fun onUpdate(update: GroupUpdate) {
        Log.i(TAG, "Group update ${update.type}")
        when (update) {
            is SyncPlayGroupJoinedUpdate -> {
                update.data.let { _group.value = SyncGroup(it.groupId, it.groupName, it.participants) }
                groupSession?.let { s -> scope.launch { runCatchingCancellable { syncClock(s) } } }
            }
            is SyncPlayUserJoinedUpdate -> _group.value = _group.value?.let { g -> g.copy(participants = g.participants + update.data) }
            is SyncPlayUserLeftUpdate -> _group.value = _group.value?.let { g -> g.copy(participants = g.participants - update.data) }
            // Switching groups sends GroupLeft for the old one first: only the current group ends here.
            is SyncPlayGroupLeftUpdate -> if (update.groupId == _group.value?.id) endGroup()
            is SyncPlayGroupDoesNotExistUpdate -> endGroup()
            // Also the answer to a request sent before the join went through: only a group we're in ends.
            is SyncPlayNotInGroupUpdate -> if (inGroup) endGroup()
            is SyncPlayLibraryAccessDeniedUpdate -> Log.w(TAG, "The group plays something this profile can't see")
            is SyncPlayPlayQueueUpdate -> {
                val q = update.data
                if (q.reason !in QUEUE_SWITCHES) return
                val entry = q.playlist.getOrNull(q.playingItemIndex) ?: return
                playlistItemId = entry.playlistItemId
                _queue.tryEmit(SyncQueueStart(entry.itemId.toString().replace("-", ""), q.startPositionTicks / TICKS_PER_MS))
            }
            else -> Unit
        }
    }

    /** The server ended our membership. The listener stays: an update for the next group may already be on its way. */
    private fun endGroup() {
        _group.value = null
        playlistItemId = null
    }

    private fun clear() {
        endGroup()
        groupSession = null
        listenSocket = null
        listenJob?.cancel()
        listenJob = null
    }

    /** Ends the group after the server refused our socket; tells the server we left, if it still listens. */
    private fun onSocketRejected() {
        val s = groupSession
        clear()
        if (s != null) scope.launch {
            runCatchingCancellable { io { s.api.syncPlayApi.syncPlayLeaveGroup() } }.onFailure { Log.w(TAG, "Leave after refused socket failed", it) }
        }
    }

    /** A few `GetUtcTime` round trips; keeps the fastest one's offset and tells the group our latency. */
    private suspend fun syncClock(s: ActiveSession) {
        val samples = (1..CLOCK_SAMPLES).mapNotNull {
            runCatchingCancellable {
                io {
                    val sent = System.currentTimeMillis()
                    val r = s.api.systemApi.getUtcTime().content
                    val received = System.currentTimeMillis()
                    ClockSample(sent, SyncClock.epochMs(r.requestReceptionTime), SyncClock.epochMs(r.responseTransmissionTime), received)
                }
            }.getOrNull()
        }
        val best = SyncClock.best(samples) ?: return
        offsetMs = best.offsetMs
        Log.i(TAG, "Clock offset ${best.offsetMs} ms, round trip ${best.roundTripMs} ms")
        // Only in a group: before the join, the server answers a ping with NotInGroup.
        if (inGroup) runCatchingCancellable { io { s.api.syncPlayApi.syncPlayPing(PingRequestDto(best.roundTripMs.coerceAtLeast(0))) } }
    }

    private fun send(call: suspend (ActiveSession) -> Unit) {
        val s = groupSession ?: return
        scope.launch {
            runCatchingCancellable { io { call(s) } }.onFailure { Log.w(TAG, "SyncPlay request failed", it) }
        }
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun String.toDashedUuid(): String =
        if (length == 32) "${substring(0, 8)}-${substring(8, 12)}-${substring(12, 16)}-${substring(16, 20)}-${substring(20)}" else this

    private companion object {
        const val TAG = "SyncPlay"
        const val TICKS_PER_MS = 10_000L
        const val CLOCK_SAMPLES = 4
        const val CLOCK_SYNC_MS = 60_000L
        const val SOCKET_WAIT_MS = 5_000L
        const val JOIN_WAIT_MS = 3_000L
        val QUEUE_SWITCHES = setOf(
            PlayQueueUpdateReason.NEW_PLAYLIST, PlayQueueUpdateReason.SET_CURRENT_ITEM,
            PlayQueueUpdateReason.NEXT_ITEM, PlayQueueUpdateReason.PREVIOUS_ITEM,
        )
    }
}
