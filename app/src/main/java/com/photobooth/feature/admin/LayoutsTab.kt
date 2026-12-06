package com.photobooth.feature.admin

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.photobooth.data.db.entity.EventLayoutConfigEntity
import com.photobooth.domain.model.LayoutType
import com.photobooth.domain.layout.DefaultLayoutPresets
import com.photobooth.domain.model.Orientation
import com.photobooth.domain.model.PhotoAspect
import com.photobooth.domain.model.SlotAdjustment
import com.photobooth.feature.booth.frenchTitle
import com.photobooth.share.FrameLinkState
import com.photobooth.share.QrCodes
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

typealias PreviewRenderer = suspend (EventLayoutConfigEntity, Int, Boolean) -> Bitmap
typealias FrameSizeReader = suspend (String) -> Pair<Int, Int>?

@Composable
fun LayoutsTab(
    state: AdminUiState,
    frameLink: FrameLinkState,
    designImport: DesignImportState,
    onIntent: (AdminIntent) -> Unit,
    render: PreviewRenderer,
    frameSize: FrameSizeReader,
) {
    var selected by remember { mutableStateOf<LayoutType?>(null) }
    var importOpen by remember { mutableStateOf(false) }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 320.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Layouts & frames: ${state.activeEvent?.name ?: "no event"}", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Switch layouts on or off for this event and give each its own frame. Every layout fills one 10×15 cm sheet; frames belong to this event only: " +
                            (state.events.firstOrNull { it.event.id == state.activeEvent?.id }?.folderPath?.let { "$it/Frames" } ?: "the event's Frames folder") + ".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PrimaryAction("Importer un collage") {
                    onIntent(AdminIntent.DismissDesignImport)
                    importOpen = true
                }
                OutlinedButton(onClick = { onIntent(AdminIntent.OpenFrameLink) }) { Text("Receive frames by QR code") }
            }
        }
        items(state.layouts, key = { it.layoutType.name }) { cfg ->
            LayoutCard(cfg, onIntent, render, onConfigure = { selected = cfg.layoutType })
        }
    }

    if (importOpen) {
        DesignImportDialog(designImport, onIntent, onClose = { importOpen = false })
    }

    if (frameLink != FrameLinkState.Closed) {
        FrameLinkDialog(frameLink, state.activeEvent?.name.orEmpty(), onClose = { onIntent(AdminIntent.CloseFrameLink) })
    }

    val current = state.layouts.firstOrNull { it.layoutType == selected }
    if (current != null) {
        FrameConfiguratorDialog(current, onIntent, render, frameSize, onClose = { selected = null })
    }
}

private fun orientationLabel(o: Orientation) = if (o == Orientation.PORTRAIT) "Portrait 10×15" else "Landscape 15×10"

/** Orientation, canvas, slot shape and the share of the sheet kept free for logos. */
private fun layoutSummary(cfg: EventLayoutConfigEntity): String {
    val aspect = cfg.photoSlots.firstOrNull()?.aspectRatio ?: 1f
    val shape = if (aspect < 1.1f) "1:1" else PhotoAspect.entries.minBy { kotlin.math.abs(it.ratio - aspect) }.label
    val zone = (DefaultLayoutPresets.forType(cfg.layoutType).safeZoneFraction * 100).roundToInt()
    return "${orientationLabel(cfg.orientation)} | ${cfg.canvasWidthPx}×${cfg.canvasHeightPx}px | ${cfg.photoCount} photos ($shape) | logo zone $zone%"
}

