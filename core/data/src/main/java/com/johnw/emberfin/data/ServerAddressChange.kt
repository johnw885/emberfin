package com.johnw.emberfin.data

/** The new address answers, but with another server than the profile's. */
class DifferentServerException : Exception("a different Jellyfin server answered")

/** The profile's own server answers at the new address, but signs in someone else with the saved token. */
class DifferentUserException : Exception("the saved sign-in belongs to another user")

/**
 * Moving a profile to its server's new address, one step after the other: any failure stops it
 * before [save], and the saved token only goes out ([currentUserId]) once the server at the new
 * address has given the profile's server id. Kept apart from the SDK so the order is unit-tested.
 */
internal class ServerAddressChange(
    /** Finds the server behind a typed address, without a token. Throws when there's none. */
    private val check: suspend (String) -> ServerInfo,
    /** The user the token in this account signs in, asked at the account's address. Throws when refused. */
    private val currentUserId: suspend (Account) -> String,
    /** Saves the address for every profile on the server. */
    private val save: suspend (serverId: String, url: String) -> Unit,
) {
    /** [account] with its new address, already saved. */
    suspend fun run(account: Account, input: String): Account {
        val server = check(input)
        if (server.id != account.serverId) throw DifferentServerException()
        val moved = account.copy(serverUrl = server.url)
        if (!sameId(currentUserId(moved), account.userId)) throw DifferentUserException()
        save(account.serverId, server.url)
        return moved
    }

    /** Ids migrated from old versions may lack the dashes. */
    private fun sameId(a: String, b: String) = a.replace("-", "").equals(b.replace("-", ""), ignoreCase = true)
}
