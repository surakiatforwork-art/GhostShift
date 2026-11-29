package com.phantom.ghostshift.data

import android.content.Context
import androidx.room.withTransaction
import com.phantom.camera.core.*
import com.phantom.ghostshift.domain.SchedulePhoto
import com.phantom.ghostshift.domain.SlotManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID

class GhostCaptureController(
    context: Context,
    private val db: AppDatabase,
    private val repo: PhotoRepository
) {
    private val jobs = db.captureJobs()
    private val photos = db.photosDao()
    private val completed = MutableSharedFlow<Long>(extraBufferCapacity = 64)
    val savedIds = completed.asSharedFlow()
    val queue = PersistentCaptureQueue(context, jobs, ::process)

    fun submit(source: File, targetId: Long?) {
        queue.submit(source, JSONObject().put("id", UUID.randomUUID().toString())
            .put("target", targetId ?: JSONObject.NULL).toString())
    }

    private suspend fun process(job: CaptureJob) {
        repo.mutationMutex.withLock {
            if (jobs.get(job.sequence) == null) return@withLock
            val json = JSONObject(job.payload)
            val targetId = if (json.isNull("target")) null else json.getLong("target")
            val current = repo.currentPhotos()
            val target = if (targetId != null) current.firstOrNull { it.id == targetId }
                ?: error("Replacement target no longer exists; original retained") else null
            val tag = target?.tag ?: SlotManager.computeNextSlot(
                current.filter { it.filePath.isNotBlank() }.map {
                    SchedulePhoto(it.id, it.tag, it.kind, it.idx, it.downloaded, it.downloadedAt)
                }
            )
            val reserved = if (target == null) current.firstOrNull { it.tag == tag && it.filePath.isBlank() } else null
            val id = repo.saveCapturedPhoto(File(job.sourcePath), tag, target?.id ?: reserved?.id,
                jobId = json.getString("id"), capturedAt = job.capturedAt) { entity ->
                db.withTransaction {
                    check(jobs.get(job.sequence) != null) { "Capture was cancelled" }
                    val inserted = photos.upsert(entity)
                    val actual = if (entity.id > 0) entity.id else inserted
                    check(actual > 0)
                    jobs.remove(job.sequence)
                    actual
                }
            } ?: error("Capture was not saved")
            completed.tryEmit(id)
        }
    }

    /** Clear accepted jobs and photos atomically. A late worker cannot resurrect them. */
    suspend fun clearAll() = queue.exclusiveSubmission {
        repo.mutationMutex.withLock {
            withContext(Dispatchers.IO + NonCancellable) {
                val inboxSources = queue.discardInboxLocked()
                var discarded = emptyList<CaptureJob>()
                repo.deleteAll {
                    db.withTransaction {
                        discarded = jobs.all()
                        jobs.clear()
                        photos.deleteAll()
                    }
                }
                (inboxSources + discarded.map { File(it.sourcePath) }).distinct().forEach { source ->
                    if (queue.isOwnedSource(source)) {
                        NativeAttemptGuard.complete(source)
                        source.delete()
                    }
                }
            }
        }
    }
}
