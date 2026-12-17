package com.keilz.testdrive.data

import androidx.room.*

@Dao
interface AppDao {
    @Insert suspend fun insertRoute(r: RouteEntity): Long
    @Insert suspend fun insertSegment(s: SegmentEntity): Long
    @Insert suspend fun insertSession(s: SessionEntity): Long
    @Insert suspend fun insertMetric(m: MetricEntity): Long
    @Insert suspend fun insertComparison(c: ComparisonEntity): Long

    @Query("SELECT * FROM routes ORDER BY createdAt DESC")
    suspend fun getAllRoutes(): List<RouteEntity>

    @Query("SELECT * FROM sessions WHERE routeId = :routeId ORDER BY startTime")
    suspend fun getSessionsByRoute(routeId: Long): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE sessionId = :id")
    suspend fun getSession(id: Long): SessionEntity?

    @Query("SELECT * FROM comparisons ORDER BY createdAt DESC")
    suspend fun getAllComparisons(): List<ComparisonEntity>

    @Query("SELECT * FROM sessions ORDER BY startTime DESC")
    suspend fun getAllSessions(): List<SessionEntity>

    @Update suspend fun updateSession(s: SessionEntity)

    @Query("DELETE FROM sessions WHERE sessionId = :id")
    suspend fun deleteSession(id: Long)

    @Query("DELETE FROM routes WHERE routeId = :id")
    suspend fun deleteRoute(id: Long)

    @Query("DELETE FROM comparisons WHERE baseSessionId = :id OR trialSessionId = :id")
    suspend fun deleteComparisonsBySession(id: Long)

    @Query("DELETE FROM comparisons WHERE comparisonId = :id")
    suspend fun deleteComparison(id: Long)

    @Query("DELETE FROM metrics WHERE sessionId = :id")
    suspend fun deleteMetricsBySession(id: Long)

    @Query("DELETE FROM segments WHERE routeId = :id")
    suspend fun deleteSegmentsByRoute(id: Long)

    // ── 标签库 ──────────────────────────────────────────────
    @Query("SELECT * FROM tags ORDER BY name")
    suspend fun getAllTags(): List<TagEntity>

    @Query("SELECT * FROM tags WHERE kind = :kind ORDER BY name")
    suspend fun getTagsByKind(kind: String): List<TagEntity>

    @Query("SELECT * FROM tags WHERE name = :name")
    suspend fun getTagByName(name: String): TagEntity?

    @Insert suspend fun insertTag(t: TagEntity): Long

    @Query("DELETE FROM tags WHERE tagId = :id")
    suspend fun deleteTag(id: Long)

    @Query("DELETE FROM session_tags WHERE tagId = :id")
    suspend fun deleteSessionTagsByTag(id: Long)

    // ── 会话-附加标签关联 ──────────────────────────────────
    @Query("SELECT tagId FROM session_tags WHERE sessionId = :sessionId")
    suspend fun getTagIdsForSession(sessionId: Long): List<Long>

    @Query("""
        SELECT t.* FROM tags t
        INNER JOIN session_tags st ON t.tagId = st.tagId
        WHERE st.sessionId = :sessionId
        ORDER BY t.name
    """)
    suspend fun getTagsForSession(sessionId: Long): List<TagEntity>

    @Insert suspend fun insertSessionTag(st: SessionTagEntity)

    @Query("DELETE FROM session_tags WHERE sessionId = :sessionId")
    suspend fun deleteSessionTagsBySession(sessionId: Long)
}
