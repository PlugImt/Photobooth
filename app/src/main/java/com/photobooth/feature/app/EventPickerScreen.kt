package com.photobooth.feature.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.photobooth.core.EventDates
import com.photobooth.data.db.entity.EventEntity
import com.photobooth.share.EventManagerState

/**
 * Start screen: continue with the running event, switch to another one, import one with its code, update or delete
 * the events of the tablet. Everything but continuing with the running event asks the PIN once.
 */
@Composable
fun EventPickerScreen(
    events: List<EventEntity>,
    work: EventManagerState,
    import: CodeImportState,
    onIntent: (AppIntent) -> Unit,
) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(40.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Choisir l'évènement", style = MaterialTheme.typography.displaySmall)
                Text(
                    "Les évènements se préparent sur photobooth.transat.dev et s'importent ici avec leur code.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = { onIntent(AppIntent.RequestSettings) },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            ) { Text("Réglages de l'application") }
            if (events.any { it.remoteCode != null }) {
                OutlinedButton(
                    onClick = { onIntent(AppIntent.RefreshAll) },
                    enabled = !work.busy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                ) { Text("Tout mettre à jour") }
            }
            Button(onClick = { onIntent(AppIntent.RequestCodeImport) }, enabled = !work.busy) { Text("Importer un évènement") }
        }
        EventWorkBanner(work, onDismiss = { onIntent(AppIntent.DismissNotice) })
        if (events.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    "Aucun évènement sur la tablette.\nTouche « Importer un évènement » et tape le code affiché sur photobooth.transat.dev.",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(events, key = { it.id }) { event ->
                    EventRow(
                        event,
                        error = work.errors[event.id],
                        busy = work.busy,
                        updating = work.runningEventId == event.id,
                        onPick = { onIntent(AppIntent.PickEvent(event.id)) },
                        onRefresh = { onIntent(AppIntent.RefreshEvent(event.id)) },
                        onDelete = { onIntent(AppIntent.RequestDelete(event.id)) },
                    )
                }
            }
        }
        Text(
            "Choisir un autre évènement que celui en cours, importer ou supprimer demande le code PIN.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EventRow(
    event: EventEntity,
    error: String?,
    busy: Boolean,
    updating: Boolean,
    onPick: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onPick),
        colors = CardDefaults.cardColors(
            containerColor = if (event.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(event.name, style = MaterialTheme.typography.headlineSmall)
                    if (event.isActive) AssistChip(onClick = onPick, label = { Text("En cours") })
                    if (event.eventDate == EventDates.todayUtc()) AssistChip(onClick = onPick, label = { Text("Aujourd'hui") })
                }
                Text(EventDates.format(event.eventDate.takeIf { it > 0 } ?: event.createdAt, "EEEE d MMMM yyyy"), style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (updating) "Mise à jour…" else eventOrigin(event),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            if (event.remoteCode != null) OutlinedButton(onClick = onRefresh, enabled = !busy) { Text("Mettre à jour") }
            TextButton(onClick = onDelete, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("Supprimer")
            }
            Button(onClick = onPick, enabled = !updating) { Text(if (event.isActive) "Continuer" else "Choisir") }
        }
    }
}
