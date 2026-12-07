package app.hermob.android.ui

import android.Manifest
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hermob.android.R
import app.hermob.android.data.AppSettings
import app.hermob.android.data.ProfileLink
import app.hermob.android.data.SavedConnection
import app.hermob.core.protocol.ProfileRow
import app.hermob.core.protocol.SessionRow
import java.text.DateFormat
import java.util.Date

@Composable
fun HermobRoot(vm: AppViewModel) {
    when (val screen = vm.screen) {
        Screen.Home -> HomeScreen(vm)
        Screen.AddConnection -> AddConnectionScreen(vm)
        Screen.Settings -> SettingsScreen(vm)
        is Screen.Profiles -> ProfilesScreen(vm, screen)
        is Screen.Sessions -> SessionsScreen(vm, screen)
        is Screen.Chat -> vm.chat?.let {
            ChatScreen(
                it, vm.avatarFor(screen.connectionId, screen.profile.name),
                onBack = { if (screen.fromList) vm.showSessions(screen.connectionId, screen.profile) else vm.showHome() },
                onAllChats = { vm.showSessions(screen.connectionId, screen.profile) },
            )
        }
    }
}

@Composable
internal fun Page(
    title: String,
    onBack: (() -> Unit)?,
    subtitle: String? = null,
    /** A dot in front of the subtitle, for a live state such as "connected". */
    statusColor: Color? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    if (onBack != null) BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            Column(Modifier.background(MaterialTheme.colorScheme.surface).statusBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onBack != null) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back), tint = Hermob.colors.muted) }
                    } else {
                        Spacer(Modifier.width(10.dp))
                    }
                    if (leading != null) {
                        leading()
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle != null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (statusColor != null) Dot(statusColor)
                                Text(subtitle, style = MaterialTheme.typography.labelMedium, color = Hermob.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    actions()
                }
                Box(Modifier.fillMaxWidth().height(Hermob.Line).background(Hermob.colors.line))
            }
        },
        floatingActionButton = floatingActionButton,
        content = content,
    )
}

/** Round toolbar action. */
@Composable
internal fun BarAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, label, tint = Hermob.colors.muted) }
}

@Composable
private fun ConnectionCard(connection: SavedConnection, onOpen: () -> Unit) {
    val host = connection.baseUrl.url.host
    Card(Modifier.fillMaxWidth(), onClick = onOpen) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Tile(host, size = 52.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(host, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                connection.serverVersion?.let {
                    Text(stringResource(R.string.server_version, it), style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted)
                }
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Hermob.colors.muted)
        }
    }
}

@Composable
private fun AddConnectionScreen(vm: AppViewModel) {
    val state = vm.add
    // Reached from the first-run page when nothing is saved yet, otherwise from Settings.
    Page(stringResource(R.string.add_connection_title), onBack = { if (vm.home == null) vm.showHome() else vm.showSettings() }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.add_connection_help), style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                colors = fieldColors(),
                value = state.url,
                onValueChange = vm::onUrlChange,
                label = { Text(stringResource(R.string.field_gateway_url)) },
                placeholder = { Text("https://pc.tailnet.ts.net") },
                singleLine = true,
                enabled = !state.busy,
                isError = state.error != null && state.checked == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { vm.checkServer() }),
                shape = Hermob.ControlShape,
                modifier = Modifier.fillMaxWidth(),
            )
            state.error?.let { ErrorText(it) }

            val checked = state.checked
            when {
                state.waitingForBrowser -> {
                    BusyRow(stringResource(R.string.sign_in_waiting))
                    OutlinedButton(onClick = vm::cancelSignIn, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
                }
                state.busy -> BusyRow(stringResource(R.string.checking_server))
                checked == null -> Button(onClick = vm::checkServer, enabled = state.url.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_check))
                }
                else -> {
                    Card(Modifier.fillMaxWidth(), face = Hermob.colors.brandSoft, edge = Hermob.colors.brand) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Tile(checked.first.url.host, size = 48.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(stringResource(R.string.server_found, checked.first.url.host), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.server_version, checked.second.version ?: "?"), style = MaterialTheme.typography.bodySmall)
                                if (!checked.second.gatewayRunning) ErrorText(UiError(R.string.warning_gateway_not_running))
                            }
                        }
                    }
                    Text(stringResource(R.string.sign_in_scope_warning), style = MaterialTheme.typography.bodyMedium, color = Hermob.colors.muted)
                    Button(onClick = vm::signInChecked, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_sign_in)) }
                }
            }
        }
    }
}

