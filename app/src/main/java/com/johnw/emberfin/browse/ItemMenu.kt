package com.johnw.emberfin.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.ui.ChoiceDialog
import com.johnw.emberfin.ui.ItemFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.compose.koinInject

/**
 * Opens a tile's menu (long press of OK, or the Menu key). Null where a screen has no menu host,
 * and then tiles have no long-press action.
 */
val LocalItemMenu = staticCompositionLocalOf<((BaseItemDto) -> Unit)?> { null }

/** The long-press action for [item]'s tile, or null when no [ItemMenuHost] is above it. */
@Composable
fun itemMenuAction(item: BaseItemDto): (() -> Unit)? = LocalItemMenu.current?.let { open -> { open(item) } }

/**
 * Hosts the small per-tile menu: Mark as watched/unwatched, My List, More info. A series or
 * season asks before it marks every episode inside. [onChanged] runs after the server accepted a
 * change, so the screen reloads its rows (Continue Watching and Next Up included).
 */
@Composable
fun ItemMenuHost(
    session: ActiveSession,
    onOpen: (BaseItemDto) -> Unit,
    onChanged: () -> Unit,
    content: @Composable () -> Unit,
) {
    val library: LibraryRepository = koinInject()
    val scope = rememberCoroutineScope()
    var menuFor by remember { mutableStateOf<BaseItemDto?>(null) }
    var confirmFor by remember { mutableStateOf<BaseItemDto?>(null) }

    fun change(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                onChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or refused: nothing changed, and the tiles still show the truth.
            }
        }
    }
    fun setPlayed(item: BaseItemDto) {
        val target = !ItemFormat.played(item)
        change { library.setPlayed(session, item.id, target) }
    }

    CompositionLocalProvider(LocalItemMenu provides { menuFor = it }, content = content)

    menuFor?.let { item ->
        val inList = item.userData?.isFavorite == true
        val entries = buildList<Pair<String, () -> Unit>> {
            if (ItemFormat.canMarkPlayed(item)) {
                add(ItemFormat.markPlayedLabel(ItemFormat.played(item)) to {
                    if (ItemFormat.isEpisodeContainer(item)) confirmFor = item else setPlayed(item)
                })
            }
            add((if (inList) "Remove from My List" else "Add to My List") to {
                change { library.setFavorite(session, item.id, !inList) }
            })
            add("More info" to { onOpen(item) })
        }
        ChoiceDialog(
            title = listOfNotNull(ItemFormat.title(item), ItemFormat.episodeLine(item)).joinToString("  ·  "),
            options = entries.map { it.first },
            selected = -1,
            onPick = { i -> menuFor = null; entries[i].second() },
            onDismiss = { menuFor = null },
        )
    }

    confirmFor?.let { item ->
        val played = ItemFormat.played(item)
        ChoiceDialog(
            title = ItemFormat.markAllQuestion(item, played),
            options = listOf(ItemFormat.markPlayedLabel(played), "Cancel"),
            selected = -1,
            onPick = { i -> confirmFor = null; if (i == 0) setPlayed(item) },
            onDismiss = { confirmFor = null },
        )
    }
}
