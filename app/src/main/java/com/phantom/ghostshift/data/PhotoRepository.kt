package com.phantom.ghostshift.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.phantom.ghostshift.domain.Kind
import com.phantom.ghostshift.domain.SlotManager
import com.phantom.ghostshift.domain.parseTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max

class PhotoRepository(
    private val context: Context,
    private val dao: PhotosDao
) {
    companion object {
        private const val TAG = "PhotoRepository"
        private const val EXPORT_FOLDER = "GhostShift"

        // java.io.File requires a prefix of at least three characters.
        internal fun createCaptureOutput(directory: File): File =
            File.createTempFile("pic_", ".jpg", directory)

        internal fun buildExportFileName(tag: String, exportedAt: Long): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date(exportedAt))
            return "${tag}_$stamp.jpg"
        }
    }

    val allPhotos: Flow<List<PhotoEntity>> = dao.getAllSortedByIdx()
    val pendingPhotos: Flow<List<PhotoEntity>> = dao.getPendingSorted()
    val downloadedPhotos: Flow<List<PhotoEntity>> = dao.getDownloadedSorted()

    // Shared across ViewModels using the application repository.
    internal val mutationMutex = kotlinx.coroutines.sync.Mutex()
    suspend fun getById(id: Long): PhotoEntity? = dao.getById(id)
    suspend fun currentPhotos(): List<PhotoEntity> = dao.getAllSortedByIdxOnce()

    private suspend fun deleteUnreferenced(path: String) {
        if (path.isBlank()) return
        val candidate = File(path)
        if (!PhotoFileSafety.isOwnedPhoto(context.filesDir, candidate)) return
        val referenced = try {
            dao.getAllSortedByIdxOnce().any {
                it.filePath.isNotBlank() && runCatching { File(it.filePath).canonicalFile == candidate.canonicalFile }.getOrDefault(true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Skip cleanup: cannot check references", e)
            true
        }
        if (!referenced && !candidate.delete() && candidate.exists()) Log.w(TAG, "Photo cleanup failed")
    }

    suspend fun reserveStorePair(request:com.phantom.ghostshift.integration.StoreContextLink.Request):Long? =
        dao.reserveStorePair(request)

    suspend fun reservePair(remark: String): Long? {
        val index = (dao.getAllSortedByIdxOnce().maxOfOrNull { it.idx } ?: 0) + 1
        dao.upsertPair(Kind.entries.map { kind ->
            PhotoEntity(tag = "${kind.name}-$index", kind = kind, idx = index,
                createdAt = System.currentTimeMillis(), downloaded = false, downloadedAt = null,
                editedAt = null, filePath = "", width = 0, height = 0,
                remark = remark.trim().take(120).ifBlank { null })
        })
        return dao.getAllSortedByIdxOnce().firstOrNull { it.idx == index && it.kind == Kind.IN }?.id
    }

    suspend fun savePairRemark(index: Int, remark: String, expectedIds: Set<Long>? = null) {
        val normalized = remark.trim().take(120).ifBlank { null }
        withContext(Dispatchers.IO) {
            if (expectedIds != null && dao.getAllSortedByIdxOnce().filter { it.idx == index }.map { it.id }.toSet() != expectedIds)
                return@withContext
            dao.updatePairRemark(index, normalized)
        }
    }

    suspend fun addPhotoFromUri(
        uri: Uri,
        tag: String,
        mirrorHorizontally: Boolean = false,
        remark: String? = null
    ): Long? {
        return processAndSave(uri, tag, mirrorHorizontally = mirrorHorizontally, remark = remark)
    }

    suspend fun replacePhotoFromUri(id: Long, uri: Uri, mirrorHorizontally: Boolean = false): Long? {
        val photo = dao.getById(id) ?: return null
        return processAndSave(uri, photo.tag, replaceId = id, mirrorHorizontally = mirrorHorizontally)
    }

    /** Camera-owned private source; keep it until the database commit succeeds. */
    suspend fun saveCapturedPhoto(
        source: File, tag: String, replaceId: Long? = null,
        jobId: String? = null, capturedAt: Long = System.currentTimeMillis(),
        commit: (suspend (PhotoEntity) -> Long)? = null
    ): Long? =
        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            val start = System.nanoTime()
            val roots = listOf(File(context.filesDir, "capture_temp"), File(context.cacheDir, "capture_temp"))
                .map { it.canonicalFile }
            require(source.canonicalFile.parentFile in roots && source.isFile)
            com.phantom.camera.core.DurablePhotoFile.sync(source)
            val old = replaceId?.let { dao.getById(it) }
            if (replaceId != null && old == null) return@withContext null
            val (kind, idx) = tag.parseTag() ?: error("Invalid capture slot")
            val file = if (jobId == null) createCaptureOutput(context.filesDir) else {
                require(java.util.UUID.fromString(jobId).toString() == jobId)
                File(context.filesDir, "pic_queue_$jobId.jpg").also { output ->
                    // Only an uncommitted output from this same job may be retried.
                    check(dao.getAllSortedByIdxOnce().none { it.filePath == output.absolutePath })
                    if (output.exists()) check(output.isFile && output.delete())
                }
            }
            val result = try {
                com.phantom.camera.core.CaptureProcessor.process(source, file,
                    engine = com.phantom.camera.core.NativeAttemptGuard.select(source,
                        com.phantom.camera.core.CaptureProcessor.experimentEngine(context))).also {
                    com.phantom.camera.core.DurablePhotoFile.sync(file)
                    com.phantom.camera.core.NativeAttemptGuard.complete(source)
                }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            // Once processing succeeds, finish the DB/file handoff even during navigation.
            withContext(kotlinx.coroutines.NonCancellable) {
                val entity = old?.copy(filePath = file.absolutePath,
                    width = result.width, height = result.height, editedAt = System.currentTimeMillis())
                    ?: PhotoEntity(tag = tag, kind = kind, idx = idx, createdAt = capturedAt,
                        downloaded = false, downloadedAt = null, editedAt = null, filePath = file.absolutePath,
                        width = result.width, height = result.height, remark = null)
                val dbStart = System.nanoTime()
                val id = try {
                    if (commit != null) commit(entity)
                    else { val inserted = dao.upsert(entity); old?.id ?: inserted.takeIf { it > 0 } }
                }
                    catch (e: Exception) { file.delete(); throw e }
                if (id != null) {
                    old?.filePath?.takeIf { it.isNotBlank() && it != file.absolutePath }?.let { deleteUnreferenced(it) }
                    source.delete()
                }
                Log.i("PhantomCameraCore", "ghost saved engine=${result.engine} dbMs=${(System.nanoTime()-dbStart)/1_000_000} repositoryMs=${(System.nanoTime()-start)/1_000_000}")
                id
            }
        }

    private suspend fun processAndSave(
        uri: Uri,
        tag: String,
        replaceId: Long? = null,
        mirrorHorizontally: Boolean = false,
        remark: String? = null
    ): Long? {
        return withContext(Dispatchers.IO) {
            val normalizedRemark = remark?.trim()?.take(120)?.ifBlank { null }
            val (kind, idx) = tag.parseTag() ?: (Kind.IN to 0) // Should validation happen before? Yes.
            
            // Decode & Resize
            val (bitmap, width, height) = decodeAndResize(uri, mirrorHorizontally)
            val file = try { createCaptureOutput(context.filesDir) }
                catch (e: Exception) { bitmap.recycle(); throw e }
            try {
                FileOutputStream(file).use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) { "JPEG encode failed" }
                    out.flush()
                    out.fd.sync()
                }
            } catch (e: Exception) {
                file.delete()
                throw e
            } finally { bitmap.recycle() }

            withContext(kotlinx.coroutines.NonCancellable) {
                val old = replaceId?.let { dao.getById(it) }
                if (replaceId != null && old == null) {
                    file.delete()
                    return@withContext null
                }
                val entity = old?.copy(filePath = file.absolutePath, width = width, height = height,
                    editedAt = System.currentTimeMillis(), remark = normalizedRemark ?: old.remark)
                    ?: PhotoEntity(tag = tag, kind = kind, idx = idx, createdAt = System.currentTimeMillis(),
                        downloaded = false, downloadedAt = null, editedAt = null, filePath = file.absolutePath,
                        width = width, height = height, remark = normalizedRemark)
                val inserted = try { dao.upsert(entity) } catch (e: Exception) { file.delete(); throw e }
                old?.let { deleteUnreferenced(it.filePath) }
                old?.id ?: inserted
            }
        }
    }

    private fun decodeAndResize(uri: Uri, mirrorHorizontally: Boolean): Triple<Bitmap, Int, Int> {
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        var original = context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input)
        } ?: throw Exception("Cannot decode image")

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> { matrix.setRotate(180f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        }
        if (!matrix.isIdentity) {
            val oriented = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
            if (oriented != original) original.recycle()
            original = oriented
        }
        if (original.width > original.height) {
            val portrait = Bitmap.createBitmap(
                original, 0, 0, original.width, original.height,
                Matrix().apply { postRotate(90f) }, true
            )
            if (portrait != original) original.recycle()
            original = portrait
        }
        if (mirrorHorizontally) {
            val mirrored = Bitmap.createBitmap(
                original, 0, 0, original.width, original.height,
                Matrix().apply { postScale(-1f, 1f) }, true
            )
            if (mirrored != original) original.recycle()
            original = mirrored
        }

        val w = original.width
        val h = original.height
        
        // 2. Center Crop to 3:4 (Portrait) or 4:3 (Landscape)?
        // Web Rule: "Portrait 4:3" -> 3:4.
        // If image is landscape, we invoke logic to crop or keep?
        // Web usually enforces "Passport/Portrait" style.
        // Let's enforce 3:4 if it's portrait-ish, or 4:3 if landscape?
        // User said "output MUST be portrait 4:3 (i.e., 3:4 in portrait)".
        
        // Determine target aspect
        val targetRatio = 3f / 4f
        val currentRatio = w.toFloat() / h.toFloat()
        
        var cropped: Bitmap = original
        
        // Only crop if significantly different? 
        // Strict parity: Force 3:4.
        // If landscape (w > h), crop to 3:4? That would lose a lot.
        // Assuming user takes portrait photos. If landscape, we might crop to center 3:4.
        
        if (w > h) {
             // Landscape source: Crop to center vertical 3:4?
             // That effectively means taking a vertical slice.
             val targetW = (h * targetRatio).toInt()
             val startX = max(0, (w - targetW) / 2)
             cropped = Bitmap.createBitmap(original, startX, 0, targetW, h)
        } else {
             // Portrait source
             if (currentRatio > targetRatio) {
                 // Too wide -> Crop width
                 val targetW = (h * targetRatio).toInt()
                 val startX = max(0, (w - targetW) / 2)
                 cropped = Bitmap.createBitmap(original, startX, 0, targetW, h)
             } else if (currentRatio < targetRatio) {
                 // Too tall -> Crop height
                 val targetH = (w / targetRatio).toInt()
                 val startY = max(0, (h - targetH) / 2)
                 cropped = Bitmap.createBitmap(original, 0, startY, w, targetH)
             }
        }
        
        if (cropped != original) original.recycle()
        
        // 3. Resize Max Side 1600
        val maxSide = 1600
        val cw = cropped.width
        val ch = cropped.height
        val s = max(cw, ch)
        
        if (s <= maxSide) return Triple(cropped, cw, ch)
        
        val scale = maxSide.toFloat() / s
        val newW = (cw * scale).toInt()
        val newH = (ch * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(cropped, newW, newH, true)
        if (scaled != cropped) cropped.recycle()
        
        return Triple(scaled, newW, newH)
    }

    suspend fun exportPhoto(photo: PhotoEntity): Boolean {
        val firstAttemptAt = System.currentTimeMillis()
        if (exportPhotoOnce(photo, firstAttemptAt)) return true

        delay(150)
        return exportPhotoOnce(photo, System.currentTimeMillis())
    }

    private suspend fun exportPhotoOnce(photo: PhotoEntity, exportedAt: Long): Boolean {
        return withContext(Dispatchers.IO) {
            var destUri: Uri? = null
            try {
                val srcFile = File(photo.filePath)
                if (!srcFile.exists()) return@withContext false

                val filename = buildExportFileName(photo.tag, exportedAt)

                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                    put(MediaStore.MediaColumns.MIME_TYPE, photo.mime)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$EXPORT_FOLDER")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                }

                val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }

                val resolver = context.contentResolver
                destUri = resolver.insert(collection, values) ?: return@withContext false
                val output = resolver.openOutputStream(destUri)
                    ?: throw IllegalStateException("Cannot open output stream for $destUri")
                output.use { out ->
                    srcFile.inputStream().use { input ->
                        input.copyTo(out)
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(destUri, values, null, null)
                }

                if (!photo.downloaded || photo.downloadedAt == null) {
                    val updated = photo.copy(downloaded = true, downloadedAt = photo.downloadedAt ?: exportedAt)
                    dao.upsert(updated)
                }

                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to export ${photo.tag}", e)
                destUri?.let { uri ->
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }
                false
            }
        }
    }
    
    suspend fun deletePhoto(photo: PhotoEntity) {
        withContext(Dispatchers.IO) {
            withContext(kotlinx.coroutines.NonCancellable) {
                dao.delete(photo)
                deleteUnreferenced(photo.filePath)
            }
        }
    }

    suspend fun deletePendingPhotoAndShift(photoId: Long): Boolean {
        return withContext(Dispatchers.IO) {
            val target = dao.getById(photoId) ?: return@withContext false
            if (target.downloadedAt != null) return@withContext false

            withContext(kotlinx.coroutines.NonCancellable) {
                val remaining = dao.getAllSortedByIdxOnce().filterNot { it.id == target.id }.sortedBySlot()
                val pending = remaining.filter { it.downloadedAt == null }
                dao.deleteAndResequence(listOf(target), resequenced(remaining, pending))
                deleteUnreferenced(target.filePath)
            }
            true
        }
    }

    suspend fun reorderPendingByIds(orderedPendingIds: List<Long>): Boolean {
        return withContext(Dispatchers.IO) {
            val all = dao.getAllSortedByIdxOnce().sortedBySlot()
            val pending = all.filter { it.downloadedAt == null }
            if (pending.isEmpty()) return@withContext false

            val pendingById = pending.associateBy { it.id }
            val orderedDistinctIds = orderedPendingIds.distinct()
            val orderedIdSet = orderedDistinctIds.toSet()

            val reorderedPending = mutableListOf<PhotoEntity>()
            for (id in orderedDistinctIds) {
                val p = pendingById[id] ?: continue
                reorderedPending.add(p)
            }
            for (p in pending) {
                if (p.id !in orderedIdSet) reorderedPending.add(p)
            }

            val originalIds = pending.map { it.id }
            val targetIds = reorderedPending.map { it.id }
            if (originalIds == targetIds) return@withContext false

            resequencePendingList(all, reorderedPending)
            true
        }
    }

    suspend fun deletePendingPairAndShift(index: Int, expectedIds: Set<Long>? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val allBeforeDelete = dao.getAllSortedByIdxOnce().sortedBySlot()
            val pair = allBeforeDelete.filter { it.idx == index }
            if (expectedIds != null && pair.map { it.id }.toSet() != expectedIds) return@withContext false
            if (pair.size != 2 || pair.any { it.downloadedAt != null }) return@withContext false

            withContext(kotlinx.coroutines.NonCancellable) {
                val ids = pair.map { it.id }.toSet()
                val remaining = allBeforeDelete.filterNot { it.id in ids }
                val pending = remaining.filter { it.downloadedAt == null }
                dao.deleteAndResequence(pair, resequenced(remaining, pending))
                pair.forEach { deleteUnreferenced(it.filePath) }
            }
            true
        }
    }

    /**
     * Reorders only complete, unexported pairs. Incomplete/exported pairs retain their slot
     * so an already exported IN/OUT image can never become paired with a different photo.
     */
    suspend fun reorderCompletePendingPairs(orderedPairIds: List<Long>): Boolean {
        return withContext(Dispatchers.IO) {
            val all = dao.getAllSortedByIdxOnce().sortedBySlot()
            val reorderablePairs = all
                .groupBy { it.idx }
                .toSortedMap()
                .mapNotNull { (index, photos) ->
                    val inPhoto = photos.firstOrNull { it.kind == Kind.IN }
                    val outPhoto = photos.firstOrNull { it.kind == Kind.OUT }
                    if (inPhoto != null && outPhoto != null &&
                        inPhoto.downloadedAt == null && outPhoto.downloadedAt == null
                    ) {
                        Triple(index, inPhoto, outPhoto)
                    } else {
                        null
                    }
                }
            if (reorderablePairs.size < 2) return@withContext false

            val pairsById = reorderablePairs.associateBy { it.second.id }
            val requested = orderedPairIds.distinct().mapNotNull(pairsById::get)
            val requestedIds = requested.map { it.second.id }.toSet()
            val reordered = requested + reorderablePairs.filter { it.second.id !in requestedIds }
            if (reordered.map { it.second.id } == reorderablePairs.map { it.second.id }) return@withContext false

            val slots = reorderablePairs.map { it.first }
            val now = System.currentTimeMillis()
            dao.upsertPair(slots.zip(reordered).flatMap { (slot, pair) ->
                listOf(pair.second.copy(idx = slot, tag = "IN-$slot", editedAt = now),
                    pair.third.copy(idx = slot, tag = "OUT-$slot", editedAt = now))
            })
            true
        }
    }

    suspend fun swapPairContents(index: Int, expectedIds: Set<Long>? = null): Boolean = withContext(Dispatchers.IO) {
        val all = dao.getAllSortedByIdxOnce()
        val inPhoto = all.firstOrNull { it.idx == index && it.kind == Kind.IN } ?: return@withContext false
        val outPhoto = all.firstOrNull { it.idx == index && it.kind == Kind.OUT } ?: return@withContext false
        if (expectedIds != null && setOf(inPhoto.id, outPhoto.id) != expectedIds) return@withContext false
        if (inPhoto.downloadedAt != null || outPhoto.downloadedAt != null) return@withContext false
        val now = System.currentTimeMillis()
        dao.upsertPair(listOf(
            inPhoto.copy(filePath = outPhoto.filePath, width = outPhoto.width, height = outPhoto.height, mime = outPhoto.mime, editedAt = now),
            outPhoto.copy(filePath = inPhoto.filePath, width = inPhoto.width, height = inPhoto.height, mime = inPhoto.mime, editedAt = now)
        ))
        true
    }
    
    suspend fun deleteAll(clearRecords: (suspend () -> Unit)? = null) {
        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            // Called under mutationMutex. Clear records first; never delete live references.
            if (clearRecords == null) dao.deleteAll() else clearRecords()
            val remaining = dao.getAllSortedByIdxOnce()
            if (remaining.isEmpty()) {
                context.filesDir.listFiles()?.filter { PhotoFileSafety.isOwnedPhoto(context.filesDir, it) }
                    ?.forEach { if (!it.delete() && it.exists()) Log.w(TAG, "Photo cleanup failed") }
            }
            // Do not touch MediaStore exports, gallery originals, settings, or failed capture sources.
        }
    }

    private fun List<PhotoEntity>.sortedBySlot(): List<PhotoEntity> {
        return this.sortedWith(compareBy<PhotoEntity> { it.idx }.thenBy { if (it.kind == Kind.IN) 0 else 1 })
    }

    private fun nextPendingStartTag(allSorted: List<PhotoEntity>): String {
        val lastDownloaded = allSorted
            .filter { it.downloadedAt != null }
            .sortedBy { it.downloadedAt }
            .lastOrNull()

        return if (lastDownloaded != null) {
            SlotManager.nextTagInSequence(lastDownloaded.tag) ?: "IN-1"
        } else {
            "IN-1"
        }
    }

    private suspend fun resequencePendingList(allSorted: List<PhotoEntity>, pendingOrdered: List<PhotoEntity>) {
        val updated = resequenced(allSorted, pendingOrdered)
        if (updated.isNotEmpty()) dao.upsertPair(updated)
    }

    private fun resequenced(allSorted: List<PhotoEntity>, pendingOrdered: List<PhotoEntity>): List<PhotoEntity> {
        var nextTag = nextPendingStartTag(allSorted)
        val updated = mutableListOf<PhotoEntity>()
        for (photo in pendingOrdered) {
            val (kind, idx) = nextTag.parseTag() ?: break
            updated.add(photo.copy(tag = nextTag, kind = kind, idx = idx))
            nextTag = SlotManager.nextTagInSequence(nextTag) ?: break
        }
        return updated
    }
}
