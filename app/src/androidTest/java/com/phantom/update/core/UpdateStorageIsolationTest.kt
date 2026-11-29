package com.phantom.update.core

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateStorageIsolationTest {
    @Test fun invalidDownloadMetadataCannotTouchPhotosOrOtherPreferences() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir,"update-isolation-" + UUID.randomUUID()).apply { mkdirs() }
        val files = File(root,"files").apply { mkdirs() }
        val cache = File(root,"cache").apply { mkdirs() }
        val downloads = File(root,"downloads").apply { mkdirs() }
        val ctx = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = files
            override fun getCacheDir() = cache
            override fun getExternalFilesDir(type: String?) = downloads
        }
        val prefName = "update-isolation-" + UUID.randomUUID()
        val userPrefName = prefName + "-user"
        val prefs = ctx.getSharedPreferences(prefName,Context.MODE_PRIVATE)
        val userPrefs = ctx.getSharedPreferences(userPrefName,Context.MODE_PRIVATE)
        val photo = File(files,"p_123.jpg").apply { writeText("photo") }
        val pending = File(files,"capture_temp/capture_123.jpg").apply {
            parentFile!!.mkdirs(); writeText("pending")
        }
        val keep = File(downloads,"unrelated.apk").apply { writeText("keep") }
        val staged = File(files,"update_install/ghost-update-" + UUID.randomUUID() + ".apk").apply {
            parentFile!!.mkdirs(); writeText("stale")
        }
        val legacy = File(cache,"updates/update.apk").apply {
            parentFile!!.mkdirs(); writeText("old updater")
        }
        try {
            prefs.edit().putString("tag","1.69-beta.3").putString("file","../p_123.jpg")
                .putString("sha256","invalid").putLong("id",99L).commit()
            userPrefs.edit().putString("setting","keep").commit()
            val store = UpdateStore(ctx,prefName,"ghost-update-","Test","test") { _,_ -> 1 }
            assertNull(store.active())
            assertFalse(prefs.contains("tag"))
            assertFalse(staged.exists())
            assertFalse(legacy.exists())
            assertEquals("photo",photo.readText())
            assertEquals("pending",pending.readText())
            assertEquals("keep",keep.readText())
            assertEquals("keep",userPrefs.getString("setting",null))
        } finally {
            base.deleteSharedPreferences(prefName)
            base.deleteSharedPreferences(userPrefName)
            root.deleteRecursively()
        }
    }
}
