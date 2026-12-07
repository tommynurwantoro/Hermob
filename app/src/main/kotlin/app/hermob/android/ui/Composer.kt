package app.hermob.android.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.hermob.android.R
import app.hermob.android.data.OutgoingFiles
import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException

/** Records one voice note into a file. AAC in an ADTS stream, a format the gateway's speech to text accepted in V9. */
private class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null

    fun start(target: File): Boolean = try {
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioChannels(1)
        r.setAudioSamplingRate(44_100)
        r.setAudioEncodingBitRate(64_000)
        r.setOutputFile(target.path)
        r.prepare()
        r.start()
        recorder = r
        true
    } catch (e: IOException) {
        release()
        false
    } catch (e: RuntimeException) {
        release()
        false
    }

    /** True when a usable recording was written. */
    fun stop(): Boolean {
        val r = recorder ?: return false
        return try {
            r.stop()
            true
        } catch (e: RuntimeException) {
            // Stopped before any audio arrived.
            false
        } finally {
            release()
        }
    }

    fun release() {
        try { recorder?.release() } catch (e: RuntimeException) { }
        recorder = null
    }
}

private sealed interface Voice {
    data object Idle : Voice
    data class Recording(val file: File, val startedAt: Long) : Voice
    data class Recorded(val file: File, val millis: Long) : Voice
}

internal const val VOICE_MIME = "audio/aac"
private const val MAX_RECORDING_MS = 5 * 60 * 1000L

