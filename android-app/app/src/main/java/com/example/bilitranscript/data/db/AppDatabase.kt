package com.example.bilitranscript.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * App-wide Room (SQLite) database.
 *
 * Schema v2:
 *  - history_records  : 新增 segments_json 列持久化逐句时间轴，通过 MIGRATION_1_2 无损迁移老用户历史
 *  - recognition_logs : per-extraction ASR pipeline metadata
 *  - error_logs       : caught exceptions during pipeline execution
 *  - download_logs    : per-attempt model download events
 */
@Database(
    entities = [
        HistoryRecordEntity::class,
        RecognitionLogEntity::class,
        ErrorLogEntity::class,
        DownloadLogEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun historyDao(): HistoryDao
    abstract fun recognitionLogDao(): RecognitionLogDao
    abstract fun errorLogDao(): ErrorLogDao
    abstract fun downloadLogDao(): DownloadLogDao

    companion object {
        private const val DB_NAME = "bilitranscript.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE history_records ADD COLUMN segments_json TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun get(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(false)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
