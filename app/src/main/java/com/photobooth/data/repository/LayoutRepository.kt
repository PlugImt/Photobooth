package com.photobooth.data.repository

import com.photobooth.data.db.dao.EventLayoutConfigDao
import com.photobooth.data.db.entity.EventLayoutConfigEntity
import com.photobooth.domain.layout.DefaultLayoutPresets
import com.photobooth.domain.model.CustomDesign
import com.photobooth.domain.model.Orientation
import com.photobooth.domain.model.LayoutType
import com.photobooth.domain.model.PhotoAspect
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LayoutRepository @Inject constructor(
    private val dao: EventLayoutConfigDao,
) {
    fun observeForEvent(eventId: String): Flow<List<EventLayoutConfigEntity>> = dao.observeForEvent(eventId)

    fun observeEnabledForEvent(eventId: String): Flow<List<EventLayoutConfigEntity>> =
        dao.observeEnabledForEvent(eventId)

    suspend fun getForEvent(eventId: String): List<EventLayoutConfigEntity> = dao.getForEvent(eventId)

    suspend fun get(eventId: String, type: LayoutType): EventLayoutConfigEntity? = dao.get(eventId, type)

    suspend fun update(config: EventLayoutConfigEntity) = dao.update(config)

    suspend fun setEnabled(eventId: String, type: LayoutType, enabled: Boolean) =
        dao.setEnabled(eventId, type, enabled)

    /** Inserts default presets for any [LayoutType] the event does not have yet. Returns how many were added. */
    suspend fun ensureDefaults(eventId: String, aspect: PhotoAspect = PhotoAspect.RATIO_4_3): Int {
        val existing = dao.getTypes(eventId).toSet()
        // A new event starts with the recommended set; layouts added by an update start off in existing events.
        val fresh = existing.isEmpty()
        val missing = DefaultLayoutPresets.all(aspect)
            .filter { it.type !in existing }
            .map {
                EventLayoutConfigEntity(
                    eventId = eventId,
                    layoutType = it.type,
                    isEnabled = fresh && it.type.enabledByDefault,
                    orientation = it.orientation,
                    canvasWidthPx = it.canvasWidthPx,
                    canvasHeightPx = it.canvasHeightPx,
                    photoSlots = it.slots,
                )
            }
        if (missing.isNotEmpty()) dao.insertAllIgnore(missing)
        return missing.size
    }

    /** Rebuilds every layout's slots for [aspect], keeping frames, backgrounds and calibration. */
    suspend fun applyAspect(eventId: String, aspect: PhotoAspect) {
        dao.getForEvent(eventId).filterNot { it.layoutType.isCustom }.forEach { current ->
            val preset = DefaultLayoutPresets.forType(current.layoutType, aspect)
            dao.update(current.copy(canvasWidthPx = preset.canvasWidthPx, canvasHeightPx = preset.canvasHeightPx, photoSlots = preset.slots))
        }
    }

    /**
     * Puts an imported collage in the event: in the layout already holding the same code (an update, which keeps
     * whether it was switched on), else in a free CUSTOM_ layout, switched on. Returns the layout used and the files of
     * the design it replaced, for the caller to delete.
     */
    suspend fun applyDesign(eventId: String, design: CustomDesign): Pair<LayoutType, List<String>> {
        val existing = dao.getForEvent(eventId)
        val previous = existing.firstOrNull { it.design?.code == design.code }
        val type = previous?.layoutType
            ?: LayoutType.custom.firstOrNull { t -> existing.none { it.layoutType == t } }
            ?: throw IllegalStateException("Le photobooth accepte au plus ${LayoutType.custom.size} collages par évènement.")
        val config = EventLayoutConfigEntity(
            eventId = eventId,
            layoutType = type,
            isEnabled = previous?.isEnabled ?: true,
            orientation = if (design.width >= design.height) Orientation.LANDSCAPE else Orientation.PORTRAIT,
            backgroundColorHex = design.backgroundColorHex,
            canvasWidthPx = design.width,
            canvasHeightPx = design.height,
            photoSlots = design.photoSlots(),
            design = design,
            // A new version keeps the calibration made for the previous one when its photos did not change in number.
            slotPaddingPx = previous?.slotPaddingPx ?: 0,
            slotOffsetXPx = previous?.slotOffsetXPx ?: 0,
            slotOffsetYPx = previous?.slotOffsetYPx ?: 0,
            slotAdjustments = previous?.slotAdjustments?.filter { it.slot < design.photoLayers.size } ?: emptyList(),
        )
        if (previous == null) dao.insertAllIgnore(listOf(config)) else dao.update(config)
        val replaced = previous?.design?.files().orEmpty().filterNot { it in design.files() }
        return type to replaced
    }

    /** Takes an imported collage out of the event; returns its files for the caller to delete. */
    suspend fun removeDesign(eventId: String, type: LayoutType): List<String> {
        val current = dao.get(eventId, type) ?: return emptyList()
        if (!type.isCustom) return emptyList()
        dao.delete(eventId, type)
        return current.design?.files().orEmpty()
    }
}
