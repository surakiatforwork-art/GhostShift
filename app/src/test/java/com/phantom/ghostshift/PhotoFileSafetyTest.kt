package com.phantom.ghostshift

import com.phantom.ghostshift.data.PhotoFileSafety
import com.phantom.ghostshift.data.PhotoRepository
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoFileSafetyTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun permitsOnlyOwnedDirectPhotoFiles() {
        val root = folder.newFolder("private")
        val current = PhotoRepository.createCaptureOutput(root)
        val legacy = File(root, "p_123456789.jpg").apply { writeText("old") }
        assertTrue(PhotoFileSafety.isOwnedPhoto(root, current))
        assertTrue(PhotoFileSafety.isOwnedPhoto(root, legacy))
        val other = File(root, "settings.jpg").apply { writeText("keep") }
        val pending = File(root, "capture_temp").apply { mkdirs() }
        val raw = File(pending, "p_123.jpg").apply { writeText("keep") }
        val exported = folder.newFile("p_123.jpg")
        assertFalse(PhotoFileSafety.isOwnedPhoto(root, other))
        assertFalse(PhotoFileSafety.isOwnedPhoto(root, raw))
        assertFalse(PhotoFileSafety.isOwnedPhoto(root, exported))
        assertFalse(PhotoFileSafety.isOwnedPhoto(root, pending))
    }
}
