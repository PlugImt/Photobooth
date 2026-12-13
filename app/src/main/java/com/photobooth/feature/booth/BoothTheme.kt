package com.photobooth.feature.booth

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * The booth's one look, the Transat app's dark theme: warm near-black surfaces and Transat's three colours: orange
 * for the main action of each screen, blue for the secondary ones and beige for text and headlines. Nothing is pure
 * white, so the screen stays easy on the eyes in a dark room.
 */
object BoothColors {
    val Background = Color(0xFF070402)
    val Surface = Color(0xFF1E1515)
    val SurfaceHigh = Color(0xFF2A1F1D)
    val Outline = Color(0x1FFFE6CC)
    val OnDark = Color(0xFFFFE6CC)
    val Muted = Color(0xFFA1A1AA)
    /** Transat orange. */
    val Accent = Color(0xFFEC7F32)
    /** Transat blue: secondary actions and half of the background glows. */
    val Blue = Color(0xFF0049A8)
    /** Transat beige, as on the app's dark theme. */
    val Beige = Color(0xFFFFE6CC)
    val AccentAlt = Blue
    val OnAccent = Color(0xFFFFFFFF)
    val Keep = Color(0xFF3DD68C)
    val Retake = Color(0xFFFF6B6B)
    /** Paper of the QR code: light enough to scan, dimmer than white. */
    val Paper = Color(0xFFFFF1E2)

    /** Plain Transat orange: buttons are flat, no gradient. */
    val AccentBrush: Brush get() = SolidColor(Accent)
}

/** Material colours for the whole app (admin panel included), matching the booth. */
val BoothColorScheme = darkColorScheme(
    primary = BoothColors.Accent,
    onPrimary = BoothColors.OnAccent,
    // Selected / active surfaces (current event, selected tab) are Transat blue, so orange stays for actions.
    primaryContainer = Color(0xFF0D2E5C),
    onPrimaryContainer = BoothColors.Beige,
    secondary = BoothColors.Blue,
    onSecondary = BoothColors.OnAccent,
    secondaryContainer = Color(0xFF0D2E5C),
    onSecondaryContainer = BoothColors.Beige,
    tertiary = BoothColors.Beige,
    onTertiary = BoothColors.Background,
    background = BoothColors.Background,
    onBackground = BoothColors.OnDark,
    surface = BoothColors.Background,
    onSurface = BoothColors.OnDark,
    surfaceVariant = BoothColors.SurfaceHigh,
    onSurfaceVariant = BoothColors.Muted,
    surfaceContainerLowest = BoothColors.Background,
    surfaceContainerLow = Color(0xFF140D0C),
    surfaceContainer = BoothColors.Surface,
    surfaceContainerHigh = BoothColors.SurfaceHigh,
    surfaceContainerHighest = Color(0xFF332623),
    outline = Color(0xFF403D3D),
    outlineVariant = Color(0xFF2E2826),
    error = BoothColors.Retake,
)

@Composable
fun BoothTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = BoothColorScheme, content = content)

/** Slow drifting glows behind every guest screen: enough life to feel dynamic, never bright. */
@Composable
fun AmbientBackdrop(modifier: Modifier = Modifier) {
    // A 19 s drift needs no more than 8 frames a second (it used to redraw the whole screen at the display rate).
    val clock = rememberAnimationClock(fps = 8)
    Canvas(modifier.background(BoothColors.Background)) {
        val t = clock.value
        val a = pingPong(t, 19_000)
        val b = pingPong(t, 27_000)
        val r = size.maxDimension * 0.62f
        drawRect(
            Brush.radialGradient(
                listOf(BoothColors.Accent.copy(alpha = 0.26f), Color.Transparent),
                center = Offset(size.width * (0.05f + 0.5f * a), size.height * (0.1f + 0.25f * b)), radius = r,
            ),
        )
        drawRect(
            Brush.radialGradient(
                listOf(BoothColors.AccentAlt.copy(alpha = 0.18f), Color.Transparent),
                center = Offset(size.width * (0.95f - 0.5f * b), size.height * (0.95f - 0.3f * a)), radius = r,
            ),
        )
    }
}

/** Shrinks slightly while pressed and springs back: the tactile answer of every booth control. */
fun Modifier.pressable(
    enabled: Boolean = true,
    role: Role = Role.Button,
    pressedScale: Float = 0.94f,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed && enabled) pressedScale else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "press",
    )
    graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/** Fades and rises into place [delayMs] after entering the composition; used to stagger a screen's content. */
fun Modifier.enter(delayMs: Int = 0, rise: Dp = 28.dp): Modifier = composed {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(delayMs.toLong())
        shown = true
    }
    val p by animateFloatAsState(if (shown) 1f else 0f, tween(520, easing = FastOutSlowInEasing), label = "enter")
    graphicsLayer {
        alpha = p
        translationY = (1f - p) * rise.toPx()
    }
}

/** Translucent panel with a hairline border. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(32.dp), color: Color = BoothColors.Surface.copy(alpha = 0.82f)): Modifier =
    clip(shape).background(color).border(1.dp, BoothColors.Outline, shape)

enum class BoothButtonStyle { PRIMARY, GLASS, DANGER }

/** Pill button readable from arm's length. PRIMARY is Transat orange; GLASS, the secondary, Transat blue. */
@Composable
fun BoothButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: BoothButtonStyle = BoothButtonStyle.PRIMARY,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    fontSize: Int = 30,
    minHeight: Dp = 92.dp,
    horizontalPadding: Dp = 48.dp,
) {
    val shape = RoundedCornerShape(50)
    val content = BoothColors.OnAccent
    Row(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .pressable(enabled, onClick = onClick)
            .defaultMinSize(minHeight = minHeight)
            .then(
                when (style) {
                    BoothButtonStyle.PRIMARY -> Modifier.clip(shape).background(BoothColors.AccentBrush)
                    BoothButtonStyle.DANGER -> Modifier.clip(shape).background(BoothColors.Retake.copy(alpha = 0.9f))
                    BoothButtonStyle.GLASS -> Modifier.clip(shape).background(BoothColors.Blue)
                },
            )
            .padding(horizontal = horizontalPadding, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size((fontSize * 1.3f).dp), tint = content)
        Text(text, color = content, fontSize = fontSize.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp, maxLines = 1)
    }
}

/** Round icon action. */
@Composable
fun CircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    container: Color = BoothColors.Accent,
    tint: Color = BoothColors.Background,
    outlined: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 64.dp,
    iconSize: Dp = 36.dp,
) {
    Box(
        modifier.size(size).graphicsLayer { alpha = if (enabled) 1f else 0.35f }.pressable(enabled, onClick = onClick)
            .then(if (outlined) Modifier.glass(CircleShape, container) else Modifier.clip(CircleShape).background(container)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, Modifier.size(iconSize), tint = tint)
    }
}
