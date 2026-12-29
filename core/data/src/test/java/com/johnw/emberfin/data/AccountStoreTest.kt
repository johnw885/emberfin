package com.johnw.emberfin.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saved text that can't be parsed must not be lost, and must not open PIN-locked profiles. */
class AccountStoreTest {
    private class MemoryStore(initial: Preferences) : DataStore<Preferences> {
        override val data = MutableStateFlow(initial)
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    private val broken = """[{"serverId":"s1","userI"""
    private val brokenLocks = """{"s1/u1":{"pinHash"""

    private fun account(user: String) = Account(
        serverId = "s1", serverUrl = "http://server.test:8096", serverName = "Server",
        userId = user, userName = user, accessToken = "token-$user",
    )

    private val ann = account("ann")
    private val bob = account("bob")

    private fun MemoryStore.texts() = data.value.asMap().values.toList()

    private fun withProfiles(vararg accounts: Account) = MemoryStore(preferencesOf()).also { store ->
        runBlocking { accounts.forEach { AccountStore(store).upsertAndActivate(it) } }
    }

    private fun MemoryStore.breakLocks() = apply {
        runBlocking { updateData { p -> p.toMutablePreferences().also { it[AccountStore.KEY_LOCKS] = brokenLocks } } }
    }

    @Test fun `signing in keeps unreadable profiles under another key`() = runBlocking {
        val store = MemoryStore(preferencesOf(AccountStore.KEY_ACCOUNTS to broken))
        AccountStore(store).upsertAndActivate(ann)
        assertEquals(listOf(ann), AccountStore(store).accounts.first())
        assertTrue("the old text is gone", broken in store.texts())
    }

    @Test fun `a second unreadable text doesn't replace the first`() = runBlocking {
        val store = MemoryStore(preferencesOf(AccountStore.KEY_ACCOUNTS to broken))
        AccountStore(store).upsertAndActivate(ann)
        store.updateData { p -> p.toMutablePreferences().also { it[AccountStore.KEY_ACCOUNTS] = "also broken" } }
        AccountStore(store).upsertAndActivate(bob)
        assertTrue(store.texts().containsAll(listOf(broken, "also broken")))
    }

    @Test fun `changes to a saved profile leave unreadable profiles as they are`() = runBlocking {
        val store = MemoryStore(preferencesOf(AccountStore.KEY_ACCOUNTS to broken))
        AccountStore(store).run { setActive(ann.key); updateServerUrl("s1", "http://new.test"); remove(ann.key) }
        assertEquals(broken, store.data.value[AccountStore.KEY_ACCOUNTS])
    }

    @Test fun `unreadable locks lock every profile`() = runBlocking {
        val locks = AccountStore(withProfiles(ann, bob).breakLocks()).locks.first()
        listOf(ann, bob).forEach {
            assertTrue(it.userName, locks[it.key]?.hasPin == true)
            assertFalse(locks.getValue(it.key).checkPin("1234"))
        }
    }

    @Test fun `saving one lock keeps the unreadable text and the other profiles locked`() = runBlocking {
        val store = withProfiles(ann, bob).breakLocks()
        AccountStore(store).setLock(ann.key, ProfileLock().withPin("1234"))
        val locks = AccountStore(store).locks.first()
        assertTrue(locks.getValue(ann.key).checkPin("1234"))
        assertTrue(locks[bob.key]?.hasPin == true)
        assertTrue(brokenLocks in store.texts())
    }

    @Test fun `signing in again unlocks only that profile`() = runBlocking {
        val store = withProfiles(ann, bob).breakLocks()
        AccountStore(store).upsertAndActivate(ann.copy(accessToken = "new"))
        val locks = AccountStore(store).locks.first()
        assertFalse(locks[ann.key]?.hasPin == true)
        assertTrue(locks[bob.key]?.hasPin == true)
        assertTrue(brokenLocks in store.texts())
    }

    @Test fun `signing in again keeps a readable PIN`() = runBlocking {
        val store = withProfiles(ann)
        AccountStore(store).setLock(ann.key, ProfileLock(kids = true).withPin("1234"))
        AccountStore(store).upsertAndActivate(ann.copy(accessToken = "new"))
        assertTrue(AccountStore(store).locks.first().getValue(ann.key).checkPin("1234"))
    }
}
