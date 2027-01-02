package com.johnw.emberfin.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinIcons
import com.johnw.emberfin.ui.EmberfinType

/** The categories on the left of Settings, from the top. */
enum class SettingsCategory(val title: String, val icon: ImageVector) {
    Profile("Profile", EmberfinIcons.Person),
    PictureSound("Picture & sound", EmberfinIcons.Screen),
    Playback("Playback", EmberfinIcons.Play),
    Subtitles("Subtitles", EmberfinIcons.Subtitles),
    Home("Home & browsing", EmberfinIcons.Home),
    Deleting("Deleting", EmberfinIcons.Trash),
    About("About", EmberfinIcons.Info),
}

/** The rows of the open category, and the one last used in each, so the focus knows where to enter. */
internal class PaneFocus {
    var category: SettingsCategory? = null
    private val rows = LinkedHashMap<String, FocusRequester>()
    private val last = HashMap<SettingsCategory, String>()

    fun add(label: String, requester: FocusRequester) { rows[label] = requester }
    fun remove(label: String, requester: FocusRequester) { rows.remove(label, requester) }
    fun used(label: String) { category?.let { last[it] = label } }
    /** The row last used in the open category, or its first one. */
    fun entry(): FocusRequester? = rows[last[category]] ?: rows.values.firstOrNull()
}

private val LocalPaneFocus = staticCompositionLocalOf<PaneFocus?> { null }

/** Makes a row known to the pane it's in. Rows on other screens (Home rows, licences) have none. */
@Composable
internal fun Modifier.paneRow(label: String): Modifier {
    val pane = LocalPaneFocus.current ?: return this
    val requester = remember { FocusRequester() }
    DisposableEffect(pane, label) {
        pane.add(label, requester)
        onDispose { pane.remove(label, requester) }
    }
    return this.focusRequester(requester).onFocusChanged { if (it.isFocused) pane.used(label) }
}

/**
 * Settings' layout: categories on the left, the open one's rows on the right. Moving through the
 * categories opens them; Right or OK goes in, Left or Back comes out, and Back on a category leaves
 * ([onBack]). [returning]: a row takes the focus itself (see [ScreenRow]), so no category does.
 */
@Composable
fun SettingsPanes(
    selected: SettingsCategory,
    onSelect: (SettingsCategory) -> Unit,
    onBack: () -> Unit,
    /** Who the category's settings apply to. */
    scopeLine: (SettingsCategory) -> String?,
    returning: Boolean = false,
    content: @Composable ColumnScope.(SettingsCategory) -> Unit,
) {
    val categories = remember { SettingsCategory.entries.associateWith { FocusRequester() } }
    val pane = remember { PaneFocus() }
    var inPane by remember { mutableStateOf(false) }
    BackHandler { if (inPane) categories.getValue(selected).requestFocus() else onBack() }
    LaunchedEffect(Unit) { if (!returning) runCatching { categories.getValue(selected).requestFocus() } }

    Row(Modifier.fillMaxSize().background(Emberfin.colors.background).padding(horizontal = Dimens.ScreenPadding)) {
        Column(
            Modifier
                .width(CategoryWidth)
                .padding(top = PaneTop)
                .focusProperties {
                    onEnter = { if (requestedFocusDirection == FocusDirection.Left) categories.getValue(selected).requestFocus() }
                    onExit = { if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange() }
                }
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Settings", style = EmberfinType.headline, color = Emberfin.colors.onBackground, modifier = Modifier.padding(start = 12.dp, bottom = 14.dp))
            SettingsCategory.entries.forEach { category ->
                CategoryRow(
                    category, selected = category == selected,
                    onFocus = { if (category != selected) onSelect(category) },
                    onClick = { runCatching { pane.entry()?.requestFocus() } },
                    modifier = Modifier.focusRequester(categories.getValue(category)),
                )
            }
        }
        Spacer(Modifier.width(28.dp))
        Column(
            Modifier
                .weight(1f)
                .padding(top = PaneTop)
                .onFocusChanged { inPane = it.hasFocus }
                .focusProperties {
                    onEnter = { if (requestedFocusDirection == FocusDirection.Right) pane.entry()?.requestFocus() }
                    // Up and Down stop at the ends, instead of jumping to a category.
                    onExit = { if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange() }
                }
                .focusGroup(),
        ) {
            Column(Modifier.height(48.dp).padding(start = 18.dp)) {
                Text(selected.title, style = EmberfinType.title, color = Emberfin.colors.onBackground)
                scopeLine(selected)?.let { Text(it, style = EmberfinType.meta, color = Emberfin.colors.muted) }
            }
            pane.category = selected
            CompositionLocalProvider(LocalPaneFocus provides pane) {
                key(selected) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = Dimens.ScreenPaddingVertical + 8.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) { content(selected) }
                }
            }
        }
    }
}

private val PaneTop = 34.dp
private val CategoryWidth = 220.dp

/** Rows that belong together, with an optional heading above them. */
@Composable
fun SettingsCard(title: String? = null, rows: @Composable ColumnScope.() -> Unit) {
    Column {
        if (title != null) {
            Text(title, style = EmberfinType.meta, color = Emberfin.colors.accent, modifier = Modifier.padding(start = 18.dp, bottom = 6.dp))
        }
        Column(Modifier.fillMaxWidth().background(Emberfin.colors.surface, RoundedCornerShape(12.dp)).padding(4.dp), content = rows)
    }
}

@Composable
private fun CategoryRow(category: SettingsCategory, selected: Boolean, onFocus: () -> Unit, onClick: () -> Unit, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .semantics { this.selected = selected },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Emberfin.colors.surfaceRaised else Color.Transparent,
            contentColor = if (selected) Emberfin.colors.onBackground else Emberfin.colors.muted,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val tint = when {
                focused -> Color.Black
                selected -> Emberfin.colors.accent
                else -> Emberfin.colors.muted
            }
            Icon(category.icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
            Text(category.title, style = EmberfinType.bodyStrong, maxLines = 1)
        }
    }
}
