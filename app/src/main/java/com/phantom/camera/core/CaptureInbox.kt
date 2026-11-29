package com.phantom.camera.core

import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** Small durable handoff written when CameraX reports success. Only app-private
 * capture sources are eligible; never scan/import arbitrary JPEGs. */
internal class CaptureInbox(private val root: File) {
    private val suffix = ".pending.json"

    fun journal(source: File) = File(source.parentFile, source.name + suffix)

    fun owns(source: File): Boolean = runCatching {
        source.isFile && !java.nio.file.Files.isSymbolicLink(source.toPath()) &&
            source.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())
    }.getOrDefault(false)

    fun write(source: File, payload: String, capturedAt: Long) {
        require(owns(source)) { "Capture is not in private persistent storage" }
        val path = journal(source)
        if (path.isFile) return // Never change the target of an existing handoff.
        val atomic = AtomicFile(path)
        val bytes = JSONObject().put("payload", payload).put("capturedAt", capturedAt)
            .toString().toByteArray(Charsets.UTF_8)
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (error: Exception) {
            atomic.failWrite(out)
            throw error
        }
        check(path.isFile) { "Capture handoff was not persisted" }
    }

    fun pending(): List<File> = root.walkTopDown().maxDepth(5)
        .onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
        .filter { it.isFile && it.name.endsWith(suffix) &&
            !java.nio.file.Files.isSymbolicLink(it.toPath()) }
        .toList()

    fun source(path: File): File {
        require(path.name.endsWith(suffix))
        val source = File(path.parentFile, path.name.removeSuffix(suffix))
        require(source.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()) &&
            !java.nio.file.Files.isSymbolicLink(source.toPath()))
        return source
    }

    fun read(path: File): CaptureJob {
        val source = source(path)
        val json = AtomicFile(path).openRead().use { JSONObject(it.bufferedReader().readText()) }
        return CaptureJob(sourcePath = source.canonicalPath,
            payload = json.getString("payload"), capturedAt = json.getLong("capturedAt"))
    }

    fun remove(path: File) {
        // Must happen before processing or explicit clear-all to avoid replay.
        AtomicFile(path).delete()
        check(!path.exists() && !File(path.path + ".bak").exists() && !File(path.path + ".new").exists())
    }
}
