package com.phantom.update.core

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

data class UpdateAsset(
    val version: String, val url: String, val size: Long, val sha256: String,
    val title: String = version, val notes: String = ""
) {
    fun sameFile(other: UpdateAsset) = version.removePrefix("v") == other.version.removePrefix("v") &&
        url == other.url && size == other.size && sha256.equals(other.sha256, true)
}
data class PendingUpdate(val id: Long, val name: String, val asset: UpdateAsset, val beta: Boolean)
data class UpdateProgress(val status: Int, val done: Long, val total: Long, val reason: Int)
data class PreparedUpdate(val intent: Intent, val code: Long)

object UpdateRules {
    const val RESERVE = 64L * 1024 * 1024
    fun obsolete(saved: UpdateAsset, latest: UpdateAsset, compare: (String,String) -> Int): Boolean {
        val order = compare(latest.version, saved.version)
        return order > 0 || (order == 0 && !saved.sameFile(latest))
    }
    fun requiredDownloadSpace(size: Long) = size + RESERVE
    // Private APK copy + approximate installer staging. Android can still reject an install.
    fun requiredInstallSpace(size: Long) = size * 2 + RESERVE
    fun canUpgrade(installedCode: Long, incomingCode: Long) = installedCode >= 0 && incomingCode > installedCode
    fun confirmedInstall(installedCode: Long, expectedCode: Long) = expectedCode > 0 && installedCode >= expectedCode
    fun resultText(result: Int, installed: Long, expected: Long): String = when {
        confirmedInstall(installed, expected) -> "ติดตั้งอัปเดตสำเร็จ"
        result == Activity.RESULT_FIRST_USER -> "Android แจ้งว่าติดตั้งไม่สำเร็จ ดาวน์โหลดใหม่ได้โดยไม่ต้องลบแอป"
        result == Activity.RESULT_CANCELED -> "ยกเลิกหรือยังติดตั้งไม่สำเร็จ สามารถลองใหม่ได้"
        else -> "ยังยืนยันการติดตั้งไม่ได้ ตรวจสอบเวอร์ชันหรือลองใหม่"
    }
}

/** Shared durable download logic. Only updater-owned files and preferences are touched.
 * Android DownloadManager continues independently of Compose and process lifetime. */
