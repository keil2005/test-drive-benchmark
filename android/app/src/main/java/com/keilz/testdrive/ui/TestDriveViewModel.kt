package com.keilz.testdrive.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.keilz.testdrive.capture.CaptureState
import com.keilz.testdrive.data.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** 会话状态机（idle -> 标定 -> 录制 -> 已完成。录制不再区分基准/试驾，选择时再指定角色） */
enum class SessionPhase { IDLE, CALIBRATING, RECORDING, PROCESSING, DONE }

/** 当前录制中的会话信息（供 UI 显示 + Service 落库） */
data class ActiveRecording(
    val routeId: Long,
    val sessionId: Long,
    val role: String,              // BASE / TRIAL
    val imuFile: String,
    val pcmFile: String,
    val gpsFile: String,
    val trackFile: String,
    val segmentType: String        // 当前标记路段类型 STEADY / ACCEL
)

data class UiState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val hasPermissions: Boolean = false,
    val currentSpeedKmh: Float = 0f,
    val targetSpeedKmh: Float = 0f,
    val routes: List<RouteEntity> = emptyList(),
    val comparisons: List<ComparisonEntity> = emptyList(),
    val sessions: List<SessionEntity> = emptyList(),
    val tags: List<TagEntity> = emptyList(),             // 通用附加标签（路况/天气/驾驶员等）
    val vehicleTags: List<TagEntity> = emptyList(),      // 车型库（主标签，独立池子）
    val sessionTags: Map<Long, List<TagEntity>> = emptyMap(),  // sessionId -> 附加 tag 列表
    val activeRecording: ActiveRecording? = null,
    val currentSegmentType: String = "STEADY",
    val calibrationDone: Boolean = false,
    val attitudeOk: Boolean = true,
    val message: String = ""
)

class TestDriveViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = AppDatabase.get(app).appDao()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            CaptureState.speedKmh.collect { speed ->
                _state.update { it.copy(currentSpeedKmh = speed) }
            }
        }
    }

    fun setPermissions(granted: Boolean) {
        _state.update { it.copy(hasPermissions = granted) }
    }

    fun refreshRoutes() {
        viewModelScope.launch {
            val routes = dao.getAllRoutes()
            val comparisons = dao.getAllComparisons()
            val sessions = dao.getAllSessions()
            val tags = dao.getTagsByKind(TagEntity.KIND_GENERIC)
            val vehicleTags = dao.getTagsByKind(TagEntity.KIND_VEHICLE)
            val sessionTags = loadSessionTags(sessions)
            _state.update { it.copy(routes = routes, comparisons = comparisons, sessions = sessions, tags = tags, vehicleTags = vehicleTags, sessionTags = sessionTags) }
        }
    }

    private suspend fun reloadLists() {
        val routes = dao.getAllRoutes()
        val comparisons = dao.getAllComparisons()
        val sessions = dao.getAllSessions()
        val tags = dao.getTagsByKind(TagEntity.KIND_GENERIC)
        val vehicleTags = dao.getTagsByKind(TagEntity.KIND_VEHICLE)
        val sessionTags = loadSessionTags(sessions)
        _state.update { it.copy(routes = routes, comparisons = comparisons, sessions = sessions, tags = tags, vehicleTags = vehicleTags, sessionTags = sessionTags) }
    }

    /** 批量加载所有会话的附加 tag（sessionId -> tag 列表），避免每条单独查 */
    private suspend fun loadSessionTags(sessions: List<SessionEntity>): Map<Long, List<TagEntity>> {
        val map = mutableMapOf<Long, List<TagEntity>>()
        for (s in sessions) {
            val ts = dao.getTagsForSession(s.sessionId)
            if (ts.isNotEmpty()) map[s.sessionId] = ts
        }
        return map
    }

    /**
     * 开始录制：创建路线 + 会话落库，返回 ActiveRecording（含真实 sessionId 和文件路径）。
     * 录制时不区分基准/试驾——角色在「选择比对」阶段才指定。suspend：Room 在 IO 线程执行。
     */
    suspend fun startRecording(captureDir: String, now: Long): ActiveRecording {
        val routeId = dao.insertRoute(RouteEntity(name = "录制路线", createdAt = now))

        val imuFile = "$captureDir/imu_rec_$now.bin"
        val pcmFile = "$captureDir/audio_rec_$now.pcm"
        val gpsFile = "$captureDir/gps_rec_$now.txt"
        val trackFile = "$captureDir/track_rec_$now.txt"
        val sessionId = dao.insertSession(SessionEntity(
            routeId = routeId,
            role = "RECORDING",           // 中性：角色在比对选择时确定
            startTime = now,
            endTime = null,
            status = "RECORDING",
            imuFile = imuFile,
            pcmFile = pcmFile,
            gpsFile = gpsFile,
            trackFile = trackFile
        ))

        val rec = ActiveRecording(
            routeId = routeId, sessionId = sessionId, role = "RECORDING",
            imuFile = imuFile, pcmFile = pcmFile, gpsFile = gpsFile, trackFile = trackFile,
            segmentType = "STEADY"
        )
        _state.update {
            it.copy(
                activeRecording = rec,
                currentSegmentType = "STEADY",
                phase = SessionPhase.RECORDING
            )
        }
        return rec
    }

    /** 停止录制：更新会话结束时间 + 状态 */
    fun stopRecording() {
        val rec = _state.value.activeRecording ?: return
        viewModelScope.launch {
            val session = dao.getSession(rec.sessionId)
            if (session != null) {
                dao.updateSession(session.copy(
                    endTime = System.currentTimeMillis(),
                    status = "DONE"
                ))
            }
            _state.update { it.copy(activeRecording = null, phase = SessionPhase.IDLE) }
            reloadLists()
        }
    }

    /** 标记路段（STEADY / ACCEL 切换）——落 SegmentEntity */
    fun toggleSegmentType() {
        val st = _state.value
        val rec = st.activeRecording ?: return
        // 以 currentSegmentType 为准（实时状态），rec.segmentType 是创建时的快照，会过期
        val next = if (st.currentSegmentType == "STEADY") "ACCEL" else "STEADY"
        viewModelScope.launch {
            dao.insertSegment(SegmentEntity(
                routeId = rec.routeId,
                type = next,
                targetSpeedKmh = 0f,
                startMeter = 0.0,
                endMeter = 0.0
            ))
            _state.update {
                it.copy(
                    currentSegmentType = next,
                    activeRecording = it.activeRecording?.copy(segmentType = next)
                )
            }
        }
    }

    /** 触发离线对比处理，并轮询等待结果落库后自动刷新 */
    fun process(baseSessionId: Long, trialSessionId: Long, enqueue: (Long, Long) -> Unit) {
        _state.update { it.copy(phase = SessionPhase.PROCESSING) }
        enqueue(baseSessionId, trialSessionId)
        // 轮询：等待 WorkManager 写完 ComparisonEntity 后刷新并回到 IDLE
        viewModelScope.launch {
            var done = false
            repeat(480) { // 最多等 240 秒（每 500ms 一次），基准车大 PCM 遍历较慢
                val comparisons = dao.getAllComparisons()
                if (comparisons.any { it.baseSessionId == baseSessionId && it.trialSessionId == trialSessionId }) {
                    done = true
                    reloadLists()
                    _state.update { it.copy(phase = SessionPhase.IDLE, message = "对比完成") }
                    return@launch
                }
                kotlinx.coroutines.delay(500)
            }
            if (!done) {
                _state.update { it.copy(phase = SessionPhase.IDLE, message = "仍在后台计算，稍后下拉刷新即可查看结果") }
                reloadLists()
            }
        }
    }

    /** 批量对比：多对 (base, trial) 一起入队，轮询等待全部完成 */
    fun processBatch(pairs: List<Pair<Long, Long>>, enqueue: (Long, Long) -> Unit) {
        if (pairs.isEmpty()) return
        _state.update { it.copy(phase = SessionPhase.PROCESSING) }
        pairs.forEach { (b, t) -> enqueue(b, t) }
        viewModelScope.launch {
            var done = false
            repeat(480) { // 最多等 240 秒
                val comparisons = dao.getAllComparisons()
                // 所有配对都有结果即视为完成
                if (pairs.all { (b, t) -> comparisons.any { it.baseSessionId == b && it.trialSessionId == t } }) {
                    done = true
                    reloadLists()
                    _state.update { it.copy(phase = SessionPhase.IDLE, message = "对比完成（${pairs.size} 组）") }
                    return@launch
                }
                kotlinx.coroutines.delay(500)
            }
            if (!done) {
                _state.update { it.copy(phase = SessionPhase.IDLE, message = "部分仍在后台计算，稍后下拉刷新即可查看结果") }
                reloadLists()
            }
        }
    }

    /**
     * 删除一个会话（记录管理）：
     * 1. 级联删除 DB 中关联的 metric / comparison（引用该 session）
     * 2. 删除 session 与 route 记录
     * 3. 删除磁盘上的 imu/pcm/gps/track 文件
     */
    fun deleteSession(sessionId: Long) {
        viewModelScope.launch {
            val session = dao.getSession(sessionId) ?: return@launch
            // 1. 级联删除关联数据
            dao.deleteMetricsBySession(sessionId)
            dao.deleteComparisonsBySession(sessionId)
            dao.deleteSessionTagsBySession(sessionId)
            // 2. 删除 session + route
            dao.deleteSession(sessionId)
            dao.deleteSegmentsByRoute(session.routeId)
            dao.deleteRoute(session.routeId)
            // 3. 删除磁盘文件（best-effort，失败不影响 DB 删除）
            listOf(session.imuFile, session.pcmFile, session.gpsFile, session.trackFile)
                .filter { it.isNotBlank() }
                .forEach { path ->
                    try { java.io.File(path).delete() } catch (_: Exception) {}
                }
            reloadLists()
        }
    }

    /** 删除单条对比结果（记录管理） */
    fun deleteComparison(comparisonId: Long) {
        viewModelScope.launch {
            dao.deleteComparison(comparisonId)
            reloadLists()
        }
    }

    /** 更新驾驶记录的备注 */
    fun updateSessionNote(sessionId: Long, note: String) {
        viewModelScope.launch {
            val session = dao.getSession(sessionId) ?: return@launch
            dao.updateSession(session.copy(note = note))
            reloadLists()
        }
    }

    /** 更新驾驶记录的车型（主标签，独立车型库） */
    fun updateSessionVehicle(sessionId: Long, vehicle: String) {
        viewModelScope.launch {
            val session = dao.getSession(sessionId) ?: return@launch
            val v = vehicle.trim()
            dao.updateSession(session.copy(vehicle = v))
            // 车型同步进车型库（kind=VEHICLE，若不存在则创建）
            if (v.isNotEmpty() && dao.getTagByName(v) == null) {
                dao.insertTag(TagEntity(name = v, kind = TagEntity.KIND_VEHICLE))
            }
            reloadLists()
        }
    }

    /** 更新驾驶记录的附加 tag 列表（整组替换） */
    fun updateSessionTags(sessionId: Long, tagIds: List<Long>) {
        viewModelScope.launch {
            dao.deleteSessionTagsBySession(sessionId)
            tagIds.forEach { tid ->
                dao.insertSessionTag(SessionTagEntity(sessionId = sessionId, tagId = tid))
            }
            reloadLists()
        }
    }

    /** 新建附加标签（kind=GENERIC），返回新 tagId */
    fun createTag(name: String, onCreated: (Long) -> Unit = {}) {
        val n = name.trim()
        if (n.isEmpty()) return
        viewModelScope.launch {
            val existing = dao.getTagByName(n)
            if (existing != null) {
                onCreated(existing.tagId)
            } else {
                val id = dao.insertTag(TagEntity(name = n, kind = TagEntity.KIND_GENERIC))
                onCreated(id)
            }
            reloadLists()
        }
    }

    /** 新建车型（kind=VEHICLE），返回新 tagId；用于主标签（车型库） */
    fun createVehicle(name: String, onCreated: (Long) -> Unit = {}) {
        val n = name.trim()
        if (n.isEmpty()) return
        viewModelScope.launch {
            val existing = dao.getTagByName(n)
            if (existing != null) {
                onCreated(existing.tagId)
            } else {
                val id = dao.insertTag(TagEntity(name = n, kind = TagEntity.KIND_VEHICLE))
                onCreated(id)
            }
            reloadLists()
        }
    }

    /** 删除标签（同时解除所有关联） */
    fun deleteTag(tagId: Long) {
        viewModelScope.launch {
            dao.deleteSessionTagsByTag(tagId)
            dao.deleteTag(tagId)
            reloadLists()
        }
    }

    fun setPhase(phase: SessionPhase) {
        _state.update { it.copy(phase = phase) }
    }

    fun setCalibrationDone(done: Boolean) {
        _state.update { it.copy(calibrationDone = done) }
    }

    fun setMessage(msg: String) {
        _state.update { it.copy(message = msg) }
    }
}
