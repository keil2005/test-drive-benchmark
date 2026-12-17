package com.keilz.testdrive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.keilz.testdrive.capture.CaptureService
import com.keilz.testdrive.capture.CalibrationHelper
import com.keilz.testdrive.data.SessionEntity
import com.keilz.testdrive.data.ResultsJson
import com.keilz.testdrive.ui.TestDriveViewModel
import com.keilz.testdrive.ui.SessionPhase
import com.keilz.testdrive.ui.UiState
import com.keilz.testdrive.ui.RadarChart
import com.keilz.testdrive.ui.ComparisonResultView
import com.keilz.testdrive.ui.TrajectoryView
import com.keilz.testdrive.ui.TrackTrajectoryView
import com.keilz.testdrive.ui.TrackPoint
import com.keilz.testdrive.ui.MapTrajectoryViewDual
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    private val permissions = mutableListOf(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    ).apply {
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            viewModelRef?.setPermissions(result.values.all { it })
        }

    private var viewModelRef: TestDriveViewModel? = null

    private val vm: TestDriveViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        viewModelRef = vm
        vm.setPermissions(hasPermissions())
        vm.refreshRoutes()

        setContent {
            com.keilz.testdrive.ui.TestDriveTheme {
                val state by vm.state.collectAsState()
                TestDriveScreen(
                    state = state,
                    onRequestPermissions = { permissionLauncher.launch(permissions) },
                    onStartCalibration = { startCalibration(vm) },
                    onStartRecording = { startRecording(vm) },
                    onStopRecording = { stopRecording(vm) },
                    onToggleSegment = { vm.toggleSegmentType() },
                    onProcess = { baseId, trialId -> process(vm, baseId, trialId) },
                    onProcessBatch = { pairs -> processBatch(vm, pairs) },
                    onDeleteSession = { id -> vm.deleteSession(id) },
                    onDeleteComparison = { id -> vm.deleteComparison(id) },
                    onUpdateSessionNote = { id, note -> vm.updateSessionNote(id, note) },
                    onUpdateSessionVehicle = { id, vehicle -> vm.updateSessionVehicle(id, vehicle) },
                    onUpdateSessionTags = { id, tagIds -> vm.updateSessionTags(id, tagIds) },
                    onCreateTag = { name, cb -> vm.createTag(name, cb) },
                    onCreateVehicle = { name, cb -> vm.createVehicle(name, cb) },
                    onDeleteTag = { tagId -> vm.deleteTag(tagId) }
                )
            }
        }
    }

    private fun hasPermissions(): Boolean {
        return permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun startCalibration(vm: TestDriveViewModel) {
        vm.setPhase(SessionPhase.CALIBRATING)
        vm.setMessage("请静置手机 2-3 秒...")
        lifecycleScope.launch {
            val result = CalibrationHelper.calibrate(this@MainActivity)
            vm.setCalibrationDone(result.success)
            vm.setMessage(result.message)
            vm.setPhase(SessionPhase.IDLE)
        }
    }

    private fun startRecording(vm: TestDriveViewModel) {
        val dir = File(getExternalFilesDir(null), "capture").apply { mkdirs() }
        val now = System.currentTimeMillis()
        lifecycleScope.launch {
            // 落库：创建路线 + 会话，拿到真实 sessionId 和文件路径（Room 在 IO 线程）
            val rec = vm.startRecording(dir.absolutePath, now)
            val intent = Intent(this@MainActivity, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_SESSION_ID, rec.sessionId)
                putExtra(CaptureService.EXTRA_IMU_FILE, rec.imuFile)
                putExtra(CaptureService.EXTRA_PCM_FILE, rec.pcmFile)
                putExtra(CaptureService.EXTRA_GPS_FILE, rec.gpsFile)
                putExtra(CaptureService.EXTRA_TRACK_FILE, rec.trackFile)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent)
            else startService(intent)
        }
    }

    private fun stopRecording(vm: TestDriveViewModel) {
        val intent = Intent(this, CaptureService::class.java).apply {
            action = CaptureService.ACTION_STOP
        }
        startService(intent)
        vm.stopRecording()
    }

    private fun process(vm: TestDriveViewModel, baseId: Long, trialId: Long) {
        vm.process(baseId, trialId) { b, t ->
            com.keilz.testdrive.pipeline.ProcessingWorker.enqueue(this, b, t)
        }
    }

    private fun processBatch(vm: TestDriveViewModel, pairs: List<Pair<Long, Long>>) {
        vm.processBatch(pairs) { b, t ->
            com.keilz.testdrive.pipeline.ProcessingWorker.enqueue(this, b, t)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestDriveScreen(
    state: UiState,
    onRequestPermissions: () -> Unit,
    onStartCalibration: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onToggleSegment: () -> Unit,
    onProcess: (Long, Long) -> Unit,
    onProcessBatch: (List<Pair<Long, Long>>) -> Unit,
    onDeleteSession: (Long) -> Unit,
    onDeleteComparison: (Long) -> Unit,
    onUpdateSessionNote: (Long, String) -> Unit,
    onUpdateSessionVehicle: (Long, String) -> Unit,
    onUpdateSessionTags: (Long, List<Long>) -> Unit,
    onCreateTag: (String, (Long) -> Unit) -> Unit,
    onCreateVehicle: (String, (Long) -> Unit) -> Unit,
    onDeleteTag: (Long) -> Unit
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("Test Drive") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            // 页面状态切换淡入淡出
            Crossfade(targetState = state.phase) { phase ->
                when {
                    !state.hasPermissions -> PermissionScreen(onRequestPermissions)
                    phase == SessionPhase.CALIBRATING -> CalibrationScreen(state)
                    phase == SessionPhase.PROCESSING -> ProcessingScreen(state)
                    phase == SessionPhase.RECORDING ->
                        RecordingScreen(state, onStopRecording, onToggleSegment)
                    else -> HomeScreen(
                        state, onStartCalibration, onStartRecording, onProcess,
                        onProcessBatch,
                        onDeleteSession, onDeleteComparison, onUpdateSessionNote,
                        onUpdateSessionVehicle, onUpdateSessionTags, onCreateTag, onCreateVehicle, onDeleteTag
                    )
                }
            }
        }
    }
}

