package com.photobooth.feature.admin

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.photobooth.core.DiagnosticLog
import com.photobooth.kiosk.KioskManager

/**
 * What the kiosk lockdown really achieves on this tablet, and the way out (this screen is behind the admin PIN):
 * leaving kiosk mode restores every setting; removing the device owner makes it an ordinary tablet again.
 */
@Composable
fun KioskLockdownSection(kioskEnabled: Boolean, onSetKiosk: (Boolean) -> Unit) {
    val context = LocalContext.current
    val kiosk = remember { KioskManager.from(context) }
    val status by kiosk.status.collectAsStateWithLifecycle()
    var confirmRemove by remember { mutableStateOf(false) }
    LaunchedEffect(kioskEnabled) { kiosk.refresh(context.findActivity()) }

    Text("Verrouillage du kiosque", style = MaterialTheme.typography.titleMedium)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        status.checks.forEach { c ->
            Text(
                "${if (c.ok) "✓" else "✗"} ${c.label} — ${c.detail}",
                style = MaterialTheme.typography.bodyMedium,
                color = if (c.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { kiosk.refresh(context.findActivity()) }) { Text("Actualiser") }
        if (kioskEnabled) {
            OutlinedButton(onClick = { onSetKiosk(false) }) { Text("Quitter le kiosque et restaurer les réglages") }
        } else {
            OutlinedButton(onClick = { onSetKiosk(true) }) { Text("Activer le kiosque") }
        }
        if (status.deviceOwner) {
            OutlinedButton(onClick = { confirmRemove = true }) { Text("Retirer le propriétaire de l'appareil") }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Retirer le propriétaire de l'appareil ?") },
            text = {
                Text(
                    "Le kiosque est quitté, les réglages restaurés et l'app n'administre plus la tablette. " +
                        "Pour le remettre, il faudra un ordinateur (adb) et une tablette sans compte.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    kiosk.removeDeviceOwner(context.findActivity())
                    onSetKiosk(false)
                }) { Text("Retirer") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Annuler") } },
        )
    }
}

/** Last lines of the hardware journal (camera found/lost, connection failures with their diagnosis). */
@Composable
fun HardwareJournalCard() {
    var lines by remember { mutableStateOf(emptyList<String>()) }
    var shown by remember { mutableStateOf(false) }
    SectionCard("Journal matériel (appareil photo, USB)") {
        Text(
            "Gardé sur la tablette entre les événements : utile pour comprendre une panne d'appareil photo après coup.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = {
            lines = DiagnosticLog.tail(150).reversed()
            shown = true
        }) { Text(if (shown) "Recharger" else "Afficher") }
        if (shown) {
            Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (lines.isEmpty()) Text("Journal vide.")
                lines.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
