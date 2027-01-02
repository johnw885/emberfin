package com.johnw.emberfin.details

import androidx.compose.ui.focus.focusProperties
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.johnw.emberfin.browse.TitleArt
import com.johnw.emberfin.browse.NoAutoScroll
import com.johnw.emberfin.browse.pivotTo
import com.johnw.emberfin.browse.stopHorizontalExit
import com.johnw.emberfin.data.ImageUrls
import com.johnw.emberfin.nav.AppNavigator
import com.johnw.emberfin.player.PlayerArgs
import com.johnw.emberfin.shell.isContainerKind
import com.johnw.emberfin.ui.EndsAt
import com.johnw.emberfin.ui.is24HourClock
import com.johnw.emberfin.ui.rememberMinuteClock
import com.johnw.emberfin.data.Thumbs
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.ChoiceDialog
import com.johnw.emberfin.ui.Art
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.EpisodeTile
import com.johnw.emberfin.ui.HeroScrims
import com.johnw.emberfin.ui.ItemFormat
import com.johnw.emberfin.ui.KenBurnsBackdrop
import com.johnw.emberfin.ui.LocalSpoilerGuard
import com.johnw.emberfin.ui.MetaLine
import com.johnw.emberfin.ui.NavItem
import com.johnw.emberfin.ui.PersonTile
import com.johnw.emberfin.ui.PosterTile
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinIcons
import com.johnw.emberfin.ui.EmberfinType
import com.johnw.emberfin.ui.VersionLabels
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PersonKind
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.johnw.emberfin.browse.DeleteDialogs
import com.johnw.emberfin.browse.applyItemMenuChange
import com.johnw.emberfin.browse.rememberDeleteAllowed
import com.johnw.emberfin.browse.rememberDeleteFlow
import com.johnw.emberfin.data.UserDataVersion
import org.koin.compose.koinInject