@Composable
fun PermissionScreen(onRequest: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("需要以下权限：", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text("• 麦克风（NVH 测量）\n• 定位（GPS 轨迹）\n• 通知（前台采集）")
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRequest) { Text("授予权限") }
    }
}

@Composable
fun CalibrationScreen(state: UiState) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(state.message)
    }
}

@Composable
fun ProcessingScreen(state: UiState) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text("正在分析对比...")
        Spacer(Modifier.height(8.dp))
        Text(state.message, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun RecordingScreen(state: UiState, onStop: () -> Unit, onToggleSegment: () -> Unit) {
    // 车速平滑滚动（避免数字瞬跳）
    val smoothSpeed by androidx.compose.animation.core.animateFloatAsState(
        targetValue = state.currentSpeedKmh,
        animationSpec = tween(150), label = "speed"
    )
    val trialRed = com.keilz.testdrive.ui.trialColor()
    val good = com.keilz.testdrive.ui.goodColor()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = 8.dp)
    ) {
        // ── 顶部状态区：录制指示 + 车速 + 偏差（紧凑一行）──
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 录制指示（红点 + 标题）
            Box(
                Modifier
                    .size(10.dp)
                    .background(trialRed, androidx.compose.foundation.shape.CircleShape)
            )
            Spacer(Modifier.width(8.dp))
            Text("录制中", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            // 车速（大字）
            Text(
                "%.1f km/h".format(smoothSpeed),
                style = MaterialTheme.typography.displaySmall
            )
        }
        // 目标速度偏差
        if (state.targetSpeedKmh > 0) {
            Spacer(Modifier.height(2.dp))
            val diff = smoothSpeed - state.targetSpeedKmh
            val color = if (abs(diff) > 5) MaterialTheme.colorScheme.error else good
            Text(
                "目标 %.0f km/h（偏差 %+.1f）".format(state.targetSpeedKmh, diff),
                style = MaterialTheme.typography.bodyMedium,
                color = color,
                modifier = Modifier.align(Alignment.End)
            )
        }

        Spacer(Modifier.height(8.dp))

        // ── 实时曲线区（上下两块：垂向加速度 + 噪声电平，各占一半高度）──
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            RealtimeAccelChart(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
            Spacer(Modifier.height(8.dp))
            RealtimeNoiseChart(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }

        Spacer(Modifier.height(8.dp))

        // ── 底部操作区：路段切换 + 停止（一行）──
        val segLabel = if (state.currentSegmentType == "STEADY") "稳态路段" else "加速路段"
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onToggleSegment,
                modifier = Modifier.weight(1f)
            ) {
                Text("路段：$segLabel")
            }
            Button(
                onClick = onStop,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.weight(1f)
            ) {
                Text("停止")
            }
        }
    }
}

/**
 * 实时垂向加速度曲线：固定 15 秒窗口，数据从右往左滚动。
 * 订阅 CaptureState.vertAccelMs2（200Hz），维护时间戳+数值缓冲。
 */
