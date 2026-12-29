package com.johnw.emberfin.data

import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressChangeTest {
    private val account = Account(
        serverId = "srv1", serverUrl = "http://10.0.0.5:8096", serverName = "Home", userId = "0000-01", userName = "me", accessToken = "tok",
    )
    private val steps = mutableListOf<String>()

    private fun change(serverId: String = "srv1", user: () -> String = { "0000-01" }) = ServerAddressChange(
        check = { input -> steps += "check $input"; ServerInfo("https://tv.example.com", serverId, "Home", "12.4.0") },
        currentUserId = { a -> steps += "token to ${a.serverUrl}"; user() },
        save = { id, url -> steps += "save $id $url" },
    )

    private fun run(change: ServerAddressChange) = runBlocking { runCatching { change.run(account, "tv.example.com") } }

    @Test fun `checks the server, then the sign-in, then saves`() {
        val moved = run(change()).getOrThrow()
        assertEquals(listOf("check tv.example.com", "token to https://tv.example.com", "save srv1 https://tv.example.com"), steps)
        assertEquals(account.copy(serverUrl = "https://tv.example.com"), moved)
        assertEquals("Settings are stored by this key", account.key, moved.key)
    }

    @Test fun `the token never goes to a different server`() {
        assertTrue(run(change(serverId = "srv2")).exceptionOrNull() is DifferentServerException)
        assertEquals(listOf("check tv.example.com"), steps)
    }

    @Test fun `no server there, so nothing is sent or saved`() {
        val none = ServerAddressChange(
            check = { throw ServerNotFoundException(ConnectionProblem.TIMEOUT) },
            currentUserId = { steps += "token"; "" }, save = { _, _ -> steps += "save" },
        )
        assertTrue(run(none).exceptionOrNull() is ServerNotFoundException)
        assertEquals(emptyList<String>(), steps)
    }

    @Test fun `a refused or foreign sign-in saves nothing`() {
        assertTrue(run(change(user = { throw InvalidStatusException(401) })).exceptionOrNull() is InvalidStatusException)
        assertTrue(run(change(user = { "0000-02" })).exceptionOrNull() is DifferentUserException)
        assertTrue(steps.none { it.startsWith("save") })
    }

    @Test fun `user ids match with or without dashes`() {
        assertTrue(run(change(user = { "000001" })).isSuccess)
    }

    @Test fun `every profile on the server moves, others stay`() {
        val second = account.copy(userId = "2", accessToken = "tok2")
        val other = account.copy(serverId = "srv2", serverUrl = "http://10.0.0.9:8096")
        val after = AccountStore.withServerUrl(listOf(account, second, other), "srv1", "https://tv.example.com")
        assertEquals(listOf("https://tv.example.com", "https://tv.example.com", "http://10.0.0.9:8096"), after.map { it.serverUrl })
        assertEquals(listOf(account.key, second.key, other.key), after.map { it.key })
        assertEquals(listOf("tok", "tok2", "tok"), after.map { it.accessToken })
    }
}