/**
 * Details: backdrop, logo, metadata and badges, synopsis, [Play/Resume] [Restart] [Trailer]
 * [My List]; then Episodes (season tabs), More Like This, Cast, and an About panel.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DetailsScreen(itemId: String, nav: AppNavigator, vm: DetailsViewModel = koinViewModel(key = "details/$itemId") { parametersOf(itemId) }) {
    val state by vm.state.collectAsStateWithLifecycle()
    val title = state.title
    val api = vm.session.api
    val spoilers = LocalSpoilerGuard.current
    val listState = rememberLazyListState()
    val restore = remember { FocusRequester() }
    val playItem: (String, Long, List<String>) -> Unit = remember(nav) {
        { id, startMs, queue -> nav.play(id, startMs, queue) }
    }

    BackHandler { nav.back() }
    // Back from the player (progress, Next Up), or the title changed on another client.
    com.johnw.emberfin.browse.RefreshOnUserData(vm.loaded, vm::load)
    LaunchedEffect(title != null) { if (title != null) runCatching { restore.requestFocus() } }
    ThemeMusicEffect(title, vm.session)
    // Deleted: leave, also when this page was further down the back stack.
    LaunchedEffect(state.deleted) { if (state.deleted) nav.back() }
    // The focused tile was deleted: its neighbour (or Play) takes the focus.
    LaunchedEffect(state.refocus) {
        if (state.refocus == null) return@LaunchedEffect
        delay(48)
        runCatching { if (state.refocus == "play") listState.scrollToItem(0); restore.requestFocus() }
        vm.refocused()
    }

    fun Modifier.track(key: String): Modifier =
        this.then(if (key == (state.refocus ?: vm.focusKey)) Modifier.focusRequester(restore) else Modifier)
            .onFocusChanged { if (it.isFocused) vm.focusKey = key }

    // The page fades in once the title has loaded, instead of popping in.
    val shown = animateFloatAsState(if (title != null) 1f else 0f, androidx.compose.animation.core.tween(300), label = "details-in")

    Box(Modifier.fillMaxSize().background(Emberfin.colors.background).graphicsLayer { alpha = if (title == null) 1f else shown.value }) {
        if (state.deleted) return@Box
        if (title == null) {
            state.error?.let { Text(it, style = EmberfinType.body, color = Emberfin.colors.error, modifier = Modifier.padding(48.dp)) }
            return@Box
        }
        // A new collection or playlist has no art of its own: borrow its first item's.
        KenBurnsBackdrop(spoilers.backdrop(api, title) ?: state.children.firstOrNull()?.let { spoilers.backdrop(api, it) }, Modifier.fillMaxSize())
        HeroScrims(strength = 1f)
        ScrolledDim(listState)

        val scope = rememberCoroutineScope()
        // Sections snap to the top when focus enters them (see NoAutoScroll in BrowseLayout).
        fun Modifier.section(index: Int): Modifier = onFocusChanged { if (it.hasFocus) scope.pivotTo(listState, index) }
        // Episodes, collection items and More Like This get the long-press menu too.
        com.johnw.emberfin.browse.ItemMenuHost(vm.session, onInfo = { com.johnw.emberfin.shell.openInfo(nav, it) }, onChanged = vm::load, loaded = { vm.loaded }) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 240.dp)) {
                var index = 0
                val headerIndex = index++
                item(key = "header") { Header(vm, state, title, nav, playItem, Modifier.section(headerIndex)) { key -> Modifier.track(key) } }

                if (state.seasons.isNotEmpty()) {
                    val i = index++
                    item(key = "episodes") {
                        Section("Episodes", Modifier.section(i)) {
                            if (state.seasons.size > 1) {
                                PivotRow(state.seasons, key = { _, s -> s.id.toString() }, gap = 4.dp, padding = PaddingValues(horizontal = Dimens.ScreenPadding), selected = state.seasonIndex) { n, season, m ->
                                    NavItem(
                                        season.name ?: "Season ${n + 1}", selected = n == state.seasonIndex,
                                        onClick = { vm.selectSeason(n) }, onFocus = { vm.selectSeason(n) }, modifier = m,
                                    )
                                }
                            }
                            PivotRow(state.episodes, key = { _, ep -> ep.id.toString() }) { _, ep, m ->
                                EpisodeTile(
                                    art = spoilers.landscape(api, ep),
                                    title = listOfNotNull(ep.indexNumber?.let { "$it." }, ep.name).joinToString(" "),
                                    meta = ItemFormat.remaining(ep) ?: ItemFormat.runtime(ep.runTimeTicks),
                                    overview = spoilers.overview(ep),
                                    progress = ItemFormat.progress(ep),
                                    played = ItemFormat.played(ep),
                                    onLongClick = com.johnw.emberfin.browse.itemMenuAction(ep),
                                    onClick = { playItem(ep.id.toString(), PlayerArgs.RESUME, emptyList()) },
                                    modifier = m.track(DetailsKeys.episode(ep)),
                                )
                            }
                        }
                    }
                }

                if (state.children.isNotEmpty()) {
                    val i = index++
                    val label = if (title.type == BaseItemKind.PLAYLIST) "In this playlist" else "In this collection"
                    item(key = "children") {
                        Section(label, Modifier.section(i)) {
                            PivotRow(state.children, key = { idx, c -> c.playlistItemId ?: "${c.id}-$idx" }) { idx, c, m ->
                                PosterTile(
                                    art = spoilers.poster(api, c), title = ItemFormat.title(c),
                                    progress = ItemFormat.progress(c), played = ItemFormat.played(c),
                                    onLongClick = com.johnw.emberfin.browse.itemMenuAction(c),
                                    onClick = { com.johnw.emberfin.shell.openItem(nav, c) }, modifier = m.track(DetailsKeys.child(c, idx)),
                                )
                            }
                        }
                    }
                }

                if (state.similar.isNotEmpty()) {
                    val i = index++
                    item(key = "similar") {
                        Section("More Like This", Modifier.section(i)) {
                            PivotRow(state.similar, key = { _, s -> s.id.toString() }) { _, s, m ->
                                PosterTile(
                                    art = ItemFormat.poster(api, s), title = ItemFormat.title(s), played = ItemFormat.played(s),
                                    onLongClick = com.johnw.emberfin.browse.itemMenuAction(s),
                                    onClick = { nav.details(s.id.toString()) }, modifier = m.track(DetailsKeys.similar(s)),
                                )
                            }
                        }
                    }
                }

                val people = title.people.orEmpty().filter { it.type == PersonKind.ACTOR || it.type == PersonKind.DIRECTOR }
                    .distinctBy { it.id }.take(24)
                if (people.isNotEmpty()) {
                    val i = index++
                    item(key = "cast") {
                        Section("Cast & Crew", Modifier.section(i)) {
                            PivotRow(people, key = { _, p -> p.id.toString() }) { _, p, m ->
                                PersonTile(
                                    art = ImageUrls.person(api, p)?.let { Art(it.url, it.blurHash) },
                                    name = p.name.orEmpty(),
                                    role = if (p.type == PersonKind.DIRECTOR) "Director" else p.role,
                                    onClick = { nav.person(p.id.toString()) },
                                    modifier = m.track("cast:${p.id}"),
                                )
                            }
                        }
                    }
                }

                item(key = "about") { About(state.playable ?: title, title) }
            }
        }
        }
    }
}

@Composable
private fun ScrolledDim(listState: LazyListState) {
    val scrolled by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 200 }
    }
    val dim = animateFloatAsState(if (scrolled) 0.82f else 0f, label = "dim")
    val bg = Emberfin.colors.background
    // Draw-phase only: zero recompositions during the fade, and skipped completely when transparent.
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val a = dim.value
                if (a > 0f) drawRect(bg, alpha = a)
            },
    )
}

/**
 * A row that keeps its focused item at the left edge, and stops at both ends. Focus comes back to
 * the item it left from, or always enters at [selected] when there is one: a season tab opens its
 * season on focus, so entering at any other tab would change the season just by passing through.
 */
