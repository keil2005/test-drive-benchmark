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
    version = 6,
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

        /**
         * v4 -> v5：sessions 表新增 note（用户备注）。
         * 旧 session 无该字段，补默认空字符串。
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN note TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * v5 -> v6：comparisons 表新增 noiseSpectrumJson（1/3 倍频程噪声频谱）。
         * 旧 comparison 无该字段，直接清空重来（对比结果可随时重新计算）。
         */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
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
                        noiseSpectrumJson TEXT NOT NULL DEFAULT '',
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
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .build().also { INSTANCE = it }
            }
        }
    }
}
