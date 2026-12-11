package com.photobooth.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import com.photobooth.core.EventDates
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.photobooth.domain.model.PhotoAspect
import com.photobooth.feature.app.EventWorkBanner
import com.photobooth.feature.app.eventOrigin

@Composable
fun EventsTab(state: AdminUiState, onIntent: (AdminIntent) -> Unit) {
    val work = state.eventWork
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Évènements", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Prépare les évènements sur photobooth.transat.dev, puis importe-les ici avec leur code.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.events.any { it.event.remoteCode != null }) {
                    OutlinedButton(onClick = { onIntent(AdminIntent.RefreshAll) }, enabled = !work.busy) { Text("Tout mettre à jour") }
                }
                PrimaryAction("Importer un évènement", enabled = !work.busy) { onIntent(AdminIntent.OpenImport) }
            }
        }
        item { EventWorkBanner(work, onDismiss = { onIntent(AdminIntent.DismissEventNotice) }) }
        if (state.events.isEmpty()) {
            item { Text("Aucun évènement sur la tablette.", style = MaterialTheme.typography.bodyLarge) }
        }
        items(state.events, key = { it.event.id }) { row ->
            EventCard(
                row,
                error = work.errors[row.event.id],
                busy = work.busy,
                updating = work.runningEventId == row.event.id,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
fun ActiveEventSettings(event: com.photobooth.data.db.entity.EventEntity, onIntent: (AdminIntent) -> Unit) {
    SectionCard("General") {
        Stepper("Countdown", event.countdownSeconds, 1..15, unit = " s", onChange = { v -> onIntent(AdminIntent.UpdateActiveEvent { it.copy(countdownSeconds = v) }) })
        Stepper("Max prints per session", event.maxPrintsPerSession, 1..20, onChange = { v -> onIntent(AdminIntent.UpdateActiveEvent { it.copy(maxPrintsPerSession = v) }) })
        SwitchRow("Allow retakes", checked = event.allowRetakes) { v -> onIntent(AdminIntent.UpdateActiveEvent { it.copy(allowRetakes = v) }) }
        SwitchRow("Welcome-screen slideshow", "Ken Burns slideshow of this event's recent photos behind the welcome screen.", event.attractSlideshow) { v ->
            onIntent(AdminIntent.UpdateActiveEvent { it.copy(attractSlideshow = v) })
        }
        SwitchRow("Online gallery & QR code", "Uploads photos to the gallery server and shows a download QR code (server set in Hardware & app).", event.enableDigitalQRShare) { v ->
            onIntent(AdminIntent.UpdateActiveEvent { it.copy(enableDigitalQRShare = v) })
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Photo ratio", style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhotoAspect.entries.forEach { a ->
                    FilterChip(selected = event.photoAspect == a, onClick = { onIntent(AdminIntent.SetPhotoAspect(a)) }, label = { Text(a.label) })
                }
            }
            Text(
                "Match your camera so photos are never cropped: tablet camera 4:3, Canon in photo mode 3:2, USB webcam mode / HDMI 16:9. " +
                    "Changing it rebuilds every layout's slots, so frames must be checked again.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EventCard(row: EventRow, error: String?, busy: Boolean, updating: Boolean, onIntent: (AdminIntent) -> Unit) {
    val event = row.event
    val active = event.isActive
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(event.name, style = MaterialTheme.typography.titleLarge)
                    if (active) AssistChip(onClick = {}, label = { Text("EN COURS") })
                }
                Text(
                    "${EventDates.format(event.eventDate.takeIf { it > 0 } ?: event.createdAt)}  |  " +
                        "${row.photoCount} photos  |  ${row.printCount} impressions",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(if (updating) "Mise à jour…" else eventOrigin(event), style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                SelectionContainer { Text(row.folderPath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (event.remoteCode != null) {
                OutlinedButton(onClick = { onIntent(AdminIntent.RefreshEvent(event.id)) }, enabled = !busy) { Text("Mettre à jour") }
            }
            TextButton(
                onClick = { onIntent(AdminIntent.RequestDelete(event.id)) },
                enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Supprimer") }
            if (!active) PrimaryAction("Utiliser") { onIntent(AdminIntent.SwitchEvent(event.id)) }
        }
    }
}
