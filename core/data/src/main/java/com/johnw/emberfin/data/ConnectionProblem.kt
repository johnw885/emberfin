package com.johnw.emberfin.data

import org.jellyfin.sdk.api.client.exception.InvalidContentException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.SecureConnectionException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.jellyfin.sdk.discovery.RecommendedServerIssue
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertPathValidatorException.BasicReason
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Why the app can't use a server. [message] is what the TV shows: one line that says what to do.
 * The order is how useful each is to someone fixing it: when several addresses were tried and
 * failed differently, the first one here is shown (see [mostUseful]).
 */
enum class ConnectionProblem(val message: String) {
    LOCAL_NETWORK_NOT_ALLOWED("Emberfin isn't allowed to use your home network."),
    CERTIFICATE_EXPIRED("The server's certificate has expired. Renew it on the server."),
    CERTIFICATE_NOT_YET_VALID("The server's certificate isn't valid yet. Check this TV's date and time."),
    CERTIFICATE_WRONG_NAME("The server's certificate is for another name. Use the address it was made for."),
    CERTIFICATE_UNTRUSTED("This TV doesn't trust the server's certificate. Install its CA certificate on the TV, or use http:// at home."),
    BLOCKED("Something in front of the server blocked Emberfin. Check the proxy's sign-in or access rules."),
    SERVER_ERROR("The server had an error. Check that Jellyfin has finished starting, then try again."),
    UNSUPPORTED_VERSION("Emberfin needs Jellyfin ${ServerVersions.MINIMUM} or newer. Update the server."),
    NOT_JELLYFIN("That isn't a Jellyfin server. Check the port and path, and whether it needs https://."),
    /** TLS failed, but not over the certificate: usually https:// to a port that only speaks http. */
    NOT_SECURE("The server didn't answer over https. Check the port, or try http://."),
    TIMEOUT("The server didn't answer. Check the address, and that the server is on."),
    REFUSED("The server refused the connection. Check the port, and that Jellyfin is running."),
    NAME_NOT_FOUND("No server has that name. Check the spelling, or use the server's IP address."),
    UNKNOWN("Can't connect to the server. Check the address and try again."),
    ;

    /**
     * [message] for a server that's already saved, whose address worked before: a name that can't be
     * found then usually means the TV is offline, not that the name is misspelled.
     */
    val savedServerMessage: String
        get() = if (this == NAME_NOT_FOUND) "This TV can't find the server. Check the TV's network connection, then try again." else message

    companion object {
        /**
         * The problem behind [error], from its whole cause chain (the SDK keeps the original
         * exception as the cause). [probing]: the request was the check for a Jellyfin server,
         * which needs no sign-in, so a 401/403 comes from something in front of the server and any
         * other odd status isn't Jellyfin. Elsewhere those can be Jellyfin's own answers: [UNKNOWN].
         */
        fun of(error: Throwable, probing: Boolean = false): ConnectionProblem {
            val chain = generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()
            chain.firstNotNullOfOrNull { (it as? ServerNotFoundException)?.problem }?.let { return it }
            fun has(test: (Throwable) -> Boolean) = chain.any(test)
            return when {
                has { it is LocalNetworkNotAllowedException } -> LOCAL_NETWORK_NOT_ALLOWED
                has { it is UnsupportedServerException } -> UNSUPPORTED_VERSION
                has { it is CertificateExpiredException || it.pathReason() == BasicReason.EXPIRED } -> CERTIFICATE_EXPIRED
                has { it is CertificateNotYetValidException || it.pathReason() == BasicReason.NOT_YET_VALID } -> CERTIFICATE_NOT_YET_VALID
                has { it is SSLPeerUnverifiedException } -> CERTIFICATE_WRONG_NAME
                has { it is CertificateException || it is CertPathValidatorException || it is CertPathBuilderException } -> CERTIFICATE_UNTRUSTED
                has { it is SSLException || it is SecureConnectionException } -> NOT_SECURE
                has { it is InvalidStatusException } -> ofStatus(chain.firstNotNullOf { it as? InvalidStatusException }.status, probing)
                has { it is InvalidContentException } -> NOT_JELLYFIN
                has { it is UnknownHostException } -> NAME_NOT_FOUND
                has { it is InterruptedIOException || it is NoRouteToHostException } -> TIMEOUT
                has { it is ConnectException } -> if (has { it.isNoRoute() }) TIMEOUT else REFUSED
                has { it is TimeoutException } -> TIMEOUT
                else -> UNKNOWN
            }
        }

        fun ofStatus(status: Int, probing: Boolean): ConnectionProblem = when {
            status in 500..599 -> SERVER_ERROR
            !probing -> UNKNOWN
            status == 401 || status == 403 || status == 407 -> BLOCKED
            else -> NOT_JELLYFIN
        }

        /** What the SDK's server discovery holds against one address, or null for a mere warning. */
        fun of(issue: RecommendedServerIssue): ConnectionProblem? = when (issue) {
            is RecommendedServerIssue.SecureConnectionFailed -> of(issue.sslException, probing = true)
            is RecommendedServerIssue.ServerUnreachable -> of(issue.throwable, probing = true)
            is RecommendedServerIssue.MissingSystemInfo -> issue.throwable?.let { of(it, probing = true) } ?: NOT_JELLYFIN
            is RecommendedServerIssue.InvalidProductName -> NOT_JELLYFIN
            is RecommendedServerIssue.UnsupportedServerVersion -> UNSUPPORTED_VERSION
            else -> null
        }

        /** The one to show when several addresses failed: the first in declaration order. */
        fun mostUseful(problems: Iterable<ConnectionProblem>): ConnectionProblem = problems.minOrNull() ?: UNKNOWN

        private const val MAX_CAUSES = 20

        private fun Throwable.pathReason() = (this as? CertPathValidatorException)?.reason

        /** Android reports "no route" as a plain ConnectException that names the errno. */
        private fun Throwable.isNoRoute(): Boolean =
            message.orEmpty().let { m -> listOf("EHOSTUNREACH", "ENETUNREACH", "ETIMEDOUT").any { it in m } }
    }
}
