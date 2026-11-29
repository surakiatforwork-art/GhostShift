package com.phantom.camera.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CaptureProcessorDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun fixture(file: File, w: Int, h: Int, orientation: Int) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(b)
            val p = Paint()
            val hw = w / 2f; val hh = h / 2f
            p.color = Color.RED; c.drawRect(0f, 0f, hw, hh, p)
            p.color = Color.GREEN; c.drawRect(hw, 0f, w.toFloat(), hh, p)
            p.color = Color.BLUE; c.drawRect(0f, hh, hw, h.toFloat(), p)
            p.color = Color.YELLOW; c.drawRect(hw, hh, w.toFloat(), h.toFloat(), p)
            file.outputStream().use { assertTrue(b.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } finally { b.recycle() }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
    }
    private fun quadrants(file: File): List<Int> {
        val b = requireNotNull(BitmapFactory.decodeFile(file.absolutePath))
        try {
            return listOf(b.getPixel(b.width/4, b.height/4), b.getPixel(b.width*3/4,b.height/4),
                b.getPixel(b.width/4,b.height*3/4), b.getPixel(b.width*3/4,b.height*3/4))
        } finally { b.recycle() }
    }
    private fun near(actual: Int, expected: Int) {
        assertTrue("R", kotlin.math.abs(Color.red(actual)-Color.red(expected)) < 25)
        assertTrue("G", kotlin.math.abs(Color.green(actual)-Color.green(expected)) < 25)
        assertTrue("B", kotlin.math.abs(Color.blue(actual)-Color.blue(expected)) < 25)
    }
    @Test fun cameraOrientationAndThumbnailParity() {
        val dir = File(context.cacheDir, "core-test-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        try {
            for (o in 1..8) {
                val source = File(dir,"source-$o.jpg")
                fixture(source, if (o in 5..8) 1600 else 1200, if (o in 5..8) 1200 else 1600, o)
                val a = File(dir,"android-$o.jpg"); val at = File(dir,"android-thumb-$o.jpg")
                val r = File(dir,"rust-$o.jpg"); val rt = File(dir,"rust-thumb-$o.jpg")
                val ar = CaptureProcessor.process(source,a,at,CaptureProcessor.Engine.ANDROID)
                val rr = CaptureProcessor.process(source,r,rt,CaptureProcessor.Engine.RUST)
                assertEquals("JNI must run, not silently fall back",CaptureProcessor.Engine.RUST,rr.engine)
                assertEquals(1200,ar.width); assertEquals(1600,ar.height)
                assertEquals(ar.width,rr.width); assertEquals(ar.height,rr.height)
                val expected = when(o) {
                    2 -> listOf(Color.GREEN,Color.RED,Color.YELLOW,Color.BLUE)
                    3 -> listOf(Color.YELLOW,Color.BLUE,Color.GREEN,Color.RED)
                    4 -> listOf(Color.BLUE,Color.YELLOW,Color.RED,Color.GREEN)
                    5 -> listOf(Color.RED,Color.BLUE,Color.GREEN,Color.YELLOW)
                    6 -> listOf(Color.BLUE,Color.RED,Color.YELLOW,Color.GREEN)
                    7 -> listOf(Color.YELLOW,Color.GREEN,Color.BLUE,Color.RED)
                    8 -> listOf(Color.GREEN,Color.YELLOW,Color.RED,Color.BLUE)
                    else -> listOf(Color.RED,Color.GREEN,Color.BLUE,Color.YELLOW)
                }
                for (out in listOf(a,at,r,rt)) quadrants(out).zip(expected).forEach { near(it.first,it.second) }
                for (out in listOf(at,rt)) {
                    val b = BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    BitmapFactory.decodeFile(out.absolutePath,b)
                    assertEquals(384,b.outWidth); assertEquals(512,b.outHeight)
                }
            }
        } finally { dir.deleteRecursively() }
    }
    @Test fun compareEngineLatencyWithoutSpeedAssertion() {
        val dir = File(context.cacheDir, "core-benchmark-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        try {
            val source=File(dir,"source.jpg"); fixture(source,3000,4000,1)
            val times=mutableMapOf<CaptureProcessor.Engine, MutableList<Long>>()
            repeat(11) { i ->
                val order=if(i%2==0) listOf(CaptureProcessor.Engine.ANDROID,CaptureProcessor.Engine.RUST)
                    else listOf(CaptureProcessor.Engine.RUST,CaptureProcessor.Engine.ANDROID)
                for(engine in order) {
                    val start=System.nanoTime()
                    val result=CaptureProcessor.process(source,File(dir,"$engine-$i.jpg"),File(dir,"$engine-$i-thumb.jpg"),engine)
                    val elapsed=(System.nanoTime()-start)/1_000_000
                    assertEquals(engine,result.engine)
                    if(i>0) times.getOrPut(engine){mutableListOf()}.add(elapsed)
                }
            }
            for((engine,samples) in times) {
                val sorted = samples.sorted()
                Log.i("PhantomCameraBenchmark","$engine samples=$samples medianMs=${(sorted[4]+sorted[5])/2} p90Ms=${sorted[8]} nativeHeapBytes=${android.os.Debug.getNativeHeapAllocatedSize()}")
            }
        } finally { dir.deleteRecursively() }
    }
}
