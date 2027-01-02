package com.johnw.emberfin.browse

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.HeroScrims
import com.johnw.emberfin.ui.ItemFormat
import com.johnw.emberfin.ui.KenBurnsBackdrop
import com.johnw.emberfin.ui.LandscapeTile
import com.johnw.emberfin.ui.LocalSpoilerGuard
import com.johnw.emberfin.ui.MetaLine
import com.johnw.emberfin.ui.PosterTile
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinIcons
import com.johnw.emberfin.ui.EmberfinType
import com.johnw.emberfin.ui.RemoteImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto

enum class RowStyle {
    Landscape, Poster;

    companion object {
        fun fromName(name: String): RowStyle = entries.firstOrNull { it.name == name } ?: Poster
    }
}

/** A row of tiles. A null [title] is a grid line (the "All" grid under the rows). */
@Immutable
data class RowUi(val key: String, val title: String?, val style: RowStyle, val items: List<BaseItemDto>)

/** Computes the LazyColumn index for [rowKey] across [rows] and [gridRows] (accounting for optional [gridHeader]). */
internal fun findRowListIndex(rows: List<RowUi>, gridRows: List<RowUi>, hasGridHeader: Boolean, rowKey: String?): Int {
    if (rowKey == null) return -1
    val inRows = rows.indexOfFirst { it.key == rowKey }
    if (inRows >= 0) return inRows
    val inGrid = gridRows.indexOfFirst { it.key == rowKey }
    if (inGrid < 0) return -1
    return rows.size + (if (hasGridHeader) 1 else 0) + inGrid
}

/** Produces unique LazyRow keys for [items], keeping the first occurrence as its id and disambiguating duplicates. */
internal fun uniqueItemKeys(items: List<BaseItemDto>): List<String> {
    val counts = HashMap<String, Int>(items.size)
    return items.map { item ->
        val id = item.id.toString()
        val n = (counts[id] ?: 0) + 1
        counts[id] = n
        if (n == 1) id else "$id#$n"
    }
}

/** Produces unique LazyColumn keys for [rows], disambiguating any duplicate row keys. */
internal fun uniqueRowKeys(rows: List<RowUi>, prefix: String = ""): List<String> {
    val counts = HashMap<String, Int>(rows.size)
    return rows.map { row ->
        val base = "$prefix${row.key}"
        val n = (counts[base] ?: 0) + 1
        counts[base] = n
        if (n == 1) base else "$base#$n"
    }
}

/** Where focus was, so it comes back to the same tile after Details or Player. Kept in the screen's ViewModel. */
@Stable
class BrowseFocus {
    var inRows by mutableStateOf(false)
    // Plain fields on purpose: writing state on every focus move would recompose all rows.
    var rowKey: String? = null
    var itemId: String? = null
    /** The tile's position in its row, so focus can land on its neighbour if the tile goes away. */
    var itemIndex: Int = 0
}

/**
 * Whether a screen may move focus into its content when it loads. The shell says no while the
 * user is on the top nav, so switching tabs doesn't yank focus away from the tabs.
 */
val LocalAutoFocus = staticCompositionLocalOf<() -> Boolean> { { true } }


/** Height of the top area (nav + hero). The rows live below it: a focused poster just fits above the TV-safe edge. */
val HeroHeight = 298.dp

/** Callbacks shared by every browse screen. */
@Immutable
data class BrowseActions(
    val open: (BaseItemDto) -> Unit,
    val play: (BaseItemDto) -> Unit,
    val toggleList: (BaseItemDto) -> Unit,
    /** "More info": the item's page, also for a home video, which [open] plays. */
    val info: (BaseItemDto) -> Unit,
)

/**
 * Lists here scroll themselves (see [pivotTo]), Netflix-style: the focused row snaps under the
 * hero and the focused tile snaps to the left edge. Compose's own bring-into-view is turned off,
 * because nested row/column requests fight each other.
 */
@OptIn(ExperimentalFoundationApi::class)
object NoAutoScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

/** Scrolls [index] to the start of the list (after its content padding). */
fun CoroutineScope.pivotTo(state: LazyListState, index: Int) {
    if (state.firstVisibleItemIndex == index && state.firstVisibleItemScrollOffset == 0 && !state.isScrollInProgress) return
    launch { state.animateScrollToItem(index) }
}

