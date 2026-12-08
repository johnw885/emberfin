package com.johnw.emberfin.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.authenticationApi
import org.jellyfin.sdk.model.api.AuthenticateUserByName
import org.jellyfin.sdk.model.api.AuthenticationResult
import org.jellyfin.sdk.model.api.QuickConnectDto

sealed interface QuickConnectState {
    data class Code(val code: String) : QuickConnectState
    data class SignedIn(val account: Account) : QuickConnectState
    /** The code timed out (the server forgot it, or nobody approved it within 10 minutes). */
    data object Expired : QuickConnectState
}

/** Signs users in (Quick Connect or password) and returns the [Account] to save. */
class AuthRepository(private val factory: JellyfinClientFactory) {
    /**
     * Quick Connect: emits the code to show, polls until the user approves it on another device,
     * then exchanges the secret for a token. Ends with [QuickConnectState.Expired] when the server
     * no longer knows the code (404) or after [timeoutMs]. A failure to start throws.
     */
    fun quickConnect(server: ServerInfo, pollMs: Long = 3_000, timeoutMs: Long = 10 * 60_000L): Flow<QuickConnectState> = flow {
        val api = factory.create(server.url).authenticationApi
        val started = api.initiateQuickConnect().content
        emit(QuickConnectState.Code(started.code))
        val approved = withTimeoutOrNull(timeoutMs) {
            var state = started
            while (!state.authenticated) {
                delay(pollMs)
                state = try {
                    api.getQuickConnectState(state.secret).content
                } catch (e: InvalidStatusException) {
                    if (e.status == 404) return@withTimeoutOrNull null else throw e
                }
            }
            state
        }
        if (approved == null) {
            emit(QuickConnectState.Expired)
            return@flow
        }
        val auth = api.authenticateWithQuickConnect(QuickConnectDto(secret = approved.secret)).content
        emit(QuickConnectState.SignedIn(auth.toAccount(server)))
    }.flowOn(Dispatchers.IO)

    suspend fun signIn(server: ServerInfo, username: String, password: String): Account = withContext(Dispatchers.IO) {
        val auth = factory.create(server.url).authenticationApi
            .authenticateUserByName(AuthenticateUserByName(username = username, pw = password)).content
        auth.toAccount(server)
    }

    private fun AuthenticationResult.toAccount(server: ServerInfo): Account {
        val u = requireNotNull(user) { "Server returned no user" }
        return Account(
            serverId = server.id,
            serverUrl = server.url,
            serverName = server.name,
            userId = u.id.toString(),
            userName = u.name.orEmpty(),
            accessToken = requireNotNull(accessToken) { "Server returned no token" },
            imageTag = u.primaryImageTag,
            lastUsed = System.currentTimeMillis(),
        )
    }
}
