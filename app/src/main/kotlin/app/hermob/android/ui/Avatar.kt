package app.hermob.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hermob.android.R
import kotlin.random.Random

/**
 * An agent's face: a head shape, a pair of eyes and a colour. Nothing else, so it stays readable
 * at 40 dp. Every part is drawn here in code. Kept on this phone only (it is a local nickname for
 * a profile, not something the gateway knows about).
 */
data class AvatarSpec(val head: Int, val eyes: Int, val color: Int) {
    fun encode(): String = "$head-$eyes-$color"

    companion object {
        const val HEADS = 7
        const val EYES = 7
        const val COLORS = 8

        /** The face a profile gets until the user picks one. Stable for a name. */
        fun forName(name: String): AvatarSpec {
            val h = name.hashCode() and Int.MAX_VALUE
            return AvatarSpec(h % HEADS, (h / HEADS) % EYES, (h / (HEADS * EYES)) % COLORS)
        }

        fun decode(text: String?): AvatarSpec? {
            val parts = text?.split('-')?.mapNotNull { it.toIntOrNull() } ?: return null
            if (parts.size != 3) return null
            val (head, eyes, color) = parts
            if (head !in 0 until HEADS || eyes !in 0 until EYES || color !in 0 until COLORS) return null
            return AvatarSpec(head, eyes, color)
        }

        fun random(): AvatarSpec = AvatarSpec(Random.nextInt(HEADS), Random.nextInt(EYES), Random.nextInt(COLORS))
    }
}

private val INK = Color(0xFF22303A)

@Composable
internal fun AgentAvatar(spec: AvatarSpec, modifier: Modifier = Modifier, size: Dp = 48.dp, onClick: (() -> Unit)? = null, label: String? = null) {
    val fill = Hermob.colors.tiles[spec.color % Hermob.colors.tiles.size]
    Canvas(
        modifier.size(size)
            .then(if (onClick != null) Modifier.clip(RoundedCornerShape(size / 4)).clickable(onClickLabel = label, onClick = onClick) else Modifier)
            .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
    ) { drawAgent(spec, fill) }
}

/** Everything is laid out on a 100 x 100 grid and scaled to the canvas. */
private fun DrawScope.drawAgent(spec: AvatarSpec, fill: Color) {
    val u = size.minDimension / 100f
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    fun box(l: Float, t: Float, r: Float, b: Float, radius: Float) =
        drawRoundRect(fill, p(l, t), Size((r - l) * u, (b - t) * u), CornerRadius(radius * u))

    var eyeY = 54f
    var eyeDx = 15f
    when (spec.head) {
        0 -> drawCircle(fill, 41f * u, p(50f, 53f))
        1 -> box(11f, 15f, 89f, 91f, 27f)
        2 -> { box(4f, 26f, 96f, 88f, 31f); eyeY = 57f; eyeDx = 19f }
        3 -> { // pointed ears
            box(11f, 28f, 89f, 92f, 27f)
            for (side in listOf(1f, -1f)) {
                val ear = Path().apply {
                    val c = 50f
                    moveTo((c - side * 35f) * u, 44f * u); lineTo((c - side * 30f) * u, 11f * u); lineTo((c - side * 7f) * u, 32f * u); close()
                }
                drawPath(ear, fill)
                drawPath(ear, fill, style = Stroke(7f * u, join = StrokeJoin.Round))
            }
            eyeY = 60f
        }
        4 -> { // round ears
            drawCircle(fill, 15f * u, p(23f, 27f)); drawCircle(fill, 15f * u, p(77f, 27f))
            drawCircle(fill, 37f * u, p(50f, 57f))
            eyeY = 58f
        }
        5 -> { // antenna
            drawLine(fill, p(50f, 32f), p(50f, 14f), 6f * u, StrokeCap.Round)
            drawCircle(fill, 8f * u, p(50f, 11f))
            box(11f, 30f, 89f, 92f, 23f)
            eyeY = 61f
        }
        else -> { // long ears
            drawOval(fill, p(24f, 2f), Size(20f * u, 46f * u)); drawOval(fill, p(56f, 2f), Size(20f * u, 46f * u))
            drawCircle(fill, 33f * u, p(50f, 63f))
            eyeY = 62f; eyeDx = 13f
        }
    }

    // A little colour on the cheeks.
    val blush = Color.White.copy(alpha = 0.3f)
    drawCircle(blush, 5.5f * u, p(50f - eyeDx - 11f, eyeY + 11f))
    drawCircle(blush, 5.5f * u, p(50f + eyeDx + 11f, eyeY + 11f))

    fun dot(x: Float, rx: Float = 6.5f, ry: Float = 6.5f) {
        drawOval(INK, p(x - rx, eyeY - ry), Size(rx * 2 * u, ry * 2 * u))
        drawCircle(Color.White, 2.1f * u, p(x - rx * 0.3f, eyeY - ry * 0.4f))
    }
    fun arc(x: Float, up: Boolean) = drawArc(
        INK, if (up) 200f else 20f, 140f, false, p(x - 8f, eyeY - (if (up) 5f else 11f)), Size(16f * u, 16f * u),
        style = Stroke(5f * u, cap = StrokeCap.Round),
    )
    val left = 50f - eyeDx
    val right = 50f + eyeDx
    when (spec.eyes) {
        0 -> { dot(left); dot(right) }
        1 -> { dot(left, 5.5f, 9.5f); dot(right, 5.5f, 9.5f) }
        2 -> { arc(left, true); arc(right, true) }
        3 -> { arc(left, false); arc(right, false) }
        4 -> { dot(left); arc(right, true) }
        5 -> for (x in listOf(left, right)) { // wide open
            drawCircle(Color.White, 10.5f * u, p(x, eyeY))
            drawCircle(INK, 5.5f * u, p(x + 1.5f, eyeY + 1.5f))
        }
        else -> for (x in listOf(left, right)) drawLine(INK, p(x - 6.5f, eyeY), p(x + 6.5f, eyeY), 5f * u, StrokeCap.Round)
    }
}

