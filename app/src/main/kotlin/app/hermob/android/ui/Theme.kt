package app.hermob.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hermob.android.R

/**
 * Hermob's look: rounded bold type, thick outlines, and controls with a solid lower edge that
 * sinks when pressed. Everything is drawn from these few tokens, so a screen never picks a
 * colour of its own.
 */
@Immutable
data class HermobColors(
    val line: Color,
    val brand: Color,
    val brandEdge: Color,
    val onBrand: Color,
    val brandSoft: Color,
    val sky: Color,
    val skySoft: Color,
    val sun: Color,
    val sunEdge: Color,
    val sunSoft: Color,
    val danger: Color,
    val dangerEdge: Color,
    val dangerSoft: Color,
    val muted: Color,
    val tiles: List<Color>,
)

private val LightHermob = HermobColors(
    line = Color(0xFFE4E7EA),
    brand = Color(0xFF12B5A0),
    brandEdge = Color(0xFF0C8E7D),
    onBrand = Color.White,
    brandSoft = Color(0xFFDCF7F2),
    sky = Color(0xFF2F9BF0),
    skySoft = Color(0xFFDDEFFD),
    sun = Color(0xFFFFB627),
    sunEdge = Color(0xFFD9900A),
    sunSoft = Color(0xFFFFF3D6),
    danger = Color(0xFFF0524B),
    dangerEdge = Color(0xFFC53A34),
    dangerSoft = Color(0xFFFDE3E1),
    muted = Color(0xFF7A848C),
    tiles = listOf(Color(0xFF12B5A0), Color(0xFF2F9BF0), Color(0xFFFF8A3D), Color(0xFF9B6BF2), Color(0xFFF0524B), Color(0xFFE0A106), Color(0xFF3FB950), Color(0xFFE2569A)),
)

private val DarkHermob = HermobColors(
    line = Color(0xFF36454C),
    brand = Color(0xFF1FC7B1),
    brandEdge = Color(0xFF12927F),
    onBrand = Color(0xFF06231F),
    brandSoft = Color(0xFF133C37),
    sky = Color(0xFF4FB0FF),
    skySoft = Color(0xFF163449),
    sun = Color(0xFFFFC44D),
    sunEdge = Color(0xFFC98A12),
    sunSoft = Color(0xFF3F3113),
    danger = Color(0xFFFF6B63),
    dangerEdge = Color(0xFFC6443E),
    dangerSoft = Color(0xFF45201E),
    muted = Color(0xFF93A1A8),
    tiles = listOf(Color(0xFF1FC7B1), Color(0xFF4FB0FF), Color(0xFFFF9A57), Color(0xFFB08CFF), Color(0xFFFF6B63), Color(0xFFF2B822), Color(0xFF56CC66), Color(0xFFF06FAE)),
)

private val LocalHermobColors = staticCompositionLocalOf { LightHermob }

object Hermob {
    val colors: HermobColors @Composable get() = LocalHermobColors.current
    val CardShape = RoundedCornerShape(18.dp)
    val ControlShape = RoundedCornerShape(16.dp)
    val Edge = 4.dp
    val Line = 2.dp
}

@OptIn(ExperimentalTextApi::class)
private val Nunito = FontFamily(
    listOf(FontWeight.Normal to 500, FontWeight.Medium to 600, FontWeight.SemiBold to 700, FontWeight.Bold to 800, FontWeight.ExtraBold to 900).map { (weight, axis) ->
        Font(R.font.nunito, weight = weight, variationSettings = FontVariation.Settings(FontVariation.weight(axis)))
    },
)

private val HermobTypography = Typography().run {
    fun androidx.compose.ui.text.TextStyle.rounded(weight: FontWeight) = copy(fontFamily = Nunito, fontWeight = weight)
    copy(
        displayLarge = displayLarge.rounded(FontWeight.ExtraBold),
        displayMedium = displayMedium.rounded(FontWeight.ExtraBold),
        displaySmall = displaySmall.rounded(FontWeight.ExtraBold),
        headlineLarge = headlineLarge.rounded(FontWeight.ExtraBold),
        headlineMedium = headlineMedium.rounded(FontWeight.ExtraBold),
        headlineSmall = headlineSmall.rounded(FontWeight.ExtraBold),
        titleLarge = titleLarge.rounded(FontWeight.ExtraBold),
        titleMedium = titleMedium.rounded(FontWeight.Bold).copy(fontSize = 17.sp),
        titleSmall = titleSmall.rounded(FontWeight.Bold),
        bodyLarge = bodyLarge.rounded(FontWeight.Normal),
        bodyMedium = bodyMedium.rounded(FontWeight.Normal).copy(fontSize = 15.sp, lineHeight = 21.sp),
        bodySmall = bodySmall.rounded(FontWeight.Normal).copy(fontSize = 13.sp),
        labelLarge = labelLarge.rounded(FontWeight.Bold).copy(fontSize = 15.sp),
        labelMedium = labelMedium.rounded(FontWeight.SemiBold).copy(fontSize = 13.sp),
        labelSmall = labelSmall.rounded(FontWeight.SemiBold).copy(fontSize = 12.sp),
    )
}