class UpdateStore(
    context: Context,
    private val prefsName: String,
    private val prefix: String,
    private val label: String,
    private val authority: String,
    private val compare: (String, String) -> Int
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val downloads get() = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val safeName = Regex(Regex.escape(prefix) + "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.apk")
    private fun downloadDir() = requireNotNull(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)) { "ไม่พบพื้นที่ดาวน์โหลด" }
    private fun installDir() = File(app.filesDir, "update_install").apply { check(isDirectory || mkdirs()) }
    private fun file(name: String): File {
        require(safeName.matches(name))
        val root = downloadDir().canonicalFile
        val f = File(root, name)
        require(f.canonicalFile.parentFile == root && !java.nio.file.Files.isSymbolicLink(f.toPath()))
        return f
    }
    private fun installed() = app.packageManager.getPackageInfo(app.packageName, 0)
    val version: String get() = installed().versionName.orEmpty()
    private fun installedCode() = PackageInfoCompat.getLongVersionCode(installed())
    private fun readAsset(): UpdateAsset? {
        val tag = prefs.getString("tag", null) ?: return null
        val url = prefs.getString("url", null) ?: return null
        val sha = prefs.getString("sha256", null) ?: return null
        val size = prefs.getLong("size", -1)
        if (size !in 1024L..(1024L * 1024 * 1024) || !sha.matches(Regex("[0-9a-fA-F]{64}")) ||
            !url.startsWith("https://github.com/")) return null
        return UpdateAsset(tag.removePrefix("v"), url, size, sha)
    }
    private fun recoverId(asset: UpdateAsset, title: String): Long {
        downloads.query(DownloadManager.Query())?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)) == title &&
                    c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)) == asset.url)
                    return c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
            }
        }
        return -1
    }
    private fun readPending(): PendingUpdate? {
        val asset = readAsset() ?: return null
        val name = prefs.getString("file", null)?.takeIf { safeName.matches(it) } ?: return null
        var id = prefs.getLong("id", -1)
        if (id < 0) {
            val title = prefs.getString("requestTitle", null) ?: return null
            id = recoverId(asset, title)
            if (id < 0) return null
            check(prefs.edit().putLong("id", id).commit()) { "บันทึกสถานะดาวน์โหลดไม่ได้" }
        }
        return PendingUpdate(id, name, asset, prefs.getBoolean("beta", asset.version.contains("-beta.")))
    }
    private fun row(p: PendingUpdate): UpdateProgress? {
        downloads.query(DownloadManager.Query().setFilterById(p.id))?.use { c ->
            if (!c.moveToFirst()) return null
            if (c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)) != p.asset.url) return null
            val title = prefs.getString("requestTitle", null)
            if (title != null && c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)) != title) return null
            val local = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
            if (local != null) {
                val uri = Uri.parse(local)
                if (uri.scheme == "file" && uri.path?.let { File(it).canonicalFile } != file(p.name).canonicalFile) return null
            }
            return UpdateProgress(c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
        }
        return null
    }
    private fun cleanupInstallerCopies() {
        val dir = File(app.filesDir, "update_install")
        dir.listFiles()?.filter { safeName.matches(it.name) &&
            !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile == dir.canonicalFile }
            ?.forEach { it.delete() }
    }
    private fun cleanupLegacy() {
        // Previous builds used these exact updater-specific names. Never scan photo folders.
        if (prefix == "ghost-update-") {
            val dir = File(app.cacheDir, "updates")
            dir.listFiles()?.filter {
                (safeName.matches(it.name) ||
                    safeName.matches(it.name.removeSuffix("-staging.apk") + ".apk") ||
                    it.name in setOf("update.apk", "update.part")) &&
                    !java.nio.file.Files.isSymbolicLink(it.toPath()) &&
                    it.canonicalFile.parentFile == dir.canonicalFile
            }?.forEach { it.delete() }
        } else if (prefix == "keeper-update-") {
            runCatching { File(downloadDir(), "ImageKeeper_official_update.apk").delete() }
        }
    }
    private fun discardLocked(p: PendingUpdate?) {
        val matching = p?.let { runCatching { row(it) != null }.getOrDefault(false) } == true
        // Clear only dedicated updater metadata, never application settings or photo files.
        check(prefs.edit().clear().commit()) { "ล้างสถานะอัปเดตไม่ได้" }
        if (p != null) {
            if (matching) runCatching { downloads.remove(p.id) }
            runCatching { file(p.name).delete() }
        }
        cleanupInstallerCopies()
        cleanupLegacy()
    }
    suspend fun active(): PendingUpdate? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val p = readPending()
            if (p == null) {
                if (prefs.contains("tag")) discardLocked(null)
                null
            } else if (UpdateRules.confirmedInstall(installedCode(), prefs.getLong("attemptCode", -1))) {
                discardLocked(p)
                prefs.edit().putString("lastResult", "ติดตั้งอัปเดตสำเร็จ").commit()
                null
            } else if (compare(p.asset.version, version) <= 0 || row(p) == null) {
                discardLocked(p); null
            } else p
        }
    }
    suspend fun progress(p: PendingUpdate): UpdateProgress? = withContext(Dispatchers.IO) {
        synchronized(lock) { if (readPending()?.id == p.id) row(p) else null }
    }
    suspend fun discard(p: PendingUpdate) = withContext(Dispatchers.IO) {
        synchronized(lock) { if (readPending()?.id == p.id) discardLocked(p) }
    }
    suspend fun start(asset: UpdateAsset, beta: Boolean): PendingUpdate = withContext(Dispatchers.IO) {
        synchronized(lock) {
            require(compare(asset.version, version) > 0) { "เวอร์ชันนี้ไม่ใหม่กว่าแอปที่ติดตั้ง" }
            require(asset.size in 1024L..(1024L * 1024 * 1024) && asset.sha256.matches(Regex("[0-9a-fA-F]{64}")))
            val previous = readPending()
            val previousRow = previous?.let { row(it) }
            if (previous != null && previous.asset.sameFile(asset) &&
                previousRow != null && previousRow.status != DownloadManager.STATUS_FAILED)
                return@synchronized previous
            val dir = downloadDir()
            check(dir.isDirectory || dir.mkdirs())
            require(StatFs(dir.absolutePath).availableBytes >= UpdateRules.requiredDownloadSpace(asset.size)) {
                "พื้นที่ไม่พอสำหรับดาวน์โหลด APK กรุณาเพิ่มพื้นที่ว่างโดยไม่ลบข้อมูลแอป"
            }
            discardLocked(previous)
            val name = prefix + UUID.randomUUID() + ".apk"
            val title = "$label v${asset.version.removePrefix("v")} · ${name.takeLast(12).removeSuffix(".apk")}"
            // Persist before enqueue: if the process dies after enqueue, recover by unique title and URL.
            check(prefs.edit().putLong("id", -1).putString("tag", asset.version)
                .putString("url", asset.url).putString("sha256", asset.sha256).putLong("size", asset.size)
                .putString("file", name).putString("requestTitle", title).putBoolean("beta", beta).commit())
            val request = DownloadManager.Request(Uri.parse(asset.url))
                .setTitle(title).setDescription("ดาวน์โหลดอัปเดตจาก GitHub")
                .setMimeType("application/vnd.android.package-archive")
                .setAllowedOverMetered(true)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, name)
            val id = downloads.enqueue(request)
            check(prefs.edit().putLong("id", id).commit()) { "บันทึกสถานะไม่ได้ เปิดแอปใหม่เพื่อกู้การดาวน์โหลด" }
            PendingUpdate(id, name, asset, beta)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun verifyFile(apk: File, asset: UpdateAsset): Long {
        require(apk.isFile && apk.length() == asset.size) { "ไฟล์ APK ไม่ครบหรือหายไป" }
        val hash = MessageDigest.getInstance("SHA-256")
        apk.inputStream().buffered().use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(bytes)
                if (n < 0) break
                hash.update(bytes,0,n)
            }
        }
        val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        require(asset.sha256.equals(digest,true)) { "SHA-256 ของ APK ไม่ตรง" }
        val pm = app.packageManager
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val incoming = pm.getPackageArchiveInfo(apk.absolutePath, flag) ?: error("APK ไม่ถูกต้อง")
        val local = pm.getPackageInfo(app.packageName, flag)
        require(incoming.packageName == app.packageName) { "APK เป็นคนละแอป" }
        require(incoming.versionName == asset.version.removePrefix("v") &&
            UpdateRules.canUpgrade(PackageInfoCompat.getLongVersionCode(local),PackageInfoCompat.getLongVersionCode(incoming))) {
            "Version Code หรือเวอร์ชันไม่ถูกต้อง"
        }
        require(incoming.applicationInfo?.minSdkVersion?.let { it <= Build.VERSION.SDK_INT } == true) { "Android รุ่นนี้ไม่รองรับ" }
        fun sign(p: android.content.pm.PackageInfo) = (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures)
            ?.map { it.toCharsString() }?.toSet().orEmpty()
        require(sign(incoming).isNotEmpty() && sign(incoming) == sign(local)) { "ลายเซ็น APK ไม่ตรงกับแอปที่ติดตั้ง" }
        return PackageInfoCompat.getLongVersionCode(incoming)
    }
    suspend fun verify(p: PendingUpdate): Long = withContext(Dispatchers.IO) {
        require(progress(p)?.status == DownloadManager.STATUS_SUCCESSFUL) { "ดาวน์โหลดยังไม่สมบูรณ์" }
        val code = verifyFile(file(p.name), p.asset)
        require(readPending()?.id == p.id) { "งานดาวน์โหลดเปลี่ยนแล้ว" }
        code
    }
    /** Copy the untrusted external download into private app storage, then verify
     * those exact bytes before granting the installer a read-only URI. */
    @Suppress("DEPRECATION")
    suspend fun prepare(p: PendingUpdate): PreparedUpdate = withContext(Dispatchers.IO) {
        require(progress(p)?.status == DownloadManager.STATUS_SUCCESSFUL)
        val dir = installDir()
        require(StatFs(dir.absolutePath).availableBytes >= UpdateRules.requiredInstallSpace(p.asset.size)) {
            "พื้นที่ไม่พอสำหรับติดตั้ง กรุณาเพิ่มพื้นที่ว่างและลองใหม่"
        }
        val target = File(dir, prefix + UUID.randomUUID() + ".apk")
        try {
            file(p.name).inputStream().use { input ->
                target.outputStream().use { output ->
                    val bytes = ByteArray(65536)
                    var count = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(bytes)
                        if (n < 0) break
                        count += n
                        require(count <= p.asset.size) { "ไฟล์ APK มีขนาดผิดปกติ" }
                        output.write(bytes,0,n)
                    }
                    output.flush(); output.fd.sync()
                }
            }
            val code = verifyFile(target,p.asset)
            val uri = FileProvider.getUriForFile(app, authority, target)
            synchronized(lock) {
                require(readPending()?.id == p.id)
                check(prefs.edit().putLong("attemptCode", code).putString("attemptFile",target.name).commit())
            }
            PreparedUpdate(Intent(Intent.ACTION_INSTALL_PACKAGE).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_RETURN_RESULT,true),code)
        } catch (e: Exception) { target.delete(); throw e }
    }
    suspend fun finish(result: Int): String = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val expected = prefs.getLong("attemptCode",-1)
            val code = installedCode()
            val message = UpdateRules.resultText(result,code,expected)
            if (UpdateRules.confirmedInstall(code, expected)) {
                discardLocked(readPending())
                prefs.edit().putString("lastResult", message).commit()
            } else {
                // Keep verified download; only the private installer copy can be retired.
                val name = prefs.getString("attemptFile",null)
                if (name != null && safeName.matches(name)) runCatching { File(installDir(),name).delete() }
                check(prefs.edit().remove("attemptCode").remove("attemptFile").putString("lastResult",message).commit())
            }
            message
        }
    }
    fun previousResult(): String? = if (prefs.getLong("attemptCode",-1) > 0)
        "ยังไม่ยืนยันผลติดตั้งครั้งก่อน สามารถตรวจสอบแล้วลองใหม่ได้"
    else prefs.getString("lastResult",null)

    companion object { private val lock = Any() }
}
