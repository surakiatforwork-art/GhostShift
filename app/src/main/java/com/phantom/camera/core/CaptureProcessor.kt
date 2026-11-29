package com.phantom.camera.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream

/** File-to-file camera-only engine. Preview mirror is not a saved-image transform. */
@androidx.annotation.Keep
object CaptureProcessor {
    private const val TAG = "PhantomCameraCore"
    private const val EDGE = 1600
    private const val THUMB = 512
    // Prototype: select the implementation explicitly for A/B measurement.
    enum class Engine { ANDROID, RUST }
    // Explicit Beta builds opt into the experimental engine; stable stays on Android.
    fun experimentEngine(context: android.content.Context): Engine {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        return if (version.contains("-beta.") ||
            context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            Engine.RUST else Engine.ANDROID
    }
    data class Result(val width: Int, val height: Int, val engine: Engine)
    private val nativeAvailable by lazy {
        try { System.loadLibrary("phantom_camera_core"); true }
        catch (e: LinkageError) { Log.w(TAG, "Native engine unavailable", e); false }
    }
    private external fun nativeProcess(source: String, main: String, thumb: String, orientation: Int): IntArray?

    /** Call from Dispatchers.IO; caller owns source and final files. */
    fun process(source: File, main: File, thumb: File? = null, engine: Engine = Engine.ANDROID): Result {
        require(source.canonicalFile != main.canonicalFile)
        require(thumb == null || (thumb.canonicalFile != source.canonicalFile && thumb.canonicalFile != main.canonicalFile))
        require(!main.exists() || main.length() == 0L) { "Output must be new" }
        require(thumb == null || !thumb.exists() || thumb.length() == 0L) { "Thumbnail must be new" }
        val start = System.nanoTime()
        val orientation = ExifInterface(source.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            .takeIf { it in 1..8 } ?: 1
        if (engine == Engine.RUST && nativeAvailable) {
            try {
                val values = nativeProcess(source.absolutePath, main.absolutePath, thumb?.absolutePath.orEmpty(), orientation)
                if (values != null && values.size == 8 && values[0] > 0 && values[1] > 0 &&
                    main.length() > 0 && (thumb == null || thumb.length() > 0)) {
                    Log.i(TAG, "rust decode=${values[2]}x${values[3]} decodeMs=${values[4]} transformMs=${values[5]} encodeMs=${values[6]} thumbMs=${values[7]} totalMs=${elapsed(start)}")
                    return Result(values[0], values[1], Engine.RUST)
                }
            } catch (e: Exception) { Log.w(TAG, "Rust processing failed; Android fallback", e) }
              catch (e: LinkageError) { Log.w(TAG, "JNI unavailable; Android fallback", e) }
            main.delete()
            thumb?.delete()
        }
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0)
            val originalShort = minOf(bounds.outWidth, bounds.outHeight)
            val originalLong = maxOf(bounds.outWidth, bounds.outHeight)
            val cropLong = minOf(originalShort / 3, originalLong / 4) * 4
            var sample = 1
            while (cropLong / (sample * 2) >= EDGE) sample *= 2
            val decoded = BitmapFactory.decodeFile(source.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }) ?: error("Cannot decode camera JPEG")
            val decodeEnd = System.nanoTime()
            val result = try { transform(decoded, orientation) } finally { decoded.recycle() }
            try {
                val transformEnd = System.nanoTime()
                writeJpeg(result, main, 92)
                val encodeEnd = System.nanoTime()
                if (thumb != null) {
                    val units = minOf(result.width / 3, result.height / 4, THUMB / 4)
                    val small = Bitmap.createScaledBitmap(result, units * 3, units * 4, true)
                    try { writeJpeg(small, thumb, 80) } finally { if (small !== result) small.recycle() }
                }
                Log.i(TAG, "android sample=$sample decodeMs=${(decodeEnd-start)/1_000_000} transformMs=${(transformEnd-decodeEnd)/1_000_000} encodeMs=${(encodeEnd-transformEnd)/1_000_000} thumbMs=${elapsed(encodeEnd)} totalMs=${elapsed(start)}")
                return Result(result.width, result.height, Engine.ANDROID)
            } finally { result.recycle() }
        } catch (e: Exception) {
            main.delete()
            thumb?.delete()
            throw e
        }
    }

    private fun transform(source: Bitmap, orientation: Int): Bitmap {
        // Same EXIF geometry as the Rust engine; rotate a remaining landscape frame +90.
        val m = Matrix()
        when (orientation) {
            2 -> m.setScale(-1f, 1f)
            3 -> m.setRotate(180f)
            4 -> m.setScale(1f, -1f)
            5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.setRotate(90f)
            7 -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
            8 -> m.setRotate(-90f)
        }
        val swap = orientation in 5..8
        val ow = if (swap) source.height else source.width
        val oh = if (swap) source.width else source.height
        if (ow > oh) m.postRotate(90f)
        val rect = android.graphics.RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
        m.mapRect(rect)
        m.postTranslate(-rect.left, -rect.top)
        val w = minOf(source.width, source.height)
        val h = maxOf(source.width, source.height)
        val cropUnits = minOf(w / 3, h / 4)
        require(cropUnits > 0)
        val units = minOf(cropUnits, EDGE / 4)
        val scale = units.toFloat() / cropUnits
        m.postTranslate(-((w - cropUnits * 3) / 2).toFloat(), -((h - cropUnits * 4) / 2).toFloat())
        m.postScale(scale, scale)
        val output = Bitmap.createBitmap(units * 3, units * 4, Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(source, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return output
    }
    private fun writeJpeg(bitmap: Bitmap, destination: File, quality: Int) {
        FileOutputStream(destination).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it)) }
    }
    private fun elapsed(start: Long) = (System.nanoTime() - start) / 1_000_000
}