@Composable
fun HermobTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) DarkHermob else LightHermob
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.brand, onPrimary = colors.onBrand, primaryContainer = colors.brandSoft, onPrimaryContainer = Color(0xFFD5F6F0),
            secondary = colors.sky, onSecondary = Color(0xFF04233A), secondaryContainer = colors.skySoft, onSecondaryContainer = Color(0xFFD6ECFF),
            tertiary = colors.sun, onTertiary = Color(0xFF3A2800), tertiaryContainer = colors.sunSoft, onTertiaryContainer = Color(0xFFFFE9B8),
            error = colors.danger, onError = Color(0xFF3B0907), errorContainer = colors.dangerSoft, onErrorContainer = Color(0xFFFFDAD7),
            background = Color(0xFF111A1E), onBackground = Color(0xFFEAF0F2),
            surface = Color(0xFF111A1E), onSurface = Color(0xFFEAF0F2),
            surfaceVariant = Color(0xFF1B272C), onSurfaceVariant = Color(0xFFC3CED3),
            surfaceContainerLowest = Color(0xFF0D1417), surfaceContainerLow = Color(0xFF162125), surfaceContainer = Color(0xFF1B272C),
            surfaceContainerHigh = Color(0xFF223036), surfaceContainerHighest = Color(0xFF2A3A41),
            outline = colors.muted, outlineVariant = colors.line,
        )
    } else {
        lightColorScheme(
            primary = colors.brand, onPrimary = colors.onBrand, primaryContainer = colors.brandSoft, onPrimaryContainer = Color(0xFF07473F),
            secondary = colors.sky, onSecondary = Color.White, secondaryContainer = colors.skySoft, onSecondaryContainer = Color(0xFF0B3A60),
            tertiary = colors.sun, onTertiary = Color(0xFF3A2800), tertiaryContainer = colors.sunSoft, onTertiaryContainer = Color(0xFF5A3D00),
            error = colors.danger, onError = Color.White, errorContainer = colors.dangerSoft, onErrorContainer = Color(0xFF7A1611),
            background = Color.White, onBackground = Color(0xFF2B3338),
            surface = Color.White, onSurface = Color(0xFF2B3338),
            surfaceVariant = Color(0xFFF3F5F6), onSurfaceVariant = Color(0xFF4A555C),
            surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF8F9FA), surfaceContainer = Color(0xFFF3F5F6),
            surfaceContainerHigh = Color(0xFFECEFF1), surfaceContainerHighest = Color(0xFFE4E7EA),
            outline = colors.muted, outlineVariant = colors.line,
        )
    }
    CompositionLocalProvider(LocalHermobColors provides colors) {
        MaterialTheme(
            colorScheme = scheme,
            typography = HermobTypography,
            shapes = Shapes(
                extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
                large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
            ),
            content = content,
        )
    }
}

enum class Tone { BRAND, PLAIN, SUN, DANGER }

@Composable
private fun toneColors(tone: Tone): Triple<Color, Color, Color> {
    val c = Hermob.colors
    return when (tone) {
        Tone.BRAND -> Triple(c.brand, c.brandEdge, c.onBrand)
        Tone.PLAIN -> Triple(MaterialTheme.colorScheme.surface, c.line, c.brand)
        Tone.SUN -> Triple(c.sun, c.sunEdge, Color(0xFF3A2800))
        Tone.DANGER -> Triple(c.danger, c.dangerEdge, Color.White)
    }
}

/**
 * The pressable block every control is built from: a face on top of a solid lower edge. Pressing
 * moves the face down onto the edge. The overall height never changes, so nothing around it jumps.
 */
