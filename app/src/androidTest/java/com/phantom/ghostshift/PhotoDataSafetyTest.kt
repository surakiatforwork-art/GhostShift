package com.phantom.ghostshift

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phantom.ghostshift.data.*
import com.phantom.ghostshift.domain.Kind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PhotoDataSafetyTest {
    private suspend fun isolated(block: suspend (ContextWrapper, AppDatabase) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "data-safety-test-" + UUID.randomUUID()).apply { mkdirs() }
        val files = File(root, "files").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val ctx = object : ContextWrapper(base) {
            override fun getFilesDir() = files
            override fun getCacheDir() = cache
            override fun getApplicationContext(): android.content.Context = this
        }
        val db = Room.inMemoryDatabaseBuilder(base, AppDatabase::class.java).build()
        try { block(ctx, db) } finally { db.close(); root.deleteRecursively() }
    }

    private fun row(index: Int, kind: Kind, file: File) =
        PhotoEntity(tag = "${kind.name}-$index", kind = kind, idx = index,
            createdAt = 1L, downloaded = false, downloadedAt = null, editedAt = null,
            filePath = file.absolutePath, width = 60, height = 80)

    private fun jpeg(file: File) {
        val bitmap = Bitmap.createBitmap(60,80,Bitmap.Config.ARGB_8888)
        try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) } }
        finally { bitmap.recycle() }
    }

    @Test fun clearAllDeletesOwnedPhotosButNotExportsOrPendingCapture() = runBlocking {
        isolated { ctx, db ->
            val dao = db.photosDao()
            val repo = PhotoRepository(ctx, dao)
            val current = File(ctx.filesDir, "p_123.jpg").apply { writeText("current") }
            val orphan = File(ctx.filesDir, "pic_123.jpg").apply { writeText("orphan") }
            val unrelated = File(ctx.filesDir, "settings.jpg").apply { writeText("keep") }
            val exported = File(ctx.cacheDir, "p_123.jpg").apply { writeText("keep") }
            val pendingDir = File(ctx.filesDir, "capture_temp").apply { mkdirs() }
            val pending = File(pendingDir, "raw.jpg").apply { writeText("keep") }
            dao.upsert(row(1, Kind.IN, current))
            repo.deleteAll()
            assertTrue(dao.getAllSortedByIdxOnce().isEmpty())
            assertFalse(current.exists()); assertFalse(orphan.exists())
            assertTrue(unrelated.exists()); assertTrue(exported.exists()); assertTrue(pending.exists())
        }
    }

    @Test fun failedReplacementKeepsPreviousFileAndCaptureSource() = runBlocking {
        isolated { ctx, db ->
            val dao = db.photosDao()
            val old = File(ctx.filesDir, "p_234.jpg").also(::jpeg)
            val id = dao.upsert(row(1, Kind.IN, old))
            val previous = old.readBytes()
            val src = File(File(ctx.filesDir, "capture_temp").apply { mkdirs() }, "source.jpg").also(::jpeg)
            val fault = object : PhotosDao by dao {
                override suspend fun upsert(photo: PhotoEntity): Long = throw IllegalStateException("test insert failure")
            }
            val repo = PhotoRepository(ctx, fault)
            val capture = runCatching { repo.saveCapturedPhoto(src, "IN-1", id) }
            assertTrue(capture.isFailure)
            assertTrue(src.isFile)
            assertArrayEquals(previous, old.readBytes())
            assertEquals(old.absolutePath, dao.getById(id)?.filePath)
            val gallery = runCatching { repo.replacePhotoFromUri(id, Uri.fromFile(src)) }
            assertTrue(gallery.isFailure)
            assertTrue(src.isFile)
            assertArrayEquals(previous, old.readBytes())
            assertEquals(old.absolutePath, dao.getById(id)?.filePath)
            assertEquals(1, ctx.filesDir.listFiles()!!.count { it.isFile && it.name.endsWith(".jpg") })
        }
    }

    @Test fun cachePurgePreservesCaptureSourceAndSavedPhoto() = runBlocking {
        isolated { ctx, db ->
            val source = File(File(ctx.filesDir, "capture_temp").apply { mkdirs() }, "raw.jpg").also(::jpeg)
            val original = source.readBytes()
            File(ctx.cacheDir, "arbitrary.jpg").also(::jpeg)
            assertTrue(ctx.cacheDir.deleteRecursively())
            assertArrayEquals(original, source.readBytes())
            val id = requireNotNull(PhotoRepository(ctx, db.photosDao()).saveCapturedPhoto(source, "IN-1"))
            val saved = File(requireNotNull(db.photosDao().getById(id)).filePath)
            val bytes = saved.readBytes()
            assertTrue(bytes.isNotEmpty())
            assertFalse(source.exists())
            assertTrue(ctx.cacheDir.mkdirs())
            File(ctx.cacheDir, "unrelated.tmp").writeText("cache")
            assertTrue(ctx.cacheDir.deleteRecursively())
            assertArrayEquals(bytes, saved.readBytes())
            assertEquals(saved.absolutePath, db.photosDao().getById(id)?.filePath)
        }
    }

    @Test fun interruptedHandoffResumesInOrderAndClearAllCancelsQueue() = runBlocking {
        isolated { ctx, db ->
            val controller = GhostCaptureController(ctx, db, PhotoRepository(ctx, db.photosDao()))
            val root = File(ctx.filesDir, "capture_temp").apply { mkdirs() }
            val inbox = com.phantom.camera.core.CaptureInbox(root)
            fun handoff(index: Int): File {
                val source = File(root, "capture_$index.jpg").also(::jpeg)
                val payload = org.json.JSONObject().put("id", UUID.randomUUID().toString())
                    .put("target", org.json.JSONObject.NULL).toString()
                inbox.write(source, payload, index.toLong())
                return source
            }
            try {
                val first = handoff(1)
                val second = handoff(2)
                val third = handoff(3)
                // Simulate death immediately after Room registered the first handoff.
                db.captureJobs().insert(inbox.read(inbox.journal(first)))
                assertFalse(controller.queue.drain())
                val rows = db.photosDao().getAllSortedByIdxOnce()
                assertEquals(listOf("IN-1","OUT-1","IN-2"), rows.map { it.tag })
                assertEquals(listOf(1L,2L,3L), rows.map { it.createdAt })
                assertTrue(rows.all { File(it.filePath).isFile })
                assertTrue(listOf(first,second,third).none { it.exists() })
                assertTrue(db.captureJobs().all().isEmpty())
                assertTrue(inbox.pending().isEmpty())
                assertFalse(controller.queue.drain())
                assertEquals(3,db.photosDao().getAllSortedByIdxOnce().size)
                val next = handoff(4)
                db.captureJobs().insert(inbox.read(inbox.journal(next)))
                val last = handoff(5)
                controller.clearAll()
                assertTrue(db.photosDao().getAllSortedByIdxOnce().isEmpty())
                assertTrue(db.captureJobs().all().isEmpty())
                assertFalse(next.exists()); assertFalse(last.exists())
                assertTrue(inbox.pending().isEmpty())
                assertFalse(controller.queue.drain())
                assertTrue(db.photosDao().getAllSortedByIdxOnce().isEmpty())
            } finally { controller.queue.close() }
        }
    }

    @Test fun failedHeadRetainsSourceAndCanRetryWithoutReordering() = runBlocking {
        isolated { ctx, db ->
            val controller = GhostCaptureController(ctx, db, PhotoRepository(ctx, db.photosDao()))
            val root = File(ctx.filesDir, "capture_temp").apply { mkdirs() }
            val inbox = com.phantom.camera.core.CaptureInbox(root)
            val first = File(root,"capture_1.jpg").apply { createNewFile() }
            val second = File(root,"capture_2.jpg").also(::jpeg)
            try {
                for ((index,file) in listOf(first,second).withIndex()) {
                    val payload = org.json.JSONObject().put("id", UUID.randomUUID().toString())
                        .put("target", org.json.JSONObject.NULL).toString()
                    inbox.write(file,payload,index.toLong())
                }
                assertTrue(controller.queue.drain())
                assertTrue(controller.queue.drain())
                assertFalse(controller.queue.drain())
                assertEquals(3,db.captureJobs().head()?.failures)
                assertTrue(first.exists() && second.exists())
                assertTrue(db.photosDao().getAllSortedByIdxOnce().isEmpty())
                jpeg(first)
                db.captureJobs().retry(requireNotNull(db.captureJobs().head()).sequence)
                assertFalse(controller.queue.drain())
                assertEquals(listOf("IN-1","OUT-1"),db.photosDao().getAllSortedByIdxOnce().map { it.tag })
            } finally { controller.queue.close() }
        }
    }

    @Test fun swapAndDeleteKeepSharedReferences() = runBlocking {
        isolated { ctx, db ->
            val dao = db.photosDao()
            val repo = PhotoRepository(ctx, dao)
            val same = File(ctx.filesDir, "p_999.jpg").apply { writeText("shared") }
            val a = dao.upsert(row(1, Kind.IN, same))
            val b = dao.upsert(row(1, Kind.OUT, same))
            assertFalse(repo.swapPairContents(1, setOf(a, b + 1000)))
            assertFalse(repo.deletePendingPairAndShift(1, setOf(a, b + 1000)))
            assertEquals(2, dao.getAllSortedByIdxOnce().size)
            assertTrue(repo.swapPairContents(1, setOf(a,b)))
            assertTrue(repo.deletePendingPhotoAndShift(a))
            assertTrue(same.exists())
            assertEquals("IN-1", dao.getById(b)?.tag)
            assertTrue(repo.deletePendingPhotoAndShift(b))
            assertFalse(same.exists())
        }
    }
}
