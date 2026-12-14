package com.keilz.testdrive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
                    onDeleteSession = { id -> vm.deleteSession(id) }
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
    onDeleteSession: (Long) -> Unit
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("试驾对比") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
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
                        state, onStartCalibration, onStartRecording, onProcess, onDeleteSession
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
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // 录制指示（红点 + 标题）
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(10.dp)
                    .background(trialRed, androidx.compose.foundation.shape.CircleShape)
            )
            Spacer(Modifier.width(8.dp))
            Text("录制中", style = MaterialTheme.typography.headlineMedium)
        }
        Spacer(Modifier.height(24.dp))
        Text(
            "车速 %.1f km/h".format(smoothSpeed),
            style = MaterialTheme.typography.displaySmall
        )
        if (state.targetSpeedKmh > 0) {
            Spacer(Modifier.height(8.dp))
            val diff = smoothSpeed - state.targetSpeedKmh
            val color = if (abs(diff) > 5) MaterialTheme.colorScheme.error else good
            Text("目标 %.0f km/h（偏差 %+.1f）".format(state.targetSpeedKmh, diff), color = color)
        }
        Spacer(Modifier.height(32.dp))

        // 路段分割：当前路段类型 + 切换按钮
        val segLabel = if (state.currentSegmentType == "STEADY") "稳态路段" else "加速路段"
        OutlinedButton(onClick = onToggleSegment, modifier = Modifier.fillMaxWidth(0.7f)) {
            Text("当前路段：$segLabel（点击切换）")
        }

        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onStop,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth(0.7f)
        ) {
            Text("停止录制")
        }
    }
}

