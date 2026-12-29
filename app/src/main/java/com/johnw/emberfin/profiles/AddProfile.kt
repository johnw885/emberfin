package com.johnw.emberfin.profiles

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Text
import com.johnw.emberfin.BuildConfig
import com.johnw.emberfin.browse.stopHorizontalExit
import com.johnw.emberfin.data.ApiHealth
import com.johnw.emberfin.data.AuthRepository
import com.johnw.emberfin.data.ConnectionProblem
import com.johnw.emberfin.data.QuickConnectState
import com.johnw.emberfin.data.ServerInfo
import com.johnw.emberfin.data.ServerRepository
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.data.isUnreachable
import com.johnw.emberfin.data.runCatchingCancellable
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import com.johnw.emberfin.ui.Wordmark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.koin.compose.viewmodel.koinViewModel

sealed interface AddStep {
    data object Server : AddStep
    data class Method(val server: ServerInfo, val users: List<String>) : AddStep
    data class QuickConnect(val server: ServerInfo, val code: String? = null, val expired: Boolean = false) : AddStep
    data class Password(val server: ServerInfo, val username: String = "") : AddStep
    data object Done : AddStep
}

/** A server that answered the LAN broadcast. */
data class LocalServer(val name: String, val address: String)

data class AddState(
    val step: AddStep = AddStep.Server,
    val url: String = "",
    val busy: Boolean = false,
    val error: ConnectError? = null,
    val local: List<LocalServer> = emptyList(),
)