/**
 * The Netflix-style browse layout used by Home, Shows and Movies: a full-bleed backdrop with a
 * billboard (focusable buttons) at the top, and rows below. When focus moves into the rows the
 * top area turns into a hero for the focused tile (300 ms debounce, crossfaded), and Up from the
 * first row returns to the billboard.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BrowseLayout(
    api: ApiClient,
    billboard: BaseItemDto?,
    rows: List<RowUi>,
    focus: BrowseFocus,
    actions: BrowseActions,
    details: (BaseItemDto) -> BaseItemDto?,
    inMyList: (BaseItemDto) -> Boolean,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    emptyText: String? = null,
    gridHeader: (@Composable () -> Unit)? = null,
    gridRows: List<RowUi> = emptyList(),
    onNearGridEnd: () -> Unit = {},
    /** The billboard's local trailer, if any (null: no trailers on this screen). */
    trailerUrl: (suspend (BaseItemDto) -> String?)? = null,
) {
    val playRequester = remember { FocusRequester() }
    val restoreRequester = remember { FocusRequester() }
    // Read only inside HeroBackdrop/HeroArea, so a focus move recomposes the hero, not the rows.
    val heroState = remember { HeroState() }
    // Rows that have already made their entrance (refreshes don't replay it).
    val entered = remember { mutableSetOf<String>() }
    var wantBillboardFocus by remember { mutableStateOf(false) }
    val hasHeroFocus = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Debounce the hero so fast scrolling doesn't load every backdrop.
    LaunchedEffect(Unit) {
        snapshotFlow { heroState.focused }.debounce(300).distinctUntilChanged().collectLatest { heroState.hero = it }
    }
    LaunchedEffect(wantBillboardFocus, billboard) {
        if (wantBillboardFocus && billboard != null) {
            runCatching { playRequester.requestFocus() }
            wantBillboardFocus = false
        }
    }
    // If the billboard title changes while it has focus, keep focus on its Play button.
    LaunchedEffect(billboard?.id) {
        if (billboard != null && !focus.inRows && hasHeroFocus.value) runCatching { playRequester.requestFocus() }
    }
    // A refresh that removes the focused tile (marked watched, so it leaves "New in…" or Continue
    // Watching) would drop focus to the nav: put it on the tile that took its place instead.
    val rowsFocus = remember { RowsFocusWatch() }
    LaunchedEffect(rows, gridRows) {
        if (!focus.inRows || rowsFocus.focused || !rowsFocus.lostRecently()) return@LaunchedEffect
        val rowIndex = findRowListIndex(rows, gridRows, gridHeader != null, focus.rowKey)
        if (rowIndex < 0 && billboard != null) {
            // It was the row's only tile, so the row went too: back to the billboard.
            focus.inRows = false
            wantBillboardFocus = true
            return@LaunchedEffect
        }
        if (rowIndex >= 0) listState.scrollToItem(rowIndex)
        delay(48)
        runCatching { restoreRequester.requestFocus(FocusDirection.Enter) }
    }
    // Restore focus on (re)entry: the tile we left from, or the billboard.
    val autoFocus = LocalAutoFocus.current
    LaunchedEffect(billboard != null, rows.isNotEmpty(), gridRows.isNotEmpty()) {
        if (!autoFocus() || rowsFocus.focused || hasHeroFocus.value) return@LaunchedEffect
        fun tryFocus(r: FocusRequester) = runCatching { r.requestFocus(FocusDirection.Enter) }.getOrDefault(false)
        val hasContent = rows.isNotEmpty() || gridRows.isNotEmpty()
        if (focus.inRows && focus.itemId != null && hasContent) {
            // Bring the remembered row on screen (rows may have refreshed and reordered), let the
            // row scroll its tile into view, then focus it.
            val rowIndex = findRowListIndex(rows, gridRows, gridHeader != null, focus.rowKey)
            if (rowIndex >= 0) {
                listState.scrollToItem(rowIndex)
                delay(48)
                if (tryFocus(restoreRequester)) return@LaunchedEffect
                // The tile is gone (e.g. finished watching): start again from the billboard.
                focus.inRows = false
            } else if (focus.rowKey?.startsWith("grid/") == true && gridRows.isEmpty()) {
                // Grid pages haven't arrived yet; keep waiting instead of yanking focus to the billboard.
                return@LaunchedEffect
            } else {
                focus.inRows = false
            }
        }
        if (billboard != null) tryFocus(playRequester)
        else if (hasContent) tryFocus(restoreRequester)
    }

    Box(modifier.fillMaxSize()) {
        HeroBackdrop(api, heroState, focus, billboard, details, trailerUrl, hasHeroFocus = hasHeroFocus)
        HeroScrims()
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(HeroHeight).padding(start = Dimens.ScreenPadding, top = 76.dp, bottom = 8.dp).onFocusChanged { hasHeroFocus.value = it.hasFocus }) {
                HeroArea(
                    api, heroState, focus, billboard, details, inMyList, actions, playRequester, emptyText,
                    onButtonFocused = {
                        focus.inRows = false
                        // Billboard mode shows the rows from the top, so Down lands on the first row.
                        // Instant, so a quick Down press already sees the first row in place.
                        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) scope.launch { listState.scrollToItem(0) }
                    },
                )
            }
            val rowKeys = remember(rows) { uniqueRowKeys(rows) }
            val gridRowKeys = remember(gridRows) { uniqueRowKeys(gridRows, prefix = "grid:") }
            CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .onFocusChanged { rowsFocus.update(it.hasFocus) }
                        .focusProperties {
                            onExit = {
                                if (requestedFocusDirection == FocusDirection.Up && billboard != null) {
                                    cancelFocusChange()
                                    focus.inRows = false
                                    wantBillboardFocus = true
                                }
                            }
                        },
                    contentPadding = PaddingValues(bottom = 200.dp),
                ) {
                    val rowItem: @Composable (RowUi, Int, Int) -> Unit = { row, gridIndex, listIndex ->
                        ContentRow(
                            api, row, inMyList,
                            entered = entered,
                            entranceIndex = if (gridIndex >= 0 || listIndex >= MAX_ENTRANCE_ROWS) -1 else listIndex,
                            restoreRequester = restoreRequester.takeIf {
                                row.key == focus.rowKey || (focus.rowKey == null && row == (rows.firstOrNull() ?: gridRows.firstOrNull()))
                            },
                            restoreItemId = focus.itemId,
                            restoreIndex = focus.itemIndex,
                            onFocus = { item ->
                                scope.pivotTo(listState, listIndex)
                                heroState.focused = item
                                focus.inRows = true
                                focus.rowKey = row.key
                                focus.itemId = item.id.toString()
                                focus.itemIndex = row.items.indexOf(item).coerceAtLeast(0)
                                if (gridIndex >= 0 && gridIndex >= gridRows.size - 3) onNearGridEnd()
                            },
                            onClick = actions.open,
                        )
                    }
                    itemsIndexed(rows, key = { i, _ -> rowKeys[i] }, contentType = { _, r -> r.style }) { i, row -> rowItem(row, -1, i) }
                    if (gridHeader != null) {
                        item(key = "grid-header") {
                            Box(Modifier.onFocusChanged { if (it.hasFocus) scope.pivotTo(listState, rows.size) }) { gridHeader() }
                        }
                    }
                    val gridStart = rows.size + if (gridHeader != null) 1 else 0
                    itemsIndexed(gridRows, key = { i, _ -> gridRowKeys[i] }, contentType = { _, r -> r.style }) { i, row -> rowItem(row, i, gridStart + i) }
                }
            }
        }
    }
}

