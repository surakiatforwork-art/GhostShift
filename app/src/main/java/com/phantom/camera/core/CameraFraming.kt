package com.phantom.camera.core

import androidx.camera.core.Camera
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A roughly 74.07% linear field width relative to 1x, subject to the lens's zoom limits. */
internal object CameraFraming {
    const val FRONT_ZOOM = 1.35f
    fun frontRatio(min: Float, max: Float): Float = FRONT_ZOOM.coerceIn(min, max)

    suspend fun applyFront(camera: Camera, executor: Executor): Float {
        val state = requireNotNull(camera.cameraInfo.zoomState.value) { "Zoom state unavailable" }
        val ratio = frontRatio(state.minZoomRatio, state.maxZoomRatio)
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
