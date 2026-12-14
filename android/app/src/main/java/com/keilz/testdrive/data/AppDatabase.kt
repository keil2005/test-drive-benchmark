package com.keilz.testdrive.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [RouteEntity::class, SegmentEntity::class, SessionEntity::class,
        MetricEntity::class, ComparisonEntity::class],
    version = 4,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun appDao(): AppDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        /**
         * v2 -> v3：comparisons 表新增路段字段（segmentIndex/startMeter/endMeter/
         * baseTrackJson/trialTrackJson）。旧 comparison 是"整段对比"结构，无意义，
         * 直接清空该表；sessions/routes 等保留。
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS comparisons")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS comparisons (
                        comparisonId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        baseSessionId INTEGER NOT NULL,
                        trialSessionId INTEGER NOT NULL,
                        segmentIndex INTEGER NOT NULL,
                        startMeter REAL NOT NULL,
                        endMeter REAL NOT NULL,
                        resultsJson TEXT NOT NULL,
                        baseTrackJson TEXT NOT NULL DEFAULT '',
                        trialTrackJson TEXT NOT NULL DEFAULT '',
                        createdAt INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        /**
         * v3 -> v4：comparisons 表新增 profileJson（沿距离分窗特征序列）。
         * 旧 comparison 无该字段，直接清空重来（对比结果可随时重新计算）。
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS comparisons")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS comparisons (
                        comparisonId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        baseSessionId INTEGER NOT NULL,
                        trialSessionId INTEGER NOT NULL,
                        segmentIndex INTEGER NOT NULL,
                        startMeter REAL NOT NULL,
                        endMeter REAL NOT NULL,
                        resultsJson TEXT NOT NULL,
                        baseTrackJson TEXT NOT NULL DEFAULT '',
                        trialTrackJson TEXT NOT NULL DEFAULT '',
                        profileJson TEXT NOT NULL DEFAULT '',
                        createdAt INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        fun get(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "testdrive.db"
                )
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                .build().also { INSTANCE = it }
            }
        }
    }
}
