package com.keilz.testdrive.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [RouteEntity::class, SegmentEntity::class, SessionEntity::class,
        MetricEntity::class, ComparisonEntity::class, TagEntity::class, SessionTagEntity::class],
        version = 9,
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

        /**
         * v6 -> v7：sessions 表新增 vehicle（车型胶囊标签）。
         * 旧 session 无该字段，补默认空字符串，保留全部数据。
         */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN vehicle TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * v7 -> v8：新增 tags（标签库）+ session_tags（会话-附加标签关联）两张表。
         * 并把已有 sessions.vehicle 非空值迁入 tags 表（作为主 tag，唯一去重）。
         * sessions.vehicle 字段保留，作为「主 tag」的冗余副本，避免大改配对逻辑。
         */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS tags (
                        tagId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_tags_name ON tags (name)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS session_tags (
                        sessionId INTEGER NOT NULL,
                        tagId INTEGER NOT NULL,
                        PRIMARY KEY (sessionId, tagId)
                    )
                """.trimIndent())
                // 把已有 vehicle 值（非空）去重后插入 tags 表
                db.execSQL("""
                    INSERT INTO tags (name)
                    SELECT DISTINCT vehicle FROM sessions
                    WHERE vehicle IS NOT NULL AND trim(vehicle) <> ''
                """.trimIndent())
            }
        }

        /**
         * v8 -> v9：tags 表新增 kind 列，区分「车型（主标签库）」与「通用附加标签」。
         * 迁移：把现有 tags 中名字等于某个 session.vehicle 的标记为 VEHICLE，其余 GENERIC。
         */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tags ADD COLUMN kind TEXT NOT NULL DEFAULT 'GENERIC'")
                db.execSQL("""
                    UPDATE tags SET kind = 'VEHICLE'
                    WHERE name IN (SELECT DISTINCT vehicle FROM sessions WHERE vehicle IS NOT NULL AND trim(vehicle) <> '')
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
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
                .build().also { INSTANCE = it }
            }
        }
    }
}
