package com.phantom.ghostshift
import com.phantom.ghostshift.system.AppUpdater
import org.junit.Assert.*
import org.junit.Test
class AppUpdaterVersionTest {
    @Test fun stableAndBetaOrdering() {
        assertTrue(AppUpdater.isNewer("v1.69-beta.1", "1.68"))
        assertTrue(AppUpdater.isNewer("v1.69-beta.2", "1.69-beta.1"))
        assertTrue(AppUpdater.isNewer("v1.69", "1.69-beta.2"))
        assertFalse(AppUpdater.isNewer("v1.68", "1.69-beta.1"))
        assertFalse(AppUpdater.isNewer("v1.69-beta.1", "1.69"))
        assertFalse(AppUpdater.isNewer("v1.69-beta.1", "1.69-beta.1"))
        assertFalse(AppUpdater.isNewer("invalid", "1.68"))
    }
}
