package com.johnw.emberfin.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.extensions.systemApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.discovery.RecommendedServerInfoScore
import org.jellyfin.sdk.discovery.RecommendedServerIssue
import org.jellyfin.sdk.model.api.PublicSystemInfo
import org.jellyfin.sdk.model.api.ServerDiscoveryInfo
import org.jellyfin.sdk.model.api.UserDto

data class ServerInfo(val url: String, val id: String, val name: String, val version: String)

class ServerRepository(private val factory: JellyfinClientFactory) {
    /**
     * Finds the server behind [input]: the SDK's discovery tries the address as typed plus https/http
     * and the default ports 8096/8920 when they're left out, and scores each answer. The best-scored
     * reachable address wins, then the version check.
     */
    suspend fun check(input: String): Result<ServerInfo> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val typed = normalize(input)
            // With no scheme typed, let the SDK try both; with one, keep it (lower-cased).
            val query = if (hasScheme(input.trim())) typed else typed.removePrefix("http://")
            val found = factory.jellyfin.discovery.getRecommendedServers(query, RecommendedServerInfoScore.BAD)
            val best = pickBest(found.map { Candidate(it.address, it.score, it.responseTime, it.systemInfo.getOrNull()) })
                ?: throw ServerNotFoundException(ConnectionProblem.mostUseful(found.flatMap { it.issues }.mapNotNull(ConnectionProblem::of)))
            val info = best.info!!
            val url = best.address.trimEnd('/')
            val version = info.version.orEmpty()
            if (!ServerVersions.isSupported(version)) {
                // Another product's version number says nothing about Jellyfin's.
                val foreign = found.any { it.address == best.address && it.issues.any { i -> i is RecommendedServerIssue.InvalidProductName } }
                throw if (foreign) ServerNotFoundException(ConnectionProblem.NOT_JELLYFIN) else UnsupportedServerException(version)
            }
            ServerInfo(url = url, id = info.id ?: url, name = info.serverName ?: "Jellyfin", version = info.version ?: "?")
        }
    }

    /** One address the discovery tried; [info] is null when it didn't answer. */
    data class Candidate(val address: String, val score: RecommendedServerInfoScore, val responseMs: Long, val info: PublicSystemInfo?)

    /** Jellyfin servers answering the LAN broadcast (UDP 7359), as they're found. */
    fun discoverLocal(): Flow<ServerDiscoveryInfo> =
        factory.jellyfin.discovery.discoverLocalServers().flowOn(Dispatchers.IO)

    /** Users the server shows on its login screen (often none: admins usually hide them). */
    suspend fun publicUsers(url: String): List<UserDto> = withContext(Dispatchers.IO) {
        runCatchingCancellable { factory.create(url).userApi.getPublicUsers().content }.getOrDefault(emptyList())
    }

    companion object {
        private val SCHEME = Regex("^(https?)://", RegexOption.IGNORE_CASE)

        fun hasScheme(input: String): Boolean = SCHEME.containsMatchIn(input)

        /** Adds http:// when no scheme is typed, lower-cases a typed one, strips trailing slashes. */
        fun normalize(input: String): String {
            val trimmed = input.trim().trimEnd('/')
            require(trimmed.isNotEmpty()) { "Enter a server address" }
            val m = SCHEME.find(trimmed) ?: return "http://$trimmed"
            return m.groupValues[1].lowercase() + "://" + trimmed.substring(m.range.last + 1)
        }

        /** The reachable candidate with the best score (GREAT first), then the fastest. */
        fun pickBest(candidates: Collection<Candidate>): Candidate? =
            candidates.filter { it.info != null }.minWithOrNull(compareBy<Candidate>({ it.score.ordinal }, { it.responseMs }))
    }
}

class ServerNotFoundException(val problem: ConnectionProblem) : Exception("no Jellyfin server answered ($problem)")

class UnsupportedServerException(val version: String) :
    Exception("this server runs Jellyfin $version; Emberfin needs ${ServerVersions.MINIMUM} or newer")

/** Emberfin supports Jellyfin 12.0 and newer (jellyfin-sdk-kotlin 1.9's own minimum; decided 2026-11-23). */
object ServerVersions {
    const val MINIMUM = "12.0.0"

    /** "12.4.0" → [12, 4, 0]; null for anything that isn't a dotted version. */
    fun parse(version: String): List<Int>? {
        val parts = version.trim().substringBefore('-').split('.')
        if (parts.isEmpty() || parts.any { it.toIntOrNull() == null }) return null
        return parts.map { it.toInt() }
    }

    /** Unknown versions are let through: better to try than to lock someone out. */
    fun isSupported(version: String): Boolean {
        val v = parse(version) ?: return true
        val min = parse(MINIMUM)!!
        for (i in 0 until maxOf(v.size, min.size)) {
            val a = v.getOrElse(i) { 0 }
            val b = min.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return true
    }
}
