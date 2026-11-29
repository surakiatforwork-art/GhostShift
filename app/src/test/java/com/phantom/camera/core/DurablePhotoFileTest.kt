package com.phantom.camera.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DurablePhotoFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun syncPreservesContents() {
        val file = folder.newFile("image.jpg")
        val bytes = byteArrayOf(1, 2, 3, 4)
        file.writeBytes(bytes)
        DurablePhotoFile.sync(file)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun rejectsEmptyAndMissingFiles() {
        val empty = folder.newFile("empty.jpg")
        assertTrue(runCatching { DurablePhotoFile.sync(empty) }.isFailure)
        assertTrue(empty.delete())
        assertTrue(runCatching { DurablePhotoFile.sync(empty) }.isFailure)
        assertFalse(empty.exists())
    }
}