@Composable
internal fun Composer(chat: ChatController) {
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var voice by remember { mutableStateOf<Voice>(Voice.Idle) }
    var micDenied by remember { mutableStateOf(false) }
    var cameraTarget by remember { mutableStateOf<File?>(null) }
    val recorder = remember { VoiceRecorder(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { recorder.release() } }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(OutgoingFiles.MAX_ATTACHMENTS)) { uris ->
        uris.forEach(chat::attach)
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uris.forEach(chat::attach) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = cameraTarget
        cameraTarget = null
        if (file != null) { if (saved) chat.attachCaptured(file, "image/jpeg") else chat.discardCapture(file) }
    }

    fun startRecording() {
        val (file, _) = chat.newCapture("aac")
        if (recorder.start(file)) voice = Voice.Recording(file, System.currentTimeMillis())
        else {
            chat.discardCapture(file)
            micDenied = true
        }
    }

    // The microphone permission is asked for at the moment the user starts a voice note, not before.
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else micDenied = true
    }

    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(Hermob.Line).background(Hermob.colors.line))
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (chat.staging) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { BusyRow(stringResource(R.string.attach_uploading)) }
                TextButton(onClick = chat::cancelStaging) { Text(stringResource(R.string.action_cancel)) }
            }
        }
        if (chat.transcribing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { BusyRow(stringResource(R.string.voice_transcribing)) }
                TextButton(onClick = chat::cancelTranscribe) { Text(stringResource(R.string.action_cancel)) }
            }
        }
        if (micDenied) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.voice_no_mic), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { micDenied = false }) { Text(stringResource(R.string.action_dismiss)) }
            }
        }

        // Commands come from this profile's live catalog. No catalog, no suggestions.
        val draft = chat.draft
        if (draft.startsWith("/") && draft.none { it.isWhitespace() } && chat.commands.isNotEmpty()) {
            val matches = remember(draft, chat.commands) { chat.commands.filter { it.name.startsWith(draft, ignoreCase = true) }.take(5) }
            matches.forEach { command ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { chat.onDraftChange(command.name + " ") }.padding(vertical = 8.dp, horizontal = 12.dp),
                ) {
                    Text(command.name, style = MaterialTheme.typography.labelLarge)
                    if (command.description.isNotBlank()) {
                        Text(command.description, style = MaterialTheme.typography.bodySmall, maxLines = 1, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }

        if (chat.attachments.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                chat.attachments.forEach { file ->
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(Hermob.colors.skySoft)
                            .clickable { chat.removeAttachment(file) }.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            stringResource(R.string.attach_chip, file.name.take(28), formatBytes(file.bytes)),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Icon(Icons.Filled.Close, stringResource(R.string.attach_remove), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
            }
            if (chat.needsTextForImages) {
                Text(stringResource(R.string.attach_needs_text), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            }
        }
        if (chat.timeline.running && chat.draft.isNotBlank()) {
            // The gateway queues a prompt sent during a turn. It is never used to steer the running one.
            Text(stringResource(R.string.chat_queue_hint), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
        }

        when (val v = voice) {
            is Voice.Recording -> {
                var elapsed by remember(v) { mutableLongStateOf(0L) }
                LaunchedEffect(v) {
                    while (true) {
                        elapsed = System.currentTimeMillis() - v.startedAt
                        if (elapsed >= MAX_RECORDING_MS) {
                            voice = if (recorder.stop()) Voice.Recorded(v.file, elapsed) else Voice.Idle.also { chat.discardCapture(v.file) }
                            break
                        }
                        delay(250)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.voice_recording, formatClock(elapsed)), color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = { recorder.stop(); chat.discardCapture(v.file); voice = Voice.Idle }) { Text(stringResource(R.string.action_cancel)) }
                    OutlinedButton(onClick = {
                        val millis = System.currentTimeMillis() - v.startedAt
                        voice = if (recorder.stop()) Voice.Recorded(v.file, millis) else Voice.Idle.also { chat.discardCapture(v.file) }
                    }) { Text(stringResource(R.string.action_stop)) }
                }
            }
            is Voice.Recorded -> {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PreviewPlayer(v.file)
                        Text(formatClock(v.millis), modifier = Modifier.weight(1f))
                        TextButton(onClick = { chat.discardCapture(v.file); voice = Voice.Idle }) { Text(stringResource(R.string.voice_discard)) }
                        OutlinedButton(onClick = { chat.transcribe(v.file, VOICE_MIME); voice = Voice.Idle }) { Text(stringResource(R.string.voice_use)) }
                    }
                    // Said plainly: the model gets words, not sound.
                    Text(stringResource(R.string.voice_explain), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                }
            }
            Voice.Idle -> Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    ChunkyIcon(Icons.Filled.Add, stringResource(R.string.attach_add), onClick = { menuOpen = true }, enabled = !chat.staging, tone = Tone.PLAIN)
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.attach_photo)) }, onClick = {
                            menuOpen = false
                            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.attach_camera)) }, onClick = {
                            menuOpen = false
                            val (file, uri) = chat.newCapture("jpg")
                            cameraTarget = file
                            try {
                                takePicture.launch(uri)
                            } catch (e: RuntimeException) {
                                // No camera app on this device.
                                cameraTarget = null
                                chat.discardCapture(file)
                            }
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.attach_file)) }, onClick = {
                            menuOpen = false
                            pickFiles.launch(arrayOf("*/*"))
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.attach_voice)) }, enabled = !chat.transcribing, onClick = {
                            menuOpen = false
                            micDenied = false
                            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                            else askMic.launch(Manifest.permission.RECORD_AUDIO)
                        })
                    }
                }
                OutlinedTextField(
                    colors = fieldColors(),
                    value = chat.draft,
                    onValueChange = chat::onDraftChange,
                    placeholder = { Text(stringResource(R.string.chat_message_hint)) },
                    maxLines = 6,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.weight(1f),
                )
                if (chat.timeline.running) {
                    Button(onClick = chat::stop, tone = Tone.DANGER) { Text(stringResource(R.string.action_stop)) }
                }
                if (!chat.timeline.running || chat.draft.isNotBlank()) {
                    ChunkyIcon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.action_send), onClick = chat::send, enabled = chat.canSend)
                }
            }
        }
    }
}

/** Plays the recording back before the user decides to use it. */
@Composable
private fun PreviewPlayer(file: File) {
    var playing by remember(file) { mutableStateOf(false) }
    val player = remember(file) { MediaPlayer() }
    DisposableEffect(file) {
        onDispose { try { player.release() } catch (e: RuntimeException) { } }
    }
    OutlinedButton(onClick = {
        try {
            if (playing) {
                player.stop()
                playing = false
            } else {
                player.reset()
                player.setDataSource(file.path)
                player.setOnCompletionListener { playing = false }
                player.prepare()
                player.start()
                playing = true
            }
        } catch (e: IOException) {
            playing = false
        } catch (e: RuntimeException) {
            playing = false
        }
    }) { Text(stringResource(if (playing) R.string.action_stop else R.string.action_play)) }
}

internal fun formatClock(millis: Long): String {
    val seconds = (millis / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
    bytes >= 1024 -> "%d kB".format(bytes / 1024)
    else -> "$bytes B"
}
