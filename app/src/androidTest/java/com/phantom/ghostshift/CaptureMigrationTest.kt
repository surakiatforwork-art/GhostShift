package com.phantom.ghostshift

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phantom.ghostshift.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CaptureMigrationTest {
    @Test fun upgradesExistingV2WithoutChangingPhotoRecords() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-test-" + UUID.randomUUID()
        val path = ctx.getDatabasePath(name)
        path.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path,null).use { old ->
            old.execSQL("CREATE TABLE photos (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tag TEXT NOT NULL, kind TEXT NOT NULL, idx INTEGER NOT NULL, createdAt INTEGER NOT NULL, downloaded INTEGER NOT NULL, downloadedAt INTEGER, editedAt INTEGER, filePath TEXT NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL, mime TEXT NOT NULL, remark TEXT)")
            old.execSQL("INSERT INTO photos VALUES(17,'IN-1','IN',1,1234,1,5678,NULL,'/existing.jpg',1200,1600,'image/jpeg','keep')")
            old.version = 2
        }
        val db = Room.databaseBuilder(ctx,AppDatabase::class.java,name)
            .addMigrations(AppDatabase.MIGRATION_2_3,AppDatabase.MIGRATION_3_4).build()
        try {
            val p = requireNotNull(db.photosDao().getById(17))
            assertEquals("IN-1",p.tag); assertEquals("/existing.jpg",p.filePath)
            assertEquals("keep",p.remark); assertEquals(5678L,p.downloadedAt)
            assertTrue(db.captureJobs().all().isEmpty())
        } finally { db.close(); ctx.deleteDatabase(name) }
    }
}
