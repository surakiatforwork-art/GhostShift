package com.phantom.ghostshift.system

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.security.MessageDigest

data class AppRelease(val version: String, val url: String, val size: Long, val digest: String?)

object AppUpdater {
    private const val REPO = "surakiatforwork-art/GhostShift"
    private const val MAX_BYTES = 100L * 1024 * 1024
    private val pattern = Regex("v?([0-9]+(?:\\.[0-9]+){0,3})(?:-beta\\.([0-9]+))?")
    fun installedVersion(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    fun compareVersions(remote: String, local: String): Int {
        fun parse(v: String): Pair<List<Int>, Int?>? {
            val m = pattern.matchEntire(v) ?: return null
            val parts = m.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
            val beta = m.groups[2]?.value?.let { it.toIntOrNull() ?: return null }
            return parts to beta
        }
        val r = parse(remote) ?: return 0
        val l = parse(local) ?: return 0
        for (i in 0 until maxOf(r.first.size,l.first.size)) {
            val a = r.first.getOrElse(i) { 0 }; val b = l.first.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return when {
            r.second == null && l.second != null -> 1
            r.second != null && l.second == null -> -1
            else -> (r.second ?: 0).compareTo(l.second ?: 0)
        }
    }
    fun isNewer(remote: String, local: String) = compareVersions(remote,local) > 0
    private fun connection(url: String): HttpsURLConnection = (URL(url).openConnection() as HttpsURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 30000
        setRequestProperty("User-Agent", "GhostShift-Updater")
    }
    private fun parse(json: JSONObject, installed: String, includeBeta: Boolean): AppRelease? {
        val tag = json.getString("tag_name")
        if (json.optBoolean("draft") || (!includeBeta && json.optBoolean("prerelease")) ||
            pattern.matchEntire(tag) == null || json.optBoolean("prerelease") != tag.contains("-beta.") ||
            !isNewer(tag, installed)) return null
        val assets = json.getJSONArray("assets")
        val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name") == "app-release.apk" }
            ?: error("ไม่พบไฟล์ APK สำหรับอัปเดต")
        val url = asset.getString("browser_download_url")
        require(url == "https://github.com/$REPO/releases/download/$tag/app-release.apk") { "ลิงก์อัปเดตไม่ถูกต้อง" }
        val size = asset.getLong("size")
        require(size in 1024..MAX_BYTES) { "ขนาดไฟล์ไม่ถูกต้อง" }
        val digest = asset.optString("digest").lowercase()
        require(digest.matches(Regex("sha256:[0-9a-f]{64}"))) { "ไม่พบ SHA-256 ที่ตรวจสอบได้" }
        return AppRelease(tag.removePrefix("v"), url, size, digest)
    }
    suspend fun check(context: Context, includeBeta: Boolean = false): AppRelease? = withContext(Dispatchers.IO) {
        val endpoint = if (includeBeta) "releases?per_page=30" else "releases/latest"
        val conn = connection("https://api.github.com/repos/$REPO/$endpoint")
        try {
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            if (conn.responseCode != 200) error("GitHub HTTP " + conn.responseCode)
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val installed = installedVersion(context)
            if (!includeBeta) parse(JSONObject(body), installed, false)
            else {
                val list = JSONArray(body)
                (0 until list.length()).mapNotNull { i -> runCatching { parse(list.getJSONObject(i), installed, true) }.getOrNull() }
                    .maxWithOrNull(Comparator { a,b -> compareVersions(a.version,b.version) })
            }
        } finally { conn.disconnect() }
    }

    private fun directory(context: Context) = File(context.cacheDir, "updates").apply { check(isDirectory || mkdirs()) }
    suspend fun discard(context: Context, file: File?) = withContext(Dispatchers.IO) {
        if (file != null && file.canonicalFile.parentFile == directory(context).canonicalFile &&
            file.name.startsWith("ghost-update-")) file.delete()
    }
    suspend fun download(context: Context, release: AppRelease, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = directory(context)
        // Never overwrite a file whose URI an earlier Android installer may still hold.
        val id = java.util.UUID.randomUUID().toString()
        val temp = File(dir, "ghost-update-$id-staging.apk")
        val apk = File(dir, "ghost-update-$id.apk")
        var success = false
        val conn = connection(release.url)
        try {
            if (conn.responseCode != 200) error("ดาวน์โหลดไม่สำเร็จ: HTTP " + conn.responseCode)
            var count = 0L
            conn.inputStream.use { input ->
                temp.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        count += n
                        require(count <= release.size && count <= MAX_BYTES) { "ขนาด APK ไม่ตรง" }
                        out.write(buf, 0, n)
                        progress(count.toFloat() / release.size)
                    }
                }
            }
            verify(context, release, temp)
            require(temp.renameTo(apk)) { "บันทึก APK ไม่สำเร็จ" }
            success = true
            // Only remove old updater-specific cache entries; never remove captured photos.
            dir.listFiles()?.filter { it != apk && (it.name == "update.apk" || it.name == "update.part" ||
                (it.name.startsWith("ghost-update-") && it.lastModified() < System.currentTimeMillis()-86400000L)) }
                ?.forEach { it.delete() }
            apk
        } finally { conn.disconnect(); temp.delete(); if (!success) apk.delete() }
    }

    @Suppress("DEPRECATION")
    suspend fun verify(context: Context, release: AppRelease, apk: File): Unit = withContext(Dispatchers.IO) {
        require(apk.canonicalFile.parentFile == directory(context).canonicalFile &&
            apk.name.startsWith("ghost-update-") && apk.extension == "apk" &&
            apk.isFile && apk.length() == release.size) { "ไฟล์ APK ไม่ครบหรือหายไป" }
        val hash = MessageDigest.getInstance("SHA-256")
        apk.inputStream().buffered().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                hash.update(buf,0,n)
            }
        }
        val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        require(release.digest.equals("sha256:$digest", true)) { "ไฟล์ APK ไม่ตรงกับ SHA-256" }
        val pm = context.packageManager
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val incoming = pm.getPackageArchiveInfo(apk.absolutePath, flag) ?: error("ไฟล์ APK ไม่ถูกต้อง")
        val installed = pm.getPackageInfo(context.packageName, flag)
        require(incoming.packageName == context.packageName) { "ชื่อแพ็กเกจไม่ตรง" }
        fun code(p: android.content.pm.PackageInfo) = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
        require(code(incoming) > code(installed) && incoming.versionName == release.version) { "เวอร์ชัน APK ไม่ตรง" }
        require(incoming.applicationInfo?.minSdkVersion?.let { it <= Build.VERSION.SDK_INT } != false) { "Android รุ่นนี้ไม่รองรับ" }
        fun sign(p: android.content.pm.PackageInfo) = (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures)
            ?.map { it.toCharsString() }?.toSet().orEmpty()
        require(sign(incoming).isNotEmpty() && sign(incoming) == sign(installed)) { "ลายเซ็น APK ไม่ตรงกับแอปที่ติดตั้ง" }
    }
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }
}