@Composable
internal fun Chunky(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    face: Color,
    edge: Color,
    outlined: Boolean = false,
    shape: Shape = Hermob.ControlShape,
    edgeHeight: Dp = Hermob.Edge,
    role: Role? = Role.Button,
    content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val sunk = if (pressed && enabled && onClick != null) edgeHeight else 0.dp
    Box(
        modifier
            .padding(top = sunk)
            .clip(shape)
            .background(edge)
            .then(if (onClick != null) Modifier.clickable(source, indication = null, enabled = enabled, role = role, onClick = onClick) else Modifier)
            .padding(bottom = edgeHeight - sunk),
        // The face fills the width the caller gave the control, and wraps its content otherwise.
        propagateMinConstraints = true,
    ) {
        Box(
            Modifier
                .clip(shape)
                .background(face)
                .then(if (outlined) Modifier.border(BorderStroke(Hermob.Line, edge), shape) else Modifier),
            propagateMinConstraints = true,
        ) { content() }
    }
}

/** Filled button. Named like the Material one on purpose: screens use it without knowing. */
@Composable
internal fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: Tone = Tone.BRAND,
    content: @Composable RowScope.() -> Unit,
) {
    val (face, edge, text) = toneColors(tone)
    val off = MaterialTheme.colorScheme.surfaceContainerHighest
    Chunky(
        onClick, modifier, enabled,
        face = if (enabled) face else off,
        edge = if (enabled) edge else off,
        outlined = tone == Tone.PLAIN && enabled,
    ) { ButtonLabel(if (enabled) text else Hermob.colors.muted, content) }
}

/** The quieter button: surface coloured with an outline and the same lower edge. */
@Composable
internal fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) = Button(onClick, modifier, enabled, Tone.PLAIN, content)

@Composable
private fun ButtonLabel(color: Color, content: @Composable RowScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides color) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
            Row(
                Modifier.defaultMinSize(minWidth = 64.dp, minHeight = 46.dp).padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/** A round or square icon control with the same lower edge. */
@Composable
internal fun ChunkyIcon(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: Tone = Tone.BRAND,
    size: Dp = 48.dp,
) {
    val (face, edge, tint) = toneColors(tone)
    val off = MaterialTheme.colorScheme.surfaceContainerHighest
    Chunky(
        onClick, modifier, enabled,
        face = if (enabled) face else off, edge = if (enabled) edge else off,
        outlined = tone == Tone.PLAIN && enabled, shape = RoundedCornerShape(15.dp),
    ) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(icon, label, tint = if (enabled) tint else Hermob.colors.muted)
        }
    }
}

/** Outlined card with a thicker lower edge. With [onClick] it presses like a button. */
@Composable
internal fun Card(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    face: Color = MaterialTheme.colorScheme.surface,
    edge: Color = Hermob.colors.line,
    content: @Composable ColumnScope.() -> Unit,
) {
    Chunky(onClick, modifier, face = face, edge = edge, outlined = true, shape = Hermob.CardShape) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { Column(content = content) }
    }
}

/** A coloured tile with a letter or an icon. The colour is picked from the name, so it is stable. */
@Composable
internal fun Tile(name: String, modifier: Modifier = Modifier, icon: ImageVector? = null, size: Dp = 48.dp, color: Color? = null) {
    val tiles = Hermob.colors.tiles
    val fill = color ?: tiles[(name.hashCode() and Int.MAX_VALUE) % tiles.size]
    Box(modifier.size(size).clip(RoundedCornerShape(size / 3.2f)).background(fill), contentAlignment = Alignment.Center) {
        if (icon != null) {
            androidx.compose.material3.Icon(icon, null, tint = Color.White, modifier = Modifier.size(size * 0.5f))
        } else {
            Text(
                name.trim().take(1).uppercase().ifEmpty { "?" },
                color = Color.White, fontFamily = Nunito, fontWeight = FontWeight.ExtraBold, fontSize = (size.value * 0.44f).sp,
            )
        }
    }
}

/** Small rounded label. */
@Composable
internal fun Pill(text: String, modifier: Modifier = Modifier, fill: Color = MaterialTheme.colorScheme.surfaceContainer, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(50)).background(fill).padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

@Composable
internal fun Dot(color: Color, modifier: Modifier = Modifier, size: Dp = 9.dp) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/** A heading for a group of settings or rows. */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = Hermob.colors.muted, modifier = modifier.offset(x = 2.dp))
}

/** Text fields share the outline of the cards, and turn to the brand colour when focused. */
@Composable
internal fun fieldColors() = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
    unfocusedBorderColor = Hermob.colors.line,
    focusedBorderColor = Hermob.colors.brand,
    cursorColor = Hermob.colors.brand,
    unfocusedPlaceholderColor = Hermob.colors.muted,
    focusedPlaceholderColor = Hermob.colors.muted,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    focusedContainerColor = MaterialTheme.colorScheme.surface,
)
