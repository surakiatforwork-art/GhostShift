package com.phantom.camera.core

import android.content.Context
import androidx.camera.core.Camera
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** App-private, integer hundredths of a zoom ratio. */
internal object CameraFraming {
    const val MIN_ZOOM = 100
    const val MAX_ZOOM = 135
    const val DEFAULT_ZOOM = 134
    internal const val PREFS = "camera_framing"
    private const val KEY = "front_zoom_hundredths"
    fun clampZoom(value: Int): Int = value.coerceIn(MIN_ZOOM, MAX_ZOOM)
    fun savedZoom(context: Context): Int {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return clampZoom(preferences.getInt(KEY, DEFAULT_ZOOM))
    }
    fun saveZoom(context: Context, value: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY, clampZoom(value)).apply()
    }
    fun frontRatio(value: Int, min: Float, max: Float): Float =
        (clampZoom(value) / 100f).coerceIn(min, max)

    suspend fun applyFront(context: Context, camera: Camera, executor: Executor): Float {
        val state = requireNotNull(camera.cameraInfo.zoomState.value) { "Zoom state unavailable" }
        val ratio = frontRatio(savedZoom(context), state.minZoomRatio, state.maxZoomRatio)
        // CameraControl applies to all bound use cases, not just PreviewView.
        suspendCancellableCoroutine<Unit> { continuation ->
            val future = camera.cameraControl.setZoomRatio(ratio)
            future.addListener({
                if (continuation.isActive) {
                    try {
                        future.get()
                        continuation.resume(Unit)
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            }, executor)
        }
        return ratio
    }
}
