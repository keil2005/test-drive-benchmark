package com.keilz.testdrive.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.keilz.testdrive.data.ComparisonResult
import com.keilz.testdrive.data.GpsFix
import com.keilz.testdrive.data.ProfileJson
import kotlin.math.*

/**
 * 可视化组件（M5）：归一化雷达图 + 波形/频谱叠加图。
 * 纯 Compose Canvas 自绘，无第三方图表库依赖。
 */

/**
 * 统一综合判定：结论横幅 / 折叠态 badge / 雷达图 三处共用的胜负口径。
 * 与雷达图面积同源——基于「全维度显著指标的综合优势」判定，而非只看单一首要指标。
 *
 * 规则：
 *  - 只统计 significant（|Δ|>2σ）的指标，不显著项无信息量、不参与判定；
 *  - 每项标准化优势幅度 = |Δ|/σ（σ 越小、差越显著，权重越大）；
 *  - 累计 trial 优势 − base 优势 → 正=试驾更优，负=基准更优，≈0=相当。
 *
 * 返回 +1=试驾(trial)更优，-1=基准(base)更优，0=两车相当。
 */
fun overallVerdict(results: List<com.keilz.testdrive.data.ComparisonResult>): Int {
    val sig = results.filter { it.significant }
    if (sig.isEmpty()) return 0
    var adv = 0.0
    for (r in sig) {
        val sigma = r.sigma.takeIf { it > 0f } ?: continue
        val magnitude = kotlin.math.abs(r.delta) / sigma  // 标准化优势幅度
        // better==true → trial 占优记正；false → base 占优记负
        when (r.better) {
            true -> adv += magnitude
            false -> adv -= magnitude
            null -> {}
        }
    }
    // 阈值：综合优势不足 0.5σ 视为相当（避免微弱差异误判方向）
    return when {
        adv > 0.5 -> 1
        adv < -0.5 -> -1
        else -> 0
    }
}

/**
 * 单指标标准化优势 0~1（trial 更优→接近 1，base 更优→接近 0，0.5=相当）。
 * 与 overallVerdict 同源：基于 Δ/σ，t4080 越大越优，其余越小越优。
 */
private fun normAdv(r: com.keilz.testdrive.data.ComparisonResult): Float {
    val sigma = r.sigma.takeIf { it > 0f } ?: return 0.5f
    val adv = when {
        r.metric == "t4080" -> (r.trial - r.base) / sigma   // 越大越优
        else -> (r.base - r.trial) / sigma                  // 越小越优
    }
    return (0.5f + 0.5f * (adv / 2f).coerceIn(-1f, 1f)).coerceIn(0f, 1f)
}