/** Whether the rows hold focus, and when they last lost it. Plain fields: nothing recomposes on them. */
internal class RowsFocusWatch {
    var focused = false
        private set
    private var lostAt = 0L

    fun update(hasFocus: Boolean) {
        if (focused && !hasFocus) lostAt = android.os.SystemClock.uptimeMillis()
        focused = hasFocus
    }

    fun lostRecently(): Boolean = android.os.SystemClock.uptimeMillis() - lostAt < 1_500
}

@Stable
private class HeroState {
    /** The tile with focus right now. */
    var focused by mutableStateOf<BaseItemDto?>(null)
    /** [focused], 300 ms later: what the hero shows. */
    var hero by mutableStateOf<BaseItemDto?>(null)

    fun shown(focus: BrowseFocus, billboard: BaseItemDto?): BaseItemDto? = if (focus.inRows) hero ?: focused else billboard
}

@Composable
private fun HeroBackdrop(
    api: ApiClient,
    heroState: HeroState,
    focus: BrowseFocus,
    billboard: BaseItemDto?,
    details: (BaseItemDto) -> BaseItemDto?,
    trailerUrl: (suspend (BaseItemDto) -> String?)?,
    hasHeroFocus: State<Boolean>,
) {
    val item = heroState.shown(focus, billboard)
    val billboardFocused = hasHeroFocus.value && !focus.inRows
    var videoOn by remember { mutableStateOf(false) }
    // The trailer's video sits under the backdrop, which fades out once frames are showing.
    if (trailerUrl != null) {
        BillboardTrailer(billboard.takeIf { !focus.inRows }, active = billboardFocused, trailerUrl = trailerUrl, onVideo = { videoOn = it })
    }
    val backdropAlpha = animateFloatAsState(if (videoOn) 0f else 1f, tween(if (videoOn) 800 else 350), label = "backdrop")
    // Ken Burns drift on the billboard only; the focus hero changes too often for it.
    KenBurnsBackdrop(
        item?.let { LocalSpoilerGuard.current.backdrop(api, fullItem(it, details)) },
        Modifier.fillMaxSize().graphicsLayer { alpha = backdropAlpha.value },
        animate = !focus.inRows && !videoOn,
    )
}