// The app's own character: a rounded head with two small wings, for the messenger it is named
// after. Same path data as the launcher icon (108 x 108 grid), so the two cannot drift apart.
private const val MASCOT_HEAD = "M46,34H62A16,16 0 0 1 78,50V62A16,16 0 0 1 62,78H46A16,16 0 0 1 30,62V50A16,16 0 0 1 46,34Z"
private const val MASCOT_WING_LEFT = "M31,57C23,58 15,53 12,44C17,46 21,46 24,45C20,42 18,38 18,33C23,37 28,39 32,42Z"
private const val MASCOT_WING_RIGHT = "M77,57C85,58 93,53 96,44C91,46 87,46 84,45C88,42 90,38 90,33C85,37 80,39 76,42Z"

@Composable
internal fun Mascot(modifier: Modifier = Modifier, size: Dp = 120.dp) {
    val head = Hermob.colors.brand
    val wing = Hermob.colors.brandEdge
    val paths = remember { listOf(MASCOT_WING_LEFT, MASCOT_WING_RIGHT, MASCOT_HEAD).map { PathParser().parsePathString(it).toPath() } }
    Canvas(modifier.size(size)) {
        // Show the 88 x 88 square around the character, centred on it.
        val s = this.size.minDimension / 88f
        scale(s, pivot = Offset.Zero) {
            translate(-10f, -12f) {
                drawPath(paths[0], wing); drawPath(paths[1], wing); drawPath(paths[2], head)
                drawCircle(Color.White.copy(alpha = 0.3f), 3.4f, Offset(37.5f, 65f))
                drawCircle(Color.White.copy(alpha = 0.3f), 3.4f, Offset(70.5f, 65f))
                for (x in listOf(44f, 64f)) {
                    drawOval(INK, Offset(x - 4f, 51.5f), Size(8f, 11f))
                    drawCircle(Color.White, 1.4f, Offset(x - 1.2f, 54.5f))
                }
            }
        }
    }
}

/** Pick a head, eyes and a colour for one agent. Nothing leaves the phone. */
@Composable
internal fun AvatarPicker(name: String, current: AvatarSpec, onSave: (AvatarSpec) -> Unit, onReset: () -> Unit, onDismiss: () -> Unit) {
    var spec by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.avatar_title, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AgentAvatar(spec, size = 104.dp) }
                SectionLabel(stringResource(R.string.avatar_head))
                OptionRow(AvatarSpec.HEADS, spec.head) { i, chosen -> Option(chosen, { spec = spec.copy(head = i) }) { AgentAvatar(spec.copy(head = i), size = 44.dp) } }
                SectionLabel(stringResource(R.string.avatar_eyes))
                OptionRow(AvatarSpec.EYES, spec.eyes) { i, chosen -> Option(chosen, { spec = spec.copy(eyes = i) }) { AgentAvatar(spec.copy(eyes = i), size = 44.dp) } }
                SectionLabel(stringResource(R.string.avatar_color))
                OptionRow(AvatarSpec.COLORS, spec.color) { i, chosen ->
                    Option(chosen, { spec = spec.copy(color = i) }) {
                        Box(Modifier.size(44.dp).padding(6.dp).clip(CircleShape).background(Hermob.colors.tiles[i]))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { spec = AvatarSpec.random() }) { Text(stringResource(R.string.avatar_random)) }
                    TextButton(onClick = onReset) { Text(stringResource(R.string.avatar_reset)) }
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(spec) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun OptionRow(count: Int, selected: Int, item: @Composable (Int, Boolean) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 0 until count) item(i, i == selected)
    }
}

@Composable
private fun Option(chosen: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.clip(shape)
            .background(if (chosen) Hermob.colors.brandSoft else MaterialTheme.colorScheme.surfaceContainerLow)
            .border(Hermob.Line, if (chosen) Hermob.colors.brand else Hermob.colors.line, shape)
            .clickable(onClick = onClick)
            .padding(6.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}