@Composable
private fun LayoutCard(
    cfg: EventLayoutConfigEntity,
    onIntent: (AdminIntent) -> Unit,
    render: PreviewRenderer,
    onConfigure: () -> Unit,
) {
    val density = LocalDensity.current.density
    val ratio = cfg.canvasWidthPx.toFloat() / cfg.canvasHeightPx
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    cfg.design?.let { "Collage « ${it.name} »" } ?: cfg.layoutType.name,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.Switch(
                    checked = cfg.isEnabled,
                    onCheckedChange = { onIntent(AdminIntent.ToggleLayout(cfg.layoutType, it)) },
                )
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                LayoutPreview(
                    config = cfg,
                    renderWidthPx = (240 * density * ratio).roundToInt(),
                    showGuides = false,
                    render = render,
                    modifier = Modifier.height(240.dp).aspectRatio(ratio).clickable(onClick = onConfigure),
                )
            }
            val design = cfg.design
            if (design != null) {
                Text(
                    "photobooth.transat.dev · code ${design.code.take(3)} ${design.code.drop(3)} · ${cfg.photoCount} photo${if (cfg.photoCount > 1) "s" else ""} · version ${design.revision}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onIntent(AdminIntent.ImportDesign(design.code, exclusive = false)) }, modifier = Modifier.weight(1f)) {
                        Text("Mettre à jour")
                    }
                    OutlinedButton(onClick = onConfigure, modifier = Modifier.weight(1f)) { Text("Calibration") }
                    TextButton(onClick = { onIntent(AdminIntent.RemoveDesign(cfg.layoutType)) }) { Text("Retirer") }
                }
                return@Column
            }
            Text(layoutSummary(cfg), style = MaterialTheme.typography.bodySmall)
            Text(
                if (cfg.customFramePngPath != null) "Frame: ${File(cfg.customFramePngPath).name}" else "No custom frame",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (cfg.overlayPngPath != null) {
                Text("Overlay: ${File(cfg.overlayPngPath).name}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = onConfigure, modifier = Modifier.fillMaxWidth()) { Text("Frame, overlay & calibration") }
        }
    }
}

/** Composite preview (dummy photos + background + PNG frame), re-rendered off the main thread whenever [config] changes. */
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
        if (b != null) Image(b.asImageBitmap(), contentDescription = "${config.layoutType.name} preview", modifier = Modifier.fillMaxSize())
        else CircularProgressIndicator(Modifier.size(28.dp))
    }
}

private val BACKGROUND_SWATCHES = listOf("#FFFFFF", "#000000", "#F5E6D3", "#1E296E", "#FCE4EC", "#E8F5E9")