@Composable
private fun ProfilesScreen(vm: AppViewModel, screen: Screen.Profiles) {
    val connections by vm.connections.collectAsState()
    val connection = connections.firstOrNull { it.id == screen.connectionId }
    var confirmRemove by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ProfileRow?>(null) }

    Page(
        connection?.baseUrl?.url?.host ?: stringResource(R.string.app_name), onBack = vm::showSettings,
        actions = { BarAction(Icons.Filled.Refresh, stringResource(R.string.action_refresh), vm::retryProfiles) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            when (val state = vm.profiles) {
                ProfilesState.Loading -> Column(Modifier.padding(16.dp)) { BusyRow(stringResource(R.string.profiles_loading)) }
                is ProfilesState.Failed -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ErrorText(state.error)
                    if (state.error.needsSignIn) {
                        Button(onClick = { vm.signInAgain(screen.connectionId) }) { Text(stringResource(R.string.action_sign_in_again)) }
                    } else {
                        Button(onClick = vm::retryProfiles) { Text(stringResource(R.string.action_retry)) }
                    }
                }
                is ProfilesState.Loaded -> LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    state.offline?.let { offline ->
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ErrorText(offline)
                                Text(stringResource(R.string.sessions_saved_copy), style = MaterialTheme.typography.labelMedium)
                                TextButton(onClick = vm::retryProfiles) { Text(stringResource(R.string.action_retry)) }
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            SectionLabel(stringResource(R.string.profiles_title, state.rows.size))
                            Text(stringResource(R.string.avatar_hint), style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted)
                        }
                    }
                    items(state.rows, key = { it.name }) { row ->
                        ProfileItem(row, vm.avatarFor(screen.connectionId, row.name), onAvatar = { editing = row }) { vm.showSessions(screen.connectionId, row) }
                    }
                }
            }
            TextButton(onClick = { confirmRemove = true }, modifier = Modifier.padding(8.dp)) {
                Text(stringResource(R.string.action_remove_connection), color = MaterialTheme.colorScheme.error)
            }
        }
    }

    editing?.let { row ->
        AvatarPicker(
            name = row.displayName ?: row.name,
            current = vm.avatarFor(screen.connectionId, row.name),
            onSave = { vm.setAvatar(screen.connectionId, row.name, it); editing = null },
            onReset = { vm.setAvatar(screen.connectionId, row.name, null); editing = null },
            onDismiss = { editing = null },
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.remove_connection_title)) },
            text = { Text(stringResource(R.string.remove_connection_body)) },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; vm.removeConnection(screen.connectionId) }) {
                    Text(stringResource(R.string.action_remove))
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun ProfileItem(row: ProfileRow, avatar: AvatarSpec, onAvatar: () -> Unit, onOpen: () -> Unit) {
    val title = row.displayName ?: row.name
    Card(Modifier.fillMaxWidth(), onClick = onOpen) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AgentAvatar(avatar, size = 56.dp, onClick = onAvatar, label = stringResource(R.string.avatar_change, title))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (row.name != title) Pill(row.name)
                    if (row.isDefault) Pill(stringResource(R.string.profile_default), fill = Hermob.colors.brandSoft, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    row.model?.let { Pill(it) }
                }
                row.description?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun SessionsScreen(vm: AppViewModel, screen: Screen.Sessions) {
    val profileTitle = screen.profile.displayName ?: screen.profile.name
    val state = vm.sessions
    val avatar = vm.avatarFor(screen.connectionId, screen.profile.name)
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        AvatarPicker(
            name = profileTitle,
            current = avatar,
            onSave = { vm.setAvatar(screen.connectionId, screen.profile.name, it); editing = false },
            onReset = { vm.setAvatar(screen.connectionId, screen.profile.name, null); editing = false },
            onDismiss = { editing = false },
        )
    }
    Page(
        profileTitle, onBack = { vm.showHome() },
        subtitle = stringResource(R.string.sessions_subtitle),
        leading = { AgentAvatar(avatar, size = 42.dp, onClick = { editing = true }, label = stringResource(R.string.avatar_change, profileTitle)) },
        actions = {
            if ((state as? SessionsState.Loaded)?.refreshing == true) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            BarAction(Icons.Filled.Refresh, stringResource(R.string.action_refresh), vm::refreshSessions)
        },
        floatingActionButton = {
            Button(onClick = { vm.openChat(screen.connectionId, screen.profile, null) }) {
                Icon(Icons.Filled.Add, null, Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_new_chat))
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (vm.owedNewChat) {
                // Never sent silently from here: the user opens it and sees it go.
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    onClick = { vm.openChat(screen.connectionId, screen.profile, null) },
                    face = Hermob.colors.sunSoft, edge = Hermob.colors.sun,
                ) { Text(stringResource(R.string.sessions_owed_new_chat), modifier = Modifier.padding(16.dp)) }
            }
            when (state) {
                SessionsState.Loading -> Column(Modifier.padding(16.dp)) { BusyRow(stringResource(R.string.sessions_loading)) }
                is SessionsState.Failed -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ErrorText(state.error)
                    Button(onClick = { vm.showSessions(screen.connectionId, screen.profile) }) { Text(stringResource(R.string.action_retry)) }
                }
                is SessionsState.Loaded -> if (state.rows.isEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 56.dp, start = 24.dp, end = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AgentAvatar(avatar, size = 96.dp)
                        Text(stringResource(R.string.sessions_empty), style = MaterialTheme.typography.bodyLarge, color = Hermob.colors.muted, textAlign = TextAlign.Center)
                    }
                } else {
                    OutlinedTextField(
                        colors = fieldColors(),
                        value = vm.sessionQuery,
                        onValueChange = vm::onSessionQueryChange,
                        placeholder = { Text(stringResource(R.string.sessions_search)) },
                        leadingIcon = { Icon(Icons.Filled.Search, null, tint = Hermob.colors.muted) },
                        singleLine = true,
                        shape = Hermob.ControlShape,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                    )
                    state.offline?.let {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            ErrorText(it)
                            Text(stringResource(R.string.sessions_saved_copy), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    // Search looks only at titles and previews already on this phone, for this profile.
                    val query = vm.sessionQuery.trim()
                    val rows = remember(state.rows, query) {
                        if (query.isEmpty()) state.rows
                        else state.rows.filter { it.title?.contains(query, true) == true || it.preview?.contains(query, true) == true }
                    }
                    if (rows.isEmpty()) Text(stringResource(R.string.sessions_no_match), modifier = Modifier.padding(16.dp))
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(rows, key = { it.sessionId }) { row ->
                            SessionCard(row, screen.profile.name, avatar) { vm.openChat(screen.connectionId, screen.profile, row) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionCard(row: SessionRow, profileName: String, avatar: AvatarSpec, onOpen: () -> Unit) {
    val main = row.isBotChat
    val headline = (if (main) stringResource(R.string.session_main_chat, profileName) else row.title) ?: stringResource(R.string.session_untitled)
    Card(
        Modifier.fillMaxWidth(), onClick = onOpen,
        face = if (main) Hermob.colors.brandSoft else MaterialTheme.colorScheme.surface,
        edge = if (main) Hermob.colors.brand else Hermob.colors.line,
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                main -> AgentAvatar(avatar, size = 46.dp)
                row.isReadOnly -> Tile(headline, icon = Icons.Filled.Lock, size = 44.dp, color = Hermob.colors.muted)
                else -> Tile(headline, size = 44.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(headline, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                row.preview?.replace(WHITESPACE, " ")?.take(140)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    row.source?.let { Pill(it) }
                    if (row.running) Pill(stringResource(R.string.session_running), fill = Hermob.colors.sunSoft, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    if (row.isReadOnly) Pill(stringResource(R.string.session_read_only))
                    // The title lookup only reports when the Bot Chat was started, not its last activity.
                    if (!main) row.lastActiveAt?.let {
                        Text(relativeTime(it), style = MaterialTheme.typography.labelSmall, color = Hermob.colors.muted, maxLines = 1)
                    }
                }
            }
        }
    }
}

private val WHITESPACE = Regex("\\s+")

internal fun relativeTime(epochSeconds: Double): String =
    DateUtils.getRelativeTimeSpanString((epochSeconds * 1000).toLong(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

@Composable
private fun SettingsScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val theme by vm.theme.collectAsState()
    val notifications by vm.notificationsEnabled.collectAsState()
    val online by vm.online.collectAsState()
    var denied by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmRestart by remember { mutableStateOf<GatewayDiagnostics?>(null) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        vm.setNotifications(granted)
    }

    val connections by vm.connections.collectAsState()
    Page(stringResource(R.string.settings_title), onBack = { vm.showHome() }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionLabel(stringResource(R.string.connections_title))
            connections.forEach { ConnectionCard(it) { vm.showProfiles(it.id) } }
            OutlinedButton(onClick = vm::showAddConnection, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Add, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_add_connection))
            }

            SectionLabel(stringResource(R.string.settings_theme), Modifier.padding(top = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    AppSettings.Theme.SYSTEM to R.string.theme_system,
                    AppSettings.Theme.LIGHT to R.string.theme_light,
                    AppSettings.Theme.DARK to R.string.theme_dark,
                ).forEach { (value, label) ->
                    Button(
                        onClick = { vm.setTheme(value) }, modifier = Modifier.weight(1f),
                        tone = if (theme == value) Tone.BRAND else Tone.PLAIN,
                    ) { Text(stringResource(label), maxLines = 1) }
                }
            }

            SectionLabel(stringResource(R.string.settings_notifications), Modifier.padding(top = 8.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.settings_notifications_switch), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Switch(checked = notifications, onCheckedChange = { wanted ->
                            denied = false
                            if (wanted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else vm.setNotifications(wanted)
                        })
                    }
                    // Said plainly, so nobody relies on a notification that cannot come.
                    Text(stringResource(R.string.settings_notifications_limits), style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted)
                    if (denied) ErrorText(UiError(R.string.settings_notifications_denied))
                }
            }

            SectionLabel(stringResource(R.string.settings_storage), Modifier.padding(top = 8.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.settings_cache_size, vm.cacheBytes?.let(::formatBytes) ?: "…"))
                    OutlinedButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.settings_clear_cache)) }
                }
            }

            SectionLabel(stringResource(R.string.settings_diagnostics), Modifier.padding(top = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Dot(if (online) Hermob.colors.brand else Hermob.colors.danger)
                Text(stringResource(if (online) R.string.diag_network_up else R.string.diag_network_down))
            }
            val gateways = remember(vm.screen) { vm.diagnostics() }
            if (gateways.isEmpty()) Text(stringResource(R.string.no_connection_title), color = Hermob.colors.muted)
            gateways.forEach { g ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(g.host, style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.server_version, g.serverVersion ?: "?"), style = MaterialTheme.typography.bodySmall)
                        Text(
                            stringResource(
                                R.string.diag_sign_in_until,
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(g.signInExpiresAtEpochSeconds * 1000)),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (g.links.isEmpty()) Text(stringResource(R.string.diag_no_links), style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted)
                        g.links.forEach { (profile, status) ->
                            val text = when (status) {
                                ProfileLink.Status.Ready -> stringResource(R.string.status_online)
                                ProfileLink.Status.Connecting -> stringResource(R.string.chat_connecting)
                                ProfileLink.Status.Idle -> stringResource(R.string.diag_link_idle)
                                is ProfileLink.Status.Down -> stringResource(status.failure.toUiError(probing = false).messageRes)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Dot(
                                    when (status) {
                                        ProfileLink.Status.Ready -> Hermob.colors.brand
                                        ProfileLink.Status.Connecting -> Hermob.colors.sun
                                        ProfileLink.Status.Idle -> Hermob.colors.muted
                                        is ProfileLink.Status.Down -> Hermob.colors.danger
                                    },
                                    size = 7.dp,
                                )
                                Text(stringResource(R.string.diag_link, profile, text), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        val restart = vm.restarts[g.id]
                        val busy = restart == RestartState.Asking || restart == RestartState.Restarting
                        Spacer(Modifier.size(6.dp))
                        when (restart) {
                            RestartState.Asking -> BusyRow(stringResource(R.string.restart_asking))
                            RestartState.Restarting -> BusyRow(stringResource(R.string.restart_waiting))
                            RestartState.Back -> Text(stringResource(R.string.restart_back), style = MaterialTheme.typography.bodySmall, color = Hermob.colors.brand)
                            is RestartState.Failed -> ErrorText(restart.error)
                            null -> Unit
                        }
                        OutlinedButton(onClick = { confirmRestart = g }, enabled = !busy) { Text(stringResource(R.string.restart_gateway)) }
                    }
                }
            }

            SectionLabel(stringResource(R.string.settings_about), Modifier.padding(top = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                // The launcher artwork itself, so what is shown here is what is on the home screen.
                Box(Modifier.size(72.dp).clip(RoundedCornerShape(22.dp)).background(Color(0xFF12A593)), contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(108.dp))
                }
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            }
            Text(stringResource(R.string.about_version, vm.appVersion, context.packageName), style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted)
            Text(stringResource(R.string.about_privacy), style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted)
        }
    }

    confirmRestart?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmRestart = null },
            title = { Text(stringResource(R.string.restart_gateway)) },
            text = { Text(stringResource(R.string.restart_gateway_body, target.host)) },
            confirmButton = { TextButton(onClick = { confirmRestart = null; vm.restartGateway(target.id) }) { Text(stringResource(R.string.action_restart)) } },
            dismissButton = { TextButton(onClick = { confirmRestart = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.settings_clear_cache)) },
            text = { Text(stringResource(R.string.settings_clear_cache_body)) },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearCache() }) { Text(stringResource(R.string.action_remove)) } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
internal fun BusyRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text)
    }
}

@Composable
internal fun ErrorText(error: UiError) {
    val text = if (error.arg == null) stringResource(error.messageRes) else stringResource(error.messageRes, error.arg)
    Text(
        text,
        color = MaterialTheme.colorScheme.onErrorContainer,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Hermob.colors.dangerSoft).padding(horizontal = 12.dp, vertical = 8.dp),
    )
}
