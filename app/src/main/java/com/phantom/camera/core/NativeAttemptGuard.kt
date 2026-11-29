package com.phantom.camera.core

import java.io.File
import java.io.FileOutputStream

/** Camera source stays private and durable. If native processing killed the
 * process, the next attempt chooses Android instead of repeating the crash. */
internal object NativeAttemptGuard {
    private fun marker(source: File) = File(source.parentFile, source.name + ".native-attempt")
    fun select(source: File, requested: CaptureProcessor.Engine): CaptureProcessor.Engine {
        if (requested != CaptureProcessor.Engine.RUST) return requested
        val flag = marker(source)
        if (flag.exists()) return CaptureProcessor.Engine.ANDROID
        return try {
            if (!flag.createNewFile()) CaptureProcessor.Engine.ANDROID
            else {
                FileOutputStream(flag).use { it.write(1); it.fd.sync() }
                CaptureProcessor.Engine.RUST
            }
        } catch (_: Exception) { CaptureProcessor.Engine.ANDROID }
    }
    fun complete(source: File) { runCatching { marker(source).delete() } }
}

/** Keep original sampling/quality, reject pathological decode sizes before OOM. */
internal object CaptureDecodeBudget {
    private const val MAX_PIXELS = 24_000_000L
    fun sample(width: Int, height: Int, edge: Int = 1600): Int {
        require(width > 0 && height > 0 && edge > 0)
        val cropLong = minOf(minOf(width,height) / 3, maxOf(width,height) / 4).toLong() * 4
        require(cropLong >= 4)
        var sample = 1
        while (cropLong / (sample.toLong() * 2) >= edge) sample *= 2
        val w = (width.toLong() + sample - 1) / sample
        val h = (height.toLong() + sample - 1) / sample
        require(w * h <= MAX_PIXELS) { "Image is too large to decode safely; original retained" }
        return sample
    }
}
