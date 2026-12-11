package com.photobooth.feature.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photobooth.core.EventDates
import com.photobooth.data.db.entity.EventEntity
import com.photobooth.share.DeletionCheck
import com.photobooth.share.EventManager
import com.photobooth.share.EventManagerState

/** The code of an event prepared on photobooth.transat.dev: 6 letters and digits, shown "ABC DEF" on the site. */
@Composable
fun ImportCodeDialog(state: CodeImportState, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    val clean = code.uppercase().filter { it.isLetterOrDigit() }
    AlertDialog(
        onDismissRequest = { if (!state.running) onDismiss() },
        title = { Text("Importer un évènement") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    "Tape le code affiché sur photobooth.transat.dev, dans la page de l'évènement. L'évènement arrive avec " +
                        "ses réglages et tous ses collages ; « Mettre à jour » reprend ensuite les modifications faites sur le site.",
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
                    keyboardActions = KeyboardActions(onGo = { if (clean.length == 6 && !state.running) onSubmit(clean) }),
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

/**
 * Confirms deleting an event from the tablet. Pending prints or uploads block it; the guests' photos stay on the
 * tablet unless the operator ticks the box.
 */
@Composable
fun DeleteEventDialog(check: DeletionCheck, onConfirm: (deleteGuestFiles: Boolean) -> Unit, onDismiss: () -> Unit) {
    var deleteFiles by remember(check.eventId) { mutableStateOf(false) }
    val blocker = check.blocker
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (blocker != null) "Suppression impossible pour l'instant" else "Supprimer « ${check.eventName} » ?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (blocker != null) {
                    Text(blocker, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    return@Column
                }
                Text(
                    "L'évènement et ses collages sont retirés de la tablette. Il reste sur photobooth.transat.dev : " +
                        "tu pourras le réimporter avec son code.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (check.isActive) Text("C'est l'évènement en cours : la borne reviendra à l'écran d'accueil.", style = MaterialTheme.typography.bodyMedium)
                if (check.guestFiles > 0) {
                    Text(
                        "${check.guestFiles} photo${if (check.guestFiles > 1) "s" else ""} et impression${if (check.guestFiles > 1) "s" else ""} " +
                            "des invités sont sur la tablette. Elles sont gardées, sauf si tu coches la case.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = deleteFiles, onCheckedChange = { deleteFiles = it })
                        Text("Supprimer aussi les photos des invités (définitif)", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            if (blocker == null) {
                Button(
                    onClick = { onConfirm(deleteFiles) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text("Supprimer") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (blocker != null) "Fermer" else "Annuler") } },
    )
}

/** What is running, or how the last import/update/deletion went. */
@Composable
fun EventWorkBanner(work: EventManagerState, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val running = work.running
    val notice = work.notice
    if (running == null && notice == null) return
    val error = running == null && notice?.isError == true
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (running != null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(
            running ?: notice!!.text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
        )
        if (running == null) TextButton(onClick = onDismiss) { Text("OK") }
    }
}

/** Where an event comes from and when it was last updated, for the event lists. */
fun eventOrigin(event: EventEntity): String = when {
    event.remoteCode != null -> "Code ${EventManager.pretty(event.remoteCode)} · " +
        (event.lastSyncedAt?.let { "mis à jour ${EventDates.formatMoment(it)}" } ?: "jamais mis à jour")
    event.remoteId != null -> "Ancien évènement du panel Transat : il ne peut pas être mis à jour"
    else -> "Créé sur la tablette : il ne peut pas être mis à jour"
}
