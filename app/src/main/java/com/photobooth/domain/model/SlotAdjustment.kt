package com.photobooth.domain.model

import kotlinx.serialization.Serializable

/**
 * Correction of one photo slot, applied after the layout-wide calibration: [sizePx] grows (or, negative, shrinks)
 * the slot's width around its centre, the height following to keep its shape; the offsets move it. Canvas pixels.
 * [slot] is the index in the layout's photo slots.
 */
@Serializable
data class SlotAdjustment(
    val slot: Int,
    val offsetXPx: Int = 0,
    val offsetYPx: Int = 0,
    val sizePx: Int = 0,
) {
    val isNeutral: Boolean get() = offsetXPx == 0 && offsetYPx == 0 && sizePx == 0
}
