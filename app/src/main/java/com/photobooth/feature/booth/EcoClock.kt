package com.photobooth.feature.booth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.delay

/**
 * False while the booth sleeps (welcome screen untouched for a while): decorative animations then stop completely,
 * so the app renders no frame at all until someone touches the screen.
 */
val LocalAnimationsRunning = compositionLocalOf { true }

/**
 * Time source for decorative loops, ticking [fps] times a second instead of at the display rate (60-144 Hz):
 * slow drifts and pulses look the same at 8-24 fps and the GPU/CPU stay mostly idle. Read the value inside a draw or
 * graphicsLayer lambda so a tick only redraws, never recomposes.
 *
 * Inside the booth every animation shares the one clock of [ProvideBoothClock], so they all advance on the same frame
 * (separate clocks would each trigger their own frames).
 */
@Composable
fun rememberAnimationClock(@Suppress("UNUSED_PARAMETER") fps: Int): State<Long> =
    LocalBoothClock.current ?: rememberTicker(BOOTH_ANIMATION_FPS)

private val LocalBoothClock = compositionLocalOf<State<Long>?> { null }

/** One shared animation clock for [content]. */
@Composable
fun ProvideBoothClock(content: @Composable () -> Unit) {
    val clock = rememberTicker(BOOTH_ANIMATION_FPS)
    CompositionLocalProvider(LocalBoothClock provides clock, content = content)
}

@Composable
private fun rememberTicker(fps: Int): State<Long> {
    val running = LocalAnimationsRunning.current
    val time = remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(running, fps) {
        if (!running) return@LaunchedEffect
        val frameMs = 1_000L / fps
        while (true) {
            delay(frameMs - FRAME_SLACK_MS)
            // Written from a frame callback so the change lands in that very frame (a write between frames costs two).
            withFrameMillis { time.longValue = SystemClock.uptimeMillis() }
        }
    }
    return time
}

/** 0..1..0 over [periodMs] (a reversing linear loop). */
fun pingPong(timeMs: Long, periodMs: Int): Float {
    val p = (timeMs % (2L * periodMs)).toFloat() / periodMs
    return if (p <= 1f) p else 2f - p
}

/** 0..1 sawtooth over [periodMs]. */
fun sawtooth(timeMs: Long, periodMs: Int): Float = (timeMs % periodMs).toFloat() / periodMs

/** Lowers the backlight while [dim] (the window's own brightness; the system setting is left untouched). */
@Composable
fun DimScreen(dim: Boolean, level: Float = ECO_BRIGHTNESS) {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(dim) {
        val window = activity.window
        window.attributes = window.attributes.apply {
            screenBrightness = if (dim) level else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        onDispose {
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Welcome screen untouched this long: animations stop and the backlight dims. */
const val ECO_AFTER_MS = 60_000L
const val ECO_BRIGHTNESS = 0.04f
/** Decorative animations (ambient glow, pulses, Ken Burns) all tick at this rate. */
const val BOOTH_ANIMATION_FPS = 20
private const val FRAME_SLACK_MS = 8L
