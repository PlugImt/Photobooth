package com.photobooth.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaScannerConnection
import android.util.Log
import com.photobooth.camera.partialFileFor
import com.photobooth.core.PhotoboothLog.TAG
import com.photobooth.data.db.entity.EventLayoutConfigEntity
import com.photobooth.domain.layout.DefaultLayoutPresets
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Supplies the bitmap for slot [index]; the engine takes ownership and recycles it after drawing. */
fun interface PhotoSupplier {
    fun photo(index: Int, widthPx: Int, heightPx: Int): Bitmap?
}

/** A shot as one slot shape shows it: slots whose shapes differ by less than 1 % share the crop. */
private data class PhotoKey(val source: Int, val shape: Int) {
    constructor(source: Int, w: Float, h: Float) : this(source, (w / h.coerceAtLeast(1e-3f) * 100f).roundToInt())
}

class PrintRender(
    val file: File,
    val widthPx: Int,
    val heightPx: Int,
    val decodeMs: Long,
    val composeMs: Long,
    val encodeMs: Long,
    val totalMs: Long,
)

/**
 * Renders a layout exactly as it prints: background, the PNG frame, the photos centre-cropped into the
 * (calibrated) slots, then the PNG overlay.
 *
 * Slot photos are decoded one at a time, each with a timeout: this tablet's hardware JPEG decoder service hung
 * for good once under four concurrent decodes, which would freeze the booth on the "preparing" screen.
 */
