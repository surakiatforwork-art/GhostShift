package com.phantom.ghostshift

import com.phantom.ghostshift.data.PhotoRepository
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class CaptureOutputTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun captureOutputCanBeCreatedAndIsUnique() {
        val first = PhotoRepository.createCaptureOutput(folder.root)
        val second = PhotoRepository.createCaptureOutput(folder.root)
        assertTrue(first.isFile)
        assertTrue(second.isFile)
        assertEquals(folder.root.canonicalFile, first.canonicalFile.parentFile)
        assertTrue(first.name.endsWith(".jpg"))
        assertNotEquals(first.name, second.name)
        assertEquals(0L, first.length())
    }
}
