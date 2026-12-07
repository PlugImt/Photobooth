package com.photobooth.feature.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.photobooth.core.EventDates
import com.photobooth.data.db.entity.EventEntity
import com.photobooth.feature.admin.EventCreatorDialog
import com.photobooth.share.EventSyncState

/** First screen of every launch: confirm the running event, switch to another one or start a new one. */
@Composable
fun EventPickerScreen(
    events: List<EventEntity>,
    onPick: (String) -> Unit,
    onCreate: (String, Long) -> Unit,
    onSettings: () -> Unit,
    sync: EventSyncState = EventSyncState.Idle,
    onSync: () -> Unit = {},
    import: CodeImportState = CodeImportState(),
    onImport: () -> Unit = {},
    onImportCode: (String) -> Unit = {},
    onDismissImport: () -> Unit = {},
) {
    var creating by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(40.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Choisir l'évènement", style = MaterialTheme.typography.displaySmall)
                Text(
                    "Les cadres et réglages sont propres à chaque évènement.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = onSync,
                enabled = sync != EventSyncState.Running && sync != EventSyncState.NotConfigured,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            ) { Text(if (sync == EventSyncState.Running) "Synchronisation…" else "Synchroniser") }
            OutlinedButton(
                onClick = onSettings,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            ) { Text("Réglages de l'application") }
            OutlinedButton(
                onClick = onImport,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            ) { Text("Importer avec un code") }
            Button(onClick = { creating = true }) { Text("Nouvel évènement") }
        }
        import.done?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary) }
        syncMessage(sync)?.let { (text, isError) ->
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(events, key = { it.id }) { event -> EventRow(event, onClick = { onPick(event.id) }) }
        }
        Text(
            "Un autre évènement que celui en cours, ou un nouvel évènement, demande le code PIN.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (creating) EventCreatorDialog(onCreate = { name, date -> creating = false; onCreate(name, date) }, onDismiss = { creating = false })
    if (import.dialogVisible) ImportCodeDialog(import, onSubmit = onImportCode, onDismiss = onDismissImport)
}

/** The code of an event prepared on photobooth.transat.dev: 6 letters and digits, shown "ABC DEF" on the site. */
@Composable
private fun ImportCodeDialog(state: CodeImportState, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    val clean = code.uppercase().filter { it.isLetterOrDigit() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Importer un évènement") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    "Tape le code affiché sur photobooth.transat.dev, dans la page de l'évènement. L'évènement arrive avec " +
                        "ses réglages et tous ses collages, puis se tient à jour tout seul.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { v -> code = v.uppercase().filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.take(7) },
                    label = { Text("Code de l'évènement") },
                    placeholder = { Text("ABC DEF") },
                    singleLine = true,
                    enabled = !state.running,
                    isError = state.error != null,
                    textStyle = MaterialTheme.typography.headlineMedium.copy(letterSpacing = 6.sp, fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (clean.length == 6) onSubmit(clean) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (state.running) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Téléchargement de l'évènement et de ses collages…", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { Button(onClick = { onSubmit(clean) }, enabled = clean.length == 6 && !state.running) { Text("Importer") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !state.running) { Text("Annuler") } },
    )
}

/** One line about the last sync with the Transat admin panel, and whether it is a problem. */
private fun syncMessage(sync: EventSyncState): Pair<String, Boolean>? = when (sync) {
    EventSyncState.Idle -> null
    EventSyncState.Running -> "Récupération des évènements préparés dans le panel Transat…" to false
    EventSyncState.NotConfigured -> "Serveur Transat non configuré : seuls les évènements créés sur la tablette sont proposés." to false
    is EventSyncState.Failed -> sync.message to true
    is EventSyncState.Done -> (
        sync.warning?.let { "Synchronisé, avec un problème : $it" }
            ?: "Synchronisé à ${EventDates.formatTime(sync.atMillis)} : ${sync.events} évènement${if (sync.events > 1) "s" else ""} du panel Transat."
        ) to (sync.warning != null)
}

@Composable
private fun EventRow(event: EventEntity, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (event.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(event.name, style = MaterialTheme.typography.headlineSmall)
                    if (event.eventDate == EventDates.todayUtc()) AssistChip(onClick = onClick, label = { Text("Aujourd'hui") })
                    when {
                        event.remoteCode != null -> AssistChip(onClick = onClick, label = { Text("Studio · ${event.remoteCode.take(3)} ${event.remoteCode.drop(3)}") })
                        event.remoteId != null -> AssistChip(onClick = onClick, label = { Text("Panel Transat") })
                    }
                }
                Text(
                    EventDates.format(event.eventDate.takeIf { it > 0 } ?: event.createdAt, "EEEE d MMMM yyyy"),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (event.isActive) {
                AssistChip(onClick = onClick, label = { Text("En cours") })
                Button(onClick = onClick) { Text("Continuer") }
            }
        }
    }
}