/** [item] with everything [details] has, but the row's own watched state: the details aren't fetched again after a refresh. */
@Composable
private fun fullItem(item: BaseItemDto, details: (BaseItemDto) -> BaseItemDto?): BaseItemDto {
    val full = details(item) ?: return item
    return remember(item, full) { full.copy(userData = item.userData ?: full.userData) }
}

@Composable
private fun HeroArea(
    api: ApiClient,
    heroState: HeroState,
    focus: BrowseFocus,
    billboard: BaseItemDto?,
    details: (BaseItemDto) -> BaseItemDto?,
    inMyList: (BaseItemDto) -> Boolean,
    actions: BrowseActions,
    playRequester: FocusRequester,
    emptyText: String?,
    onButtonFocused: () -> Unit,
) {
    val shown = heroState.shown(focus, billboard)
    val showItem = shown?.let { fullItem(it, details) }
    AnimatedContent(
        targetState = showItem to focus.inRows,
        transitionSpec = { fadeIn(tween(320, delayMillis = 60)) togetherWith fadeOut(tween(180)) },
        contentKey = { (item, rowsMode) -> (item?.id?.toString() ?: "") + rowsMode },
        label = "hero",
    ) { (item, rowsMode) ->
        if (item != null) {
            HeroInfo(
                api, item, showButtons = !rowsMode, playRequester = playRequester,
                inMyList = inMyList(item), actions = actions, onButtonFocused = onButtonFocused,
            )
        } else if (emptyText != null && !rowsMode) {
            Text(emptyText, style = EmberfinType.body, color = Emberfin.colors.muted)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContentRow(
    api: ApiClient,
    row: RowUi,
    inMyList: (BaseItemDto) -> Boolean,
    entered: MutableSet<String>,
    entranceIndex: Int,
    restoreRequester: FocusRequester?,
    restoreItemId: String?,
    restoreIndex: Int,
    onFocus: (BaseItemDto) -> Unit,
    onClick: (BaseItemDto) -> Unit,
) {
    // A titled row fills the room under the hero, so the next row's title doesn't show half cut off.
    val minHeight = if (row.title != null) Dimens.ScreenHeight - HeroHeight else 0.dp
    Column(Modifier.fillMaxWidth().heightIn(min = minHeight).entrance(row.key, entered, entranceIndex)) {
        if (row.title != null) {
            Text(
                row.title, style = EmberfinType.rowTitle, color = Emberfin.colors.onBackground,
                modifier = Modifier.padding(start = Dimens.ScreenPadding, top = 10.dp),
            )
        }
        val rowState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val spoilers = LocalSpoilerGuard.current
        // The row holding the remembered tile scrolls it into view so focus can be restored.
        // The remembered tile, or (if it left the row) the one now in its place.
        val restoreAt = remember(row.items, restoreItemId, restoreIndex) {
            row.items.indexOfFirst { it.id.toString() == restoreItemId }.takeIf { it >= 0 }
                ?: restoreIndex.coerceIn(0, (row.items.size - 1).coerceAtLeast(0))
        }
        LaunchedEffect(restoreRequester != null, restoreAt, row.items) {
            if (restoreRequester == null) return@LaunchedEffect
            rowState.scrollToItem(restoreAt)
        }
            val itemKeys = remember(row.items) { uniqueItemKeys(row.items) }
            LazyRow(
                state = rowState,
                modifier = Modifier.focusRestorer().stopHorizontalExit(),
                contentPadding = Dimens.RowPadding,
                horizontalArrangement = Arrangement.spacedBy(Dimens.TileGap),
            ) {
                itemsIndexed(row.items, key = { i, _ -> itemKeys[i] }) { index, item ->
                    val restore = restoreRequester != null && index == restoreAt
                    val m = if (restore) Modifier.focusRequester(restoreRequester!!) else Modifier
                    when (row.style) {
                        RowStyle.Landscape -> LandscapeTile(
                            art = spoilers.landscape(api, item),
                            title = ItemFormat.title(item),
                            subtitle = ItemFormat.tileLine(item),
                            progress = ItemFormat.progress(item),
                            played = ItemFormat.played(item),
                            onClick = { onClick(item) },
                            onLongClick = itemMenuAction(item, inMyList),
                            onFocus = { scope.pivotTo(rowState, index); onFocus(item) },
                            modifier = m,
                        )
                        RowStyle.Poster -> PosterTile(
                            art = spoilers.poster(api, item),
                            title = ItemFormat.title(item),
                            progress = ItemFormat.progress(item),
                            played = ItemFormat.played(item),
                            onClick = { onClick(item) },
                            onLongClick = itemMenuAction(item, inMyList),
                            onFocus = { scope.pivotTo(rowState, index); onFocus(item) },
                            modifier = m,
                        )
                    }
                }
            }
    }
}

private const val MAX_ENTRANCE_ROWS = 3

/**
 * The first visible rows rise and fade in once (staggered top to bottom), then the graphics layer
 * is dropped so refreshes and scrolling pay zero extra layer cost.
 */
@Composable
private fun Modifier.entrance(key: String, entered: MutableSet<String>, index: Int): Modifier {
    if (index < 0) return this
    var finished by remember(key) { mutableStateOf(key in entered) }
    if (finished) return this
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        delay(index * 55L)
        progress.animateTo(1f, tween(320))
        entered += key
        finished = true
    }
    val rise = with(LocalDensity.current) { 18.dp.toPx() }
    return this.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * rise
    }
}

/** Logo (or title), metadata line with badges, synopsis and, on the billboard, the buttons. */
@Composable
fun HeroInfo(
    api: ApiClient,
    item: BaseItemDto,
    showButtons: Boolean,
    playRequester: FocusRequester?,
    inMyList: Boolean,
    actions: BrowseActions,
    onButtonFocused: () -> Unit = {},
    overviewLines: Int = 3,
    logoHeight: Dp = 72.dp,
) {
    Column(Modifier.widthIn(max = 460.dp)) {
        TitleArt(api, item, logoHeight)
        Spacer(Modifier.height(10.dp))
        MetaLine(
            ItemFormat.metaParts(item), ItemFormat.badges(item),
            critic = ItemFormat.criticScore(item), ageRating = ItemFormat.ageRating(item),
        )
        ItemFormat.subtitleLine(item)?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, style = EmberfinType.bodyStrong, color = Emberfin.colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        LocalSpoilerGuard.current.overview(item)?.let {
            Spacer(Modifier.height(6.dp))
            // Measured last: when the rest needs more room it loses a line, instead of pushing the buttons into the rows.
            Text(
                it, style = EmberfinType.body, color = Emberfin.colors.onBackground.copy(alpha = 0.85f),
                maxLines = overviewLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (showButtons) {
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.stopHorizontalExit()) {
                val resume = (item.userData?.playbackPositionTicks ?: 0) > 0
                ActionButton(
                    if (resume) "Resume" else "Play", onClick = { actions.play(item) }, icon = EmberfinIcons.Play, primary = true,
                    modifier = Modifier.then(if (playRequester != null) Modifier.focusRequester(playRequester) else Modifier)
                        .onFocusGained(onButtonFocused),
                )
                ActionButton("More Info", onClick = { actions.info(item) }, icon = EmberfinIcons.Info, modifier = Modifier.onFocusGained(onButtonFocused))
                ActionButton(
                    "My List", onClick = { actions.toggleList(item) },
                    icon = if (inMyList) EmberfinIcons.Check else EmberfinIcons.Plus, modifier = Modifier.onFocusGained(onButtonFocused),
                )
            }
        }
    }
}

/** The clear logo when the item (or its series) has one, the name in display type otherwise. */
@Composable
fun TitleArt(api: ApiClient, item: BaseItemDto, height: Dp = 88.dp) {
    val logo = ItemFormat.logo(api, item)
    if (logo != null) {
        RemoteImage(
            logo, contentDescription = ItemFormat.title(item), opaque = false, contentScale = ContentScale.Fit,
            alignment = Alignment.BottomStart, modifier = Modifier.width(320.dp).heightIn(max = height).height(height),
        )
    } else {
        Text(
            ItemFormat.title(item), style = EmberfinType.display, color = Emberfin.colors.onBackground,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun Modifier.onFocusGained(block: () -> Unit): Modifier = this.onFocusChanged { if (it.isFocused) block() }

/** Left/Right at either end of a row stays put instead of jumping to another row or the nav. */
fun Modifier.stopHorizontalExit(): Modifier = this.focusProperties {
    onExit = {
        if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange()
    }
}.focusGroup()