@Composable
fun FrameConfiguratorDialog(
    cfg: EventLayoutConfigEntity,
    onIntent: (AdminIntent) -> Unit,
    render: PreviewRenderer,
    frameSize: FrameSizeReader,
    onClose: () -> Unit,
) {
    var showGuides by remember { mutableStateOf(true) }
    var padding by remember(cfg.slotPaddingPx) { mutableIntStateOf(cfg.slotPaddingPx) }
    var offsetX by remember(cfg.slotOffsetXPx) { mutableIntStateOf(cfg.slotOffsetXPx) }
    var offsetY by remember(cfg.slotOffsetYPx) { mutableIntStateOf(cfg.slotOffsetYPx) }
    var selectedSlot by remember { mutableIntStateOf(0) }
    var slotDraft by remember(cfg.slotAdjustments, selectedSlot) { mutableStateOf(cfg.adjustmentOf(selectedSlot)) }
    val draft = cfg.copy(
        slotPaddingPx = padding,
        slotOffsetXPx = offsetX,
        slotOffsetYPx = offsetY,
        slotAdjustments = cfg.slotAdjustments.filter { it.slot != selectedSlot } + slotDraft,
    )
    val overlayPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) onIntent(AdminIntent.ImportOverlay(cfg.layoutType, uri))
    }
    val overlayDimensions by produceState<Pair<Int, Int>?>(null, cfg.overlayPngPath) {
        value = cfg.overlayPngPath?.let { frameSize(it) }
    }
    fun commitSlot(a: SlotAdjustment) {
        slotDraft = a
        onIntent(AdminIntent.SetSlotAdjustment(cfg.layoutType, a))
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) onIntent(AdminIntent.ImportFrame(cfg.layoutType, uri))
    }
    val frameDimensions by produceState<Pair<Int, Int>?>(null, cfg.customFramePngPath) {
        value = cfg.customFramePngPath?.let { frameSize(it) }
    }
    val ratio = cfg.canvasWidthPx.toFloat() / cfg.canvasHeightPx

    fun commit() = onIntent(AdminIntent.SetCalibration(cfg.layoutType, padding, offsetX, offsetY))

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(0.96f), shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp) {
            Row(Modifier.fillMaxSize().padding(24.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    val slots = draft.effectiveSlots()
                    Box(
                        Modifier.aspectRatio(ratio).pointerInput(slots) {
                            detectTapGestures { tap ->
                                val x = tap.x / size.width
                                val y = tap.y / size.height
                                // The smallest slot under the finger wins (overlapping mosaics).
                                slots.withIndex()
                                    .filter { (_, s) -> x in s.x..(s.x + s.width) && y in s.y..(s.y + s.height) }
                                    .minByOrNull { (_, s) -> s.width * s.height }
                                    ?.let { selectedSlot = it.index }
                            }
                        },
                    ) {
                        LayoutPreview(
                            config = draft,
                            renderWidthPx = if (ratio < 1f) 900 else 1200,
                            showGuides = showGuides,
                            render = render,
                            modifier = Modifier.fillMaxSize(),
                        )
                        slots.getOrNull(selectedSlot)?.let { s ->
                            Canvas(Modifier.fillMaxSize()) {
                                drawRect(
                                    color = Color(0xFFFFD60A),
                                    topLeft = Offset(s.x * size.width, s.y * size.height),
                                    size = Size(s.width * size.width, s.height * size.height),
                                    style = Stroke(width = 3.dp.toPx()),
                                )
                            }
                        }
                    }
                }
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(cfg.design?.let { "Collage « ${it.name} »" } ?: cfg.layoutType.name, style = MaterialTheme.typography.titleLarge)
                            Text(layoutSummary(cfg), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = onClose) { Text("Close") }
                    }
                    SwitchRow("Enabled for guests", checked = cfg.isEnabled) { onIntent(AdminIntent.ToggleLayout(cfg.layoutType, it)) }

                    // An imported collage brings its own background and artwork: only the calibration applies.
                    if (cfg.design == null) {
                        SectionCard("Custom frame") {
                            val path = cfg.customFramePngPath
                            Text(
                                "PNG drawn behind the photos, so photos always cover it. Stored in this event's Frames folder; never shared with other events. Keep logos inside the dashed logo zone of the test frame.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                if (path == null) "No frame: photos print on the background only."
                                else "${File(path).name}" + (frameDimensions?.let { " (${it.first}×${it.second})" } ?: ""),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            frameDimensions?.let { (w, h) ->
                                if (w != cfg.canvasWidthPx || h != cfg.canvasHeightPx) {
                                    Text(
                                        "Expected ${cfg.canvasWidthPx}×${cfg.canvasHeightPx}px; the frame will be stretched to fit.",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PrimaryAction("Pick PNG…") { picker.launch("image/png") }
                                OutlinedButton(onClick = { onIntent(AdminIntent.GenerateTestFrame(cfg.layoutType)) }) { Text("Generate test frame") }
                                if (path != null) TextButton(onClick = { onIntent(AdminIntent.RemoveFrame(cfg.layoutType)) }) { Text("Remove") }
                            }
                        }

                        SectionCard("Overlay") {
                            val path = cfg.overlayPngPath
                            Text(
                                "PNG drawn over the photos (stickers, borders cutting into them, logos on a photo). Its transparent areas let the photos show through. Same size as the frame: ${cfg.canvasWidthPx}×${cfg.canvasHeightPx}px.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                if (path == null) "No overlay." else "${File(path).name}" + (overlayDimensions?.let { " (${it.first}×${it.second})" } ?: ""),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            overlayDimensions?.let { (w, h) ->
                                if (w != cfg.canvasWidthPx || h != cfg.canvasHeightPx) {
                                    Text(
                                        "Expected ${cfg.canvasWidthPx}×${cfg.canvasHeightPx}px; the overlay will be stretched to fit.",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PrimaryAction("Pick PNG…") { overlayPicker.launch("image/png") }
                                if (path != null) TextButton(onClick = { onIntent(AdminIntent.RemoveOverlay(cfg.layoutType)) }) { Text("Remove") }
                            }
                        }
                    }

                    SectionCard("Slot calibration") {
                        SwitchRow("Show slot guides", "Pink outlines mark where photos land", showGuides) { showGuides = it }
                        CalibrationRow("Padding (inset)", padding, -40..120, { padding = it }, ::commit)
                        CalibrationRow("Shift X", offsetX, -120..120, { offsetX = it }, ::commit)
                        CalibrationRow("Shift Y", offsetY, -120..120, { offsetY = it }, ::commit)
                        OutlinedButton(onClick = {
                            padding = 0
                            offsetX = 0
                            offsetY = 0
                            onIntent(AdminIntent.SetCalibration(cfg.layoutType, 0, 0, 0))
                        }) { Text("Reset calibration") }
                    }

                    SectionCard("Adjust each photo") {
                        Text(
                            "Fine-tunes one photo on top of the calibration above. Tap a photo on the preview or pick it below; the yellow outline shows which one you are moving.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            cfg.photoSlots.forEachIndexed { i, slot ->
                                val adjusted = !cfg.adjustmentOf(i).isNeutral
                                FilterChip(
                                    selected = i == selectedSlot,
                                    onClick = { selectedSlot = i },
                                    label = { Text("${i + 1}" + (if (slot.sourceIndex != null && slot.sourceIndex != i) " (shot ${slot.sourceIndex + 1})" else "") + if (adjusted) " •" else "") },
                                )
                            }
                        }
                        AdjustRow("Size", slotDraft.sizePx, -150..150, { slotDraft = slotDraft.copy(sizePx = it) }, { commitSlot(slotDraft) })
                        AdjustRow("Shift X", slotDraft.offsetXPx, -150..150, { slotDraft = slotDraft.copy(offsetXPx = it) }, { commitSlot(slotDraft) })
                        AdjustRow("Shift Y", slotDraft.offsetYPx, -150..150, { slotDraft = slotDraft.copy(offsetYPx = it) }, { commitSlot(slotDraft) })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { commitSlot(SlotAdjustment(selectedSlot)) }) { Text("Reset photo ${selectedSlot + 1}") }
                            if (cfg.slotAdjustments.isNotEmpty()) {
                                TextButton(onClick = {
                                    slotDraft = SlotAdjustment(selectedSlot)
                                    onIntent(AdminIntent.ResetSlotAdjustments(cfg.layoutType))
                                }) { Text("Reset all photos") }
                            }
                        }
                    }

                    if (cfg.design == null) {
                        SectionCard("Background colour") {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                BACKGROUND_SWATCHES.forEach { hex ->
                                    val selected = cfg.backgroundColorHex.equals(hex, ignoreCase = true)
                                    Box(
                                        Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(android.graphics.Color.parseColor(hex)))
                                            .border(
                                                BorderStroke(if (selected) 4.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Gray),
                                                RoundedCornerShape(8.dp),
                                            )
                                            .clickable { onIntent(AdminIntent.SetBackgroundColor(cfg.layoutType, hex)) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalibrationRow(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit, onFinished: () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text("$value px", style = MaterialTheme.typography.titleMedium)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            onValueChangeFinished = onFinished,
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}

/** A slider with −/+ buttons for pixel-precise nudges; every change is saved. */
@Composable
private fun AdjustRow(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit, onFinished: () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            TextButton(onClick = { onChange((value - 1).coerceIn(range)); onFinished() }) { Text("−") }
            Text("$value px", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { onChange((value + 1).coerceIn(range)); onFinished() }) { Text("+") }
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            onValueChangeFinished = onFinished,
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}

/**
 * The QR code organisers scan to send the event's frames from their phones. Every frame sent is downloaded and
 * applied to its layout within seconds; closing the dialog closes the link.
 */
@Composable
private fun FrameLinkDialog(link: FrameLinkState, eventName: String, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.8f), shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp) {
            Row(Modifier.padding(32.dp), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(360.dp).clip(RoundedCornerShape(16.dp)).background(Color.White), contentAlignment = Alignment.Center) {
                    when (link) {
                        is FrameLinkState.Open -> {
                            val qr = remember(link.url) { QrCodes.bitmap(link.url, 720).asImageBitmap() }
                            Image(qr, contentDescription = "QR code of the frame upload page", modifier = Modifier.fillMaxSize().padding(12.dp))
                        }
                        is FrameLinkState.Failed -> Text("!", style = MaterialTheme.typography.displayLarge, color = MaterialTheme.colorScheme.error)
                        else -> CircularProgressIndicator()
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Frames for $eventName", style = MaterialTheme.typography.headlineSmall)
                    when (link) {
                        is FrameLinkState.Open -> {
                            Text(
                                "Scan with a phone to download each collage's template and send its PNG frame. " +
                                    "Each frame is applied here automatically as soon as it is sent.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(link.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val minutesLeft by produceState(minutesUntil(link.expiresAtMillis), link.expiresAtMillis) {
                                while (true) {
                                    delay(30_000)
                                    value = minutesUntil(link.expiresAtMillis)
                                }
                            }
                            Text("Link valid for $minutesLeft more minutes", style = MaterialTheme.typography.bodySmall)
                            Text(
                                "Received: ${link.received.size} / ${link.layouts.size}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            link.layouts.forEach { type ->
                                val done = type in link.received
                                Text(
                                    (if (done) "✓  " else "•  ") + type.frenchTitle(),
                                    color = if (done) Color(0xFF4ADE80) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            link.warning?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        }
                        is FrameLinkState.Failed -> Text(link.message, color = MaterialTheme.colorScheme.error)
                        else -> Text("Opening a link on the Transat server…")
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onClose) { Text(if (link is FrameLinkState.Open) "Done" else "Close") }
                    }
                }
            }
        }
    }
}

private fun minutesUntil(millis: Long) = ((millis - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)

/** The code of a collage designed on photobooth.transat.dev, typed by whoever runs the booth. */
@Composable
private fun DesignImportDialog(state: DesignImportState, onIntent: (AdminIntent) -> Unit, onClose: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var exclusive by remember { mutableStateOf(true) }
    val normalized = com.photobooth.share.DesignImporter.normalizeCode(code)
    val running = state == DesignImportState.Running
    Dialog(onDismissRequest = { if (!running) onClose() }) {
        Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 6.dp) {
            Column(Modifier.padding(28.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Importer un collage", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Tape le code de 6 caractères affiché sur photobooth.transat.dev. Le collage s'ajoute à l'événement en cours ; " +
                        "retaper le code d'un collage déjà importé récupère sa dernière version.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.material3.OutlinedTextField(
                    value = code,
                    onValueChange = { v -> code = v.uppercase().filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.take(9) },
                    label = { Text("Code du collage") },
                    placeholder = { Text("ABC 234") },
                    singleLine = true,
                    enabled = !running,
                    textStyle = MaterialTheme.typography.headlineMedium.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(6f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Ascii,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = {
                        if (normalized != null && !running) onIntent(AdminIntent.ImportDesign(normalized, exclusive))
                    }),
                    modifier = Modifier.fillMaxWidth(),
                )
                SwitchRow("Proposer uniquement ce collage aux invités", checked = exclusive) { exclusive = it }
                when (state) {
                    DesignImportState.Running -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp))
                        Text("Téléchargement du collage…")
                    }
                    is DesignImportState.Done -> Text(state.message, color = Color(0xFF4CAF50), style = MaterialTheme.typography.bodyLarge)
                    is DesignImportState.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
                    DesignImportState.Idle -> Unit
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
                    TextButton(onClick = onClose, enabled = !running) { Text(if (state is DesignImportState.Done) "Fermer" else "Annuler") }
                    PrimaryAction("Importer", enabled = normalized != null && !running) { onIntent(AdminIntent.ImportDesign(normalized!!, exclusive)) }
                }
            }
        }
    }
}
