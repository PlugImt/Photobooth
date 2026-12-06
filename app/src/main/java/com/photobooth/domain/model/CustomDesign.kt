package com.photobooth.domain.model

import kotlinx.serialization.Serializable

/**
 * A collage designed on photobooth.transat.dev and imported with its 6-character code. Everything is in canvas
 * pixels; layers are drawn first to last over the background colour and picture. Photo layers show shot [DesignLayer.shot]
 * (1 = first) centre-cropped; image layers (pictures and texts, which the site sends drawn as pictures) are
 * stretched to their box. Rotation is in degrees clockwise around the layer's centre.
 */
@Serializable
data class CustomDesign(
    val code: String,
    val name: String,
    val revision: Int,
    val width: Int,
    val height: Int,
    val backgroundColorHex: String = "#FFFFFF",
    val backgroundImagePath: String? = null,
    val layers: List<DesignLayer>,
) {
    val photoLayers: List<DesignLayer> get() = layers.filter { it.isPhoto }

    /** One slot per photo layer, in layer order: what the capture screens and the calibration work with. */
    fun photoSlots(): List<PhotoSlot> = photoLayers.map { l ->
        PhotoSlot(
            x = l.x / width,
            y = l.y / height,
            width = l.w / width,
            height = l.h / height,
            rotation = l.rotation,
            aspectRatio = l.w / l.h,
            sourceIndex = (l.shot ?: 1) - 1,
        )
    }

    /** Every file the design draws, to delete them with it. */
    fun files(): List<String> = listOfNotNull(backgroundImagePath) + layers.mapNotNull { it.imagePath }
}

@Serializable
data class DesignLayer(
    val kind: String,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
    val shot: Int? = null,
    val imagePath: String? = null,
) {
    val isPhoto: Boolean get() = kind == KIND_PHOTO

    companion object {
        const val KIND_PHOTO = "photo"
        const val KIND_IMAGE = "image"
    }
}