@Composable
private fun <T> PivotRow(
    items: List<T>,
    key: (Int, T) -> Any,
    gap: androidx.compose.ui.unit.Dp = Dimens.TileGap,
    padding: PaddingValues = Dimens.RowPadding,
    selected: Int? = null,
    content: @Composable (Int, T, Modifier) -> Unit,
) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = selected ?: 0)
    val scope = rememberCoroutineScope()
    val entry = remember { FocusRequester() }
    val focused = remember { mutableStateOf(false) }
    // The selected item must be on screen to take focus.
    LaunchedEffect(selected) { if (selected != null && !focused.value) state.scrollToItem(selected) }
    val enter = if (selected == null) Modifier.focusRestorer()
    else Modifier.onFocusChanged { focused.value = it.hasFocus }.focusProperties { onEnter = { entry.requestFocus() } }
    LazyRow(
        state = state,
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(gap),
        modifier = enter.stopHorizontalExit(),
    ) {
        itemsIndexed(items, key = { i, it -> key(i, it) }) { i, item ->
            val m = if (i == selected) Modifier.focusRequester(entry) else Modifier
            content(i, item, m.onFocusChanged { if (it.isFocused || it.hasFocus) scope.pivotTo(state, i) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(
    vm: DetailsViewModel,
    state: DetailsState,
    title: BaseItemDto,
    nav: AppNavigator,
    playItem: (String, Long, List<String>) -> Unit,
    modifier: Modifier,
    track: (String) -> Modifier,
) {
    val api = vm.session.api
    val target = state.playable
    // Badges come from the thing that plays (the movie, or the episode for a series).
    val badgeSource = target?.takeIf { it.mediaSources != null || it.mediaStreams != null } ?: title
    Column(modifier.fillMaxWidth().height(DetailsHeaderHeight).padding(start = Dimens.ScreenPadding, top = 48.dp)) {
        TitleArt(api, title, height = 96.dp)
        Spacer(Modifier.height(14.dp))
        MetaLine(
            ItemFormat.metaParts(title), ItemFormat.badges(badgeSource),
            critic = ItemFormat.criticScore(title), ageRating = ItemFormat.ageRating(title),
        )
        title.genres?.takeIf { it.isNotEmpty() }?.let {
            Spacer(Modifier.height(4.dp))
            Text(it.take(3).joinToString("  ·  "), style = EmberfinType.meta, color = Emberfin.colors.muted)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            LocalSpoilerGuard.current.overview(title).orEmpty(), style = EmberfinType.body, color = Emberfin.colors.onBackground.copy(alpha = 0.88f),
            maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 500.dp).weight(1f, fill = false),
        )
        if (target != null && title.type == BaseItemKind.SERIES) {
            Spacer(Modifier.height(10.dp))
            Text(ItemFormat.episodeLine(target).orEmpty(), style = EmberfinType.bodyStrong, color = Emberfin.colors.onBackground)
            ItemFormat.progress(target)?.let { p ->
                Spacer(Modifier.height(6.dp))
                Row { Box(Modifier.width(220.dp)) { com.johnw.emberfin.ui.ProgressBar(p) } }
            }
        }
        Spacer(Modifier.height(18.dp))
        // Wraps onto a second line when they don't all fit (a half-watched series has the most).
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(end = Dimens.ScreenPadding).stopHorizontalExit(),
        ) {
            val targetIsContainer = target != null && isContainerKind(target.type)
            val resumeAt = target?.userData?.playbackPositionTicks ?: 0
            val resume = !targetIsContainer && resumeAt > 0 && ItemFormat.progress(target!!) != null
            ActionButton(
                text = if (resume) "Resume" else "Play", icon = EmberfinIcons.Play, primary = true,
                onClick = {
                    target?.let {
                        if (isContainerKind(it.type)) com.johnw.emberfin.shell.openItem(nav, it)
                        else nav.play(it.id.toString(), PlayerArgs.RESUME, state.playQueue, mediaSourceId = state.pickedVersion)
                    }
                },
                modifier = track("play"),
            )
            if (resume) {
                ActionButton("Restart", icon = EmberfinIcons.Restart, onClick = { nav.play(target!!.id.toString(), 0, state.playQueue, mediaSourceId = state.pickedVersion) }, modifier = track("restart"))
            }
            VersionButton(state.versions, state.pickedVersion, vm::pickVersion, track("version"))
            if (state.canShuffle) {
                ShuffleButton(vm::shuffleQueue, onPlay = { queue -> nav.play(queue.first(), PlayerArgs.RESUME, queue, shuffle = true) }, track("shuffle"))
            }
            state.trailerId?.let { id ->
                ActionButton("Trailer", icon = EmberfinIcons.Episodes, onClick = { playItem(id, 0, emptyList()) }, modifier = track("trailer"))
            }
            ActionButton(
                "My List", icon = if (state.inMyList) EmberfinIcons.Check else EmberfinIcons.Plus,
                onClick = vm::toggleMyList, modifier = track("mylist"),
            )
            RateButton(state.thumbs, vm::setThumbs, track("rate"))
            if (ItemFormat.canMarkPlayed(title)) WatchedButton(title, state.played, vm::setPlayed, track("watched"))
            if (rememberDeleteAllowed(vm.session) && ItemFormat.canDelete(title)) {
                DeleteButton(vm, title, state.seasons.getOrNull(state.seasonIndex)?.takeIf { state.seasons.size > 1 }, track("delete"))
            }
        }
        // "Ends at 10:42 PM" under Play/Resume, from what's left to watch.
        target?.let { EndsAt.remainingMs(it, resume = (it.userData?.playbackPositionTicks ?: 0) > 0 && ItemFormat.progress(it) != null) }?.let { left ->
            val now by rememberMinuteClock()
            Spacer(Modifier.height(8.dp))
            Text(EndsAt.label(now, left, is24HourClock()), style = EmberfinType.meta, color = Emberfin.colors.muted)
        }
    }
}

/** Plays everything in random order, once [load] has the list. Leaving the page meanwhile cancels it. */
@Composable
private fun ShuffleButton(load: suspend () -> List<String>, onPlay: (List<String>) -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    ActionButton(
        "Shuffle", icon = EmberfinIcons.Shuffle,
        onClick = {
            if (!loading) {
                loading = true
                scope.launch {
                    val queue = try { load() } finally { loading = false }
                    if (queue.isNotEmpty()) onPlay(queue)
                }
            }
        },
        modifier = modifier,
    )
}

/** Which version Play uses, for a title with several ([versions]); OK opens the list. [picked] null = the first, usual one. */
@Composable
private fun VersionButton(versions: List<MediaSourceInfo>, picked: String?, onPick: (String) -> Unit, modifier: Modifier) {
    if (versions.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    val labels = remember(versions) { VersionLabels.of(versions) }
    val selected = versions.indexOfFirst { it.id == picked }.coerceAtLeast(0)
    ActionButton(labels[selected], onClick = { open = true }, modifier = modifier.widthIn(max = 300.dp))
    if (open) {
        ChoiceDialog(
            title = "Version", options = labels, selected = selected,
            onPick = { i -> open = false; versions[i].id?.let(onPick) },
            onDismiss = { open = false },
        )
    }
}

/** Mark as watched / unwatched. A series asks first, since the server marks every episode. */
@Composable
private fun WatchedButton(title: BaseItemDto, played: Boolean, onSet: (Boolean) -> Unit, modifier: Modifier) {
    var confirm by remember { mutableStateOf(false) }
    ActionButton(
        ItemFormat.markPlayedLabel(played), icon = if (played) EmberfinIcons.Restart else EmberfinIcons.Check,
        onClick = { if (ItemFormat.isEpisodeContainer(title)) confirm = true else onSet(!played) },
        modifier = modifier,
    )
    if (confirm) {
        ChoiceDialog(
            title = ItemFormat.markAllQuestion(title, played),
            options = listOf(ItemFormat.markPlayedLabel(played), "Cancel"),
            selected = -1,
            onPick = { i -> confirm = false; if (i == 0) onSet(!played) },
            onDismiss = { confirm = false },
        )
    }
}

/** Deletes the title from the server. With several seasons it first asks: the open [season], or the whole show. */
@Composable
private fun DeleteButton(vm: DetailsViewModel, title: BaseItemDto, season: BaseItemDto?, modifier: Modifier) {
    val versions: UserDataVersion = koinInject()
    val flow = rememberDeleteFlow(vm.session) { applyItemMenuChange(versions, vm.loaded, onChanged = { if (!vm.state.value.deleted) vm.load() }) }
    var choosing by remember { mutableStateOf(false) }
    ActionButton("Delete", icon = EmberfinIcons.Trash, onClick = { if (season != null) choosing = true else flow.start(title) }, modifier = modifier)
    if (choosing && season != null) {
        ChoiceDialog(
            title = "Delete from ${title.name.orEmpty()}",
            options = listOf(season.name ?: "This season", "The whole show", "Cancel"),
            selected = -1,
            onPick = { i ->
                choosing = false
                if (i == 0) flow.start(season) else if (i == 1) flow.start(title)
            },
            onDismiss = { choosing = false },
        )
    }
    DeleteDialogs(flow)
}

/** Netflix-style rating: one button showing the current rating; OK opens the three choices. */
@Composable
private fun RateButton(thumbs: Thumbs, onRate: (Thumbs) -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    val icon = when (thumbs) {
        Thumbs.Down -> EmberfinIcons.ThumbDown
        Thumbs.Love -> EmberfinIcons.ThumbsUpDouble
        else -> EmberfinIcons.ThumbUp
    }
    val label = when (thumbs) {
        Thumbs.None -> "Rate"
        Thumbs.Down -> "Not for me"
        Thumbs.Up -> "I like this"
        Thumbs.Love -> "Love this!"
    }
    ActionButton(label, onClick = { open = true }, icon = icon, modifier = modifier)
    if (open) {
        val choices = listOf(Thumbs.Down, Thumbs.Up, Thumbs.Love)
        val labels = listOf("Not for me", "I like this", "Love this!") + if (thumbs != Thumbs.None) listOf("Remove rating") else emptyList()
        ChoiceDialog(
            title = "Rate this title",
            options = labels,
            selected = choices.indexOf(thumbs), // -1 (not rated): no check, focus on the first choice
            onPick = { i ->
                open = false
                val pick = choices.getOrNull(i) ?: Thumbs.None
                if (pick != thumbs) onRate(pick)
            },
            onDismiss = { open = false },
        )
    }
}

/** The header leaves room for the next section's heading above the TV-safe edge. */
internal val DetailsHeaderHeight = 462.dp
/** A focused section snaps to the top of the screen, so its heading needs the TV-safe margin itself. */
internal val SectionTop = Dimens.ScreenPaddingVertical + 1.dp

@Composable
private fun Section(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().padding(top = SectionTop)) {
        Text(title, style = EmberfinType.rowTitle, color = Emberfin.colors.onBackground, modifier = Modifier.padding(start = Dimens.ScreenPadding, bottom = 2.dp))
        content()
    }
}

/** The About panel: genres, director, and the playable audio/subtitle tracks and file details. */
@Composable
private fun About(playable: BaseItemDto, title: BaseItemDto) {
    val streams = playable.mediaSources?.firstOrNull()?.mediaStreams ?: playable.mediaStreams.orEmpty()
    val video = streams.firstOrNull { it.type == MediaStreamType.VIDEO }
    val audio = streams.filter { it.type == MediaStreamType.AUDIO }
        .map { it.displayTitle ?: listOfNotNull(it.language, it.codec?.uppercase()).joinToString(" ") }
    val subs = streams.filter { it.type == MediaStreamType.SUBTITLE }
        .map { it.displayTitle ?: it.language ?: "Unknown" }.distinct()
    val source = playable.mediaSources?.firstOrNull()
    val file = listOfNotNull(
        video?.let { v -> listOfNotNull(v.width?.let { w -> "${w}×${v.height}" }, v.codec?.uppercase(), v.videoRangeType?.toString(), v.realFrameRate?.let { "%.3f fps".format(it) }).joinToString(" · ") },
        source?.container?.uppercase(),
        source?.size?.let { "%.1f GB".format(it / 1_073_741_824.0) },
    ).joinToString(" · ")
    val director = title.people.orEmpty().filter { it.type == PersonKind.DIRECTOR }.mapNotNull { it.name }

    Column(Modifier.fillMaxWidth().padding(start = Dimens.ScreenPadding, end = Dimens.ScreenPadding, top = 16.dp)) {
        Text("About", style = EmberfinType.rowTitle, color = Emberfin.colors.onBackground)
        Spacer(Modifier.height(8.dp))
        Fact("Genres", title.genres.orEmpty().joinToString(", "))
        Fact("Director", director.joinToString(", "))
        Fact("Studio", title.studios.orEmpty().mapNotNull { it.name }.take(3).joinToString(", "))
        Fact("Audio", audio.joinToString("  ·  "))
        Fact("Subtitles", subs.take(8).joinToString(", "))
        Fact("Video", file)
    }
}

@Composable
private fun Fact(label: String, value: String) {
    if (value.isBlank()) return
    Row(Modifier.padding(vertical = 3.dp)) {
        Text(label, style = EmberfinType.meta, color = Emberfin.colors.faint, modifier = Modifier.width(96.dp))
        Text(value, style = EmberfinType.meta, color = Emberfin.colors.onBackground.copy(alpha = 0.85f), modifier = Modifier.alpha(1f))
    }
}
