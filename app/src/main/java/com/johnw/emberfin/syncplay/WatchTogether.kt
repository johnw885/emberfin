package com.johnw.emberfin.syncplay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.ChoiceDialog
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.GroupInfoDto
import org.koin.compose.koinInject

/** The Watch Together menu's lines. Pure, so it's unit-tested. */
object WatchTogetherMenu {
    sealed interface Choice {
        data class Join(val group: GroupInfoDto) : Choice
        data object Create : Choice
        data object Leave : Choice
        data object Cancel : Choice
    }

    fun choices(current: SyncGroup?, groups: List<GroupInfoDto>): List<Pair<String, Choice>> = buildList {
        if (current != null) {
            add("Leave ${current.name}" to Choice.Leave)
        } else {
            groups.forEach { g -> add("Join ${g.groupName} (${people(g.participants.size)})" to Choice.Join(g)) }
            add("Start a group" to Choice.Create)
        }
        add("Cancel" to Choice.Cancel)
    }

    fun buttonLabel(current: SyncGroup?): String = current?.let { "Together: ${people(it.participants.size)}" } ?: "Watch together"

    private fun people(n: Int) = if (n == 1) "1 person" else "$n people"
}

/**
 * "Watch together" on Details (Jellyfin SyncPlay): join a group, start one, or leave. While in a
 * group, Play on this page plays for the whole group.
 */
@Composable
fun WatchTogetherButton(userName: String, modifier: Modifier = Modifier) {
    val sync: SyncPlay = koinInject()
    val current by sync.group.collectAsState()
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<List<Pair<String, WatchTogetherMenu.Choice>>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    ActionButton(
        WatchTogetherMenu.buttonLabel(current),
        onClick = {
            scope.launch {
                val groups = if (current == null) runCatching { sync.groups() }.getOrElse { error = "Couldn't load SyncPlay groups"; return@launch } else emptyList()
                menu = WatchTogetherMenu.choices(current, groups)
            }
        },
        modifier = modifier,
    )
    menu?.let { lines ->
        ChoiceDialog(
            title = current?.let { "Watching with ${it.participants.joinToString(", ")}" } ?: "Watch together (SyncPlay)",
            options = lines.map { it.first },
            selected = -1,
            onPick = { i ->
                menu = null
                scope.launch {
                    runCatching {
                        when (val c = lines[i].second) {
                            is WatchTogetherMenu.Choice.Join -> sync.join(c.group.groupId)
                            WatchTogetherMenu.Choice.Create -> sync.create("${userName.ifBlank { "Emberfin" }}'s group")
                            WatchTogetherMenu.Choice.Leave -> sync.leave()
                            WatchTogetherMenu.Choice.Cancel -> Unit
                        }
                    }.onFailure { error = "SyncPlay: ${it.message ?: it.javaClass.simpleName}" }
                }
            },
            onDismiss = { menu = null },
        )
    }
    error?.let { msg ->
        ChoiceDialog(title = msg, options = listOf("OK"), selected = -1, onPick = { error = null }, onDismiss = { error = null })
    }
}
