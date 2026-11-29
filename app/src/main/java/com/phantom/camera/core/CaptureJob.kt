package com.phantom.camera.core

import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "capture_jobs", indices = [Index(value = ["sourcePath"], unique = true)])
data class CaptureJob(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val sourcePath: String,
    val payload: String,
    val capturedAt: Long,
    val failures: Int = 0
)

@Dao
interface CaptureJobDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(job: CaptureJob): Long

    @Query("SELECT * FROM capture_jobs ORDER BY sequence")
    fun observe(): Flow<List<CaptureJob>>

    @Query("SELECT * FROM capture_jobs ORDER BY sequence LIMIT 1")
    suspend fun head(): CaptureJob?

    @Query("SELECT * FROM capture_jobs WHERE sequence = :sequence")
    suspend fun get(sequence: Long): CaptureJob?

    @Query("SELECT * FROM capture_jobs ORDER BY sequence")
    suspend fun all(): List<CaptureJob>

    @Query("DELETE FROM capture_jobs WHERE sequence = :sequence")
    suspend fun remove(sequence: Long)

    @Query("DELETE FROM capture_jobs")
    suspend fun clear()

    @Query("UPDATE capture_jobs SET failures = failures + 1 WHERE sequence = :sequence")
    suspend fun fail(sequence: Long)

    @Query("UPDATE capture_jobs SET failures = 0 WHERE sequence = :sequence")
    suspend fun retry(sequence: Long)
}

object CaptureJobSchema {
    fun create(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `capture_jobs` (`sequence` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sourcePath` TEXT NOT NULL, `payload` TEXT NOT NULL, `capturedAt` INTEGER NOT NULL, `failures` INTEGER NOT NULL)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_capture_jobs_sourcePath` ON `capture_jobs` (`sourcePath`)")
    }
}
