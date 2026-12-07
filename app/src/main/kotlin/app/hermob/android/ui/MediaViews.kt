package app.hermob.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hermob.android.R
import app.hermob.android.data.LocalMedia
import app.hermob.core.media.MediaKind
import app.hermob.core.media.MediaTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** One file the agent attached to a reply with a `MEDIA:` line. */
@Composable
internal fun MediaCard(path: String, chat: ChatController) {
    val kind = chat.kindOf(path)
    val name = MediaTypes.safeFileName(path)
    val state = chat.media[path]
    // Pictures show by themselves (with a size limit). Everything else waits for a tap.
    LaunchedEffect(path) { if (kind == MediaKind.IMAGE) chat.loadMedia(path, preview = true) else chat.peekMedia(path) }

    Card(Modifier.widthIn(max = 360.dp).fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            when (state) {
                null -> OutlinedButton(onClick = { chat.loadMedia(path, preview = false) }) { Text(stringResource(R.string.media_download)) }
                is MediaState.Loading -> {
                    val total = state.total
                    if (total != null && total > 0) LinearProgressIndicator(progress = { state.received.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (total != null) stringResource(R.string.media_progress, formatBytes(state.received), formatBytes(total)) else formatBytes(state.received),
                            style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { chat.cancelMedia(path) }) { Text(stringResource(R.string.action_cancel)) }
                    }
                }
                is MediaState.Failed -> {
                    ErrorText(state.error)
                    OutlinedButton(onClick = { chat.loadMedia(path, preview = false) }) { Text(stringResource(R.string.media_download)) }
                }
                is MediaState.Ready -> ReadyMedia(state.media, chat)
            }
        }
    }
}

@Composable
private fun ReadyMedia(media: LocalMedia, chat: ChatController) {
    val context = LocalContext.current
    var viewing by remember(media.file) { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { target ->
        if (target != null) chat.saveCopy(media) { source ->
            val out = context.contentResolver.openOutputStream(target) ?: return@saveCopy false
            out.use { sink -> source.inputStream().use { it.copyTo(sink) } }
            true
        }
    }

    when (media.kind) {
        MediaKind.IMAGE -> {
            val bitmap by produceState<Bitmap?>(null, media.file) { value = decodeSampled(media.file, 1024) }
            val shown = bitmap
            if (shown != null) {
                Image(
                    shown.asImageBitmap(), contentDescription = media.name, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(RoundedCornerShape(14.dp)).clickable { viewing = true },
                )
            } else {
                Text(stringResource(R.string.media_not_previewable), style = MaterialTheme.typography.labelMedium)
            }
        }
        MediaKind.AUDIO -> AudioPlayer(media.file)
        MediaKind.VIDEO -> OutlinedButton(onClick = { viewing = true }) { Text(stringResource(R.string.action_play)) }
        MediaKind.DOCUMENT -> Unit
    }
    Text(formatBytes(media.bytes), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        // An app package is never handed to the installer from here. It can only be saved.
        if (media.kind == MediaKind.DOCUMENT && MediaTypes.extension(media.name) !in NEVER_OPEN) {
            TextButton(onClick = {
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(chat.shareUri(media), media.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    context.startActivity(Intent.createChooser(intent, null))
                } catch (e: ActivityNotFoundException) {
                    // Nothing on the phone opens this type. Save and share still work.
                }
            }) { Text(stringResource(R.string.action_open)) }
        }
        TextButton(onClick = { save.launch(media.name) }) { Text(stringResource(R.string.action_save)) }
        TextButton(onClick = {
            val intent = Intent(Intent.ACTION_SEND).setType(media.mime).putExtra(Intent.EXTRA_STREAM, chat.shareUri(media))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                context.startActivity(Intent.createChooser(intent, null))
            } catch (e: ActivityNotFoundException) {
            }
        }) { Text(stringResource(R.string.action_share)) }
    }

    if (viewing && media.kind == MediaKind.IMAGE) ImageViewer(media.file) { viewing = false }
    if (viewing && media.kind == MediaKind.VIDEO) VideoViewer(media.file) { viewing = false }
}

private val NEVER_OPEN = setOf("apk", "apks", "xapk", "aab", "jar", "dex", "sh")

private suspend fun decodeSampled(file: File, maxEdge: Int): Bitmap? = withContext(Dispatchers.IO) {
    try {
        val head = ByteArray(16)
        val n = file.inputStream().use { it.read(head) }
        // Only real pictures go to the decoder, whatever the file is called.
        if (n <= 0 || MediaTypes.sniffImage(head.copyOf(n)) == null) return@withContext null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (e: IOException) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}

@Composable
private fun ImageViewer(file: File, onClose: () -> Unit) {
    val bitmap by produceState<Bitmap?>(null, file) { value = decodeSampled(file, 2560) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            bitmap?.let {
                Image(
                    it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 6f)
                                offset = if (scale == 1f) Offset.Zero else offset + pan
                            }
                        }
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                )
            }
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Text(stringResource(R.string.action_close), color = Color.White)
            }
        }
    }
}

@Composable
private fun VideoViewer(file: File, onClose: () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            if (failed) {
                Text(stringResource(R.string.media_cannot_play), color = Color.White, modifier = Modifier.padding(24.dp))
            } else {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                            setOnErrorListener { _, _, _ -> failed = true; true }
                            setVideoPath(file.path)
                            start()
                        }
                    },
                    onRelease = { it.stopPlayback() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Text(stringResource(R.string.action_close), color = Color.White)
            }
        }
    }
}

@Composable
private fun AudioPlayer(file: File) {
    var playing by remember(file) { mutableStateOf(false) }
    var prepared by remember(file) { mutableStateOf(false) }
    var failed by remember(file) { mutableStateOf(false) }
    var position by remember(file) { mutableIntStateOf(0) }
    var duration by remember(file) { mutableIntStateOf(0) }
    val player = remember(file) { MediaPlayer() }
    DisposableEffect(file) {
        onDispose { try { player.release() } catch (e: RuntimeException) { } }
    }
    LaunchedEffect(playing) {
        while (playing) {
            position = try { player.currentPosition } catch (e: RuntimeException) { 0 }
            delay(250)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = {
                try {
                    if (!prepared) {
                        player.setDataSource(file.path)
                        player.setOnCompletionListener { playing = false; position = 0 }
                        player.prepare()
                        duration = player.duration
                        prepared = true
                    }
                    if (playing) player.pause() else player.start()
                    playing = !playing
                } catch (e: IOException) {
                    failed = true
                } catch (e: RuntimeException) {
                    failed = true
                }
            }) { Text(stringResource(if (playing) R.string.action_pause else R.string.action_play)) }
            if (prepared) Text("${formatClock(position.toLong())} / ${formatClock(duration.toLong())}", style = MaterialTheme.typography.labelMedium)
        }
        if (prepared && duration > 0) LinearProgressIndicator(progress = { position.toFloat() / duration }, modifier = Modifier.fillMaxWidth())
        if (failed) Text(stringResource(R.string.media_cannot_play), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
    }
}
