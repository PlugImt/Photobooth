package com.photobooth.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import com.photobooth.domain.layout.withAdjustments
import com.photobooth.domain.layout.withCalibration
import com.photobooth.domain.model.CustomDesign
import com.photobooth.feature.booth.frenchTitle
import com.photobooth.domain.model.LayoutType
import com.photobooth.domain.model.Orientation
import com.photobooth.domain.model.PhotoSlot
import com.photobooth.domain.model.SlotAdjustment

@Entity(
    tableName = "event_layout_configs",
    primaryKeys = ["eventId", "layoutType"],
    foreignKeys = [
        ForeignKey(
            entity = EventEntity::class,
            parentColumns = ["id"],
            childColumns = ["eventId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class EventLayoutConfigEntity(
    val eventId: String,
    val layoutType: LayoutType,
    val isEnabled: Boolean,
    val orientation: Orientation,
    /** Transparent PNG at canvas resolution, stored in the owning event's Frames folder and drawn behind the photos. */
    val customFramePngPath: String? = null,
    val backgroundImagePath: String? = null,
    val backgroundColorHex: String = "#FFFFFF",
    val canvasWidthPx: Int,
    val canvasHeightPx: Int,
    val photoSlots: List<PhotoSlot>,
    /** Calibration applied on top of [photoSlots]: uniform inset and a shift, in canvas pixels. */
    @ColumnInfo(defaultValue = "0") val slotPaddingPx: Int = 0,
    @ColumnInfo(defaultValue = "0") val slotOffsetXPx: Int = 0,
    @ColumnInfo(defaultValue = "0") val slotOffsetYPx: Int = 0,
    /** SHA-256 of the frame downloaded from the Transat server; null when the frame (if any) was set on the tablet. */
    val remoteFrameSha256: String? = null,
    /** Transparent PNG at canvas resolution, stored in the event's Frames folder and drawn over the photos. */
    val overlayPngPath: String? = null,
    /** Per-slot corrections applied after the layout-wide calibration. */
    @ColumnInfo(defaultValue = "[]") val slotAdjustments: List<SlotAdjustment> = emptyList(),
    /** The collage imported from photobooth.transat.dev a CUSTOM_ layout holds; it replaces frame, overlay and background. */
    val design: CustomDesign? = null,
) {
    /** What the guests and the admin panel call this layout. */
    val title: String get() = design?.name ?: layoutType.frenchTitle()

    /** One slot per shot the guest takes (the first slot showing it); previews use its shape. */
    fun captureSlots(): List<PhotoSlot> {
        val bySource = java.util.TreeMap<Int, PhotoSlot>()
        effectiveSlots().forEachIndexed { i, slot -> bySource.putIfAbsent(slot.sourceIndex ?: i, slot) }
        return bySource.values.toList()
    }

    val photoCount: Int get() = photoSlots.withIndex().map { (i, slot) -> slot.sourceIndex ?: i }.distinct().size

    /** Slots with calibration and per-slot corrections applied; this is what previews and the compositor must use. */
    fun effectiveSlots(): List<PhotoSlot> =
        photoSlots.withCalibration(canvasWidthPx, canvasHeightPx, slotPaddingPx, slotOffsetXPx, slotOffsetYPx)
            .withAdjustments(canvasWidthPx, canvasHeightPx, slotAdjustments)

    fun adjustmentOf(slot: Int): SlotAdjustment = slotAdjustments.firstOrNull { it.slot == slot } ?: SlotAdjustment(slot)
}
