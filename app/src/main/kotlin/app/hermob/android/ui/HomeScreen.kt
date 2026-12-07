package app.hermob.android.ui

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hermob.android.R
import app.hermob.android.data.SavedConnection
import app.hermob.core.protocol.HomeRules
import app.hermob.core.protocol.LiveState
import app.hermob.core.protocol.ProfileRow
import app.hermob.core.protocol.SessionRow
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val COLUMNS = 4
private const val CONTINUE_ROWS = 3

@Composable
internal fun HomeScreen(vm: AppViewModel) {
    val connections by vm.connections.collectAsState()
    val home = vm.home
    Page(
        stringResource(R.string.app_name), onBack = null,
        leading = { Mascot(size = 48.dp) },
        actions = { BarAction(Icons.Filled.Settings, stringResource(R.string.settings_title), vm::showSettings) },
    ) { padding ->
        if (home == null) FirstRun(vm, padding) else Dashboard(vm, home, connections, padding)
    }
}

@Composable
private fun FirstRun(vm: AppViewModel, padding: PaddingValues) {
    Column(
        Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Box(
            Modifier.align(Alignment.CenterHorizontally).size(148.dp).clip(CircleShape).background(Hermob.colors.brandSoft),
            contentAlignment = Alignment.Center,
        ) { Mascot(size = 124.dp) }
        Text(stringResource(R.string.no_connection_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Text(
            stringResource(R.string.no_connection_body), style = MaterialTheme.typography.bodyLarge, color = Hermob.colors.muted,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Button(onClick = vm::showAddConnection, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_add_connection)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Dashboard(vm: AppViewModel, home: HomeController, connections: List<SavedConnection>, padding: PaddingValues) {
    // Live only while the page is really on screen: not behind another screen, not in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(home, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> home.setVisible(true)
                Lifecycle.Event.ON_STOP -> home.setVisible(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) home.setVisible(true)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            home.setVisible(false)
        }
    }

    // Ages and countdowns on the page move on without any new answer from the gateway.
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            nowMillis = System.currentTimeMillis()
        }
    }

    var editing by remember(home) { mutableStateOf(false) }
    var facePicker by remember(home) { mutableStateOf<ProfileRow?>(null) }
    BackHandler(enabled = editing) { editing = false }

    val id = home.connectionId
    val profiles = home.profiles
    fun title(profile: ProfileRow) = profile.displayName ?: profile.name

    val waiting = profiles.flatMap { p -> home.agents[p.name]?.live.orEmpty().filter { it.state == LiveState.WAITING }.map { p to it } }
    val waitingIds = waiting.map { it.second.sessionId }.toSet()
    val recent = profiles
        .flatMap { p ->
            val mainId = (home.agents[p.name]?.main as? MainChat.Known)?.row?.sessionId
            home.agents[p.name]?.recent.orEmpty().filter { it.sessionId != mainId && it.sessionId !in waitingIds }.map { p to it }
        }
        .sortedByDescending { it.second.lastActiveAt ?: 0.0 }
        .take(CONTINUE_ROWS)

    PullToRefreshBox(isRefreshing = home.refreshing, onRefresh = home::refresh, modifier = Modifier.padding(padding).fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (connections.size > 1) GatewaySwitch(connections, id) { vm.showHome(it) }

            home.error?.let { error ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ErrorText(error)
                    if (error.needsSignIn) {
                        Button(onClick = { vm.showProfiles(id) }) { Text(stringResource(R.string.action_sign_in_again)) }
                    } else if (profiles.isNotEmpty()) {
                        Text(stringResource(R.string.sessions_saved_copy), style = MaterialTheme.typography.labelMedium, color = Hermob.colors.muted)
                    }
                }
            }

            LimitCards(home, nowMillis, ::title)

            if (waiting.isNotEmpty()) {
                SectionLabel(stringResource(R.string.home_needs_you, waiting.size), Modifier.padding(top = 6.dp))
                waiting.forEach { (profile, chat) ->
                    val main = (home.agents[profile.name]?.main as? MainChat.Known)?.row?.sessionId == chat.sessionId
                    ChatRow(
                        avatar = vm.avatarFor(id, profile.name),
                        agent = title(profile),
                        chat = if (main) stringResource(R.string.home_main_chat) else chat.title ?: stringResource(R.string.session_untitled),
                        trailing = null,
                        locked = false,
                        attention = true,
                    ) { home.openChat(profile, chat.toSessionRow()) }
                }
            }

            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(stringResource(R.string.home_agents), Modifier.weight(1f))
                if (profiles.size > 1) TextButton(onClick = { editing = !editing }) {
                    Text(stringResource(if (editing) R.string.action_done else R.string.action_edit), color = Hermob.colors.brand)
                }
            }
            when {
                profiles.isNotEmpty() -> {
                    if (editing) Text(stringResource(R.string.home_edit_hint), style = MaterialTheme.typography.bodySmall, color = Hermob.colors.muted)
                    AgentGrid(vm, home, editing, onAllChats = { vm.showSessions(id, it) }, onFace = { facePicker = it })
                }
                home.loading -> BusyRow(stringResource(R.string.profiles_loading))
                home.error == null -> Text(stringResource(R.string.home_no_agents), color = Hermob.colors.muted)
            }

            if (recent.isNotEmpty()) {
                SectionLabel(stringResource(R.string.home_continue), Modifier.padding(top = 6.dp))
                recent.forEach { (profile, row) ->
                    ChatRow(
                        avatar = vm.avatarFor(id, profile.name),
                        agent = title(profile),
                        chat = row.title ?: stringResource(R.string.session_untitled),
                        trailing = row.lastActiveAt?.let(::relativeTime),
                        locked = row.isReadOnly,
                        attention = false,
                    ) { home.openChat(profile, row) }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    facePicker?.let { profile ->
        AvatarPicker(
            name = title(profile),
            current = vm.avatarFor(id, profile.name),
            onSave = { vm.setAvatar(id, profile.name, it); facePicker = null },
            onReset = { vm.setAvatar(id, profile.name, null); facePicker = null },
            onDismiss = { facePicker = null },
        )
    }
}

@Composable
private fun GatewaySwitch(connections: List<SavedConnection>, current: app.hermob.core.model.ConnectionId, onPick: (app.hermob.core.model.ConnectionId) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Card(onClick = { open = true }) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    connections.firstOrNull { it.id == current }?.baseUrl?.url?.host.orEmpty(),
                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.home_switch_gateway), tint = Hermob.colors.muted, modifier = Modifier.size(20.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            connections.forEach { connection ->
                DropdownMenuItem(text = { Text(connection.baseUrl.url.host) }, onClick = { open = false; onPick(connection.id) })
            }
        }
    }
}

