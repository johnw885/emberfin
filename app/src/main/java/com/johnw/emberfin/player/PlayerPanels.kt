package com.johnw.emberfin.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.johnw.emberfin.ui.Art
import com.johnw.emberfin.ui.EmberfinColors
import com.johnw.emberfin.ui.ProgressBar
import com.johnw.emberfin.ui.RemoteImage

/** Which row of the Episodes panel the D-pad is on. */
enum class EpisodesRow { SEASONS, EPISODES }

/**
 * The Episodes panel, over the bottom of the playing video: season tabs, then the season's
 * episodes (still, number, title, length, progress). The video keeps playing above it.
 */
@Composable
fun BoxScope.EpisodesPanelView(panel: EpisodesPanel, row: EpisodesRow, episode: Int) {
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .panelScrim()
            .padding(top = PlayerDimens.PanelFade, bottom = PlayerDimens.MarginVertical),
    ) {
        Text("Episodes", color = Color.White, style = PlayerType.panelTitle, modifier = Modifier.padding(start = PlayerDimens.MarginHorizontal))
        Spacer(Modifier.height(10.dp))
        if (panel.seasons.size > 1) {
            val seasonsState = rememberLazyListState()
            LaunchedEffect(panel.season, panel.seasons.size) {
                if (panel.season in panel.seasons.indices) {
                    seasonsState.animateScrollToItem((panel.season - 1).coerceAtLeast(0))
                }
            }
            LazyRow(
                state = seasonsState,
                contentPadding = PaddingValues(horizontal = PlayerDimens.MarginHorizontal),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(panel.seasons, key = { _, s -> s.id }) { i, s ->
                    val selected = i == panel.season
                    val focused = selected && row == EpisodesRow.SEASONS
                    Box(
                        Modifier
                            .background(if (focused) Color.White else if (selected) Color(0x44FFFFFF) else Color.Transparent, PlayerButtonShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(s.name, color = if (focused) Color.Black else if (selected) Color.White else EmberfinColors.Muted, style = PlayerType.button)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        val listState = rememberLazyListState()
        LaunchedEffect(episode, panel.episodes.size) {
            if (panel.episodes.isNotEmpty()) listState.animateScrollToItem((episode - 1).coerceAtLeast(0))
        }
        if (panel.loading && panel.episodes.isEmpty()) {
            Text("Loading…", color = EmberfinColors.Muted, style = PlayerType.body, modifier = Modifier.padding(start = PlayerDimens.MarginHorizontal, top = 40.dp, bottom = 60.dp))
        } else {
            LazyRow(state = listState, contentPadding = PaddingValues(horizontal = PlayerDimens.MarginHorizontal), horizontalArrangement = Arrangement.spacedBy(PlayerDimens.CardGap)) {
                itemsIndexed(panel.episodes, key = { _, e -> e.id }) { i, e ->
                    EpisodeCardView(e, focused = row == EpisodesRow.EPISODES && i == episode)
                }
            }
        }
    }
}

@Composable
private fun EpisodeCardView(e: EpisodeCard, focused: Boolean) {
    Column(Modifier.width(PlayerDimens.CardWidth)) {
        Thumb(e.art, focused, width = PlayerDimens.CardWidth) {
            e.progress?.let { ProgressBar(it, Modifier.align(Alignment.BottomStart).fillMaxWidth()) }
            if (e.current) PanelBadge("Now playing", Modifier.align(Alignment.TopStart))
            else if (e.played) PanelBadge("Watched", Modifier.align(Alignment.TopStart))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            listOf(e.number, e.title).filter { it.isNotBlank() }.joinToString(". "),
            color = Color.White, style = PlayerType.cardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        e.runtime?.let { Text(it, color = EmberfinColors.Muted, style = PlayerType.small) }
        if (focused) {
            e.overview?.let { Text(it, color = EmberfinColors.Muted, style = PlayerType.small, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** A 16:9 still with the player's own focus look (white border, slight zoom). */
@Composable
private fun Thumb(art: Art?, focused: Boolean, width: Dp, content: @Composable BoxScope.() -> Unit = {}) = ThumbFrame(focused, width) {
    RemoteImage(art, contentDescription = null, modifier = Modifier.fillMaxSize())
    content()
}

/** The box and focus look of a card's 16:9 picture. */
@Composable
internal fun ThumbFrame(focused: Boolean, width: Dp, content: @Composable BoxScope.() -> Unit) {
    val shape = PlayerButtonShape
    Box(
        Modifier
            .width(width)
            .aspectRatio(16f / 9f)
            .scale(if (focused) PlayerDimens.CARD_FOCUS_SCALE else 1f)
            .clip(shape)
            .background(Color(0xFF1B1D22))
            .border(if (focused) PlayerDimens.CardFocusBorder else 0.dp, if (focused) Color.White else Color.Transparent, shape),
        content = content,
    )
}

@Composable
internal fun PanelBadge(text: String, modifier: Modifier = Modifier) {
    Box(modifier.padding(4.dp).background(Color(0xCC000000), PlayerButtonShape).padding(horizontal = 5.dp, vertical = 1.dp)) {
        Text(text, color = Color.White, style = PlayerType.small)
    }
}

/** [PostPlayView]'s focus index for the "Watch Credits" button (the cards are 0…n-1). */
const val WATCH_CREDITS = -1

/** Over the credits the film keeps playing in this corner box (see `VideoSurface`). */
const val CREDITS_VIDEO_FRACTION = 0.42f
val CreditsVideoTop = PlayerDimens.MarginVertical
val CreditsVideoEnd = PlayerDimens.MarginHorizontal

/**
 * Post-play "More like this". Over the credits the film shrinks into the top-right corner and
 * keeps playing, with the title, a "Watch Credits" button (or Back) to return to it full screen,
 * and the row below. After the end it fills the screen. OK on a card opens that title's page.
 */
@Composable
fun BoxScope.PostPlayView(post: PostPlay, focus: Int) {
    val listState = rememberLazyListState()
    LaunchedEffect(focus) { listState.animateScrollToItem((focus - 1).coerceAtLeast(0)) }
    if (!post.ended) {
        Column(Modifier.align(Alignment.TopStart).padding(start = PlayerDimens.MarginHorizontal, top = 48.dp).width(PlayerDimens.PostPlayTextWidth)) {
            Text("Credits", color = EmberfinColors.Muted, style = PlayerType.body)
            Text(post.title, color = Color.White, style = PlayerType.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            PillButton("Watch Credits", focus == WATCH_CREDITS)
            Spacer(Modifier.height(12.dp))
            Text("Back to keep watching", color = EmberfinColors.Muted, style = PlayerType.meta)
        }
    }
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .then(if (post.ended) Modifier.fillMaxSize().background(Color(0xFF0E0F11)) else Modifier)
            .padding(bottom = PlayerDimens.MarginVertical),
        verticalArrangement = if (post.ended) Arrangement.Center else Arrangement.Top,
    ) {
        if (post.ended) {
            Text("You've finished", color = EmberfinColors.Muted, style = PlayerType.body, modifier = Modifier.padding(start = PlayerDimens.MarginHorizontal))
            Text(post.title, color = Color.White, style = PlayerType.headline, maxLines = 1, modifier = Modifier.padding(start = PlayerDimens.MarginHorizontal))
            Spacer(Modifier.height(20.dp))
        }
        Text("More like this", color = Color.White, style = PlayerType.panelTitle, modifier = Modifier.padding(start = PlayerDimens.MarginHorizontal))
        Spacer(Modifier.height(14.dp))
        LazyRow(state = listState, contentPadding = PaddingValues(horizontal = PlayerDimens.MarginHorizontal), horizontalArrangement = Arrangement.spacedBy(PlayerDimens.CardGap)) {
            itemsIndexed(post.items, key = { _, c -> c.id }) { i, c ->
                val focused = i == focus
                Column(Modifier.width(PlayerDimens.CardWidth)) {
                    Thumb(c.art, focused, width = PlayerDimens.CardWidth)
                    Spacer(Modifier.height(8.dp))
                    Text(c.title, color = Color.White, style = PlayerType.cardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    c.meta?.let { Text(it, color = EmberfinColors.Muted, style = PlayerType.small) }
                }
            }
        }
        if (post.ended) {
            Spacer(Modifier.height(16.dp))
            Text("OK to see details  ·  Back to browse", color = EmberfinColors.Muted, style = PlayerType.meta, modifier = Modifier.padding(start = PlayerDimens.MarginHorizontal))
        }
    }
}

/** "Are you still watching?": playback is paused until the viewer answers. */
@Composable
fun BoxScope.StillWatchingView(name: String, focus: Int) {
    Box(Modifier.fillMaxSize().background(Color(0xEB000000)))
    Column(Modifier.align(Alignment.CenterStart).padding(start = 96.dp, end = 96.dp)) {
        Text("Are you still watching", color = Color.White, style = PlayerType.headline)
        Text("$name?", color = EmberfinColors.Accent, style = PlayerType.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(PlayerDimens.PillGap)) {
            PillButton("Continue watching", focus == 0)
            PillButton("Back to browse", focus == 1)
        }
    }
}
