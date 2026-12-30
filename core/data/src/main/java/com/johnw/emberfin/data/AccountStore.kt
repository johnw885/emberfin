package com.johnw.emberfin.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

private val Context.accountsStore: DataStore<Preferences> by preferencesDataStore(name = AccountStore.FILE)

/**
 * The profiles saved on this device (server, user, token) and which one was used last.
 * Lives in its own DataStore file, which the backup rules exclude so tokens never leave the device.
 *
 * Saved text that can't be parsed is never overwritten: it moves to its own key first (see [keepUnreadable]).
 */
class AccountStore internal constructor(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.accountsStore)

    private val listSerializer = ListSerializer(Account.serializer())

    val accounts: Flow<List<Account>> = store.data.map { decode(it[KEY_ACCOUNTS]) }
    val lastServerUrl: Flow<String?> = store.data.map { it[KEY_LAST_SERVER] }

    suspend fun snapshot(): Pair<List<Account>, String?> = store.data.first().let { decode(it[KEY_ACCOUNTS]) to it[KEY_ACTIVE] }

    /**
     * Adds or replaces (same server + user) an account that just signed in, and makes it the active
     * one. Signing in proves whose profile it is, so it also clears an unreadable lock; a PIN that
     * can be read stays.
     */
    suspend fun upsertAndActivate(account: Account) {
        store.edit { p ->
            val locks = locksIn(p)
            if (locks[account.key]?.unreadable == true || parseLocks(p[KEY_LOCKS]) == null) saveLocks(p, locks - account.key)
            val list = decode(p[KEY_ACCOUNTS]).filterNot { it.key == account.key } + account
            if (parse(p[KEY_ACCOUNTS]) == null) keepUnreadable(p, KEY_ACCOUNTS)
            p[KEY_ACCOUNTS] = encode(list)
            p[KEY_ACTIVE] = account.key
            p[KEY_LAST_SERVER] = account.serverUrl
        }
    }

    suspend fun setActive(key: String, touched: Long = System.currentTimeMillis()) {
        store.edit { p ->
            p[KEY_ACTIVE] = key
            change(p) { list -> list.map { if (it.key == key) it.copy(lastUsed = touched) else it } }
        }
    }

    suspend fun remove(key: String) {
        store.edit { p ->
            change(p) { list -> list.filterNot { it.key == key } }
            if (p[KEY_ACTIVE] == key) p.remove(KEY_ACTIVE)
        }
    }

    suspend fun setLastServer(url: String) {
        store.edit { it[KEY_LAST_SERVER] = url }
    }

    /** Points every profile on [serverId] to [newUrl], which also becomes the last-used server. */
    suspend fun updateServerUrl(serverId: String, newUrl: String) {
        store.edit { p ->
            change(p) { withServerUrl(it, serverId, newUrl) }
            p[KEY_LAST_SERVER] = newUrl
        }
    }

    /**
     * Kids mode and PIN per profile key (see [ProfileLock]). When the saved locks can't be read,
     * any profile may have had a PIN, so all of them are [ProfileLock.Unreadable].
     */
    val locks: Flow<Map<String, ProfileLock>> = store.data.map(::locksIn)

    suspend fun setLock(key: String, lock: ProfileLock) = updateLock(key) { lock }

    /** Changes one profile's lock in a single step, so parts of it that change elsewhere aren't overwritten. */
    suspend fun updateLock(key: String, change: (ProfileLock) -> ProfileLock) {
        store.edit { p ->
            val lock = change(locksIn(p)[key] ?: ProfileLock())
            saveLocks(p, if (lock == ProfileLock()) locksIn(p) - key else locksIn(p) + (key to lock))
        }
    }

    /** See [SessionManager.tryDeletePin]. Without a delete PIN nothing is accepted. */
    suspend fun tryDeletePin(key: String, pin: String, now: Long): PinGuard.Outcome {
        var outcome: PinGuard.Outcome? = null
        updateLock(key) { lock ->
            val result = PinGuard.attempt(lock.deleteLock ?: ProfileLock(), pin, now)
            outcome = result
            if (lock.deleteLock == null) lock else lock.copy(deleteLock = result.lock)
        }
        return outcome!!
    }

    /** The saved profiles: empty when there are none yet, null when the text can't be read. */
    private fun parse(text: String?): List<Account>? =
        if (text == null) emptyList() else runCatching { RowCodec.json.decodeFromString(listSerializer, text) }.getOrNull()

    private fun decode(text: String?): List<Account> = parse(text).orEmpty()

    /** Changes the saved profiles; unreadable ones stay as they are, since there's nothing to change. */
    private fun change(p: MutablePreferences, transform: (List<Account>) -> List<Account>) {
        parse(p[KEY_ACCOUNTS])?.let { p[KEY_ACCOUNTS] = encode(transform(it)) }
    }

    private fun encode(list: List<Account>): String = RowCodec.json.encodeToString(listSerializer, list)

    private val lockSerializer = MapSerializer(String.serializer(), ProfileLock.serializer())

    /** The saved locks: empty when there are none yet, null when the text can't be read. */
    private fun parseLocks(text: String?): Map<String, ProfileLock>? =
        if (text == null) emptyMap() else runCatching { RowCodec.json.decodeFromString(lockSerializer, text) }.getOrNull()

    private fun locksIn(p: Preferences): Map<String, ProfileLock> =
        parseLocks(p[KEY_LOCKS]) ?: decode(p[KEY_ACCOUNTS]).associate { it.key to ProfileLock.Unreadable }

    private fun saveLocks(p: MutablePreferences, locks: Map<String, ProfileLock>) {
        if (parseLocks(p[KEY_LOCKS]) == null) keepUnreadable(p, KEY_LOCKS)
        p[KEY_LOCKS] = RowCodec.json.encodeToString(lockSerializer, locks)
    }

    /** Copies [key]'s text to the first free `<key>_unreadable_<n>` key, before [key] is written again. */
    private fun keepUnreadable(p: MutablePreferences, key: Preferences.Key<String>) {
        val text = p[key] ?: return
        val free = generateSequence(1) { it + 1 }.map { stringPreferencesKey("${key.name}_unreadable_$it") }.first { it !in p }
        p[free] = text
    }

    companion object {
        /** Must match the exclusions in app/src/main/res/xml/backup_rules.xml and data_extraction_rules.xml. */
        const val FILE = "emberfin_accounts"
        internal val KEY_ACCOUNTS = stringPreferencesKey("accounts")
        internal val KEY_ACTIVE = stringPreferencesKey("active")
        internal val KEY_LAST_SERVER = stringPreferencesKey("last_server")
        internal val KEY_LOCKS = stringPreferencesKey("profile_locks")

        internal fun withServerUrl(accounts: List<Account>, serverId: String, newUrl: String): List<Account> =
            accounts.map { if (it.serverId == serverId) it.copy(serverUrl = newUrl) else it }
    }
}