// ---- plan limit ----

@Composable
private fun LimitCards(home: HomeController, nowMillis: Long, title: (ProfileRow) -> String) {
    val reads = home.profiles.mapNotNull { p -> home.limits[p.name]?.let { p to it } }
    if (reads.isEmpty()) {
        if (home.profiles.isEmpty()) return
        val asked = home.profiles.all { home.limitAsked[it.name] == true }
        Card(Modifier.fillMaxWidth()) {
            Text(
                stringResource(if (asked) R.string.home_limit_unavailable else R.string.home_limit_checking),
                style = MaterialTheme.typography.bodyMedium, color = Hermob.colors.muted, modifier = Modifier.padding(14.dp),
            )
        }
        return
    }
    // One card per login that reported numbers. Agents on the same login share it, and the newest read wins.
    val groups = HomeRules.groupByLogin(reads.filter { it.second.usage.windows.isNotEmpty() }) { it.second.usage }
    // A read without numbers does not say which login it was, so it never gets a card of its own.
    // Its provider is named in one line, unless a card for that provider is already there.
    val shown = groups.map { it.first().second.usage.slug }.toSet()
    val silent = reads.map { it.second.usage }.filter { it.windows.isEmpty() && it.slug !in shown }.distinctBy { it.slug }
    if (groups.isEmpty()) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                silent.forEach { Text(stringResource(R.string.home_limit_none, it.name), style = MaterialTheme.typography.bodyMedium, color = Hermob.colors.muted) }
            }
        }
        return
    }
    groups.forEach { group ->
        val read = group.maxBy { it.second.atMillis }.second
        val usage = read.usage
        val faded = if (read.stale) 0.55f else 1f
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.home_limit_title, usage.name), style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
                }
                // Only worth saying which agents a card covers when there is more than one login.
                if (groups.size > 1) Text(
                    group.joinToString(", ") { title(it.first) }, style = MaterialTheme.typography.labelSmall, color = Hermob.colors.muted,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                run {
                    usage.windows.forEach { window ->
                        val color = when {
                            window.usedPercent >= 90 -> Hermob.colors.danger
                            window.usedPercent >= 75 -> Hermob.colors.sun
                            else -> Hermob.colors.brand
                        }
                        val left = window.resetsAtEpochSeconds()?.let { it - nowMillis / 1000 }?.takeIf { it > 0 }
                        Column(Modifier.alpha(faded), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(window.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                if (left != null) Text(stringResource(R.string.home_limit_resets, shortDuration(left)), style = MaterialTheme.typography.labelSmall, color = Hermob.colors.muted, maxLines = 1)
                                Text(stringResource(R.string.home_limit_percent, window.usedPercent.roundToInt()), style = MaterialTheme.typography.labelLarge, color = color)
                            }
                            Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50)).background(Hermob.colors.line)) {
                                if (window.fraction > 0f) Box(Modifier.fillMaxWidth(window.fraction.coerceAtLeast(0.02f)).height(10.dp).clip(RoundedCornerShape(50)).background(color))
                            }
                        }
                    }
                }
                val age = DateUtils.getRelativeTimeSpanString(read.atMillis, maxOf(nowMillis, read.atMillis), DateUtils.MINUTE_IN_MILLIS).toString()
                Text(
                    stringResource(if (read.stale) R.string.home_limit_stale else R.string.home_limit_updated, age),
                    style = MaterialTheme.typography.labelSmall, color = Hermob.colors.muted,
                )
            }
        }
    }
    silent.forEach {
        Text(stringResource(R.string.home_limit_none, it.name), style = MaterialTheme.typography.labelSmall, color = Hermob.colors.muted, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

/** "45m", "2h 5m", "4d 15h". */
private fun shortDuration(seconds: Long): String {
    val minutes = (seconds + 59) / 60
    val days = minutes / (24 * 60)
    val hours = (minutes / 60) % 24
    return when {
        days > 0 -> "${days}d ${hours}h"
        hours > 0 -> "${hours}h ${minutes % 60}m"
        else -> "${minutes}m"
    }
}

// ---- agents ----

@Composable
private fun AgentGrid(vm: AppViewModel, home: HomeController, editing: Boolean, onAllChats: (ProfileRow) -> Unit, onFace: (ProfileRow) -> Unit) {
    var cell by remember { mutableStateOf(IntSize.Zero) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    if (!editing && dragging != null) dragging = null

    Layout(
        content = {
            home.profiles.forEach { profile ->
                // Keyed, so a tile keeps its drag while it changes place.
                key(profile.name) {
                    val name = profile.name
                    val drag = if (!editing) Modifier else Modifier.pointerInput(name) {
                        detectDragGestures(
                            onDragStart = { dragging = name; dragOffset = Offset.Zero },
                            onDragEnd = { dragging = null },
                            onDragCancel = { dragging = null },
                        ) { change, amount ->
                            change.consume()
                            dragOffset += amount
                            val count = home.profiles.size
                            val index = home.profiles.indexOfFirst { it.name == name }
                            if (index >= 0 && cell.width > 0 && cell.height > 0) {
                                val column = (index % COLUMNS + (dragOffset.x / cell.width).roundToInt()).coerceIn(0, COLUMNS - 1)
                                val row = (index / COLUMNS + (dragOffset.y / cell.height).roundToInt()).coerceIn(0, (count - 1) / COLUMNS)
                                val target = (row * COLUMNS + column).coerceAtMost(count - 1)
                                if (target != index) {
                                    home.move(index, target)
                                    // The tile's own slot moved, so the finger offset shrinks by that much.
                                    dragOffset -= Offset(
                                        ((target % COLUMNS) - (index % COLUMNS)) * cell.width.toFloat(),
                                        ((target / COLUMNS) - (index / COLUMNS)) * cell.height.toFloat(),
                                    )
                                }
                            }
                        }
                    }
                    val lifted = dragging == name
                    Box(
                        drag
                            .zIndex(if (lifted) 1f else 0f)
                            .graphicsLayer {
                                if (lifted) {
                                    translationX = dragOffset.x
                                    translationY = dragOffset.y
                                    scaleX = 1.08f
                                    scaleY = 1.08f
                                }
                            }
                    ) {
                        AgentTile(
                            profile = profile,
                            avatar = vm.avatarFor(home.connectionId, name),
                            state = home.agents[name] ?: AgentState(),
                            dot = home.dot(name),
                            editing = editing,
                            onTap = { home.tap(profile) },
                            onAllChats = { onAllChats(profile) },
                            onFace = { onFace(profile) },
                        )
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth / COLUMNS
        val placeables = measurables.map { it.measure(Constraints(minWidth = width, maxWidth = width)) }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        cell = IntSize(width, height)
        val rows = (placeables.size + COLUMNS - 1) / COLUMNS
        layout(constraints.maxWidth, rows * height) {
            placeables.forEachIndexed { i, p -> p.place((i % COLUMNS) * width, (i / COLUMNS) * height) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AgentTile(
    profile: ProfileRow, avatar: AvatarSpec, state: AgentState, dot: LiveState?, editing: Boolean,
    onTap: () -> Unit, onAllChats: () -> Unit, onFace: () -> Unit,
) {
    val title = profile.displayName ?: profile.name
    var menu by remember { mutableStateOf(false) }
    val offline = state.connected == false
    val status = when {
        state.tapError -> stringResource(R.string.home_agent_unreachable)
        offline -> stringResource(R.string.home_agent_offline)
        dot == LiveState.WAITING -> stringResource(R.string.home_agent_waiting)
        dot == LiveState.WORKING -> stringResource(R.string.home_agent_busy)
        else -> ""
    }
    val statusColor = when {
        state.tapError -> Hermob.colors.danger
        dot == LiveState.WAITING -> MaterialTheme.colorScheme.onTertiaryContainer
        dot == LiveState.WORKING -> Hermob.colors.brand
        else -> Hermob.colors.muted
    }
    val described = if (status.isEmpty()) title else "$title, $status"
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(3.dp)
            .clip(shape)
            .then(if (editing) Modifier.border(Hermob.Line, Hermob.colors.line, shape) else Modifier)
            .then(
                if (editing) Modifier
                else Modifier.combinedClickable(role = Role.Button, onClick = onTap, onLongClick = { menu = true }, onLongClickLabel = stringResource(R.string.home_agent_more))
            )
            .semantics(mergeDescendants = true) { contentDescription = described }
            .padding(vertical = 8.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            AgentAvatar(avatar, Modifier.alpha(if (offline) 0.45f else 1f), size = 56.dp)
            if (state.opening) CircularProgressIndicator(Modifier.size(62.dp), strokeWidth = 3.dp, color = Hermob.colors.brand)
            if (!offline && dot != null) {
                val pulse = if (dot == LiveState.WORKING) {
                    val transition = rememberInfiniteTransition(label = "busy")
                    transition.animateFloat(1f, 0.35f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "busy").value
                } else 1f
                Box(
                    Modifier.align(Alignment.BottomEnd).size(16.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) { Dot(if (dot == LiveState.WAITING) Hermob.colors.sun else Hermob.colors.brand, Modifier.alpha(pulse), size = 11.dp) }
            }
        }
        Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        // Always one line high, so tiles do not jump when a status comes and goes.
        Text(status.ifEmpty { " " }, style = MaterialTheme.typography.labelSmall, color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.home_all_chats)) }, onClick = { menu = false; onAllChats() })
            DropdownMenuItem(text = { Text(stringResource(R.string.avatar_title_short)) }, onClick = { menu = false; onFace() })
        }
    }
}

// ---- chat rows of "Needs you" and "Continue" ----

@Composable
private fun ChatRow(avatar: AvatarSpec, agent: String, chat: String, trailing: String?, locked: Boolean, attention: Boolean, onOpen: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(), onClick = onOpen,
        face = if (attention) Hermob.colors.sunSoft else MaterialTheme.colorScheme.surface,
        edge = if (attention) Hermob.colors.sun else Hermob.colors.line,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AgentAvatar(avatar, size = 40.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(chat, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (locked) Icon(Icons.Filled.Lock, stringResource(R.string.session_read_only), tint = Hermob.colors.muted, modifier = Modifier.size(13.dp))
                    Text(
                        if (trailing == null) agent else stringResource(R.string.home_row_meta, agent, trailing),
                        style = MaterialTheme.typography.labelSmall, color = if (attention) Color.Unspecified else Hermob.colors.muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Hermob.colors.muted)
        }
    }
}
