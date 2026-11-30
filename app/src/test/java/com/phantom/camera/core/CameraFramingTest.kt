package com.phantom.camera.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraFramingTest {
    @Test fun frontFramingUsesFixedZoomRatio() {
        assertEquals(1.35f, CameraFraming.frontRatio(1f, 4f), .00001f)
        assertEquals(.74074074f, 1f / CameraFraming.frontRatio(1f, 4f), .00001f)
    }
    @Test fun neverRequestsUnsupportedZoom() {
        assertEquals(1f, CameraFraming.frontRatio(1f, 1f), .00001f)
        assertEquals(1.2f, CameraFraming.frontRatio(1f, 1.2f), .00001f)
    }
}
