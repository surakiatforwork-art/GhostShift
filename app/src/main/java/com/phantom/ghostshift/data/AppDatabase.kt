package com.phantom.ghostshift.data

import android.content.Context
import androidx.room.Database
import androidx.room.migration.Migration
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [PhotoEntity::class, com.phantom.camera.core.CaptureJob::class, StoreContextReceipt::class], version = 4, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun photosDao(): PhotosDao
    abstract fun captureJobs(): com.phantom.camera.core.CaptureJobDao

    companion object {
        @Volatile
        private var Instance: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return Instance ?: synchronized(this) {
                Room.databaseBuilder(context, AppDatabase::class.java, "ghostshift_db")
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3,MIGRATION_3_4)
                    // Fail closed if a future migration is missing; never erase user data.
                    .build()
                    .also { Instance = it }
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) = com.phantom.camera.core.CaptureJobSchema.create(database)
        }

        internal val MIGRATION_3_4=object:Migration(3,4){
            override fun migrate(database:SupportSQLiteDatabase){
                database.execSQL("CREATE TABLE IF NOT EXISTS store_context_receipts (requestKey TEXT NOT NULL PRIMARY KEY, account TEXT NOT NULL, branchCode TEXT NOT NULL, photoId INTEGER NOT NULL)")
            }
        }
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE photos ADD COLUMN remark TEXT")
            }
        }
    }
}
