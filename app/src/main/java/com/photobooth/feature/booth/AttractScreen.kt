package com.photobooth.feature.booth

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.io.File

/** Welcome screen: the event's name over its recent photos (or the ambient glow), and one thing to do. */
@Composable
fun AttractScreen(state: BoothUiState, onStart: () -> Unit) {
    val clock = rememberAnimationClock(fps = 20)

    Box(
        Modifier.fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onStart),
    ) {
        if (state.slideshowEnabled && state.slideshow.isNotEmpty()) {
            KenBurnsSlideshow(state.slideshow)
            // Photos stay a backdrop: darkened overall, and more where the text sits.
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(
                            BoothColors.Background.copy(alpha = 0.9f), BoothColors.Background.copy(alpha = 0.68f),
                            BoothColors.Background.copy(alpha = 0.92f),
                        ),
                    ),
                ),
            )
        }
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(56.dp)) {
            val titleSp = (minOf(maxHeight.value * 0.13f, maxWidth.value * 0.085f)).coerceIn(40f, 120f)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
                // Empty top slot: keeps the event name centred between the edge and the start button.
                Spacer(Modifier.height(1.dp))
                Text(
                    state.event?.name ?: "Photobooth", Modifier.enter(120),
                    color = BoothColors.OnDark, fontSize = titleSp.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center,
                    lineHeight = (titleSp * 1.05f).sp, letterSpacing = (-1.5).sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Column(Modifier.enter(260), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    state.cameraNotice?.let {
                        // For the operator: what to do so the photo camera is used instead of the tablet's.
                        Text(
                            "Appareil photo : $it", Modifier.glass(RoundedCornerShape(24.dp), BoothColors.Retake.copy(alpha = 0.16f))
                                .padding(horizontal = 24.dp, vertical = 12.dp),
                            color = BoothColors.OnDark, fontSize = 18.sp, textAlign = TextAlign.Center,
                        )
                    }
                    state.message?.let {
                        Text(
                            it, Modifier.glass(RoundedCornerShape(50), BoothColors.Retake.copy(alpha = 0.16f)).padding(horizontal = 28.dp, vertical = 12.dp),
                            color = BoothColors.Retake, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                        )
                    }
                    Box(Modifier.padding(40.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.pulseOutline().graphicsLayer {
                                val scale = 1f + 0.04f * FastOutSlowInEasing.transform(pingPong(clock.value, 1_800))
                                scaleX = scale
                                scaleY = scale
                            }
                                .clip(CircleShape).background(BoothColors.AccentBrush).padding(horizontal = 72.dp, vertical = 30.dp),
                        ) {
                            Text("Touchez pour commencer", color = BoothColors.OnAccent, fontSize = (titleSp * 0.34f).coerceAtLeast(26f).sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Slow zoom-and-pan on each recent photo, cross-faded to the next one. Everything (slide change, fade, drift) is
 * derived from the booth's shared low-rate clock, so the slideshow never asks for 60 fps frames and stops dead
 * while the booth sleeps.
 */
@Composable
private fun KenBurnsSlideshow(files: List<File>) {
    val clock = rememberAnimationClock(fps = 20)
    val startedAt = remember(files) { android.os.SystemClock.uptimeMillis() }
    val index by remember(files) { derivedStateOf { if (files.size > 1) ((clock.value - startedAt) / SLIDE_MS).toInt() else 0 } }
    Box(Modifier.fillMaxSize()) {
        // Previous photo under the current one while it fades in.
        if (index > 0) KenBurnsImage(files[(index - 1) % files.size], seed = index - 1, slideStart = startedAt + (index - 1) * SLIDE_MS, clock = clock, fadeFrom = null)
        KenBurnsImage(files[index % files.size], seed = index, slideStart = startedAt + index * SLIDE_MS, clock = clock, fadeFrom = if (index > 0) startedAt + index * SLIDE_MS else null)
    }
}

@Composable
private fun KenBurnsImage(file: File, seed: Int, slideStart: Long, clock: State<Long>, fadeFrom: Long?) {
    val direction = if (seed % 2 == 0) 1f else -1f
    key(seed) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current).data(file).size(1800).crossfade(false).build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                val t = clock.value
                val progress = ((t - slideStart).toFloat() / (SLIDE_MS + FADE_MS)).coerceIn(0f, 1f)
                val s = 1.04f + 0.16f * progress
                scaleX = s
                scaleY = s
                translationX = direction * size.width * 0.04f * (progress - 0.5f)
                translationY = -size.height * 0.03f * (progress - 0.5f)
                alpha = if (fadeFrom == null) 1f else ((t - fadeFrom).toFloat() / FADE_MS).coerceIn(0f, 1f)
            },
        )
    }
}

private const val FADE_MS = 1_400L
private const val SLIDE_MS = 6_500L