@Composable
fun RadarChart(
    results: List<ComparisonResult>,
    modifier: Modifier = Modifier,
    baseLabel: String = "基准",
    trialLabel: String = "试驾",
    baseColor: Color = Color(0xFF1E88E5),
    trialColor: Color = Color(0xFFE53935)
) {
    // 按维度聚合：每个维度计算两车各自的「优势度」(0~1)，与结论口径一致。
    // 关键：不能按「谁赢记 1 分」计数（否则单指标维度会顶满外圈、多指标维度被稀释，
    // 造成「结论说 N90 优、雷达图面积却反向」的矛盾）。
    // 改为基于数值差 Δ 归一化：对每个子指标取 |Δ|/σ 的标准化优势，再按维度取平均，
    // 让多边形面积真正反映「综合优劣程度」，与 VerdictBanner/Scoring 同源。
    val dims = listOf(
        com.keilz.testdrive.data.Dimension.FILTER,
        com.keilz.testdrive.data.Dimension.NVH,
        com.keilz.testdrive.data.Dimension.ACCEL
    )
    val labels = listOf("滤震", "NVH", "加速")
    val baseScore = dims.map { dim ->
        val subs = results.filter { it.dimension == dim }
        if (subs.isEmpty()) 0.5f
        else subs.map { r -> 1f - normAdv(r) }.average().toFloat()
    }
    val trialScore = dims.map { dim ->
        val subs = results.filter { it.dimension == dim }
        if (subs.isEmpty()) 0.5f
        else subs.map { r -> normAdv(r) }.average().toFloat()
    }

    Column(modifier = modifier) {
        Text("谁更优（越靠外圈越优，两车包络对比）",
            style = MaterialTheme.typography.labelMedium)
        val gridColor = MaterialTheme.colorScheme.outlineVariant
        Canvas(modifier = Modifier.fillMaxWidth().height(220.dp)) {
            val center = Offset(size.width / 2, size.height / 2)
            val radius = min(size.width, size.height) / 2 - 40.dp.toPx()
            val n = dims.size
            val angleStep = 2 * PI / n

            // 网格（3 层同心多边形）
            for (ring in 1..3) {
                val r = radius * ring / 3.0
                val path = Path()
                for (i in 0 until n) {
                    val angle = -PI / 2 + i * angleStep
                    val p = Offset(center.x + (r * cos(angle)).toFloat(),
                        center.y + (r * sin(angle)).toFloat())
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                path.close()
                drawPath(path, gridColor, style = Stroke(width = 1.dp.toPx()))
            }

            // 轴线 + 顶点标签
            for (i in 0 until n) {
                val angle = -PI / 2 + i * angleStep
                drawLine(gridColor, center,
                    Offset(center.x + (radius * cos(angle)).toFloat(),
                        center.y + (radius * sin(angle)).toFloat()),
                    strokeWidth = 1.dp.toPx())
            }

            // 数据多边形（先 base 后 trial，trial 在上层）
            fun polygonPath(score: List<Float>): Path {
                val p = Path()
                score.forEachIndexed { i, v ->
                    val angle = -PI / 2 + i * angleStep
                    val rr = radius * v.coerceIn(0f, 1f)
                    val pt = Offset(center.x + (rr * cos(angle)).toFloat(),
                        center.y + (rr * sin(angle)).toFloat())
                    if (i == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y)
                }
                p.close()
                return p
            }
            val basePath = polygonPath(baseScore)
            val trialPath = polygonPath(trialScore)
            drawPath(basePath, baseColor.copy(alpha = 0.25f))
            drawPath(basePath, baseColor, style = Stroke(width = 2.dp.toPx()))
            drawPath(trialPath, trialColor.copy(alpha = 0.25f))
            drawPath(trialPath, trialColor, style = Stroke(width = 2.dp.toPx()))
        }

        // 图例：两车颜色 + 顶点维度名
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            labels.forEachIndexed { i, label ->
                Text(label, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Box(Modifier.size(10.dp).background(baseColor, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
            Spacer(Modifier.width(4.dp))
            Text(baseLabel, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            Box(Modifier.size(10.dp).background(trialColor, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
            Spacer(Modifier.width(4.dp))
            Text(trialLabel, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun WaveformChart(
    data: FloatArray,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF1E88E5)
) {
    Canvas(modifier = modifier) {
        if (data.isEmpty()) return@Canvas
        val minV = data.minOrNull() ?: 0f
        val maxV = data.maxOrNull() ?: 1f
        val range = maxOf(maxV - minV, 1e-6f)
        val stepX = size.width / data.size
        val path = Path()
        for (i in data.indices) {
            val x = i * stepX
            val y = size.height - ((data[i] - minV) / range) * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 1.5.dp.toPx()))
    }
}

@Composable
fun SpectrumChart(
    data: FloatArray,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFFE53935)
) {
    Canvas(modifier = modifier) {
        if (data.isEmpty()) return@Canvas
        val maxV = data.maxOrNull() ?: 1f
        val stepX = size.width / data.size
        for (i in data.indices) {
            val x = i * stepX
            val h = (data[i] / maxOf(maxV, 1e-6f)) * size.height
            drawLine(color, Offset(x, size.height), Offset(x, size.height - h),
                strokeWidth = max(stepX, 1f))
        }
    }
}

@Composable
fun ComparisonResultView(
    results: List<ComparisonResult>,
    baseLabel: String = "基准",
    trialLabel: String = "试驾"
) {
    val good = goodColor()
    Column {
        results.forEach { r ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text(
                            "${dimensionName(r.dimension)} · ${metricName(r.metric)}",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(unitOf(r.metric), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // 胜负：明确方向（相对谁），并用 ✓/✗ + 绿/error 色表达，不再用「红」表示差
                    val (betterText, color) = when {
                        r.better == true -> "$trialLabel 更优" to good
                        r.better == false -> "$baseLabel 更优" to MaterialTheme.colorScheme.error
                        else -> "两车相当" to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val sigText = if (r.significant) "差异显著" else "差异不明显"
                    // 数值按量级分级精度（振动/能量不再 %.3f 冗余）
                    val deltaStr = formatMetric(r.delta, r.metric)
                    val baseStr = formatMetric(r.base, r.metric)
                    val trialStr = formatMetric(r.trial, r.metric)
                    Text(
                        "$betterText · Δ $deltaStr ${unitOf(r.metric)}",
                        color = color,
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        "$baseLabel $baseStr → $trialLabel $trialStr（$sigText）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 按指标量级分级格式化，避免无效精度 */
private fun formatMetric(v: Float, metric: String): String = when (metric) {
    "rms_vertical", "pp_vertical" -> "%.2f".format(v)
    "bandE12", "bandE1015" -> "%.1f".format(v)
    "spl_dba" -> "%.1f".format(v)
    "t4080" -> "%.2f".format(v)
    else -> "%.2f".format(v)
}

/**
 * 沿距离特征分布图：横轴为里程（米），纵轴为特征值。
 * 基准（蓝）+ 试驾（红）两条曲线叠加，4 项核心指标各自一张小图。
 *
 * 支持十字光标：点击/拖拽任意一张子图移动光标，4 张子图横向同步，
 * 光标处显示该里程下 base/trial 的读数；光标里程通过 onCursorChange 上抛，
 * 供外部（地图）按里程定位位置点。
 */
@Composable
fun DistanceProfileChart(
    points: List<ProfileJson.ProfilePoint>,
    modifier: Modifier = Modifier,
    baseLabel: String = "基准",
    trialLabel: String = "试驾",
    onCursorChange: ((Double?) -> Unit)? = null
) {
    if (points.isEmpty()) {
        Text("无分窗数据", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }

    val baseColor = baseColor()
    val trialColor = trialColor()
    val axisColor = axisColor()

    // 光标所在里程（null = 未激活）；4 张子图共享
    var cursorMeter by remember(points) { mutableStateOf<Double?>(null) }

    // 4 项指标：标题 + 单位 + 取值函数
    val specs = listOf(
        MetricSpec("垂向RMS", "m/s²", { it.baseRms }, { it.trialRms }),
        MetricSpec("冲击峰峰值", "m/s²", { it.basePp }, { it.trialPp }),
        MetricSpec("簧上能量 1–2Hz", "(m/s²)²", { it.baseE12 }, { it.trialE12 }),
        MetricSpec("簧下能量 10–15Hz", "(m/s²)²", { it.baseE1015 }, { it.trialE1015 })
    )

    // 光标处的采样点（吸附到最近窗口）
    val cursorPoint = cursorMeter?.let { m ->
        points.minByOrNull { kotlin.math.abs(it.meter - m) }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 图例只显示一次（顶部）
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LegendRow(baseColor, baseLabel)
            LegendRow(trialColor, trialLabel)
        }
        specs.forEach { spec ->
            Column {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(spec.name, style = MaterialTheme.typography.labelMedium)
                    Text(spec.unit, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(2.dp))
                SingleMetricProfile(
                    points, spec.baseOf, spec.trialOf,
                    baseColor, trialColor, axisColor,
                    cursorMeter = cursorMeter,
                    onCursorDrag = { m ->
                        cursorMeter = m
                        onCursorChange?.invoke(m)
                    }
                )
            }
        }

        // 光标读数面板（当光标激活时显示）
        if (cursorPoint != null && cursorMeter != null) {
            CursorReadoutPanel(cursorPoint, specs, baseColor, trialColor, cursorMeter!!, baseLabel, trialLabel)
        }
    }
}

/** 指标规格（供读数面板复用） */
private data class MetricSpec(
    val name: String,
    val unit: String,
    val baseOf: (ProfileJson.ProfilePoint) -> Float,
    val trialOf: (ProfileJson.ProfilePoint) -> Float
)

/** 光标读数面板：显示当前里程下 base/trial 的 4 项读数 */
@Composable
private fun CursorReadoutPanel(
    p: ProfileJson.ProfilePoint,
    specs: List<MetricSpec>,
    baseColor: Color,
    trialColor: Color,
    cursorMeter: Double,
    baseLabel: String = "基准",
    trialLabel: String = "试驾"
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                "光标 @ %.0f m".format(cursorMeter),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            specs.forEach { spec ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(spec.name, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("$baseLabel ${"%.2f".format(spec.baseOf(p))}",
                            style = MaterialTheme.typography.bodySmall, color = baseColor)
                        Text("$trialLabel ${"%.2f".format(spec.trialOf(p))}",
                            style = MaterialTheme.typography.bodySmall, color = trialColor)
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}

/** 图例：色块 + 文字 */
@Composable
private fun LegendRow(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 单个指标的距离折线（base + trial 双曲线）+ 十字光标 */
@Composable
private fun SingleMetricProfile(
    points: List<ProfileJson.ProfilePoint>,
    baseOf: (ProfileJson.ProfilePoint) -> Float,
    trialOf: (ProfileJson.ProfilePoint) -> Float,
    baseColor: Color,
    trialColor: Color,
    axisColor: Color,
    cursorMeter: Double?,
    onCursorDrag: (Double) -> Unit
) {
    val baseVals = points.map { baseOf(it) }
    val trialVals = points.map { trialOf(it) }
    val allVals = baseVals + trialVals
    val minV = allVals.minOrNull() ?: 0f
    val maxV = allVals.maxOrNull() ?: 1f
    val range = maxOf(maxV - minV, 1e-6f)
    val minMeter = points.first().meter
    val maxMeter = points.last().meter
    val meterSpan = maxOf(maxMeter - minMeter, 1e-6)

    // 记录画布实际宽度（像素），供手势坐标反解里程
    var canvasWidthPx by remember { mutableStateOf(0f) }
    // 光标竖线颜色（DrawScope 内不可调 MaterialTheme，预先取出）
    val cursorColor = MaterialTheme.colorScheme.primary

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(100.dp)
            .onSizeChanged { canvasWidthPx = it.width.toFloat() }
            .pointerInput(points, minMeter, meterSpan, canvasWidthPx) {
                val padPx = 8.dp.toPx()
                fun meterAt(xPx: Float): Double {
                    if (canvasWidthPx <= 0f) return minMeter
                    val usable = (canvasWidthPx - 2 * padPx).coerceAtLeast(1f)
                    val ratio = ((xPx - padPx) / usable).coerceIn(0f, 1f)
                    val raw = minMeter + ratio * meterSpan
                    return points.minByOrNull { kotlin.math.abs(it.meter - raw) }?.meter ?: minMeter
                }
                detectTapGestures { offset -> onCursorDrag(meterAt(offset.x)) }
                detectDragGestures(
                    onDragStart = { offset -> onCursorDrag(meterAt(offset.x)) },
                    onDrag = { change, _ ->
                        change.consume()
                        onCursorDrag(meterAt(change.position.x))
                    }
                )
            }
    ) {
        val pad = 8.dp.toPx()
        val w = size.width
        val h = size.height

        fun xOf(meter: Double) = pad + ((meter - minMeter) / meterSpan * (w - 2 * pad)).toFloat()
        fun yOf(v: Float) = h - pad - ((v - minV) / range * (h - 2 * pad)).toFloat()

        // 基线（横轴）
        drawLine(axisColor, Offset(pad, h - pad), Offset(w - pad, h - pad), strokeWidth = 1.dp.toPx())

        // base 曲线
        if (points.size >= 2) {
            val path = Path()
            points.forEachIndexed { i, p ->
                val x = xOf(p.meter); val y = yOf(baseOf(p))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, baseColor, style = Stroke(width = 2.dp.toPx()))
        }
        // trial 曲线
        if (points.size >= 2) {
            val path = Path()
            points.forEachIndexed { i, p ->
                val x = xOf(p.meter); val y = yOf(trialOf(p))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, trialColor, style = Stroke(width = 2.dp.toPx()))
        }

        // 十字光标（竖线 + 两曲线上交点高亮）
        cursorMeter?.let { m ->
            val x = xOf(m)
            drawLine(cursorColor.copy(alpha = 0.5f), Offset(x, pad), Offset(x, h - pad),
                strokeWidth = 1.dp.toPx())
            val bp = points.minByOrNull { kotlin.math.abs(it.meter - m) }
            if (bp != null) {
                drawCircle(baseColor, radius = 4.dp.toPx(), center = Offset(x, yOf(baseOf(bp))))
                drawCircle(trialColor, radius = 4.dp.toPx(), center = Offset(x, yOf(trialOf(bp))))
            }
        }
    }

    // 横轴标注（起止里程）
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("%.0f m".format(minMeter), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("%.0f m".format(maxMeter), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun unitOf(metric: String): String = when (metric) {
    "rms_vertical" -> "m/s²"
    "pp_vertical" -> "m/s²"
    "bandE12" -> "(m/s²)²"
    "bandE1015" -> "(m/s²)²"
    "spl_dba" -> "dB"
    "t4080" -> "s"
    else -> ""
}

private fun dimensionName(d: com.keilz.testdrive.data.Dimension) = when (d) {
    com.keilz.testdrive.data.Dimension.FILTER -> "滤震"
    com.keilz.testdrive.data.Dimension.NVH -> "NVH"
    com.keilz.testdrive.data.Dimension.ACCEL -> "加速"
}

private fun metricName(m: String) = when (m) {
    "rms_vertical" -> "稳态RMS"
    "pp_vertical" -> "冲击峰峰值"
    "bandE12" -> "簧上能量"
    "bandE1015" -> "簧下能量"
    "spl_dba" -> "声压级(相对)"
    "t4080" -> "40→80耗时"
    else -> m
}

/** 轨迹点（相对坐标，米）——航位推算轨迹用 */
data class TrackPoint(val x: Float, val y: Float)

/**
 * 通用轨迹路径图：接受相对坐标点列表，等比缩放到画布。
 * 用于航位推算轨迹（室内无 GPS）和 GPS 轨迹（转相对坐标后）。
 */
@Composable
fun TrackTrajectoryView(
    points: List<TrackPoint>,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF1E88E5),
    height: androidx.compose.ui.unit.Dp = 160.dp
) {
    // 空态：无轨迹点
    if (points.isEmpty()) {
        Box(
            Modifier.fillMaxWidth().height(height),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            Text("无轨迹（室内无 GPS 且未移动）", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    // 空态：所有点重合（位移为 0，手机静止或航位推算未产生位移）
    val minX = points.minOf { it.x }; val maxX = points.maxOf { it.x }
    val minY = points.minOf { it.y }; val maxY = points.maxOf { it.y }
    if (maxX - minX < 1e-3f && maxY - minY < 1e-3f) {
        Box(
            Modifier.fillMaxWidth().height(height),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            Text("无位移（手机未移动，或室内无 GPS）", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Canvas(Modifier.fillMaxWidth().height(height)) {
        if (points.size < 2) return@Canvas
        val spanX = maxOf(maxX - minX, 1e-3f)
        val spanY = maxOf(maxY - minY, 1e-3f)

        val pad = 12.dp.toPx()
        val scale = min((size.width - 2 * pad) / spanX, (size.height - 2 * pad) / spanY)
        val offX = (size.width - spanX * scale) / 2
        val offY = (size.height - spanY * scale) / 2

        fun toXY(p: TrackPoint) = Offset(
            offX + (p.x - minX) * scale,
            offY + (maxY - p.y) * scale // y 轴反转
        )

        val path = Path()
        points.forEachIndexed { i, p ->
            val xy = toXY(p)
            if (i == 0) path.moveTo(xy.x, xy.y) else path.lineTo(xy.x, xy.y)
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx()))

        drawCircle(Color(0xFF43A047), radius = 4.dp.toPx(), center = toXY(points.first()))
        drawCircle(Color(0xFFE53935), radius = 4.dp.toPx(), center = toXY(points.last()))
    }
}

/**
 * 轨迹路径图：把 GPS 轨迹点画成 2D 路径（等距经纬度投影）。
 * 室内无 GPS 时 points 为空，显示提示。
 */
@Composable
fun TrajectoryView(
    points: List<GpsFix>,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF1E88E5)
) {
    Column(modifier = modifier) {
        if (points.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().height(180.dp),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
                Text("无轨迹数据（室内无 GPS，请到室外录制）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }
        Canvas(Modifier.fillMaxWidth().height(180.dp)) {
            if (points.size < 2) return@Canvas
            val lats = points.map { it.lat }
            val lons = points.map { it.lon }
            val minLat = lats.min(); val maxLat = lats.max()
            val minLon = lons.min(); val maxLon = lons.max()
            val latSpan = maxOf(maxLat - minLat, 1e-7)
            val lonSpan = maxOf(maxLon - minLon, 1e-7)

            val pad = 16.dp.toPx()
            val scaleX = (size.width - 2 * pad) / lonSpan
            val scaleY = (size.height - 2 * pad) / latSpan
            val scale = min(scaleX, scaleY)
            val drawW = lonSpan * scale
            val drawH = latSpan * scale
            val offX = (size.width - drawW) / 2
            val offY = (size.height - drawH) / 2

            fun toXY(fix: GpsFix): Offset = Offset(
                (offX + (fix.lon - minLon) * scale).toFloat(),
                (offY + (maxLat - fix.lat) * scale).toFloat()
            )

            val path = Path()
            points.forEachIndexed { i, p ->
                val xy = toXY(p)
                if (i == 0) path.moveTo(xy.x, xy.y) else path.lineTo(xy.x, xy.y)
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx()))

            drawCircle(Color(0xFF43A047), radius = 5.dp.toPx(), center = toXY(points.first()))
            drawCircle(Color(0xFFE53935), radius = 5.dp.toPx(), center = toXY(points.last()))
        }
    }
}

/**
 * 噪声频谱图（1/3 倍频程，base vs trial 叠加）。
 * 横轴为对数频率（20 Hz ~ 20 kHz），纵轴为相对声压级（dB）。
 * 用色带标注汽车 NVH 行业里的"令人不适"频段：
 *   - 20–200 Hz   低频压耳/轰鸣（鼓音+轰鸣）
 *   - 1–4 kHz     中高频啸叫/口哨（人耳最敏感）
 *   - 4–10 kHz    高频异响（squeak/rattle）
 */
@Composable
fun NoiseSpectrumChart(
    bands: List<com.keilz.testdrive.data.NoiseSpectrumJson.Band>,
    modifier: Modifier = Modifier,
    baseLabel: String = "基准",
    trialLabel: String = "试驾"
) {
    val baseColor = baseColor()
    val trialColor = trialColor()
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    // 不适频段色带（低饱和，作背景不抢曲线）
    val band1 = Color(0xFFB39DDB).copy(alpha = 0.10f) // 20-200Hz 紫（压耳/轰鸣）
    val band2 = Color(0xFFEF9A9A).copy(alpha = 0.14f) // 1-4kHz 红（啸叫）
    val band3 = Color(0xFFFFB74D).copy(alpha = 0.12f) // 4-10kHz 橙（异响）

    Column(modifier) {
        // 图例
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LegendSwatch(baseColor, baseLabel)
            LegendSwatch(trialColor, trialLabel)
        }
        Spacer(Modifier.height(4.dp))
        // 读数说明：相对值 + 方向提示（越高越吵），避免把相对 dB 误读成真实分贝
        Text(
            "纵轴为相对声级（手机麦克风无绝对标定，仅用于两车同路段对比）· 越高越吵",
            style = MaterialTheme.typography.labelSmall,
            color = labelColor
        )
        Spacer(Modifier.height(4.dp))
        Canvas(Modifier.fillMaxWidth().height(220.dp)) {
            if (bands.isEmpty()) return@Canvas
            val w = size.width
            val h = size.height
            val padLeft = 40.dp.toPx()
            val padRight = 8.dp.toPx()
            val padTop = 8.dp.toPx()
            val padBottom = 24.dp.toPx()
            val plotW = w - padLeft - padRight
            val plotH = h - padTop - padBottom

            // 频率对数映射：20 Hz -> 0，20 kHz -> 1
            val fMin = 20.0
            val fMax = 20000.0
            val logMin = ln(fMin)
            val logMax = ln(fMax)
            fun xFor(fc: Double): Float =
                padLeft + ((ln(fc) - logMin) / (logMax - logMin)).toFloat() * plotW

            // dB 范围：取数据范围，下限 -120
            val allDb = bands.flatMap { listOf(it.baseDb, it.trialDb) }.filter { it > -119.0 }
            val dbMax = allDb.maxOrNull() ?: -20.0
            val dbMin = -120.0
            fun yFor(db: Double): Float {
                val t = ((db - dbMin) / (dbMax - dbMin)).toFloat().coerceIn(0f, 1f)
                return padTop + (1f - t) * plotH
            }

            // 不适频段色带（先画，作背景）
            fun bandRegion(fLo: Double, fHi: Double, color: Color) {
                val x0 = xFor(fLo)
                val x1 = xFor(fHi)
                drawRect(color, topLeft = Offset(x0, padTop), size = androidx.compose.ui.geometry.Size(x1 - x0, plotH))
            }
            bandRegion(20.0, 200.0, band1)
            bandRegion(1000.0, 4000.0, band2)
            bandRegion(4000.0, 10000.0, band3)

            // 网格横线（每 20 dB）
            var gdb = -120.0
            while (gdb <= dbMax) {
                val gy = yFor(gdb)
                drawLine(gridColor.copy(alpha = 0.3f),
                    Offset(padLeft, gy), Offset(padLeft + plotW, gy), strokeWidth = 1.dp.toPx())
                gdb += 20.0
            }

            // 网格竖线（1/3 倍频程刻度：100/1k/10k 主刻度）
            listOf(100.0, 1000.0, 10000.0).forEach { f ->
                val gx = xFor(f)
                drawLine(gridColor.copy(alpha = 0.3f),
                    Offset(gx, padTop), Offset(gx, padTop + plotH), strokeWidth = 1.dp.toPx())
            }

            // 频带宽度（1/3 倍频程相邻中心频率间距）
            val bandWidth = if (bands.size >= 2)
                (xFor(bands[1].fc) - xFor(bands[0].fc)) * 0.7f
            else 6.dp.toPx()

            // base 与 trial 棒状频谱（成对，并排）
            val barW = bandWidth / 2f * 0.85f
            bands.forEach { b ->
                val cx = xFor(b.fc)
                // base 左半，trial 右半
                if (b.baseDb > -119.0) {
                    drawRect(baseColor, topLeft = Offset(cx - barW, yFor(b.baseDb)),
                        size = androidx.compose.ui.geometry.Size(barW, padTop + plotH - yFor(b.baseDb)))
                }
                if (b.trialDb > -119.0) {
                    drawRect(trialColor, topLeft = Offset(cx, yFor(b.trialDb)),
                        size = androidx.compose.ui.geometry.Size(barW, padTop + plotH - yFor(b.trialDb)))
                }
            }
        }
        // 底部频率刻度（对数轴主刻度）
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 40.dp, end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("100 Hz", style = MaterialTheme.typography.labelSmall, color = labelColor)
            Text("1 kHz", style = MaterialTheme.typography.labelSmall, color = labelColor)
            Text("10 kHz", style = MaterialTheme.typography.labelSmall, color = labelColor)
        }
        // 不适频段说明
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("低频压耳/轰鸣 20–200Hz", style = MaterialTheme.typography.labelSmall, color = labelColor)
            Text("·", style = MaterialTheme.typography.labelSmall, color = labelColor)
            Text("啸叫 1–4kHz", style = MaterialTheme.typography.labelSmall, color = labelColor)
            Text("·", style = MaterialTheme.typography.labelSmall, color = labelColor)
            Text("异响 4–10kHz", style = MaterialTheme.typography.labelSmall, color = labelColor)
        }
    }
}

@Composable
private fun LegendSwatch(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(10.dp)
                .background(color, androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
        )
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
