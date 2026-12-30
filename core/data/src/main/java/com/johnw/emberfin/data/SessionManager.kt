package com.johnw.emberfin.data

import com.johnw.emberfin.data.db.SeriesTracksDao
import com.johnw.emberfin.data.db.SeriesTracksKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.api.client.extensions.systemApi
import org.jellyfin.sdk.api.client.extensions.userApi

/**
 * Which profile is in use. Screens read [current]; the profile picker and sign-in flow call
 * [activate] / [add]. Switching profiles builds a fresh SDK client with that account's token.
 */
class SessionManager(
    private val factory: JellyfinClientFactory,
    private val store: AccountStore,
    private val legacy: SessionStore,
    private val health: ApiHealth,
    scope: CoroutineScope,
    /** A removed or expired profile's cached screens are deleted from here. */
    private val rowCache: RowCache? = null,
    private val seriesTracks: SeriesTracksDao? = null,
    private val onProfileCleared: (suspend (String) -> Unit)? = null,
) {
    private val _current = MutableStateFlow<ActiveSession?>(null)
    val current: StateFlow<ActiveSession?> = _current.asStateFlow()

    private val _expired = MutableSharedFlow<Account>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** A profile whose sign-in the server no longer accepts; the app sends the user to sign in again. */
    val expired: SharedFlow<Account> = _expired.asSharedFlow()

    private val gate = RejectionGate()

    init {
        scope.launch {
            // One 401 isn't proof (a proxy hiccup, a server restart): ask the server who we are with
            // the same token, and only expire when that is a 401 too. Collecting one at a time means
            // one check at a time; the check's own 401 comes back through ApiHealth and lands
            // inside the gate's one-minute window, so it doesn't start a second check.
            health.authRejected.collect { token ->
                val active = _current.value?.account ?: return@collect
                if (active.accessToken != token || !gate.tryStart(System.currentTimeMillis())) return@collect
                if (confirmRejected(active) && _current.value?.account?.accessToken == token) expire(active)
            }
        }
    }

    /** True only when the server answers 401 to `/Users/Me` with [account]'s token. */
    private suspend fun confirmRejected(account: Account): Boolean = withContext(Dispatchers.IO) {
        try {
            factory.create(account.serverUrl, account.accessToken).userApi.getCurrentUser()
            false
        } catch (e: InvalidStatusException) {
            e.status == 401
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false // Unreachable or anything else: keep the profile.
        }
    }

    /** The server rejected [account]'s token: forget the token (the profile must sign in again). */
    private suspend fun expire(account: Account) {
        store.remove(account.key)
        forgetCache(account)
        _current.value = null
        health.setActiveServer(null)
        _expired.tryEmit(account)
    }

    /** The app has shown the "sign in again" screen for the last expired profile. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun clearExpired() = _expired.resetReplayCache()

    val accounts: Flow<List<Account>> = store.accounts
    val lastServerUrl: Flow<String?> = store.lastServerUrl

    /** The active session; only call from screens that are behind sign-in. */
    fun require(): ActiveSession = current.value ?: error("No active profile")

    /**
     * Startup: migrates the spike's saved session, then returns the saved accounts. With exactly
     * one saved profile it's activated straight away; with several, the picker asks.
     */
    suspend fun restore(): List<Account> {
        migrateLegacy()
        val (accounts, _) = store.snapshot()
        // A PIN-locked profile always goes through the picker, which asks for the PIN.
        if (accounts.size == 1 && locks.first()[accounts.first().key]?.hasPin != true) activate(accounts.first())
        return accounts
    }

    /** Kids mode and PIN per profile key. */
    val locks: Flow<Map<String, ProfileLock>> = store.locks

    fun lock(account: Account): Flow<ProfileLock> = store.locks.map { it[account.key] ?: ProfileLock() }

    suspend fun setLock(account: Account, lock: ProfileLock) = store.setLock(account.key, lock)

    suspend fun updateLock(account: Account, change: (ProfileLock) -> ProfileLock) = store.updateLock(account.key, change)

    /**
     * Checks the delete PIN through [PinGuard] and saves the new attempt counter in the same step.
     * Closing the PIN pad meanwhile doesn't stop it, so a wrong try always counts.
     */
    suspend fun tryDeletePin(account: Account, pin: String, now: Long = System.currentTimeMillis()): PinGuard.Outcome =
        withContext(NonCancellable) { store.tryDeletePin(account.key, pin, now) }

    /**
     * A session for background work that has no UI to pick a profile (the screensaver): the active
     * one, or else the most recently used profile without a PIN (a PIN-locked profile's titles
     * shouldn't show on screen while nobody unlocked it). Null when there's none.
     */
    suspend fun backgroundSession(): ActiveSession? {
        current.value?.let { return it }
        val (accounts, _) = store.snapshot()
        val lockMap = locks.first()
        val account = accounts.filter { lockMap[it.key]?.hasPin != true }.maxByOrNull { it.lastUsed } ?: return null
        return ActiveSession(account, factory.create(account.serverUrl, account.accessToken))
    }

    suspend fun activate(account: Account) {
        health.setActiveServer(account.serverUrl)
        _current.value = ActiveSession(account, factory.create(account.serverUrl, account.accessToken))
        store.setActive(account.key)
    }

    suspend fun add(account: Account) {
        store.upsertAndActivate(account)
        health.setActiveServer(account.serverUrl)
        _current.value = ActiveSession(account, factory.create(account.serverUrl, account.accessToken))
    }

    /**
     * Moves [account]'s server to the address typed in [input], for every profile saved on it, and
     * opens [account] there. The address must lead to the same server and accept the saved sign-in
     * (see [ServerAddressChange]); otherwise nothing changes. Settings, PINs and track choices are
     * stored by server and user id, so they stay.
     */
    suspend fun changeServerAddress(account: Account, input: String, servers: ServerRepository): Result<Unit> = runCatchingCancellable {
        ServerAddressChange(
            check = { servers.check(it).getOrThrow() },
            currentUserId = { moved ->
                withContext(Dispatchers.IO) { factory.create(moved.serverUrl, moved.accessToken).userApi.getCurrentUser().content.id.toString() }
            },
            save = { serverId, url ->
                // Closing the dialog now must not leave the new address saved and the old one in use.
                withContext(NonCancellable) {
                    store.updateServerUrl(serverId, url)
                    activate(account.copy(serverUrl = url))
                }
            },
        ).run(account, input)
    }

    /** Signs a profile out on this device (and tells the server to end its session, best effort). */
    suspend fun remove(account: Account) {
        withContext(Dispatchers.IO) {
            runCatchingCancellable { factory.create(account.serverUrl, account.accessToken).sessionApi.reportSessionEnded() }
        }
        store.remove(account.key)
        forgetCache(account)
        if (_current.value?.account?.key == account.key) {
            _current.value = null
            health.setActiveServer(null)
        }
    }

    private suspend fun forgetCache(account: Account) {
        clearProfileData(account.key, rowCache, seriesTracks, onProfileCleared)
    }

    suspend fun rememberServer(url: String) = store.setLastServer(url)

    /** `Authorization: MediaBrowser …` for the active profile (ExoPlayer, Coil trickplay). */
    fun authorizationHeader(): String = factory.authorizationHeader(current.value?.account?.accessToken)

    /** Sessions 1 and 2 kept one session in SharedPreferences; turn it into a saved account. */
    private suspend fun migrateLegacy() {
        val old = legacy.legacySession ?: return
        val account = withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val api = factory.create(old.serverUrl, old.accessToken)
                val info = api.systemApi.getPublicSystemInfo().content
                val me = api.userApi.getCurrentUser().content
                Account(
                    serverId = info.id ?: old.serverUrl, serverUrl = old.serverUrl, serverName = info.serverName ?: "Jellyfin",
                    userId = old.userId, userName = me.name.orEmpty(), accessToken = old.accessToken,
                    imageTag = me.primaryImageTag, lastUsed = System.currentTimeMillis(),
                )
            }.getOrNull()
        } ?: return // Server unreachable: try again next launch.
        store.upsertAndActivate(account)
        legacy.clearLegacySession()
    }

    internal companion object {
        suspend fun clearProfileData(
            profileKey: String,
            rowCache: RowCache?,
            seriesTracks: SeriesTracksDao?,
            onProfileCleared: (suspend (String) -> Unit)?,
        ) {
            rowCache?.let { cache -> runCatchingCancellable { cache.clearProfile(profileKey) } }
            seriesTracks?.let { dao ->
                withContext(Dispatchers.IO) {
                    runCatchingCancellable { dao.deletePrefix(SeriesTracksKeys.likePrefix(profileKey)) }
                }
            }
            onProfileCleared?.let { clear -> runCatchingCancellable { clear(profileKey) } }
        }
    }
}

/** Lets a sign-in check start at most once per [intervalMs]. */
class RejectionGate(private val intervalMs: Long = 60_000) {
    private var last: Long? = null

    @Synchronized
    fun tryStart(now: Long): Boolean {
        val prev = last
        if (prev != null && now - prev < intervalMs) return false
        last = now
        return true
    }
}