@Singleton
class PhotoCompositorEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val decodePool = Executors.newCachedThreadPool { r -> Thread(r, "compositor-decode").apply { isDaemon = true } }

    /** Frame, background, overlay and collage pictures being rendered, so each is decoded once per layout. */
    private val cachedImages = ArrayDeque<CachedBitmap>()

    private class CachedBitmap(val key: String, val bitmap: Bitmap)

    /** Bitmap-backed render at [scale] (1.0 = full 300 DPI canvas); used for previews and the print path. */
    @Synchronized
    fun render(
        config: EventLayoutConfigEntity,
        scale: Float,
        photos: PhotoSupplier,
        showGuides: Boolean = false,
    ): Bitmap = renderTimed(config, scale, photos, showGuides, null)

    /**
     * The real final composition (background, frame, event artwork) with the [validated] photos in their slots,
     * [newPhoto] in slot [newIndex] and a subtle numbered placeholder in every slot still empty.
     */
    @Synchronized
    fun renderProgressivePreview(
        config: EventLayoutConfigEntity,
        scale: Float,
        validated: List<File?>,
        newPhoto: File?,
        newIndex: Int,
    ): Bitmap {
        val files = validated.toMutableList()
        if (newPhoto != null && newIndex in files.indices) files[newIndex] = newPhoto
        val supplier = PhotoSupplier { i, w, h -> files.getOrNull(i)?.let { PhotoDecoder.decodeCrop(it, w, h) } }
        return renderTimed(config, scale, supplier, false, null, placeholders = true)
    }

    /** Full-resolution print render written as a 98% JPEG tagged 300 DPI; blocks, so call it off the main thread. */
    @Synchronized
    fun renderPrint(
        config: EventLayoutConfigEntity,
        photoFiles: List<File?>,
        target: File,
    ): PrintRender {
        val started = System.nanoTime()
        val timing = LongArray(2)
        val supplier = PhotoSupplier { i, w, h -> photoFiles.getOrNull(i)?.let { PhotoDecoder.decodeCrop(it, w, h) } }
        val bitmap = renderTimed(config, 1f, supplier, false, timing)

        val encodeStart = System.nanoTime()
        val bytes = ByteArrayOutputStream(512 * 1024).also {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) { "JPEG encode failed" }
        }.toByteArray()
        tagJfifDensity(bytes, PRINT_DPI)
        val width = bitmap.width
        val height = bitmap.height
        bitmap.recycle()

        target.absoluteFile.parentFile?.mkdirs()
        val partial = partialFileFor(target)
        try {
            FileOutputStream(partial).use { it.write(bytes) }
            if (!partial.renameTo(target)) throw IOException("Could not move ${partial.name} to ${target.name}")
        } catch (t: Throwable) {
            partial.delete()
            throw t
        }
        val done = System.nanoTime()
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf("image/jpeg"), null)

        return PrintRender(
            file = target,
            widthPx = width,
            heightPx = height,
            decodeMs = timing[0] / 1_000_000,
            composeMs = timing[1] / 1_000_000,
            encodeMs = (done - encodeStart) / 1_000_000,
            totalMs = (done - started) / 1_000_000,
        ).also {
            Log.i(TAG, "PhotoCompositor: ${config.layoutType} ${it.widthPx}x${it.heightPx} total=${it.totalMs}ms " +
                "(decode=${it.decodeMs} compose=${it.composeMs} encode=${it.encodeMs}) ${target.name}")
        }
    }

    private fun renderTimed(
        config: EventLayoutConfigEntity,
        scale: Float,
        photos: PhotoSupplier,
        showGuides: Boolean,
        timing: LongArray?,
        placeholders: Boolean = false,
    ): Bitmap {
        val outW = (config.canvasWidthPx * scale).roundToInt().coerceAtLeast(1)
        val outH = (config.canvasHeightPx * scale).roundToInt().coerceAtLeast(1)
        val slots = config.effectiveSlots()

        val decodeStart = System.nanoTime()
        // One decode per shot and slot shape: each slot crops the full photo to its own shape, and slots of the same
        // shape showing the same shot (the mosaic columns) share the bitmap, decoded for the largest of them.
        val keys = slots.mapIndexed { i, s -> PhotoKey(s.sourceIndex ?: i, s.width * outW, s.height * outH) }
        val sizes = LinkedHashMap<PhotoKey, IntArray>()
        slots.forEachIndexed { i, s ->
            val w = (s.width * outW).roundToInt().coerceAtLeast(1)
            val h = (s.height * outH).roundToInt().coerceAtLeast(1)
            val size = sizes.getOrPut(keys[i]) { intArrayOf(w, h) }
            size[0] = max(size[0], w)
            size[1] = max(size[1], h)
        }
        val decoded = LinkedHashMap<PhotoKey, Bitmap?>()
        try {
            for ((key, size) in sizes) {
                val task = decodePool.submit(Callable { photos.photo(key.source, size[0], size[1]) })
                decoded[key] = try {
                    task.get(DECODE_TIMEOUT_S, TimeUnit.SECONDS)
                } catch (e: TimeoutException) {
                    task.cancel(true)
                    throw IOException("Photo decoder not responding (shot ${key.source + 1})")
                }
            }
        } catch (t: Throwable) {
            decoded.values.forEach { it?.recycle() }
            throw t
        }
        val composeStart = System.nanoTime()

        val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(result)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawColor(parseColor(config.backgroundColorHex))
            val design = config.design
            if (design != null) {
                drawDesign(canvas, design, slots, keys.map { decoded[it] }, outW, outH, placeholders, paint)
            } else {
                config.backgroundImagePath?.let { path ->
                    loadScaled(path, outW)?.let { drawCenterCrop(canvas, it, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), paint) }
                }
                // The frame sits under the photos: they always cover it.
                config.customFramePngPath?.let { path ->
                    loadScaled(path, outW)?.let { canvas.drawBitmap(it, null, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), paint) }
                }

                slots.forEachIndexed { index, s ->
                    val rect = RectF(s.x * outW, s.y * outH, (s.x + s.width) * outW, (s.y + s.height) * outH)
                    canvas.save()
                    canvas.rotate(s.rotation, rect.centerX(), rect.centerY())
                    canvas.clipRect(rect)
                    val source = s.sourceIndex ?: index
                    val photo = decoded[keys[index]]
                    when {
                        photo != null -> drawCenterCrop(canvas, photo, rect, paint)
                        placeholders -> drawPlaceholder(canvas, rect, source + 1)
                        else -> canvas.drawColor(Color.DKGRAY)
                    }
                    canvas.restore()
                }

                // The overlay sits over the photos (stickers, borders cutting into them).
                config.overlayPngPath?.let { path ->
                    loadScaled(path, outW)?.let { canvas.drawBitmap(it, null, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), paint) }
                }
            }

            if (showGuides) drawGuides(canvas, config, outW, outH)
        } finally {
            decoded.values.forEach { it?.recycle() }
        }
        if (timing != null) {
            timing[0] = composeStart - decodeStart
            timing[1] = System.nanoTime() - composeStart
        }
        return result
    }

    /**
     * A collage from photobooth.transat.dev: background picture (cover), then every layer in its order. The k-th photo
     * layer takes the k-th slot, so the booth's calibration and per-photo corrections apply to imported collages too.
     */
    private fun drawDesign(
        canvas: Canvas,
        design: com.photobooth.domain.model.CustomDesign,
        slots: List<com.photobooth.domain.model.PhotoSlot>,
        /** The photo cropped for each slot, in slot order. */
        decoded: List<Bitmap?>,
        outW: Int,
        outH: Int,
        placeholders: Boolean,
        paint: Paint,
    ) {
        val sx = outW.toFloat() / design.width
        val sy = outH.toFloat() / design.height
        design.backgroundImagePath?.let { path ->
            loadScaled(path, outW)?.let { drawCenterCrop(canvas, it, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), paint) }
        }
        var photoIndex = 0
        val layerPaint = Paint(paint)
        for (layer in design.layers) {
            if (layer.isPhoto) {
                val index = photoIndex++
                val s = slots.getOrNull(index) ?: continue
                val rect = RectF(s.x * outW, s.y * outH, (s.x + s.width) * outW, (s.y + s.height) * outH)
                canvas.save()
                canvas.rotate(s.rotation, rect.centerX(), rect.centerY())
                canvas.clipRect(rect)
                val source = s.sourceIndex ?: index
                val photo = decoded.getOrNull(index)
                if (layer.opacity < 1f) canvas.saveLayerAlpha(rect, (layer.opacity * 255).roundToInt())
                when {
                    photo != null -> drawCenterCrop(canvas, photo, rect, paint)
                    placeholders -> drawPlaceholder(canvas, rect, source + 1)
                    else -> canvas.drawColor(Color.DKGRAY)
                }
                canvas.restore() // the alpha layer, when there is one, then the clip
                if (layer.opacity < 1f) canvas.restore()
            } else {
                val path = layer.imagePath ?: continue
                val rect = RectF(layer.x * sx, layer.y * sy, (layer.x + layer.w) * sx, (layer.y + layer.h) * sy)
                val bitmap = loadScaled(path, rect.width().roundToInt().coerceAtLeast(1)) ?: continue
                layerPaint.alpha = (layer.opacity * 255).roundToInt().coerceIn(0, 255)
                canvas.save()
                canvas.rotate(layer.rotation, rect.centerX(), rect.centerY())
                canvas.drawBitmap(bitmap, null, rect, layerPaint)
                canvas.restore()
            }
        }
    }

    private fun drawPlaceholder(canvas: Canvas, rect: RectF, number: Int) {
        val unit = min(rect.width(), rect.height())
        canvas.drawRect(rect, Paint().apply { color = Color.argb(40, 128, 128, 128) })
        val stroke = max(2f, unit * 0.012f)
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            color = Color.argb(150, 128, 128, 128)
            pathEffect = DashPathEffect(floatArrayOf(unit * 0.05f, unit * 0.04f), 0f)
        }
        canvas.drawRect(rect.left + stroke, rect.top + stroke, rect.right - stroke, rect.bottom - stroke, outline)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 128, 128, 128)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            textSize = unit * 0.35f
        }
        canvas.drawText("$number", rect.centerX(), rect.centerY() - (label.ascent() + label.descent()) / 2f, label)
    }

    private fun drawGuides(canvas: Canvas, config: EventLayoutConfigEntity, outW: Int, outH: Int) {
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(255, 64, 129)
            strokeWidth = (outW / 300f).coerceAtLeast(1.5f)
        }
        config.effectiveSlots().forEach { s ->
            canvas.drawRect(s.x * outW, s.y * outH, (s.x + s.width) * outW, (s.y + s.height) * outH, stroke)
        }
        // Logo safe zone of the preset, so artwork can be placed against it (an imported collage has none).
        if (config.design != null) return
        val zone = DefaultLayoutPresets.forType(config.layoutType).safeZone
        val sx = outW.toFloat() / config.canvasWidthPx
        val sy = outH.toFloat() / config.canvasHeightPx
        val dashed = Paint(stroke).apply {
            color = Color.rgb(0, 229, 255)
            pathEffect = DashPathEffect(floatArrayOf(stroke.strokeWidth * 6, stroke.strokeWidth * 4), 0f)
        }
        canvas.drawRect(zone.x * sx, zone.y * sy, (zone.x + zone.width) * sx, (zone.y + zone.height) * sy, dashed)
    }

    /** Frame/background/overlay decoded no larger than needed for [targetWidth]; the most recent ones are cached. */
    private fun loadScaled(path: String, targetWidth: Int): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
        val key = "$path:${file.lastModified()}:$sample"
        cachedImages.firstOrNull { it.key == key && !it.bitmap.isRecycled }?.let { return it.bitmap }
        val bitmap = BitmapFactory.decodeFile(
            path, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 },
        ) ?: return null
        cachedImages.addFirst(CachedBitmap(key, bitmap))
        while (cachedImages.size > MAX_CACHED_IMAGES) cachedImages.removeLast()
        return bitmap
    }

    private fun parseColor(hex: String): Int = runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE)

    /** Android's encoder writes a JFIF header with no density; patch it so printers see 300 DPI. */
    private fun tagJfifDensity(jpeg: ByteArray, dpi: Int) {
        val isJfif = jpeg.size > 18 && jpeg[2] == 0xFF.toByte() && jpeg[3] == 0xE0.toByte() &&
            jpeg[6] == 'J'.code.toByte() && jpeg[7] == 'F'.code.toByte() && jpeg[8] == 'I'.code.toByte() && jpeg[9] == 'F'.code.toByte()
        if (!isJfif) return
        jpeg[13] = 1
        jpeg[14] = (dpi shr 8).toByte()
        jpeg[15] = dpi.toByte()
        jpeg[16] = (dpi shr 8).toByte()
        jpeg[17] = dpi.toByte()
    }

    private companion object {
        const val JPEG_QUALITY = 98
        const val DECODE_TIMEOUT_S = 10L
        const val PRINT_DPI = 300
        const val MAX_CACHED_IMAGES = 8
    }
}
