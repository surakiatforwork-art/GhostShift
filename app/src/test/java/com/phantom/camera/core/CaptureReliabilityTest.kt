package com.phantom.camera.core

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CaptureReliabilityTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun interruptedNativeAttemptUsesAndroidOnRetry() {
        val source = folder.newFile("capture.jpg").apply { writeText("original") }
        assertEquals(CaptureProcessor.Engine.RUST, NativeAttemptGuard.select(source,CaptureProcessor.Engine.RUST))
        assertEquals(CaptureProcessor.Engine.ANDROID, NativeAttemptGuard.select(source,CaptureProcessor.Engine.RUST))
        assertEquals("original",source.readText())
        NativeAttemptGuard.complete(source)
        assertEquals(CaptureProcessor.Engine.RUST, NativeAttemptGuard.select(source,CaptureProcessor.Engine.RUST))
        NativeAttemptGuard.complete(source)
        assertEquals(1,folder.root.listFiles()!!.size)
    }
    @Test fun normalCameraSamplingUnchangedAndOversizedDecodeRejected() {
        assertEquals(1,CaptureDecodeBudget.sample(1200,1600))
        assertEquals(2,CaptureDecodeBudget.sample(3000,4000))
        assertEquals(4,CaptureDecodeBudget.sample(6000,8000))
        assertEquals(2,CaptureDecodeBudget.sample(4000,3000))
        assertTrue(runCatching { CaptureDecodeBudget.sample(100000,1200) }.isFailure)
        assertTrue(runCatching { CaptureDecodeBudget.sample(0,100) }.isFailure)
    }
}
