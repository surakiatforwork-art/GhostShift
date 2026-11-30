package com.phantom.camera.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraFramingTest {
    @Test fun defaultAndSliderBounds() {
        assertEquals(134, CameraFraming.DEFAULT_ZOOM)
        assertEquals(100, CameraFraming.clampZoom(99))
        assertEquals(135, CameraFraming.clampZoom(136))
        for (value in 100..135) {
            assertEquals(value / 100f, CameraFraming.frontRatio(value, 1f, 4f), .00001f)
        }
    }
    @Test fun neverRequestsUnsupportedZoom() {
        assertEquals(1f, CameraFraming.frontRatio(134, 1f, 1f), .00001f)
        assertEquals(1.2f, CameraFraming.frontRatio(134, 1f, 1.2f), .00001f)
        assertEquals(1.1f, CameraFraming.frontRatio(100, 1.1f, 4f), .00001f)
    }
}