@Composable
private fun RealtimeAccelChart(modifier: Modifier = Modifier) {
    // 缓冲：成对的 (elapsedNanos, 垂向加速度 m/s²)
    val buffer = remember { mutableStateListOf<Pair<Long, Float>>() }
    // 当前垂向加速度实时值（用于顶部读数）
    var currentAccel by remember { mutableStateOf(0f) }
    // 降采样：200Hz 采样若逐样本写 state 会每帧触发全量重组 + 扫全量 buffer，卡顿主因。
    // 这里按时间节流到 ~30fps 批量写入，肉眼无差，重组次数降一个数量级。
    val pending = remember { mutableListOf<Pair<Long, Float>>() }
    var lastFlushNs by remember { mutableStateOf(0L) }

    LaunchedEffect(Unit) {
        com.keilz.testdrive.capture.CaptureState.vertAccelMs2.collect { v ->
            currentAccel = v
            val now = SystemClock.elapsedRealtimeNanos()
            pending.add(now to v)
            // 每 33ms（约 30fps）批量刷新一次，减少重组
            if (now - lastFlushNs >= 33_000_000L) {
                lastFlushNs = now
                buffer.addAll(pending)
                pending.clear()
                // 裁剪：只保留 15 秒内的点
                val cutoff = now - 15_000_000_000L
                while (buffer.isNotEmpty() && buffer.first().first < cutoff) {
                    buffer.removeAt(0)
                }
            }
        }
    }

    val lineColor = com.keilz.testdrive.ui.trialColor()
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    // 加速度幅值上限（m/s²，动态取当前窗口峰值的 1.2 倍，下限 ±2 防过于灵敏）
    // 仅在 buffer 大小变化时重算，避免每次重组全量扫 3000 点
    val range = remember(buffer.size) {
        val peak = buffer.maxOfOrNull { kotlin.math.abs(it.second) } ?: 0f
        maxOf(peak * 1.2f, 2f)
    }

    Column(modifier) {
        // 顶部读数行
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("垂向加速度", style = MaterialTheme.typography.labelMedium, color = labelColor)
            Text("%.2f m/s²".format(currentAccel),
                style = MaterialTheme.typography.titleMedium, color = lineColor)
        }
        Spacer(Modifier.height(4.dp))
        // 曲线画布
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val w = size.width
            val h = size.height
            val padTop = 6.dp.toPx()
            val padBottom = 12.dp.toPx()

            // 网格：水平中线（0 轴）+ 上下 ±range
            val zeroY = h / 2f
            drawLine(gridColor, Offset(0f, zeroY), Offset(w, zeroY), strokeWidth = 1.dp.toPx())
            drawLine(gridColor.copy(alpha = 0.12f),
                Offset(0f, padTop), Offset(w, padTop), strokeWidth = 1.dp.toPx())
            drawLine(gridColor.copy(alpha = 0.12f),
                Offset(0f, h - padBottom), Offset(w, h - padBottom), strokeWidth = 1.dp.toPx())

            if (buffer.size >= 2) {
                // 时间轴：右边界 = 最新点，左边界 = 15 秒前
                val nowNs = buffer.last().first
                val t0 = nowNs - 15_000_000_000L
                val span = 15_000_000_000L

                // 折线：x 按时间映射到 [0, w]，y 按加速度映射到 [padTop, h-padBottom]
                val path = Path()
                var started = false
                for ((t, v) in buffer) {
                    val x = ((t - t0).toFloat() / span) * w
                    val y = zeroY - (v / range) * (h / 2f - padTop)
                    val cy = y.coerceIn(padTop, h - padBottom)
                    if (!started) {
                        path.moveTo(x, cy)
                        started = true
                    } else {
                        path.lineTo(x, cy)
                    }
                }
                drawPath(path, lineColor, style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
}

/**
 * 实时噪声电平曲线：固定 15 秒窗口，数据从右往左滚动。
 * 订阅 CaptureState.noiseLevelDb（约 10Hz），维护时间戳+数值缓冲。
 */
@Composable
private fun RealtimeNoiseChart(modifier: Modifier = Modifier) {
    val buffer = remember { mutableStateListOf<Pair<Long, Float>>() }
    var currentDb by remember { mutableStateOf(-90f) }

    LaunchedEffect(Unit) {
        com.keilz.testdrive.capture.CaptureState.noiseLevelDb.collect { v ->
            currentDb = v
            val now = SystemClock.elapsedRealtimeNanos()
            buffer.add(now to v)
            val cutoff = now - 15_000_000_000L
            while (buffer.isNotEmpty() && buffer.first().first < cutoff) {
                buffer.removeAt(0)
            }
        }
    }

    val lineColor = com.keilz.testdrive.ui.baseColor()
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    // 动态量程：取窗口内 dB 的 min/max，上下留 5% 余量；静音(-90)被排除，避免拉大量程
    // 仅在 buffer 大小变化时重算（remember 以 size 为 key），避免每次重组全量扫
    val (loDb, hiDb) = remember(buffer.size) {
        val active = buffer.map { it.second }.filter { it > -88f }
        val lo = if (active.isEmpty()) -90f else (active.minOrNull() ?: -90f) - 3f
        val hi = if (active.isEmpty()) 0f else (active.maxOrNull() ?: 0f) + 3f
        lo to hi
    }

    Column(modifier) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("噪声电平", style = MaterialTheme.typography.labelMedium, color = labelColor)
            Text("%.1f dB".format(currentDb),
                style = MaterialTheme.typography.titleMedium, color = lineColor)
        }
        Spacer(Modifier.height(4.dp))
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val w = size.width
            val h = size.height
            val padTop = 6.dp.toPx()
            val padBottom = 12.dp.toPx()

            // 网格：上/中/下三条线
            drawLine(gridColor, Offset(0f, padTop), Offset(w, padTop), strokeWidth = 1.dp.toPx())
            drawLine(gridColor.copy(alpha = 0.12f), Offset(0f, h / 2f), Offset(w, h / 2f), strokeWidth = 1.dp.toPx())
            drawLine(gridColor.copy(alpha = 0.12f), Offset(0f, h - padBottom), Offset(w, h - padBottom), strokeWidth = 1.dp.toPx())

            if (buffer.size >= 2) {
                val nowNs = buffer.last().first
                val t0 = nowNs - 15_000_000_000L
                val span = 15_000_000_000L
                val range = (hiDb - loDb).coerceAtLeast(1f)

                val path = Path()
                var started = false
                for ((t, v) in buffer) {
                    val x = ((t - t0).toFloat() / span) * w
                    // v 映射到 [h-padBottom, padTop]；静音(-120)归到最底部
                    val norm = ((v - loDb) / range).coerceIn(0f, 1f)
                    val y = padTop + (1f - norm) * (h - padTop - padBottom)
                    if (!started) {
                        path.moveTo(x, y)
                        started = true
                    } else {
                        path.lineTo(x, y)
                    }
                }
                drawPath(path, lineColor, style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: UiState,
    onStartCalibration: () -> Unit,
    onStartRecording: () -> Unit,
    onProcess: (Long, Long) -> Unit,
    onProcessBatch: (List<Pair<Long, Long>>) -> Unit,
    onDeleteSession: (Long) -> Unit,
    onDeleteComparison: (Long) -> Unit,
    onUpdateSessionNote: (Long, String) -> Unit,
    onUpdateSessionVehicle: (Long, String) -> Unit,
    onUpdateSessionTags: (Long, List<Long>) -> Unit,
    onCreateTag: (String, (Long) -> Unit) -> Unit,
    onCreateVehicle: (String, (Long) -> Unit) -> Unit,
    onDeleteTag: (Long) -> Unit
) {
    // 多选比对集合（勾选哪些驾驶记录参与比对）
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var expandedComparison by remember { mutableStateOf<Long?>(null) }
    // 记录管理：待删除会话（弹确认对话框）
    var pendingDelete by remember { mutableStateOf<SessionEntity?>(null) }
    // 待删除对比（弹确认对话框）
    var pendingDeleteComparison by remember { mutableStateOf<com.keilz.testdrive.data.ComparisonEntity?>(null) }
    // 待编辑备注的会话
    var pendingNoteEdit by remember { mutableStateOf<SessionEntity?>(null) }
    // 待编辑标签的会话
    var pendingTagsEdit by remember { mutableStateOf<SessionEntity?>(null) }
    // 展开的日期抽屉（yyyy-MM-dd）
    var expandedDates by remember { mutableStateOf<Set<String>>(emptySet()) }

    // 对比结果分组（按 base+trial，组内按路段排序）——纯计算，缓存避免列表滚动时反复 groupBy/sortedBy
    val groupedComparisons = remember(state.comparisons) {
        state.comparisons
            .groupBy { it.baseSessionId to it.trialSessionId }
            .map { (pair, segs) -> Triple(pair, segs.sortedBy { it.segmentIndex },
                segs.sumOf { it.endMeter - it.startMeter }) }
    }

    // 驾驶记录按日期分组（yyyy-MM-dd，倒序）——纯计算，缓存
    val sessionsByDate = remember(state.sessions) {
        state.sessions
            .groupBy { s -> sessionDateFmt.format(java.util.Date(s.startTime)) }
            .toList()
            .sortedByDescending { it.first }
    }

    // 勾选的会话按车型分组（用于开始对比按钮的概览提示）
    val byVehicle = remember(state.sessions, selectedIds) {
        state.sessions.filter { it.sessionId in selectedIds }
            .groupBy { it.vehicle.trim().ifBlank { "未标注车型" } }
    }
    val canCompare = byVehicle.keys.size >= 2

    Column(Modifier.fillMaxSize()) {
        // ── 固定顶区：开始对比按钮 + 标定/录制（不随列表滚动）──
        Column(Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    val groups = byVehicle.values.filter { it.isNotEmpty() }
                    val pairs = mutableListOf<Pair<Long, Long>>()
                    for (bi in groups.indices) {
                        for (tj in bi + 1 until groups.size) {
                            for (b in groups[bi]) {
                                for (t in groups[tj]) {
                                    pairs.add(b.sessionId to t.sessionId)
                                }
                            }
                        }
                    }
                    if (pairs.isNotEmpty()) onProcessBatch(pairs)
                },
                enabled = canCompare,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (canCompare) "开始对比" else "开始对比（需勾选多个车型）")
            }
            if (selectedIds.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "已勾选 ${selectedIds.size} 条：" +
                        byVehicle.entries.joinToString("；") { "${it.key} ${it.value.size} 条" } +
                        (if (canCompare) " → 将两两对比" else " → 需至少两个车型"),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (canCompare) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            // 标定 + 录制 左右并排
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onStartCalibration,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("静止标定")
                }
                Button(
                    onClick = { onStartRecording() },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("开始录制")
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // ── 滚动区：驾驶记录（日期抽屉）+ 对比结果 ──
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 会话标题
            item(key = "header_sessions") {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("驾驶记录", style = MaterialTheme.typography.titleMedium)
                    Text("点右侧图标删除 / 编辑备注", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 会话列表（按日期分组，日期作为可折叠抽屉）
            if (state.sessions.isEmpty()) {
                item(key = "sessions_empty") { Text("暂无会话，先录制一段行程", style = MaterialTheme.typography.bodyMedium) }
            } else {
                sessionsByDate.forEach { (date, daySessions) ->
                    item(key = "date_$date") {
                        DateDrawerHeader(
                            date = date,
                            count = daySessions.size,
                            expanded = date in expandedDates,
                            onToggle = {
                                expandedDates = if (date in expandedDates) expandedDates - date
                                    else expandedDates + date
                            }
                        )
                    }
                    if (date in expandedDates) {
                        items(daySessions, key = { "session_${it.sessionId}" }) { s ->
                            val isSelected = s.sessionId in selectedIds
                            SessionCard(s, isSelected,
                                additionalTags = state.sessionTags[s.sessionId] ?: emptyList(),
                                onToggleSelect = {
                                    if (s.status == "DONE") {
                                        selectedIds = if (isSelected) selectedIds - s.sessionId
                                            else selectedIds + s.sessionId
                                    }
                                },
                                onDelete = {
                                    selectedIds = selectedIds - s.sessionId
                                    pendingDelete = s
                                },
                                onEditNote = {
                                    pendingNoteEdit = s
                                },
                                onEditTags = {
                                    pendingTagsEdit = s
                                })
                        }
                    }
                }
            }

            // 对比结果标题
            item(key = "header_comparisons") { Text("对比结果", style = MaterialTheme.typography.titleMedium) }

            // 对比结果（按 base+trial 分组）
            if (state.comparisons.isEmpty()) {
                item(key = "comparisons_empty") { Text("暂无对比结果", style = MaterialTheme.typography.bodyMedium) }
            } else {
                groupedComparisons.forEach { (pair, sorted, totalMeters) ->
                    item(key = "grp_${pair.first}_${pair.second}") {
                        val gBase = vehicleNameOf(pair.first, state.sessions)
                        val gTrial = vehicleNameOf(pair.second, state.sessions)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("$gBase vs $gTrial",
                                    style = MaterialTheme.typography.titleSmall)
                                Text("总里程 %.2f km".format(totalMeters / 1000.0),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary)
                            }
                            TextButton(onClick = {
                                pendingDeleteComparison = sorted.firstOrNull()
                            }) {
                                Icon(Icons.Outlined.Delete, contentDescription = "删除对比",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("删除", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    items(sorted, key = { "cmp_${it.comparisonId}" }) { c ->
                        ComparisonCard(
                            c,
                            state.sessions,
                            expandedComparison == c.comparisonId
                        ) {
                            expandedComparison = if (expandedComparison == c.comparisonId) null else c.comparisonId
                        }
                    }
                }
            }
        }
    }

    // 记录管理：删除确认对话框
    pendingDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除记录") },
            text = {
                Text("确定删除会话 #${s.sessionId}？\n关联的采集文件（IMU/音频/GPS/轨迹）也会一并删除，不可恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteSession(s.sessionId)
                    pendingDelete = null
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }

    // 删除对比确认对话框
    pendingDeleteComparison?.let { c ->
        AlertDialog(
            onDismissRequest = { pendingDeleteComparison = null },
            title = { Text("删除对比结果") },
            text = {
                val db = vehicleNameOf(c.baseSessionId, state.sessions)
                val dt = vehicleNameOf(c.trialSessionId, state.sessions)
                Text("确定删除「$db vs $dt」这组对比结果？\n仅删除对比数据，不影响原始驾驶记录。")
            },
            confirmButton = {
                TextButton(onClick = {
                    // 删除该 base+trial 对的所有对比记录
                    state.comparisons
                        .filter { it.baseSessionId == c.baseSessionId && it.trialSessionId == c.trialSessionId }
                        .forEach { onDeleteComparison(it.comparisonId) }
                    pendingDeleteComparison = null
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteComparison = null }) { Text("取消") }
            }
        )
    }

    // 备注编辑对话框
    pendingNoteEdit?.let { s ->
        var note by remember(s.sessionId) { mutableStateOf(s.note) }
        AlertDialog(
            onDismissRequest = { pendingNoteEdit = null },
            title = { Text("编辑备注") },
            text = {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("添加备注说明（如：路段特征、天气、载重…）") },
                    minLines = 2,
                    maxLines = 4
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onUpdateSessionNote(s.sessionId, note.trim())
                    pendingNoteEdit = null
                }) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingNoteEdit = null }) { Text("取消") }
            }
        )
    }

    // 标签编辑对话框（主标签=车型单选 + 附加标签多选 + 新建车型/标签 + 管理）
    pendingTagsEdit?.let { s ->
        var mainVehicle by remember(s.sessionId) { mutableStateOf(s.vehicle) }
        var selectedExtraIds by remember(s.sessionId) {
            mutableStateOf((state.sessionTags[s.sessionId] ?: emptyList()).map { it.tagId }.toSet())
        }
        var newVehicleName by remember(s.sessionId) { mutableStateOf("") }
        var newTagName by remember(s.sessionId) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingTagsEdit = null },
            title = { Text("编辑标签") },
            text = {
                Column {
                    // 主标签（车型，单选）
                    Text("车型（主标签）", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    if (state.vehicleTags.isEmpty()) {
                        Text("暂无车型，先在下方输入框创建", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            state.vehicleTags.forEach { t ->
                                val sel = t.name == mainVehicle
                                androidx.compose.material3.FilterChip(
                                    selected = sel,
                                    onClick = { mainVehicle = if (sel) "" else t.name },
                                    label = { Text(t.name) }
                                )
                            }
                        }
                    }
                    // 新建车型
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newVehicleName,
                            onValueChange = { newVehicleName = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("新建车型名") },
                            singleLine = true
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = {
                                val n = newVehicleName.trim()
                                if (n.isNotEmpty()) {
                                    onCreateVehicle(n) { id ->
                                        // 新建车型后直接设为主标签（车型）
                                        mainVehicle = state.vehicleTags.firstOrNull { it.tagId == id }?.name ?: n
                                    }
                                    newVehicleName = ""
                                }
                            }
                        ) {
                            Text("添加车型")
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    // 附加标签（多选，路况/天气/驾驶员等）
                    Text("附加标签（可选，如路况/天气/驾驶员）", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    if (state.tags.isEmpty()) {
                        Text("暂无标签", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            state.tags.forEach { t ->
                                val sel = t.tagId in selectedExtraIds
                                androidx.compose.material3.FilterChip(
                                    selected = sel,
                                    onClick = {
                                        selectedExtraIds = if (sel) selectedExtraIds - t.tagId
                                            else selectedExtraIds + t.tagId
                                    },
                                    label = { Text(t.name) }
                                )
                            }
                        }
                    }
                    // 新建附加标签
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newTagName,
                            onValueChange = { newTagName = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("新建附加标签名") },
                            singleLine = true
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = {
                                val n = newTagName.trim()
                                if (n.isNotEmpty()) {
                                    onCreateTag(n) { id ->
                                        selectedExtraIds = selectedExtraIds + id
                                    }
                                    newTagName = ""
                                }
                            }
                        ) {
                            Text("添加标签")
                        }
                    }
                    // 管理已有标签（删除）
                    if (state.tags.isNotEmpty() || state.vehicleTags.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("管理标签（点 × 删除）", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            (state.vehicleTags + state.tags).forEach { t ->
                                androidx.compose.material3.InputChip(
                                    selected = false,
                                    onClick = {},
                                    label = { Text(t.name) },
                                    trailingIcon = {
                                        Icon(
                                            Icons.Outlined.Delete,
                                            contentDescription = "删除 ${t.name}",
                                            modifier = Modifier
                                                .size(16.dp)
                                                .clickable { onDeleteTag(t.tagId) },
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onUpdateSessionVehicle(s.sessionId, mainVehicle.trim())
                    onUpdateSessionTags(s.sessionId, selectedExtraIds.toList())
                    pendingTagsEdit = null
                }) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingTagsEdit = null }) { Text("取消") }
            }
        )
    }
}

@Composable
fun ComparisonCard(
    c: com.keilz.testdrive.data.ComparisonEntity,
    sessions: List<com.keilz.testdrive.data.SessionEntity>,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val results = remember(c.resultsJson) {
        com.keilz.testdrive.data.ResultsJson.parse(c.resultsJson)
    }
    // 该路段的轨迹点（从 trackJson 解析，一条记录一个路径）
    val baseFixes = remember(c.baseTrackJson) {
        com.keilz.testdrive.pipeline.SegmentTrack.parse(c.baseTrackJson)
    }
    val trialFixes = remember(c.trialTrackJson) {
        com.keilz.testdrive.pipeline.SegmentTrack.parse(c.trialTrackJson)
    }
    // 沿距离分窗特征序列（数据沿路段分布）
    val profile = remember(c.profileJson) {
        com.keilz.testdrive.data.ProfileJson.parse(c.profileJson)
    }
    // 噪声频谱（1/3 倍频程）
    val noiseSpectrum = remember(c.noiseSpectrumJson) {
        com.keilz.testdrive.data.NoiseSpectrumJson.parse(c.noiseSpectrumJson)
    }
    val baseBlue = com.keilz.testdrive.ui.baseColor()
    val trialRed = com.keilz.testdrive.ui.trialColor()
    val good = com.keilz.testdrive.ui.goodColor()

    // 车型名（胶囊标签），未标注回退「未标注#id」
    val baseLabel = remember(c.baseSessionId, sessions) {
        vehicleNameOf(c.baseSessionId, sessions)
    }
    val trialLabel = remember(c.trialSessionId, sessions) {
        vehicleNameOf(c.trialSessionId, sessions)
    }

    // 十字光标：光标里程（由数据分布图拖拽驱动），映射到地图位置点
    var cursorMeter by remember(c.comparisonId) { mutableStateOf<Double?>(null) }
    // 光标对应的地图位置（用 base 轨迹插值，缺省回退 trial）
    val cursorGeo = cursorMeter?.let { m ->
        val refFixes = if (baseFixes.size >= 2) baseFixes else trialFixes
        com.keilz.testdrive.ui.interpolateGeoAtMeter(refFixes, m)
    }

    // 折叠态结论摘要：统一综合判定（与雷达图/横幅同口径），不再只看 rms_vertical 单指标
    val overall = com.keilz.testdrive.ui.overallVerdict(results)
    val verdict = when (overall) {
        1 -> "$trialLabel 更优"
        -1 -> "$baseLabel 更优"
        else -> "两车相当"
    }
    val verdictColor = when (overall) {
        1 -> good
        -1 -> trialRed
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(
            Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .animateContentSize()
        ) {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onToggle),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$baseLabel vs $trialLabel", style = MaterialTheme.typography.titleSmall)
                        if (verdict != null) {
                            Spacer(Modifier.width(8.dp))
                            Box(
                                Modifier
                                    .background(verdictColor.copy(alpha = 0.12f),
                                        androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(verdict, style = MaterialTheme.typography.labelSmall, color = verdictColor)
                            }
                        }
                    }
                    Text(
                        "匹配里程 %.0f m".format(c.endMeter),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    if (expanded) androidx.compose.material.icons.Icons.Filled.KeyboardArrowUp
                    else androidx.compose.material.icons.Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column {
                    if (results.isEmpty()) {
                        Text("无有效结果（数据不足）", style = MaterialTheme.typography.bodySmall)
                    } else {
                        // 一句话核心结论横幅（不埋底部，展开即见）
                        VerdictBanner(results, baseLabel, trialLabel)
                        Spacer(Modifier.height(8.dp))
                        RadarChart(results, baseLabel = baseLabel, trialLabel = trialLabel,
                            baseColor = baseBlue, trialColor = trialRed)
                        Spacer(Modifier.height(8.dp))
                        ComparisonResultView(results, baseLabel, trialLabel)
                    }
                    // 该路段的轨迹地图（base + trial 两条路径叠加在同一张地图）
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("轨迹（地图）", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LegendDot(baseBlue, baseLabel)
                            LegendDot(trialRed, trialLabel)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    if (baseFixes.isNotEmpty() || trialFixes.isNotEmpty()) {
                        com.keilz.testdrive.ui.MapTrajectoryViewDual(
                            baseFixes = baseFixes,
                            trialFixes = trialFixes,
                            baseColor = baseBlue,
                            trialColor = trialRed,
                            baseLabel = baseLabel,
                            trialLabel = trialLabel,
                            cursorPoint = cursorGeo
                        )
                    } else {
                        Text("无 GPS 轨迹（室内无定位）", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    // 数据沿路段分布（距离-特征折线，base/trial 叠加）
                    if (profile.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Text("数据沿里程分布（横轴 = 里程，点击/拖动查看读数）", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        com.keilz.testdrive.ui.DistanceProfileChart(
                            profile,
                            baseLabel = baseLabel,
                            trialLabel = trialLabel,
                            onCursorChange = { m -> cursorMeter = m }
                        )
                    }

                    // 噪声频谱（1/3 倍频程，base/trial 叠加，标注不适频段）
                    if (noiseSpectrum.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Text("噪声频谱（1/3 倍频程，标注不适频段）", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        com.keilz.testdrive.ui.NoiseSpectrumChart(noiseSpectrum, baseLabel = baseLabel, trialLabel = trialLabel)
                    }
                }
            }
        }
    }
}

/** 根据会话 ID 解析车型名（胶囊标签）；未标注回退「未标注#id」 */
private fun vehicleNameOf(sessionId: Long, sessions: List<com.keilz.testdrive.data.SessionEntity>): String {
    val v = sessions.firstOrNull { it.sessionId == sessionId }?.vehicle?.trim().orEmpty()
    return v.ifBlank { "未标注#$sessionId" }
}

/** 图例小色块 + 文字 */
@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .background(color, androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
        )
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 读取轨迹：优先航位推算 track 文件（x,y），为空则回退 GPS 文件（经纬度转相对） */
private fun readTrack(trackFile: String, gpsFile: String): List<com.keilz.testdrive.ui.TrackPoint> {
    val track = java.io.File(trackFile)
    if (track.exists() && track.length() > 0) {
        return track.readLines().mapNotNull { line ->
            val p = line.split(",")
            if (p.size >= 2) {
                com.keilz.testdrive.ui.TrackPoint(
                    p[0].trim().toFloatOrNull() ?: return@mapNotNull null,
                    p[1].trim().toFloatOrNull() ?: return@mapNotNull null
                )
            } else null
        }
    }
    // 回退 GPS：经纬度转相对坐标（等距投影，米）
    val fixes = com.keilz.testdrive.pipeline.GpsReader.read(java.io.File(gpsFile))
    if (fixes.isEmpty()) return emptyList()
    val lat0 = fixes.first().lat; val lon0 = fixes.first().lon
    val mPerDegLat = 111320.0
    val mPerDegLon = 111320.0 * kotlin.math.cos(Math.toRadians(lat0))
    return fixes.map { f ->
        com.keilz.testdrive.ui.TrackPoint(
            ((f.lon - lon0) * mPerDegLon).toFloat(),
            ((f.lat - lat0) * mPerDegLat).toFloat()
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SessionCard(
    s: com.keilz.testdrive.data.SessionEntity,
    selected: Boolean,
    additionalTags: List<com.keilz.testdrive.data.TagEntity>,
    onToggleSelect: () -> Unit,
    onDelete: () -> Unit,
    onEditNote: () -> Unit,
    onEditTags: () -> Unit
) {
    var track by remember(s.sessionId) { mutableStateOf<List<com.keilz.testdrive.ui.TrackPoint>>(emptyList()) }
    LaunchedEffect(s.sessionId) {
        track = withContext(kotlinx.coroutines.Dispatchers.IO) {
            readTrack(s.trackFile, s.gpsFile)
        }
    }
    val distM = remember(track) { com.keilz.testdrive.ui.trackDistanceMeters(track) }
    val trialRed = com.keilz.testdrive.ui.trialColor()
    val selectColor = MaterialTheme.colorScheme.primary

    // 选中态容器色平滑过渡
    val containerColor by animateColorAsState(
        targetValue = if (selected) selectColor.copy(alpha = 0.10f) else Color.Transparent,
        animationSpec = tween(200),
        label = "sessionSelected"
    )
    // 状态徽标颜色
    val statusColor = when (s.status) {
        "DONE" -> com.keilz.testdrive.ui.goodColor()
        "RECORDING" -> trialRed
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    // 时间/时长（人类可读）——SimpleDateFormat 构造昂贵，提为顶层常量复用
    val startStr = sessionTimeFmt.format(java.util.Date(s.startTime))
    val durationSec = ((s.endTime ?: System.currentTimeMillis()) - s.startTime) / 1000
    val durationStr = if (s.status == "RECORDING") "录制中"
        else "%d:%02d".format(durationSec / 60, durationSec % 60)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            // 左侧选中色条（选中态主色 / 无）
            Box(
                Modifier
                    .width(4.dp)
                    .heightIn(min = 56.dp)
                    .background(
                        if (selected) selectColor else Color.Transparent,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(2.dp)
                    )
            )
            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$startStr", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.width(8.dp))
                    Text("· 时长 $durationStr", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    if (distM > 0) {
                        Text(
                            if (distM >= 1000) "%.2f km".format(distM / 1000.0) else "%.0f m".format(distM),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 状态徽标
                    Box(
                        Modifier
                            .background(statusColor.copy(alpha = 0.15f),
                                androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(s.status, style = MaterialTheme.typography.labelSmall, color = statusColor)
                    }
                    Spacer(Modifier.width(12.dp))
                    // 标签胶囊（主 tag + 附加 tag，点击编辑）
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TagChip(s.vehicle, isMain = true, onClick = onEditTags)
                        additionalTags.forEach { t ->
                            TagChip(t.name, isMain = false, onClick = onEditTags)
                        }
                        if (s.vehicle.isBlank() && additionalTags.isEmpty()) {
                            TagChip("", isMain = false, isPlaceholder = true, onClick = onEditTags)
                        }
                    }
                }
                // 比对选择勾选框（DONE 才可选）
                if (s.status == "DONE") {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(onClick = onToggleSelect)
                    ) {
                        Checkbox(
                            checked = selected,
                            onCheckedChange = { onToggleSelect() },
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (selected) "已选入比对" else "选入比对",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) selectColor else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Spacer(Modifier.height(6.dp))
                    Text("未完成，暂不可选", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // 备注展示（有内容时显示）
                if (s.note.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        s.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            }

            // 右侧缩略轨迹图（提示路段，帮助回忆）
            Box(Modifier.width(84.dp)) {
                TrackTrajectoryView(
                    track,
                    modifier = Modifier.fillMaxWidth(),
                    color = if (selected) selectColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    height = 56.dp
                )
            }
            Spacer(Modifier.width(4.dp))
            // 备注编辑按钮（48dp 触达，图标化）
            IconButton(onClick = onEditNote) {
                Icon(Icons.Outlined.Edit, contentDescription = "编辑备注",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // 删除按钮（48dp 触达，图标化）
            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.Delete, contentDescription = "删除",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 通用标签胶囊：主 tag 用主色实心，附加 tag 用次级色，占位显示「+ 标签」虚线；点击编辑 */
@Composable
private fun TagChip(
    name: String,
    isMain: Boolean,
    onClick: () -> Unit,
    isPlaceholder: Boolean = false
) {
    if (isPlaceholder) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outline,
                    androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 10.dp, vertical = 4.dp)
                .clickable(onClick = onClick)
        ) {
            Icon(
                Icons.Outlined.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text("标签", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val bg = if (isMain) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
    val fg = if (isMain) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSecondaryContainer
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(bg, androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .clickable(onClick = onClick)
    ) {
        Icon(
            if (isMain) Icons.Outlined.DirectionsCar else Icons.Outlined.Label,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(name, style = MaterialTheme.typography.labelMedium, color = fg)
    }
}

private fun abs(x: Float) = kotlin.math.abs(x)

/** 会话时间格式化器（顶层复用，避免每次重组新建 SimpleDateFormat）。仅主线程调用，线程安全。 */
private val sessionTimeFmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())

/** 会话日期分组格式化器（yyyy-MM-dd），用于驾驶记录按日期分抽屉。 */
private val sessionDateFmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())

/** 驾驶记录日期抽屉头：显示日期 + 条数，点击折叠/展开。 */
@Composable
private fun DateDrawerHeader(
    date: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = if (expanded) "收起" else "展开",
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(8.dp))
        Text(date, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.weight(1f))
        Text("$count 条", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 一句话核心结论横幅（展开对比即见，不埋底部）。
 * 用统一综合判定（与雷达图/折叠态 badge 同口径），不再只看滤震 RMS 单指标。
 */
@Composable
private fun VerdictBanner(
    results: List<com.keilz.testdrive.data.ComparisonResult>,
    baseLabel: String = "基准",
    trialLabel: String = "试驾"
) {
    val hasNvh = results.any { it.metric == "spl_dba" }
    val good = com.keilz.testdrive.ui.goodColor()
    val overall = com.keilz.testdrive.ui.overallVerdict(results)

    val (text, color) = when {
        results.isEmpty() -> "本次对比数据不足，无法下结论" to MaterialTheme.colorScheme.onSurfaceVariant
        overall == 1 -> "本次对比 $trialLabel 综合更优" to good
        overall == -1 -> "本次对比 $baseLabel 综合更优" to MaterialTheme.colorScheme.onSurfaceVariant
        else -> "本次对比两车综合相当" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        color = color.copy(alpha = 0.10f),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = color)
            Spacer(Modifier.height(4.dp))
            Text(
                "口径：垂向加速度经 Mahony 姿态解算后取 RMS，越小越稳；" +
                    if (hasNvh) "噪声为手机麦克风相对 dB，仅同路段对比，越高越吵。" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
