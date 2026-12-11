package com.photobooth.feature.admin

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.photobooth.data.db.entity.EventLayoutConfigEntity
import com.photobooth.domain.model.LayoutType
import com.photobooth.feature.app.EventWorkBanner
import com.photobooth.feature.app.eventOrigin
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

typealias PreviewRenderer = suspend (EventLayoutConfigEntity, Int, Boolean) -> Bitmap

/**
 * The collages of the running event, as imported from photobooth.transat.dev: a preview of each, whether guests are
 * offered it, and the update that brings the site's changes. Collages are designed and edited on the site only.
 */
@Composable
fun LayoutsTab(state: AdminUiState, onIntent: (AdminIntent) -> Unit, render: PreviewRenderer) {
    var zoomed by remember { mutableStateOf<LayoutType?>(null) }
    val event = state.activeEvent
    val imported = event?.remoteCode != null
    // An event imported with its code offers only its collages; an older event its built-in layouts.
    val shown = if (imported) state.layouts.filter { it.layoutType.isCustom } else state.layouts

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 320.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(event?.let { "Collages de « ${it.name} »" } ?: "Collages", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            when {
                                event == null -> "Aucun évènement en cours : choisis-en un ou importe-le dans l'onglet Évènements."
                                imported -> "Les collages se créent et se modifient sur photobooth.transat.dev. " +
                                    "« Mettre à jour » récupère les collages ajoutés, modifiés ou retirés sur le site."
                                else -> "Cet évènement n'a pas été importé depuis photobooth.transat.dev : il propose les mises en page " +
                                    "intégrées ci-dessous. Pour utiliser des collages, importe l'évènement du site avec son code."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (event != null) {
                            Text(eventOrigin(event), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            state.eventWork.errors[event.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                    if (event != null && imported) {
                        PrimaryAction(if (state.eventWork.runningEventId == event.id) "Mise à jour…" else "Mettre à jour", enabled = !state.eventWork.busy) {
                            onIntent(AdminIntent.RefreshEvent(event.id))
                        }
                    }
                }
                EventWorkBanner(state.eventWork, onDismiss = { onIntent(AdminIntent.DismissEventNotice) })
                if (event != null && shown.isNotEmpty() && shown.none { it.isEnabled }) {
                    Text(
                        "Aucun collage activé : les invités n'auront rien à choisir. Active au moins un collage.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (event != null && imported && shown.isEmpty()) {
                    Text(
                        "Cet évènement n'a aucun collage sur la tablette. Ajoute des collages à l'évènement sur photobooth.transat.dev, puis touche « Mettre à jour ».",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
        items(shown, key = { it.layoutType.name }) { cfg ->
            CollageCard(cfg, render, onToggle = { onIntent(AdminIntent.ToggleLayout(cfg.layoutType, it)) }, onZoom = { zoomed = cfg.layoutType })
        }
    }

    shown.firstOrNull { it.layoutType == zoomed }?.let { cfg -> PreviewDialog(cfg, render, onClose = { zoomed = null }) }
}

@Composable
private fun CollageCard(cfg: EventLayoutConfigEntity, render: PreviewRenderer, onToggle: (Boolean) -> Unit, onZoom: () -> Unit) {
    val density = LocalDensity.current.density
    val ratio = cfg.canvasWidthPx.toFloat() / cfg.canvasHeightPx
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(cfg.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${cfg.photoCount} photo${if (cfg.photoCount > 1) "s" else ""}" + (cfg.design?.let { " · version ${it.revision}" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(if (cfg.isEnabled) "Proposé" else "Masqué", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 8.dp))
                Switch(checked = cfg.isEnabled, onCheckedChange = onToggle)
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                LayoutPreview(
                    config = cfg,
                    renderWidthPx = (240 * density * ratio).roundToInt(),
                    showGuides = false,
                    render = render,
                    modifier = Modifier.height(240.dp).aspectRatio(ratio).clickable(onClick = onZoom),
                )
            }
        }
    }
}

@Composable
private fun PreviewDialog(cfg: EventLayoutConfigEntity, render: PreviewRenderer, onClose: () -> Unit) {
    val ratio = cfg.canvasWidthPx.toFloat() / cfg.canvasHeightPx
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(0.92f), shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(cfg.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("Fermer") }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    LayoutPreview(
                        config = cfg,
                        renderWidthPx = if (ratio < 1f) 900 else 1200,
                        showGuides = false,
                        render = render,
                        modifier = Modifier.aspectRatio(ratio),
                    )
                }
                Text(
                    "Aperçu avec des photos d'exemple, tel qu'il sera imprimé.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Composite preview (dummy photos + background + artwork), re-rendered off the main thread whenever [config] changes. */
@Composable
fun LayoutPreview(
    config: EventLayoutConfigEntity,
    renderWidthPx: Int,
    showGuides: Boolean,
    render: PreviewRenderer,
    modifier: Modifier = Modifier,
) {
    val bitmap by produceState<Bitmap?>(null, config, renderWidthPx, showGuides) {
        delay(60)
        value = render(config, renderWidthPx, showGuides)
    }
    Box(modifier.background(Color(0xFF2B2B2B)), contentAlignment = Alignment.Center) {
        val b = bitmap
        if (b != null) Image(b.asImageBitmap(), contentDescription = "Aperçu de ${config.title}", modifier = Modifier.fillMaxSize())
        else CircularProgressIndicator(Modifier.size(28.dp))
    }
}