@Composable
fun HomeScreen(
    state: UiState,
    onStartCalibration: () -> Unit,
    onStartRecording: () -> Unit,
    onProcess: (Long, Long) -> Unit,
    onDeleteSession: (Long) -> Unit
) {
    var selectedBase by remember { mutableStateOf<Long?>(null) }
    var selectedTrial by remember { mutableStateOf<Long?>(null) }
    var expandedComparison by remember { mutableStateOf<Long?>(null) }
    // 记录管理：待删除会话（弹确认对话框）
    var pendingDelete by remember { mutableStateOf<SessionEntity?>(null) }

    // 整页单 LazyColumn，会话与对比结果都作为 item，保证任何内容都能滚动可见
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 顶部 hero（品牌渐变 + 标题 + 标语）
        item(key = "hero") {
            BrandHero()
        }
        // 操作区
        item(key = "btn_calibration") {
            Button(onClick = onStartCalibration, modifier = Modifier.fillMaxWidth()) {
                Text("静止标定 / 姿态自检")
            }
        }
        item(key = "btn_record") {
            Button(onClick = { onStartRecording() }, modifier = Modifier.fillMaxWidth()) {
                Text("开始录制")
            }
        }

        // 会话标题
        item(key = "header_sessions") {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("会话", style = MaterialTheme.typography.titleMedium)
                Text("点右上角删除图标删除记录", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 会话列表
        if (state.sessions.isEmpty()) {
            item(key = "sessions_empty") { Text("暂无会话，先录制一段行程", style = MaterialTheme.typography.bodyMedium) }
        } else {
            items(state.sessions, key = { "session_${it.sessionId}" }) { s ->
                val isBase = selectedBase == s.sessionId
                val isTrial = selectedTrial == s.sessionId
                val selected = isBase || isTrial
                SessionCard(s, isBase, isTrial, selected,
                    onSelectBase = {
                        if (s.status == "DONE") {
                            selectedBase = if (isBase) null else s.sessionId
                            if (selectedBase != null && selectedTrial == s.sessionId) selectedTrial = null
                        }
                    },
                    onSelectTrial = {
                        if (s.status == "DONE") {
                            selectedTrial = if (isTrial) null else s.sessionId
                            if (selectedTrial != null && selectedBase == s.sessionId) selectedBase = null
                        }
                    },
                    onDelete = {
                        if (selectedBase == s.sessionId) selectedBase = null
                        if (selectedTrial == s.sessionId) selectedTrial = null
                        pendingDelete = s
                    })
            }
        }

        // 对比按钮
        item(key = "btn_compare") {
            Column {
                Button(
                    onClick = { selectedBase?.let { b -> selectedTrial?.let { t -> onProcess(b, t) } } },
                    enabled = selectedBase != null && selectedTrial != null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("开始对比")
                }
                if (selectedBase == null || selectedTrial == null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "需先在上方各选一条「基准」和一条「试驾」",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 对比结果标题
        item(key = "header_comparisons") { Text("对比结果", style = MaterialTheme.typography.titleMedium) }

        // 对比结果（按 base+trial 分组，每组多个路段）
        if (state.comparisons.isEmpty()) {
            item(key = "comparisons_empty") { Text("暂无对比结果", style = MaterialTheme.typography.bodyMedium) }
        } else {
            // 按 (baseSessionId, trialSessionId) 分组，保持顺序
            val groups = state.comparisons.groupBy { it.baseSessionId to it.trialSessionId }
            groups.forEach { (pair, segs) ->
                val sorted = segs.sortedBy { it.segmentIndex }
                val totalMeters = sorted.sumOf { it.endMeter - it.startMeter }
                // 组标题：会话对 + 总里程
                item(key = "grp_${pair.first}_${pair.second}") {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("基准 #${pair.first} vs 试驾 #${pair.second}",
                            style = MaterialTheme.typography.titleSmall)
                        Text("总里程 %.2f km".format(totalMeters / 1000.0),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary)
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
}

/** 首页顶部 hero：品牌渐变背景 + 仪表盘图标 + 标题/标语 */
@Composable
private fun BrandHero() {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF0A58CA), Color(0xFF1565C0), Color(0xFF0D47A1))
                )
            )
            .padding(20.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 仪表盘图标（复用启动图标前景意象，白色）
            Icon(
                painter = painterResource(R.drawable.ic_notify),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(44.dp)
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "试驾对比",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "基准 vs 试驾 · 滤震 / NVH / 加速",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f)
                )
            }
        }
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
    val baseBlue = com.keilz.testdrive.ui.baseColor()
    val trialRed = com.keilz.testdrive.ui.trialColor()
    val good = com.keilz.testdrive.ui.goodColor()

    // 十字光标：光标里程（由数据分布图拖拽驱动），映射到地图位置点
    var cursorMeter by remember(c.comparisonId) { mutableStateOf<Double?>(null) }
    // 光标对应的地图位置（用 base 轨迹插值，缺省回退 trial）
    val cursorGeo = cursorMeter?.let { m ->
        val refFixes = if (baseFixes.size >= 2) baseFixes else trialFixes
        com.keilz.testdrive.ui.interpolateGeoAtMeter(refFixes, m)
    }

    // 折叠态结论摘要：取首要指标（rms_vertical 滤震）的胜负
    val primary = results.firstOrNull { it.metric == "rms_vertical" } ?: results.firstOrNull()
    val verdict = when {
        primary == null -> null
        primary.better == true -> "试驾车更优"
        primary.better == false -> "基准车更优"
        else -> "两车相当"
    }
    val verdictColor = when {
        primary == null -> MaterialTheme.colorScheme.onSurfaceVariant
        primary.better == true -> good
        primary.better == false -> trialRed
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
                        Text("路段 ${c.segmentIndex + 1}", style = MaterialTheme.typography.titleSmall)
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
                        "里程 %.0f–%.0f m".format(c.startMeter, c.endMeter),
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
                        RadarChart(results)
                        Spacer(Modifier.height(8.dp))
                        ComparisonResultView(results)
                    }
                    // 该路段的轨迹地图（base + trial 两条路径叠加在同一张地图）
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("路段轨迹（地图）", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LegendDot(baseBlue, "基准")
                            LegendDot(trialRed, "试驾")
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    if (baseFixes.isNotEmpty() || trialFixes.isNotEmpty()) {
                        com.keilz.testdrive.ui.MapTrajectoryViewDual(
                            baseFixes = baseFixes,
                            trialFixes = trialFixes,
                            baseColor = baseBlue,
                            trialColor = trialRed,
                            cursorPoint = cursorGeo
                        )
                    } else {
                        Text("无 GPS 轨迹（室内无定位）", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    // 数据沿路段分布（距离-特征折线，base/trial 叠加）
                    if (profile.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Text("数据沿路段分布（横轴 = 里程，点击/拖动查看读数）", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        com.keilz.testdrive.ui.DistanceProfileChart(
                            profile,
                            onCursorChange = { m -> cursorMeter = m }
                        )
                    }
                }
            }
        }
    }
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

@Composable
fun SessionCard(
    s: com.keilz.testdrive.data.SessionEntity,
    isBase: Boolean,
    isTrial: Boolean,
    selected: Boolean,
    onSelectBase: () -> Unit,
    onSelectTrial: () -> Unit,
    onDelete: () -> Unit
) {
    var track by remember(s.sessionId) { mutableStateOf<List<com.keilz.testdrive.ui.TrackPoint>>(emptyList()) }
    LaunchedEffect(s.sessionId) {
        track = readTrack(s.trackFile, s.gpsFile)
    }
    val distM = remember(track) { com.keilz.testdrive.ui.trackDistanceMeters(track) }
    val baseBlue = com.keilz.testdrive.ui.baseColor()
    val trialRed = com.keilz.testdrive.ui.trialColor()

    // 选中态容器色平滑过渡
    val containerColor by animateColorAsState(
        targetValue = when {
            isBase -> baseBlue.copy(alpha = 0.10f)
            isTrial -> trialRed.copy(alpha = 0.10f)
            else -> Color.Transparent
        },
        animationSpec = tween(200),
        label = "sessionSelected"
    )
    // 状态徽标颜色
    val statusColor = when (s.status) {
        "DONE" -> com.keilz.testdrive.ui.goodColor()
        "RECORDING" -> trialRed
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    // 时间/时长（人类可读）
    val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
    val startStr = fmt.format(java.util.Date(s.startTime))
    val durationSec = ((s.endTime ?: System.currentTimeMillis()) - s.startTime) / 1000
    val durationStr = if (s.status == "RECORDING") "录制中"
        else "%d:%02d".format(durationSec / 60, durationSec % 60)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            // 左侧选中色条（基准蓝 / 试驾红 / 无）
            Box(
                Modifier
                    .width(4.dp)
                    .height(64.dp)
                    .background(
                        when {
                            isBase -> baseBlue
                            isTrial -> trialRed
                            else -> Color.Transparent
                        },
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
                    if (s.status == "DONE") {
                        // 选为基准 / 选为试驾（图标化）
                        SelectionChip(
                            label = "基准", selected = isBase, color = baseBlue, onClick = onSelectBase
                        )
                        Spacer(Modifier.width(8.dp))
                        SelectionChip(
                            label = "试驾", selected = isTrial, color = trialRed, onClick = onSelectTrial
                        )
                    } else {
                        Text("未完成，暂不可选", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // 右侧缩略轨迹图（提示路段，帮助回忆）
            Box(Modifier.width(84.dp)) {
                TrackTrajectoryView(
                    track,
                    modifier = Modifier.fillMaxWidth(),
                    color = if (isBase) baseBlue else if (isTrial) trialRed else MaterialTheme.colorScheme.onSurfaceVariant,
                    height = 56.dp
                )
            }
            Spacer(Modifier.width(4.dp))
            // 删除按钮（48dp 触达，图标化）
            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.Delete, contentDescription = "删除",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 选择基准/试驾的小型 chip（带勾选图标 + 颜色过渡） */
@Composable
private fun SelectionChip(
    label: String,
    selected: Boolean,
    color: Color,
    onClick: () -> Unit
) {
    val textColor by animateColorAsState(
        targetValue = if (selected) color else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(200), label = "chipText"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(
                if (selected) color.copy(alpha = 0.12f) else Color.Transparent,
                androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
            )
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clickable(onClick = onClick)
    ) {
        if (selected) {
            Icon(Icons.Filled.Check, contentDescription = null,
                tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(2.dp))
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = textColor)
    }
}

private fun abs(x: Float) = kotlin.math.abs(x)
