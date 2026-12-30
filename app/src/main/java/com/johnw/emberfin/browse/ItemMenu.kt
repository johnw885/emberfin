package com.johnw.emberfin.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.ui.ChoiceDialog
import com.johnw.emberfin.ui.ItemFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.compose.koinInject

/** The tile a menu is for, and whether it's in My List right now (the tile's own copy may be stale). */
data class ItemMenuTarget(val item: BaseItemDto, val inMyList: Boolean)

/**
 * Opens a tile's menu (long press of OK, or the Menu key). Null where a screen has no menu host,
 * and then tiles have no long-press action.
 */
val LocalItemMenu = staticCompositionLocalOf<((ItemMenuTarget) -> Unit)?> { null }

/**
 * The long-press action for [item]'s tile, or null when no [ItemMenuHost] is above it. Screens
 * that track My List changes pass [inMyList] (BrowseViewModel.inMyList); otherwise the item's own
 * user data is used.
 */
@Composable
fun itemMenuAction(item: BaseItemDto, inMyList: Boolean = item.userData?.isFavorite == true): (() -> Unit)? =
    LocalItemMenu.current?.let { open -> { open(ItemMenuTarget(item, inMyList)) } }

/** Same, with My List read when the menu opens (so tiles don't recompose on every My List change). */
@Composable
fun itemMenuAction(item: BaseItemDto, inMyList: (BaseItemDto) -> Boolean): (() -> Unit)? =
    LocalItemMenu.current?.let { open -> { open(ItemMenuTarget(item, inMyList(item))) } }

/**
 * Hosts the small per-tile menu: Mark as watched/unwatched, My List, More info, and Delete when the
 * profile allows it (see [rememberDeleteAllowed]). A series or
 * season asks before it marks every episode inside. [onChanged] runs after the server accepted a
 * change, so the screen reloads its rows (Continue Watching and Next Up included); every other
 * screen reloads through [UserDataVersion] when it's back on screen.
 */
internal fun applyItemMenuChange(
    versions: UserDataVersion,
    loaded: UserDataVersion.Loaded?,
    onChanged: () -> Unit,
    recordLocal: (Long) -> Unit = { EchoSuppressor.recordLocal(it) },
) {
    if (loaded != null) {
        versions.bumpFrom(loaded)
        recordLocal(versions.version.value)
        onChanged()
    } else {
        versions.bump()
        recordLocal(versions.version.value)
    }
}

@Composable
fun ItemMenuHost(
    session: ActiveSession,
    onInfo: (BaseItemDto) -> Unit,
    onChanged: () -> Unit,
    loaded: () -> UserDataVersion.Loaded? = { null },
    content: @Composable () -> Unit,
) {
    val library: LibraryRepository = koinInject()
    val versions: UserDataVersion = koinInject()
    val scope = rememberCoroutineScope()
    val currentLoaded by rememberUpdatedState(loaded)
    val currentOnChanged by rememberUpdatedState(onChanged)
    var menuFor by remember { mutableStateOf<ItemMenuTarget?>(null) }
    var confirmFor by remember { mutableStateOf<BaseItemDto?>(null) }

    fun change(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                applyItemMenuChange(versions, currentLoaded(), currentOnChanged)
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

    val deleteAllowed = rememberDeleteAllowed(session)
    val deleting = rememberDeleteFlow(session) { applyItemMenuChange(versions, currentLoaded(), currentOnChanged) }

    val openMenu = remember { { target: ItemMenuTarget -> menuFor = target } }
    CompositionLocalProvider(LocalItemMenu provides openMenu, content = content)

    menuFor?.let { target ->
        val item = target.item
        val inList = target.inMyList
        val entries = buildList<Pair<String, () -> Unit>> {
            if (ItemFormat.canMarkPlayed(item)) {
                add(ItemFormat.markPlayedLabel(ItemFormat.played(item)) to {
                    if (ItemFormat.isEpisodeContainer(item)) confirmFor = item else setPlayed(item)
                })
            }
            add((if (inList) "Remove from My List" else "Add to My List") to {
                change { library.setFavorite(session, item.id, !inList) }
            })
            add("More info" to { onInfo(item) })
            if (deleteAllowed && ItemFormat.canDelete(item)) add("Delete…" to { deleting.start(item) })
        }
        ChoiceDialog(
            title = listOfNotNull(ItemFormat.title(item), ItemFormat.subtitleLine(item)).joinToString("  ·  "),
            options = entries.map { it.first },
            selected = -1,
            onPick = { i -> menuFor = null; entries[i].second() },
            onDismiss = { menuFor = null },
        )
    }

    DeleteDialogs(deleting)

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
