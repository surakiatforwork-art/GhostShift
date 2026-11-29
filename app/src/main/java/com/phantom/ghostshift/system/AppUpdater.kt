package com.phantom.ghostshift.system

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.net.URL
import javax.net.ssl.HttpsURLConnection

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
    private fun eligible(json: JSONObject, includeBeta: Boolean): Boolean {
        val tag = json.optString("tag_name")
        return !json.optBoolean("draft") && (includeBeta || !json.optBoolean("prerelease")) &&
            pattern.matchEntire(tag) != null && json.optBoolean("prerelease") == tag.contains("-beta.")
    }
    private fun parse(json: JSONObject, installed: String, includeBeta: Boolean): AppRelease? {
        require(eligible(json, includeBeta)) { "Release ไม่ตรงกับช่องทางอัปเดต" }
        val tag = json.getString("tag_name")
        if (!isNewer(tag, installed)) return null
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
                val newest = (0 until list.length()).map { list.getJSONObject(it) }
                    .filter { eligible(it, true) }
                    .maxWithOrNull(Comparator { a,b -> compareVersions(a.getString("tag_name"),b.getString("tag_name")) })
                    ?: error("ไม่พบ Release ที่รองรับ")
                parse(newest, installed, true)
            }
        } finally { conn.disconnect() }
    }

}
