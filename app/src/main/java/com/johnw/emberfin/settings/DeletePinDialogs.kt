package com.johnw.emberfin.settings

import androidx.compose.runtime.Composable
import com.johnw.emberfin.data.PinGuard
import com.johnw.emberfin.data.ProfileLock
import com.johnw.emberfin.profiles.PinPad
import com.johnw.emberfin.ui.ChoiceDialog

/** What Settings is asking about the delete PIN. */
internal sealed interface DeletePinPrompt {
    /** The current PIN, before it's changed or turned off. */
    data object Unlock : DeletePinPrompt
    data object Options : DeletePinPrompt
    /** A new PIN: typed once, then [first] is set and it's typed again to confirm. */
    data class New(val first: String? = null) : DeletePinPrompt
}

/** Sets, changes or removes the delete PIN, one [prompt] after another; [show] moves on (null closes). */
@Composable
internal fun DeletePinDialogs(
    prompt: DeletePinPrompt,
    lock: ProfileLock,
    tryPin: suspend (String) -> PinGuard.Outcome,
    setPin: (String?) -> Unit,
    show: (DeletePinPrompt?) -> Unit,
) {
    when (prompt) {
        DeletePinPrompt.Unlock -> PinPad(
            title = "Enter the current delete PIN",
            lockedUntil = lock.deleteLock?.lockedUntil ?: 0,
            onComplete = { pin ->
                when (val out = tryPin(pin)) {
                    is PinGuard.Outcome.Accepted -> { show(DeletePinPrompt.Options); null }
                    is PinGuard.Outcome.Locked -> null // The pad shows the wait.
                    is PinGuard.Outcome.Wrong -> if (out.waitMs > 0) null else "Wrong PIN. Try again."
                }
            },
            onDismiss = { show(null) },
        )
        DeletePinPrompt.Options -> ChoiceDialog(
            title = "Delete PIN",
            options = listOf("Change the PIN", "Turn it off", "Cancel"),
            selected = -1,
            onPick = { i ->
                if (i == 1) setPin(null)
                show(if (i == 0) DeletePinPrompt.New() else null)
            },
            onDismiss = { show(null) },
        )
        is DeletePinPrompt.New -> PinPad(
            title = if (prompt.first == null) "Choose a 4-digit delete PIN" else "Enter the PIN again",
            subtitle = "This TV asks for it before every delete. It can't be recovered if you forget it.",
            onComplete = { pin ->
                when {
                    prompt.first == null -> { show(DeletePinPrompt.New(pin)); null }
                    pin != prompt.first -> { show(DeletePinPrompt.New()); "The PINs didn't match. Choose one again." }
                    else -> { setPin(pin); show(null); null }
                }
            },
            onDismiss = { show(null) },
        )
    }
}