/** Add a profile: server address → Quick Connect or username/password → saved and made active. */
class AddProfileViewModel(
    private val servers: ServerRepository,
    private val auth: AuthRepository,
    private val sessions: SessionManager,
    private val health: ApiHealth,
) : ViewModel() {
    private val _state = MutableStateFlow(AddState())
    val state: StateFlow<AddState> = _state.asStateFlow()
    private var job: Job? = null
    private var discovery: Job? = null
    private val usersByServer = mutableMapOf<String, List<String>>()

    init {
        viewModelScope.launch {
            val url = sessions.lastServerUrl.first() ?: BuildConfig.DEV_SERVER_URL
            _state.update { if (it.url.isEmpty()) it.copy(url = url) else it }
        }
    }

    /** Looks for servers on the home network. The screen calls it once it has asked for permission to. */
    fun discover() {
        if (discovery?.isActive == true) return
        discovery = viewModelScope.launch {
            runCatchingCancellable {
                servers.discoverLocal().collect { found ->
                    val server = LocalServer(name = found.name ?: "Jellyfin", address = found.address ?: return@collect)
                    _state.update { s -> if (s.local.any { it.address == server.address }) s else s.copy(local = s.local + server) }
                }
            }
        }
    }

    fun connect(input: String) {
        _state.update { it.copy(url = input, busy = true, error = null) }
        job?.cancel()
        job = viewModelScope.launch {
            servers.check(input)
                .onSuccess { info ->
                    sessions.rememberServer(info.url)
                    val users = servers.publicUsers(info.url).mapNotNull { it.name }
                    usersByServer[info.id] = users
                    _state.update { it.copy(step = AddStep.Method(info, users), busy = false) }
                }
                .onFailure { e -> fail(ConnectError.connecting(e)) }
        }
    }

    fun quickConnect(server: ServerInfo) {
        _state.update { it.copy(step = AddStep.QuickConnect(server), error = null) }
        job?.cancel()
        job = viewModelScope.launch {
            var started = false
            try {
                auth.quickConnect(server).collect { s ->
                    when (s) {
                        is QuickConnectState.Code -> {
                            started = true
                            _state.update { it.copy(step = AddStep.QuickConnect(server, s.code)) }
                        }
                        QuickConnectState.Expired -> _state.update { it.copy(step = AddStep.QuickConnect(server, expired = true)) }
                        is QuickConnectState.SignedIn -> {
                            sessions.add(s.account)
                            _state.update { it.copy(step = AddStep.Done) }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(ConnectError.quickConnect(e, started))
            }
        }
    }

    fun password(server: ServerInfo, username: String = "") =
        _state.update { it.copy(step = AddStep.Password(server, username), error = null) }

    fun signIn(server: ServerInfo, username: String, password: String) {
        _state.update { it.copy(busy = true, error = null) }
        job?.cancel()
        job = viewModelScope.launch {
            try {
                sessions.add(auth.signIn(server, username.trim(), password))
                _state.update { it.copy(step = AddStep.Done, busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(ConnectError.signingIn(e))
            }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    private fun fail(error: ConnectError) {
        error.problem?.let(health::remember)
        _state.update { it.copy(busy = false, error = error) }
    }

    /** Back: one step at a time. Returns false at the first step so the screen can leave. */
    fun back(): Boolean {
        job?.cancel()
        val s = _state.value.step
        _state.update {
            when (s) {
                is AddStep.QuickConnect -> it.copy(step = AddStep.Method(s.server, usersByServer[s.server.id].orEmpty()), error = null, busy = false)
                is AddStep.Password -> it.copy(step = AddStep.Method(s.server, usersByServer[s.server.id].orEmpty()), error = null, busy = false)
                is AddStep.Method -> it.copy(step = AddStep.Server, error = null, busy = false)
                else -> return false
            }
        }
        return true
    }
}

/** Classifies a sign-in failure so network, server, permission, and credential errors read accurately. */
internal fun signInErrorMessage(status: Int?, unreachable: Boolean): String = when {
    unreachable -> "Can't reach the server. Check the connection and try again."
    status == 403 -> "This account isn't allowed to sign in here (403)."
    status != null && status in 500..599 -> "The server had an error ($status). Try again in a moment."
    status == 400 || status == 401 -> "Sign-in failed. Check the username and password."
    status != null -> "Sign-in failed (HTTP $status)."
    else -> "Sign-in failed. Try again."
}

internal fun signInErrorMessage(e: Throwable): String {
    val status = (e as? InvalidStatusException)?.status
    // A status is the server's own answer to the sign-in (401 = wrong password), so it's read as that.
    val problem = if (status == null) ConnectionProblem.of(e) else ConnectionProblem.UNKNOWN
    return if (problem != ConnectionProblem.UNKNOWN) problem.message else signInErrorMessage(status, e.isUnreachable())
}

@Composable
fun AddProfileScreen(firstRun: Boolean, onDone: () -> Unit, onBack: () -> Unit, expiredUser: String? = null, vm: AddProfileViewModel = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler { if (!vm.back()) onBack() }
    LaunchedEffect(state.step) { if (state.step == AddStep.Done) onDone() }
    // Asked before anything here touches the network: looking for servers, then connecting.
    val askThenDiscover = rememberLocalNetworkRequest(onAnswer = vm::discover)
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (asked) vm.discover() else { asked = true; askThenDiscover() } }

    Column(
        Modifier.fillMaxSize().background(Emberfin.colors.background).padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Wordmark(size = 30)
        Spacer(Modifier.height(28.dp))
        if (expiredUser != null && state.step == AddStep.Server) {
            Text(
                "The server signed $expiredUser out (the sign-in was removed or expired). Sign in again to keep watching.",
                style = EmberfinType.body, color = Emberfin.colors.accent,
            )
            Spacer(Modifier.height(16.dp))
        }
        when (val step = state.step) {
            AddStep.Server -> ServerStep(state, firstRun, vm::connect)
            is AddStep.Method -> MethodStep(step, vm)
            is AddStep.QuickConnect -> QuickConnectStep(step, onRetry = { vm.quickConnect(step.server) })
            is AddStep.Password -> PasswordStep(step, state.busy) { u, p -> vm.signIn(step.server, u, p) }
            AddStep.Done -> Unit
        }
        state.error?.let {
            Spacer(Modifier.height(18.dp))
            ConnectErrorText(it, onRetry = {
                vm.discover()
                when (val step = state.step) {
                    AddStep.Server -> vm.connect(state.url)
                    is AddStep.QuickConnect -> vm.quickConnect(step.server)
                    else -> vm.clearError() // The password form still has what was typed.
                }
            })
        }
    }
}

@Composable
private fun ServerStep(state: AddState, firstRun: Boolean, onConnect: (String) -> Unit) {
    val url = rememberTextFieldState(state.url)
    // The view model fills in the last server (or a debug default) once it has read it.
    LaunchedEffect(state.url) { if (url.text.toString() != state.url) url.setTextAndPlaceCursorAtEnd(state.url) }
    val button = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { button.requestFocus() } }
    Text(if (firstRun) "Welcome" else "Add a profile", style = EmberfinType.headline, color = Emberfin.colors.onBackground)
    Spacer(Modifier.height(6.dp))
    Text("Enter your Jellyfin server's address", style = EmberfinType.body, color = Emberfin.colors.muted)
    Spacer(Modifier.height(24.dp))
    TvTextField(url, placeholder = "http://server:8096", keyboard = KeyboardType.Uri, onDone = { onConnect(url.text.toString()) })
    Spacer(Modifier.height(18.dp))
    ActionButton(if (state.busy) "Connecting…" else "Connect", onClick = { onConnect(url.text.toString()) }, modifier = Modifier.focusRequester(button))
    if (state.local.isNotEmpty()) {
        Spacer(Modifier.height(26.dp))
        Text("Servers on your network", style = EmberfinType.meta, color = Emberfin.colors.muted)
        Spacer(Modifier.height(6.dp))
        LazyRow(
            modifier = Modifier.fillMaxWidth().focusRestorer().stopHorizontalExit(),
            contentPadding = PaddingValues(horizontal = Dimens.ScreenPadding, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        ) {
            items(state.local, key = { it.address }) { server ->
                ActionButton(server.name, onClick = { url.setTextAndPlaceCursorAtEnd(server.address); onConnect(server.address) })
            }
        }
    }
}

@Composable
private fun MethodStep(step: AddStep.Method, vm: AddProfileViewModel) {
    val first = remember { FocusRequester() }
    LaunchedEffect(step) { runCatching { first.requestFocus() } }
    Text("Sign in to ${step.server.name}", style = EmberfinType.headline, color = Emberfin.colors.onBackground)
    Spacer(Modifier.height(6.dp))
    Text("Jellyfin ${step.server.version}", style = EmberfinType.body, color = Emberfin.colors.muted)
    Spacer(Modifier.height(26.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ActionButton("Quick Connect", onClick = { vm.quickConnect(step.server) }, modifier = Modifier.focusRequester(first))
        ActionButton("Username & password", onClick = { vm.password(step.server) })
    }
    if (step.users.isNotEmpty()) {
        Spacer(Modifier.height(22.dp))
        Text("Or pick a user", style = EmberfinType.meta, color = Emberfin.colors.muted)
        Spacer(Modifier.height(6.dp))
        LazyRow(
            modifier = Modifier.fillMaxWidth().focusRestorer().stopHorizontalExit(),
            contentPadding = PaddingValues(horizontal = Dimens.ScreenPadding, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        ) {
            items(step.users, key = { it }) { name ->
                ActionButton(name, onClick = { vm.password(step.server, name) })
            }
        }
    }
}

@Composable
private fun QuickConnectStep(step: AddStep.QuickConnect, onRetry: () -> Unit) {
    Text("Sign in with Quick Connect", style = EmberfinType.headline, color = Emberfin.colors.onBackground)
    Spacer(Modifier.height(28.dp))
    val code = step.code
    if (step.expired) {
        val retry = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
        Text("That code expired before it was approved.", style = EmberfinType.title, color = Emberfin.colors.onBackground)
        Spacer(Modifier.height(18.dp))
        ActionButton("Get a new code", onClick = onRetry, modifier = Modifier.focusRequester(retry))
    } else if (code == null) {
        Text("Getting a code…", style = EmberfinType.title, color = Emberfin.colors.muted)
    } else {
        Text(code, style = EmberfinType.display.copy(fontSize = 72.sp, letterSpacing = 14.sp), color = Emberfin.colors.accent)
        Spacer(Modifier.height(22.dp))
        Text(
            "On your phone or computer, open Jellyfin, go to your profile → Quick Connect, and enter this code.",
            style = EmberfinType.body, color = Emberfin.colors.onBackground,
        )
    }
    Spacer(Modifier.height(18.dp))
    Text("Press Back to choose another way", style = EmberfinType.meta, color = Emberfin.colors.faint)
}

@Composable
private fun PasswordStep(step: AddStep.Password, busy: Boolean, onSignIn: (String, String) -> Unit) {
    val user = remember(step) { TextFieldState(step.username) }
    val pass = remember(step) { TextFieldState() }
    val userField = remember { FocusRequester() }
    LaunchedEffect(step) { runCatching { userField.requestFocus() } }
    Text("Sign in to ${step.server.name}", style = EmberfinType.headline, color = Emberfin.colors.onBackground)
    Spacer(Modifier.height(24.dp))
    TvTextField(user, placeholder = "Username", modifier = Modifier.focusRequester(userField), imeAction = ImeAction.Next)
    Spacer(Modifier.height(12.dp))
    TvTextField(pass, placeholder = "Password", keyboard = KeyboardType.Password, secret = true, onDone = { onSignIn(user.text.toString(), pass.text.toString()) })
    Spacer(Modifier.height(18.dp))
    ActionButton(if (busy) "Signing in…" else "Sign in", onClick = { onSignIn(user.text.toString(), pass.text.toString()) })
}

/**
 * A D-pad friendly text field on [TextFieldState]: white border when focused; OK opens the
 * on-screen keyboard. [ImeAction.Done] (and Go) runs [onDone]; [ImeAction.Next] keeps the default
 * (focus moves to the next field). [secret] masks the text ([BasicSecureTextField]).
 */
@Composable
fun TvTextField(
    state: TextFieldState,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
    secret: Boolean = false,
    onDone: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(6.dp)
    val textStyle = EmberfinType.title.copy(color = Emberfin.colors.onBackground, fontWeight = FontWeight.Medium)
    val keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = imeAction)
    val onKeyboardAction: KeyboardActionHandler? = if (imeAction == ImeAction.Next) null else KeyboardActionHandler { hideKeyboard ->
        onDone()
        hideKeyboard()
    }
    val decorator = TextFieldDecorator { inner ->
        Box {
            if (state.text.isEmpty()) Text(placeholder, style = EmberfinType.title.copy(fontWeight = FontWeight.Normal), color = Emberfin.colors.faint)
            inner()
        }
    }
    val fieldModifier = modifier
        .width(460.dp)
        .onFocusChanged { focused = it.isFocused }
        .background(Emberfin.colors.surface, shape)
        .border(if (focused) 2.5.dp else 1.dp, if (focused) Color.White else Emberfin.colors.faint, shape)
        .padding(horizontal = 16.dp, vertical = 12.dp)
    val cursor = SolidColor(Emberfin.colors.accent)
    if (secret) {
        BasicSecureTextField(
            state = state,
            modifier = fieldModifier,
            textStyle = textStyle,
            keyboardOptions = keyboardOptions,
            onKeyboardAction = onKeyboardAction,
            cursorBrush = cursor,
            decorator = decorator,
        )
    } else {
        BasicTextField(
            state = state,
            modifier = fieldModifier,
            textStyle = textStyle,
            keyboardOptions = keyboardOptions,
            onKeyboardAction = onKeyboardAction,
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = cursor,
            decorator = decorator,
        )
    }
}