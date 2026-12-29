package com.johnw.emberfin.profiles

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.johnw.emberfin.data.ConnectionProblem
import com.johnw.emberfin.data.DifferentServerException
import com.johnw.emberfin.data.DifferentUserException
import com.johnw.emberfin.data.ServerVersions
import com.johnw.emberfin.data.UnsupportedServerException
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import org.jellyfin.sdk.api.client.exception.InvalidStatusException

/** A failed connection in words, and what kind it was ([problem] null: not about the connection). */
data class ConnectError(val message: String, val problem: ConnectionProblem? = null) {
    companion object {
        /** Adding a server. */
        fun connecting(e: Throwable): ConnectError = when (e) {
            is UnsupportedServerException -> ConnectError(
                "Emberfin needs Jellyfin ${ServerVersions.MINIMUM} or newer; this server runs ${e.version}.",
                ConnectionProblem.UNSUPPORTED_VERSION,
            )
            is IllegalArgumentException -> ConnectError("Enter your server's address.")
            else -> ConnectionProblem.of(e, probing = true).let { ConnectError(it.message, it) }
        }

        /** Changing a saved server's address: the same, plus what can be wrong with the server that answered. */
        fun changingAddress(e: Throwable): ConnectError = when {
            e is DifferentServerException -> ConnectError("That's a different Jellyfin server. Add it as a new profile instead.")
            e is DifferentUserException || (e as? InvalidStatusException)?.status in listOf(401, 403) ->
                ConnectError("The server didn't accept this profile's saved sign-in, so nothing was changed. Add the profile again instead.")
            else -> connecting(e)
        }

        fun signingIn(e: Throwable): ConnectError = ConnectError(signInErrorMessage(e), ConnectionProblem.of(e).takeIf { it != ConnectionProblem.UNKNOWN })

        /** [started]: a code was already on screen. */
        fun quickConnect(e: Throwable, started: Boolean): ConnectError {
            val problem = ConnectionProblem.of(e)
            val status = (e as? InvalidStatusException)?.status
            return when {
                problem != ConnectionProblem.UNKNOWN -> ConnectError(problem.message, problem)
                started -> ConnectError("Quick Connect stopped${status?.let { " (HTTP $it)" }.orEmpty()}. Press Back and try again.")
                status == 401 || status == 403 -> ConnectError("Quick Connect is off on this server. Press Back and sign in with a password.")
                else -> ConnectError("Quick Connect failed${status?.let { " (HTTP $it)" }.orEmpty()}. Is it turned on in the server's dashboard?")
            }
        }
    }
}

/** The error under a connection form, with a way to fix it when the TV is what blocks the connection. */
@Composable
fun ConnectErrorText(error: ConnectError, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            error.message, style = EmberfinType.body, color = Emberfin.colors.error, textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 560.dp),
        )
        if (error.problem == ConnectionProblem.LOCAL_NETWORK_NOT_ALLOWED) {
            Spacer(Modifier.height(12.dp))
            ActionButton("Allow access", onClick = rememberLocalNetworkFix(onAllowed = onRetry))
        }
    }
}
