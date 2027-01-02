package com.johnw.emberfin.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Text
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.nav.AppNavigator
import com.johnw.emberfin.settings.SettingRow
import com.johnw.emberfin.settings.SettingsStore
import com.johnw.emberfin.ui.ChoiceDialog
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

class HomeRowsViewModel(private val store: SettingsStore, session: ActiveSession) : ViewModel() {
    private val profile = session.account.key
    val prefs: StateFlow<HomeRowPrefs> = store.settings(profile).map { it.homeRows }
        .stateIn(viewModelScope, SharingStarted.Eagerly, store.snapshot(profile).homeRows)

    fun update(change: (HomeRowPrefs) -> HomeRowPrefs) {
        viewModelScope.launch { store.update(profile) { it.withHomeRows(change(it.homeRows)) } }
    }
}

/** Settings → Home & browsing → Home rows: which rows this profile's Home shows, and in what order. */
@Composable
fun HomeRowsScreen(nav: AppNavigator, vm: HomeRowsViewModel = koinViewModel()) {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    BackHandler { nav.back() }
    HomeRowsContent(prefs, vm::update)
}

/** What OK on a row offers. */
private enum class RowAction(val label: String) { Show("Show"), Hide("Hide"), Up("Move up"), Down("Move down"), Top("Move to top") }

/** The list itself, without a ViewModel (so the D-pad tests can show it). */
@Composable
internal fun HomeRowsContent(prefs: HomeRowPrefs, onChange: ((HomeRowPrefs) -> HomeRowPrefs) -> Unit) {
    val groups = prefs.groups
    val listState = rememberLazyListState()
    var menuFor by remember { mutableStateOf<HomeRowGroup?>(null) }
    // The row that should take the focus next: the first one, then whichever was just moved. Null
    // once it has, so a row that scrolls away and back doesn't pull the focus to it.
    var focusOn by remember { mutableStateOf<HomeRowGroup?>(groups.first()) }

    // A row moved off screen (to the top, say) comes back into view; it then takes the focus itself.
    LaunchedEffect(groups) {
        val index = focusOn?.let(groups::indexOf) ?: return@LaunchedEffect
        val info = listState.layoutInfo
        val row = info.visibleItemsInfo.firstOrNull { it.index == index }
        val inView = row != null && row.offset >= 0 && row.offset + row.size <= info.viewportEndOffset
        if (!inView) listState.scrollToItem(index)
    }

    Column(Modifier.fillMaxSize().background(Emberfin.colors.background)) {
        Text(
            "Home rows", style = EmberfinType.headline, color = Emberfin.colors.onBackground,
            modifier = Modifier.padding(start = Dimens.ScreenPadding, top = 36.dp),
        )
        Text(
            "Press OK on a row to show, hide or move it.", style = EmberfinType.meta, color = Emberfin.colors.muted,
            modifier = Modifier.padding(start = Dimens.ScreenPadding, top = 2.dp, bottom = 6.dp),
        )
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = Dimens.ScreenPadding, end = Dimens.ScreenPadding, top = 8.dp, bottom = 40.dp),
            modifier = Modifier.widthIn(max = 720.dp),
        ) {
            itemsIndexed(groups, key = { _, group -> group.id }) { index, group ->
                val requester = remember { FocusRequester() }
                SettingRow(
                    group.title, value = if (prefs.shows(group)) "Shown" else "Hidden",
                    hint = "Christmas Movies from mid-November, Halloween Movies in October".takeIf { group == HomeRowGroup.Seasonal },
                    opens = true, onClick = { menuFor = group }, modifier = Modifier.focusRequester(requester),
                )
                // On entry, and again each time the row lands somewhere else.
                LaunchedEffect(index) {
                    if (group == focusOn) {
                        runCatching { requester.requestFocus() }
                        focusOn = null
                    }
                }
            }
            item(key = "reset") {
                SettingRow("Reset to default", value = null, hint = "Every row, in the usual mix") { onChange { HomeRowPrefs() } }
            }
        }
    }

    menuFor?.let { group ->
        val index = groups.indexOf(group)
        val actions = buildList {
            add(if (prefs.shows(group)) RowAction.Hide else RowAction.Show)
            if (index > 0) add(RowAction.Up)
            if (index < groups.lastIndex) add(RowAction.Down)
            if (index > 0) add(RowAction.Top)
        }
        ChoiceDialog(
            title = group.title, options = actions.map { it.label }, selected = -1,
            onPick = { i ->
                menuFor = null
                val action = actions[i]
                if (action != RowAction.Show && action != RowAction.Hide) focusOn = group
                when (action) {
                    RowAction.Show, RowAction.Hide -> onChange { it.toggle(group) }
                    RowAction.Up -> onChange { it.moveUp(group) }
                    RowAction.Down -> onChange { it.moveDown(group) }
                    RowAction.Top -> onChange { it.moveToTop(group) }
                }
            },
            onDismiss = { menuFor = null },
        )
    }
}
