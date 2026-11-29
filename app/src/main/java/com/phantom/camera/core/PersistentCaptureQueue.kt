package com.phantom.camera.core

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.work.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class CaptureQueueStatus(val pending: Int = 0, val blocked: Boolean = false)

/** Application-owned FIFO. Commit photo and remove its job in one Room transaction. */
class PersistentCaptureQueue(
    context: Context,
    private val dao: CaptureJobDao,
    private val process: suspend (CaptureJob) -> Unit
) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val drainMutex = Mutex()
    private val submitMutex = Mutex()
    // Conflated wake-up signals, not the durable jobs themselves. A burst of captures
    // must not create one coroutine/WorkManager request per shutter press.
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val captureRoot = File(app.filesDir, "capture_temp")
    private val inbox = CaptureInbox(captureRoot)
    private val inboxIssues = MutableStateFlow<Set<String>>(emptySet())
    val status: StateFlow<CaptureQueueStatus> = combine(dao.observe(), inboxIssues) { jobs, issues ->
        val registered = jobs.map { it.sourcePath }.toSet()
        CaptureQueueStatus(jobs.size + issues.count { it !in registered },
            issues.isNotEmpty() || (jobs.firstOrNull()?.failures ?: 0) >= MAX_FAILURES)
    }.catch { error ->
        Log.e(TAG, "Queue status unavailable", error)
        emit(CaptureQueueStatus(1, true))
    }.stateIn(scope, SharingStarted.Eagerly, CaptureQueueStatus())

    init {
        scope.launch {
            for (signal in wakeups) {
                try { scheduleAndDrain() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.e(TAG, "Capture scheduler failed", e) }
            }
        }
    }

    /** Called on the CameraX callback, before the camera closes. A small AtomicFile
     * records the destination immediately; image processing and Room run off UI. */
    fun submit(source: File, payload: String, capturedAt: Long = System.currentTimeMillis()) {
        if (inbox.owns(source)) {
            try {
                inbox.write(source, payload, capturedAt)
                kick()
            } catch (e: Exception) {
                Log.e(TAG, "Could not persist handoff; source retained", e)
                Toast.makeText(app, "บันทึกคิวไม่สำเร็จ ภาพต้นฉบับยังถูกเก็บไว้", Toast.LENGTH_LONG).show()
            }
        } else {
            // Only the legacy cache callback needs a copy; normal captures never use cache.
            scope.launch {
                try {
                    submitMutex.withLock {
                        withContext(Dispatchers.IO + NonCancellable) {
                            val owned = promoteLegacySource(source)
                            inbox.write(owned, payload, capturedAt)
                            DurablePhotoFile.sync(owned)
                            if (owned != source) source.delete()
                        }
                    }
                    kick()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (e: Exception) {
                    Log.e(TAG, "Could not register legacy capture; original retained", e)
                    Toast.makeText(app, "บันทึกคิวไม่สำเร็จ ภาพต้นฉบับยังถูกเก็บไว้", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Called only under submitMutex. A journal is removed BEFORE the job can run;
     * if interrupted after INSERT, its unique source path prevents duplicate INSERT. */
    private suspend fun registerInboxLocked() {
        val issues = mutableSetOf<String>()
        val entries = inbox.pending().mapNotNull { path ->
            try { path to inbox.read(path) }
            catch (e: Exception) {
                issues += runCatching { inbox.source(path).canonicalPath }.getOrDefault(path.path)
                Log.e(TAG, "Unreadable capture handoff; retained", e)
                null
            }
        }.sortedWith(compareBy<Pair<File, CaptureJob>> { it.second.capturedAt }.thenBy { it.first.name })
        for ((path, job) in entries) {
            try {
                // Missing or damaged originals remain represented as failed jobs.
                val source = File(job.sourcePath)
                if (source.isFile && source.length() > 0) DurablePhotoFile.sync(source)
                dao.insert(job)
                inbox.remove(path)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                issues += job.sourcePath
                Log.e(TAG, "Capture registration failed; handoff retained", e)
                // Do not register later jobs before an earlier unregistered capture.
                entries.dropWhile { it.first != path }.forEach { issues += it.second.sourcePath }
                break
            }
        }
        inboxIssues.value = issues
    }

    /** Startup recovery and every newly accepted JPEG. */
    fun kick() { wakeups.trySend(Unit) }

    private suspend fun scheduleAndDrain() {
        try {
            withContext(Dispatchers.IO) {
                submitMutex.withLock { registerInboxLocked() }
                if (dao.head() != null || inboxIssues.value.isNotEmpty()) {
                    val request = OneTimeWorkRequestBuilder<CaptureQueueWorker>()
                        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, java.util.concurrent.TimeUnit.SECONDS)
                        .build()
                    // Persist the recovery request before starting the fast in-process drain.
                    WorkManager.getInstance(app).enqueueUniqueWork(WORK_NAME,
                        ExistingWorkPolicy.APPEND_OR_REPLACE, request).result.get()
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w(TAG, "WorkManager scheduling failed; startup recovery remains available", e) }
        try { drain() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.e(TAG, "Capture drain failed", e) }
    }

    /** True means a transient problem should be retried by WorkManager. */
    suspend fun drain(): Boolean = withContext(Dispatchers.IO) {
        drainMutex.withLock {
            submitMutex.withLock { registerInboxLocked() }
            while (true) {
                currentCoroutineContext().ensureActive()
                val job = submitMutex.withLock { dao.head() } ?: return@withLock inboxIssues.value.isNotEmpty()
                // Never run a job until its handoff has been removed; otherwise
                // process death after commit could replay it.
                if (inbox.journal(File(job.sourcePath)).exists()) return@withLock true
                if (job.failures >= MAX_FAILURES) return@withLock false
                try {
                    process(job)
                    check(dao.get(job.sequence) == null) { "Capture job not completed" }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    Log.e(TAG, "Capture job failed; source retained", e)
                    dao.fail(job.sequence)
                    val remaining = dao.get(job.sequence)
                    if (remaining != null && remaining.failures >= MAX_FAILURES) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(app, "มีภาพรอบันทึกไม่สำเร็จ กรุณาลองใหม่", Toast.LENGTH_LONG).show()
                        }
                    }
                    return@withLock remaining != null && remaining.failures < MAX_FAILURES
                }
            }
            @Suppress("UNREACHABLE_CODE")
            false
        }
    }

    fun retry() {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { dao.head()?.let { dao.retry(it.sequence) } }
                kick()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Log.e(TAG, "Retry could not start", e) }
        }
    }

    /** Serialize delete-all with submissions. Caller also locks photo mutations. */
    suspend fun <T> exclusiveSubmission(block: suspend () -> T): T = submitMutex.withLock { block() }

    /** Explicit GhostShift delete-all only. Remove handoffs before clearing the DB,
     * so a stale handoff cannot recreate a deleted job after restart. */
    fun discardInboxLocked(): List<File> {
        val discarded = inbox.pending().map { path -> inbox.source(path).also { inbox.remove(path) } }
        inboxIssues.value = emptySet()
        return discarded
    }

    private fun promoteLegacySource(source: File): File {
        if (inbox.owns(source)) return source
        val legacyRoot = File(app.cacheDir, "capture_temp").canonicalFile
        val input = source.canonicalFile
        require(source.isFile && !java.nio.file.Files.isSymbolicLink(source.toPath()) &&
            input.toPath().startsWith(legacyRoot.toPath())) { "Invalid capture source" }
        val relativeParent = input.parentFile!!.relativeTo(legacyRoot)
        val destinationDir = File(captureRoot, relativeParent.path)
        check(destinationDir.isDirectory || destinationDir.mkdirs())
        val destination = File.createTempFile("capture_", ".jpg", destinationDir)
        try {
            input.inputStream().use { from ->
                destination.outputStream().use { to -> from.copyTo(to) }
            }
            DurablePhotoFile.sync(destination)
            return destination
        } catch (e: Exception) {
            destination.delete()
            throw e
        }
    }

    fun isOwnedSource(file: File): Boolean = inbox.owns(file)

    internal fun close() { wakeups.close(); scope.cancel() }

    companion object {
        const val MAX_FAILURES = 3
        private const val TAG = "PhantomCaptureQueue"
        private const val WORK_NAME = "phantom-capture-queue"
    }
}

interface CaptureQueueOwner {
    val persistentCaptureQueue: PersistentCaptureQueue
}

@androidx.annotation.Keep
class CaptureQueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val queue = (applicationContext as? CaptureQueueOwner)?.persistentCaptureQueue
            ?: return Result.failure()
        return try {
            if (queue.drain() && runAttemptCount < 3) Result.retry() else Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            Log.e("PhantomCaptureQueue", "Worker failed", e)
            if (runAttemptCount < 3) Result.retry() else Result.success()
        }
    }
}
