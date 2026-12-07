package app.hermob.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.hermob.android.R
import app.hermob.android.data.ProfileLink
import app.hermob.core.chat.TimelineItem
import app.hermob.core.protocol.Requests
import kotlinx.coroutines.launch

@Composable
internal fun ChatScreen(chat: ChatController, avatar: AvatarSpec, onBack: () -> Unit, onAllChats: () -> Unit) {
    val timeline = chat.timeline
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var pendingLink by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmArchive by remember { mutableStateOf(false) }

    // Follow new content only while the reader is already at the bottom. Someone reading older
    // messages is never yanked away.
    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    val lastLength = (timeline.items.lastOrNull() as? TimelineItem.Assistant)?.text?.length ?: 0
    // Decided when a scroll ends: content that grows by itself does not change it.
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling -> if (!scrolling) follow = !listState.canScrollForward }
    }
    // A picture that finishes loading also makes the list taller.
    val shownMedia = chat.media.values.count { it is MediaState.Ready }
    LaunchedEffect(timeline.items.size, lastLength, timeline.thinking, shownMedia) {
        if (shownMedia > 0) kotlinx.coroutines.delay(150)
        // An index past the end lands on the last item, whatever headers the list has right now.
        if (follow && timeline.items.isNotEmpty()) listState.scrollToItem(timeline.items.size + 2, 0)
    }
    LaunchedEffect(chat.archived) { if (chat.archived) onBack() }

    val status = when (val s = chat.linkStatus) {
        ProfileLink.Status.Ready -> when {
            timeline.items.any { (it is TimelineItem.Approval && it.state == TimelineItem.ApprovalState.PENDING) || (it is TimelineItem.Clarify && it.state == TimelineItem.ApprovalState.PENDING) } ->
                stringResource(R.string.status_waiting_for_you)
            timeline.items.any { it is TimelineItem.Tool && it.state == TimelineItem.ToolState.RUNNING } -> stringResource(R.string.status_tool)
            timeline.items.lastOrNull().let { it is TimelineItem.Assistant && it.streaming } -> stringResource(R.string.status_writing)
            timeline.thinking -> stringResource(R.string.chat_thinking)
            timeline.running -> stringResource(R.string.status_working)
            else -> stringResource(R.string.status_online)
        }
        ProfileLink.Status.Connecting, ProfileLink.Status.Idle -> stringResource(R.string.chat_connecting)
        is ProfileLink.Status.Down -> stringResource(R.string.status_offline)
    }

    Page(
        // Same name as in the chat list, whatever the gateway calls the newest segment.
        title = if (chat.botChat) stringResource(R.string.session_main_chat, chat.profileName) else chat.title ?: stringResource(R.string.session_untitled),
        // The profile is always on screen, so it is never a guess which agent receives a message.
        subtitle = stringResource(R.string.chat_header, chat.profileName, status),
        statusColor = when {
            chat.linkStatus is ProfileLink.Status.Down -> Hermob.colors.danger
            chat.linkStatus == ProfileLink.Status.Connecting || chat.linkStatus == ProfileLink.Status.Idle || timeline.running || timeline.thinking -> Hermob.colors.sun
            else -> Hermob.colors.brand
        },
        leading = { AgentAvatar(avatar, size = 42.dp) },
        onBack = onBack,
        actions = {
            BarAction(Icons.AutoMirrored.Filled.List, stringResource(R.string.home_all_chats), onAllChats)
            if (chat.canOrganize) {
                IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.action_more), tint = Hermob.colors.muted) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, onClick = { menuOpen = false; renaming = true })
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_archive)) }, onClick = { menuOpen = false; confirmArchive = true })
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            (chat.linkStatus as? ProfileLink.Status.Down)?.let { down ->
                Banner(stringResource(down.failure.toUiError(probing = false).messageRes))
            }
            chat.error?.let { error ->
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { ErrorText(error) }
                    TextButton(onClick = chat::dismissError) { Text(stringResource(R.string.action_dismiss)) }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp),
                ) {
                    if (timeline.olderCursor != null) {
                        item(key = "older") {
                            TextButton(onClick = chat::loadOlder, enabled = !chat.loadingOlder) { Text(stringResource(R.string.chat_load_older)) }
                        }
                    }
                    if (chat.loading) item(key = "loading") { BusyRow(stringResource(R.string.chat_loading)) }
                    items(timeline.items, key = { it.key }) { item ->
                        when (item) {
                            is TimelineItem.User -> UserBubble(item)
                            is TimelineItem.Assistant -> AssistantBubble(item, chat) { pendingLink = it }
                            is TimelineItem.Tool -> ToolRow(item)
                            is TimelineItem.Approval -> ApprovalCard(item, chat)
                            is TimelineItem.Clarify -> ClarifyCard(item, chat)
                            is TimelineItem.Note -> NoteBlock(item)
                        }
                    }
                    item(key = "tail") {
                        if (timeline.thinking) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AgentAvatar(avatar, size = 28.dp)
                            Pill(stringResource(R.string.chat_thinking), fill = Hermob.colors.sunSoft, color = MaterialTheme.colorScheme.onTertiaryContainer)
                        }
                    }
                }
                if (!atBottom) {
                    ChunkyIcon(
                        Icons.Filled.KeyboardArrowDown, stringResource(R.string.action_jump_latest),
                        onClick = {
                            follow = true
                            scope.launch { listState.scrollToItem(timeline.items.size + 2, 0) }
                        },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                        tone = Tone.PLAIN, size = 42.dp,
                    )
                }
            }

            if (chat.readOnly) {
                Row(
                    Modifier.fillMaxWidth().padding(12.dp).clip(Hermob.ControlShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Filled.Lock, null, tint = Hermob.colors.muted, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.chat_read_only), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Composer(chat)
            }
        }
    }

    pendingLink?.let { url -> LinkDialog(url) { pendingLink = null } }

    if (renaming) {
        var text by rememberSaveable { mutableStateOf(chat.title.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.rename_title)) },
            text = { OutlinedTextField(colors = fieldColors(), value = text, onValueChange = { text = it.take(120) }, singleLine = true, shape = Hermob.ControlShape) },
            confirmButton = {
                TextButton(enabled = text.isNotBlank(), onClick = { renaming = false; chat.rename(text) }) { Text(stringResource(R.string.action_rename)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (confirmArchive) {
        AlertDialog(
            onDismissRequest = { confirmArchive = false },
            title = { Text(stringResource(R.string.archive_title)) },
            text = { Text(stringResource(R.string.archive_body)) },
            confirmButton = { TextButton(onClick = { confirmArchive = false; chat.archive() }) { Text(stringResource(R.string.action_archive)) } },
            dismissButton = { TextButton(onClick = { confirmArchive = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** A link in a reply is opened only after the user has seen where it really goes. */
@Composable
private fun LinkDialog(url: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.link_title)) },
        text = { SelectionContainer { Text(url, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) } },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (e: ActivityNotFoundException) {
                    // No app handles it. The address stays copyable from the dialog text.
                }
            }) { Text(stringResource(R.string.action_open)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun Banner(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.fillMaxWidth().background(Hermob.colors.sunSoft).padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun UserBubble(item: TimelineItem.User) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Column(
            Modifier.widthIn(max = 320.dp).background(Hermob.colors.brand, USER_BUBBLE).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (item.text.isNotEmpty()) {
                SelectionContainer { Text(item.text, color = Hermob.colors.onBrand, style = MaterialTheme.typography.bodyLarge) }
            }
            item.attachments.forEach { name ->
                Text(
                    stringResource(R.string.chat_attached_file, name),
                    style = MaterialTheme.typography.labelMedium,
                    color = Hermob.colors.onBrand,
                )
            }
        }
        val status = when (item.delivery) {
            TimelineItem.Delivery.SENDING -> R.string.delivery_sending
            TimelineItem.Delivery.UNCERTAIN -> R.string.delivery_uncertain
            TimelineItem.Delivery.FAILED -> R.string.delivery_failed
            TimelineItem.Delivery.SENT -> null
        }
        if (status != null) {
            Text(
                stringResource(status),
                style = MaterialTheme.typography.labelSmall,
                color = if (item.delivery == TimelineItem.Delivery.SENDING) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 3.dp, end = 4.dp),
            )
        }
    }
}

@Composable
private fun AssistantBubble(item: TimelineItem.Assistant, chat: ChatController, onLink: (String) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (item.text.isNotBlank()) {
            SelectionContainer {
                MarkdownView(
                    item.text,
                    color = if (item.failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                    onLink = onLink,
                    modifier = Modifier.widthIn(max = 360.dp)
                        .background(if (item.failed) Hermob.colors.dangerSoft else MaterialTheme.colorScheme.surface, AGENT_BUBBLE)
                        .border(BorderStroke(Hermob.Line, if (item.failed) Hermob.colors.danger else Hermob.colors.line), AGENT_BUBBLE)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        item.media.forEach { path -> MediaCard(path, chat) }
    }
}

@Composable
private fun NoteBlock(item: TimelineItem.Note) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.note_label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        SelectionContainer { MarkdownView(item.text, color = MaterialTheme.colorScheme.onSurface, onLink = {}) }
    }
}

@Composable
private fun ToolRow(item: TimelineItem.Tool) {
    var open by remember(item.key) { mutableStateOf(false) }
    val state = when (item.state) {
        TimelineItem.ToolState.RUNNING -> stringResource(R.string.tool_running)
        TimelineItem.ToolState.DONE -> stringResource(R.string.tool_done)
        TimelineItem.ToolState.FAILED -> stringResource(R.string.tool_failed)
        // History does not record how a tool call ended, so no result is claimed.
        TimelineItem.ToolState.PAST -> null
    }
    val context = item.context?.takeIf { it.isNotBlank() }
    val failed = item.state == TimelineItem.ToolState.FAILED
    val running = item.state == TimelineItem.ToolState.RUNNING
    Column(
        Modifier.widthIn(max = 360.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (failed) Hermob.colors.dangerSoft else MaterialTheme.colorScheme.surfaceContainer)
            .then(if (context != null) Modifier.clickable { open = !open } else Modifier)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                Icons.Filled.Build, null, modifier = Modifier.size(15.dp),
                tint = when {
                    failed -> Hermob.colors.danger
                    running -> Hermob.colors.sunEdge
                    else -> Hermob.colors.muted
                },
            )
            Text(
                listOfNotNull(item.name, state).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (context != null) {
            Text(
                if (open) context.take(4000) else context.lineSequence().first().take(80),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = Hermob.colors.muted,
            )
        }
    }
}

@Composable
private fun ApprovalCard(item: TimelineItem.Approval, chat: ChatController) {
    Card(Modifier.fillMaxWidth(), face = Hermob.colors.sunSoft, edge = Hermob.colors.sun) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.approval_title), style = MaterialTheme.typography.titleMedium)
            // Which profile and chat is asking is always on the card, so an approval cannot be misread.
            Text(
                stringResource(R.string.approval_scope, chat.profileName, chat.title ?: stringResource(R.string.session_untitled)),
                style = MaterialTheme.typography.labelMedium,
            )
            item.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            SelectionContainer {
                Text(
                    item.command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(10.dp),
                )
            }
            when (item.state) {
                TimelineItem.ApprovalState.PENDING -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Only the two one-off choices. "Always" and "this session" stay on the desktop.
                    if ("deny" in item.choices) OutlinedButton(onClick = { chat.answer(item, "deny") }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.approval_deny)) }
                    if ("once" in item.choices) Button(onClick = { chat.answer(item, "once") }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.approval_allow_once)) }
                }
                TimelineItem.ApprovalState.RESPONDING -> BusyRow(stringResource(R.string.approval_sending))
                TimelineItem.ApprovalState.SETTLED -> Text(stringResource(R.string.approval_settled), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClarifyCard(item: TimelineItem.Clarify, chat: ChatController) {
    var text by rememberSaveable(item.key) { mutableStateOf("") }
    var picked by remember(item.key) { mutableStateOf(setOf<String>()) }
    Card(Modifier.fillMaxWidth(), face = Hermob.colors.skySoft, edge = Hermob.colors.sky) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.clarify_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.approval_scope, chat.profileName, chat.title ?: stringResource(R.string.session_untitled)),
                style = MaterialTheme.typography.labelMedium,
            )
            SelectionContainer { Text(item.question, style = MaterialTheme.typography.bodyLarge) }
            when (item.state) {
                TimelineItem.ApprovalState.PENDING -> {
                    if (item.multiSelect) {
                        item.choices.forEach { choice ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = choice in picked, onCheckedChange = { picked = if (it) picked + choice else picked - choice })
                                Text(choice)
                            }
                        }
                        Button(
                            enabled = picked.isNotEmpty(),
                            // Sent in the order the agent listed them.
                            onClick = { chat.answer(item, Requests.multiSelectAnswer(item.choices.filter { it in picked })) },
                        ) { Text(stringResource(R.string.clarify_send_choices)) }
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            item.choices.forEach { choice -> OutlinedButton(onClick = { chat.answer(item, choice) }) { Text(choice) } }
                        }
                    }
                    OutlinedTextField(
                        colors = fieldColors(),
                        value = text,
                        onValueChange = { text = it },
                        placeholder = { Text(stringResource(R.string.clarify_own_answer)) },
                        shape = Hermob.ControlShape,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 4,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        // An empty answer is how this protocol says "skipped".
                        OutlinedButton(onClick = { chat.answer(item, "") }) { Text(stringResource(R.string.clarify_skip)) }
                        Button(enabled = text.isNotBlank(), onClick = { chat.answer(item, text.trim()) }) { Text(stringResource(R.string.clarify_answer)) }
                    }
                }
                TimelineItem.ApprovalState.RESPONDING -> BusyRow(stringResource(R.string.approval_sending))
                TimelineItem.ApprovalState.SETTLED -> Text(stringResource(R.string.approval_settled), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

// The corner nearest the speaker is tighter, like a tail.
private val USER_BUBBLE = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp)
private val AGENT_BUBBLE = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 6.dp)
