package com.johnw.emberfin.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.PinGuard
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.data.isUnreachable
import com.johnw.emberfin.profiles.PinPad
import com.johnw.emberfin.ui.ChoiceDialog
import com.johnw.emberfin.ui.ItemFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.compose.koinInject

/** Whether this profile may delete titles (Settings, off by default; never on a kids profile). */
@Composable
fun rememberDeleteAllowed(session: ActiveSession): Boolean {
    val sessions: SessionManager = koinInject()
    val allowed by remember(session.account.key) { sessions.lock(session.account).map { it.canDelete } }.collectAsState(false)
    return allowed
}

/** What deleting needs from the server and the profile; faked in tests. */
interface DeleteActions {
    /** The full item, or null when it's gone already. */
    suspend fun load(id: UUID): BaseItemDto?
    /** The delete PIN's lock-out end (0 = open), or null when no PIN is asked. */
    suspend fun pinLockedUntil(): Long?
    suspend fun tryPin(pin: String): PinGuard.Outcome
    suspend fun delete(item: BaseItemDto)
}

/** One delete at a time: look the title up, ask, ask for the PIN if there is one, delete, and say so when it failed. */
class DeleteFlow(private val scope: CoroutineScope, private val actions: DeleteActions, private val onDeleted: () -> Unit) {
    internal sealed interface Step {
        val item: BaseItemDto
        data class Loading(override val item: BaseItemDto) : Step
        data class Confirm(override val item: BaseItemDto) : Step
        data class EnterPin(override val item: BaseItemDto) : Step
        data class Deleting(override val item: BaseItemDto) : Step
        data class Failed(override val item: BaseItemDto, val message: String) : Step
    }

    internal var step by mutableStateOf<Step?>(null)
        private set
    internal var lockedUntil by mutableLongStateOf(0L)
        private set
    private var job: Job? = null

    fun start(item: BaseItemDto) {
        if (step != null) return
        step = Step.Loading(item)
        run(item, "Couldn't look this title up on the server. Nothing was deleted.") {
            val full = actions.load(item.id)
            when {
                full == null -> finish()
                full.canDelete != true -> step = Step.Failed(full, ItemFormat.deleteRefused(full))
                else -> step = Step.Confirm(full)
            }
        }
    }

    internal fun confirm() {
        val item = (step as? Step.Confirm)?.item ?: return
        step = Step.Loading(item)
        run(item, "Couldn't check the delete PIN. Nothing was deleted.") {
            val until = actions.pinLockedUntil()
            if (until == null) delete(item)
            else {
                lockedUntil = until
                step = Step.EnterPin(item)
            }
        }
    }

    /** The error to show on the pad, or null when the PIN was right or the pad is locked. */
    internal suspend fun enterPin(pin: String): String? {
        val item = (step as? Step.EnterPin)?.item ?: return null
        val outcome = actions.tryPin(pin)
        lockedUntil = outcome.lock.lockedUntil
        return when (outcome) {
            is PinGuard.Outcome.Accepted -> {
                // Back while the PIN was being checked: don't delete after all.
                if ((step as? Step.EnterPin)?.item == item) delete(item)
                null
            }
            is PinGuard.Outcome.Locked -> null
            is PinGuard.Outcome.Wrong -> if (outcome.waitMs > 0) null else "Wrong PIN. Try again."
        }
    }

    internal fun dismiss() {
        if (step is Step.Deleting) return
        job?.cancel()
        step = null
    }

    private fun delete(item: BaseItemDto) {
        step = Step.Deleting(item)
        run(item, "The server couldn't delete it. Its files may be write-protected.") {
            actions.delete(item)
            finish()
        }
    }

    private fun finish() {
        onDeleted()
        step = null
    }

    private fun run(item: BaseItemDto, failure: String, block: suspend () -> Unit) {
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val sent = step is Step.Deleting
                step = Step.Failed(
                    item,
                    when {
                        !e.isUnreachable() -> failure
                        sent -> "The server stopped answering, so it may or may not have been deleted. Check again in a few minutes."
                        else -> "Can't reach the server. Nothing was deleted."
                    },
                )
            }
        }
    }
}

/** The delete flow for a screen; [DeleteDialogs] shows it. [onDeleted] runs once the title is gone. */
@Composable
fun rememberDeleteFlow(session: ActiveSession, onDeleted: () -> Unit): DeleteFlow {
    val library: LibraryRepository = koinInject()
    val sessions: SessionManager = koinInject()
    val scope = rememberCoroutineScope()
    val currentOnDeleted by rememberUpdatedState(onDeleted)
    return remember(session) {
        DeleteFlow(
            scope,
            object : DeleteActions {
                override suspend fun load(id: UUID) = library.itemToDelete(session, id)
                override suspend fun pinLockedUntil(): Long? {
                    val lock = sessions.lock(session.account).first()
                    // Locks that became unreadable may have held a PIN.
                    check(lock.canDelete) { "Deleting is off for this profile" }
                    return lock.deleteLock?.takeIf { it.hasPin }?.lockedUntil
                }
                override suspend fun tryPin(pin: String) = sessions.tryDeletePin(session.account, pin)
                override suspend fun delete(item: BaseItemDto) = library.delete(session, item)
            },
            onDeleted = { currentOnDeleted() },
        )
    }
}

/** The dialogs of [flow]. The confirmation starts on Cancel, so pressing OK twice never deletes. */
@Composable
fun DeleteDialogs(flow: DeleteFlow) {
    val step = flow.step ?: return
    if (step is DeleteFlow.Step.EnterPin) {
        PinPad(
            title = "Enter the delete PIN",
            subtitle = ItemFormat.deleteQuestion(step.item),
            lockedUntil = flow.lockedUntil,
            onComplete = flow::enterPin,
            onDismiss = flow::dismiss,
        )
        return
    }
    val options = when (step) {
        is DeleteFlow.Step.Confirm -> listOf("Cancel", "Delete")
        is DeleteFlow.Step.Failed -> listOf("OK")
        else -> emptyList()
    }
    ChoiceDialog(
        title = if (step is DeleteFlow.Step.Failed) "Couldn't delete ${ItemFormat.deleteQuestion(step.item).removePrefix("Delete ").removeSuffix("?")}"
        else ItemFormat.deleteQuestion(step.item),
        message = when (step) {
            is DeleteFlow.Step.Confirm -> ItemFormat.deleteMessage(step.item)
            is DeleteFlow.Step.Deleting -> "Deleting…"
            is DeleteFlow.Step.Failed -> step.message
            else -> "Checking…"
        },
        options = options,
        selected = -1,
        onPick = { i -> if (step is DeleteFlow.Step.Confirm && i == 1) flow.confirm() else flow.dismiss() },
        onDismiss = flow::dismiss,
    )
}
