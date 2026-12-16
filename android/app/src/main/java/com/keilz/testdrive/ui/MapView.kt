package com.keilz.testdrive.ui

import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.keilz.testdrive.data.GpsFix
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File

/**
 * OSM 在线瓦片地图 + 轨迹叠加（osmdroid）。
 * 仅在有 GPS 经纬度轨迹时使用；室内 DR 轨迹无经纬度，无法上地图。
 */
@Composable
fun MapTrajectoryView(
    fixes: List<GpsFix>,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF1E88E5),
    height: androidx.compose.ui.unit.Dp = 220.dp
) {
    val context = LocalContext.current

    // 初始化 osmdroid（必须在首次 MapView 前设置 userAgent）
    val initialized = remember {
        try {
            Configuration.getInstance().load(
                context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
            Configuration.getInstance().userAgentValue = context.packageName
            true
        } catch (_: Exception) { false }
    }

    if (fixes.isEmpty()) {
        Box(
            Modifier.fillMaxWidth().height(height),
            contentAlignment = Alignment.Center
        ) {
            Text("无 GPS 轨迹（室内无定位，无法加载地图）",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    if (!initialized) {
        Box(
            Modifier.fillMaxWidth().height(height),
            contentAlignment = Alignment.Center
        ) {
            Text("地图初始化失败", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    // 过滤有效经纬度（GPS 偶发 0,0）
    val valid = fixes.filter { it.lat != 0.0 || it.lon != 0.0 }
    if (valid.size < 2) {
        Box(
            Modifier.fillMaxWidth().height(height),
            contentAlignment = Alignment.Center
        ) {
            Text("GPS 定位点不足，无法绘制地图轨迹",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    val geoPoints = remember(valid) { valid.map { GeoPoint(it.lat, it.lon) } }

    AndroidView(
        modifier = modifier.fillMaxWidth().height(height),
        factory = { ctx ->
            MapView(ctx).apply {
                setTileSource(TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)
                controller.setZoom(16.0)
                controller.setCenter(geoPoints.first())

                // 轨迹折线
                val line = Polyline().apply {
                    setPoints(geoPoints)
                    setColor(color.toAndroidColor())
                    setWidth(8f)
                }
                overlays.add(line)

                // 起点 / 终点标记
                overlays.add(Marker(this).apply {
                    position = geoPoints.first()
                    setDefaultIcon()
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    title = "起点"
                })
                overlays.add(Marker(this).apply {
                    position = geoPoints.last()
                    setDefaultIcon()
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    title = "终点"
                })

                // 缩放适配整条轨迹
                post {
                    val box = boundingBoxOf(geoPoints)
                    zoomToBoundingBox(box, true, 64)
                }
            }
        },
        update = { map ->
            // 复用地图实例，仅更新轨迹
            map.overlays.removeAll { it is Polyline }
            val line = Polyline().apply {
                setPoints(geoPoints)
                setColor(color.toAndroidColor())
                setWidth(8f)
            }
            map.overlays.add(line)
            map.invalidate()
        }
    )
}

private fun Color.toAndroidColor(): Int =
    AndroidColor.argb((alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/**
 * 单地图双路径叠加：基准（蓝）+ 试驾（红）绘制在同一张地图上，用于路段比对。
 * 两条路径的包围盒合并后统一缩放，可直接看到两车空间重叠/偏离。
 */
@Composable
fun MapTrajectoryViewDual(
    baseFixes: List<GpsFix>,
    trialFixes: List<GpsFix>,
    modifier: Modifier = Modifier,
    baseColor: Color = Color(0xFF1E88E5),
    trialColor: Color = Color(0xFFE53935),
    baseLabel: String = "基准",
    trialLabel: String = "试驾",
    cursorPoint: GeoPoint? = null,
    height: androidx.compose.ui.unit.Dp = 220.dp
) {
    val context = LocalContext.current
    val initialized = remember {
        try {
            Configuration.getInstance().load(
                context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
            Configuration.getInstance().userAgentValue = context.packageName
            true
        } catch (_: Exception) { false }
    }

    val validBase = baseFixes.filter { it.lat != 0.0 || it.lon != 0.0 }
    val validTrial = trialFixes.filter { it.lat != 0.0 || it.lon != 0.0 }
    val total = validBase.size + validTrial.size

    if (total < 2) {
        Box(
            Modifier.fillMaxWidth().height(height),
            contentAlignment = Alignment.Center
        ) {
            Text("GPS 定位点不足，无法绘制地图轨迹",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    if (!initialized) {
        Box(
            Modifier.fillMaxWidth().height(height),
            contentAlignment = Alignment.Center
        ) {
            Text("地图初始化失败", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    val basePts = remember(validBase) { validBase.map { GeoPoint(it.lat, it.lon) } }
    val trialPts = remember(validTrial) { validTrial.map { GeoPoint(it.lat, it.lon) } }
    val allPts = remember(basePts, trialPts) { basePts + trialPts }
    val center = remember(allPts) { allPts.firstOrNull() ?: GeoPoint(0.0, 0.0) }

    AndroidView(
        modifier = modifier.fillMaxWidth().height(height),
        factory = { ctx ->
            MapView(ctx).apply {
                setTileSource(TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)
                controller.setZoom(16.0)
                controller.setCenter(center)

                if (basePts.size >= 2) {
                    overlays.add(Polyline().apply {
                        setPoints(basePts); setColor(baseColor.toAndroidColor()); setWidth(8f)
                    })
                    overlays.add(Marker(this).apply {
                        position = basePts.first(); setDefaultIcon()
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); title = "$baseLabel 起点"
                    })
                }
                if (trialPts.size >= 2) {
                    overlays.add(Polyline().apply {
                        setPoints(trialPts); setColor(trialColor.toAndroidColor()); setWidth(8f)
                    })
                    overlays.add(Marker(this).apply {
                        position = trialPts.first(); setDefaultIcon()
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); title = "$trialLabel 起点"
                    })
                }
                // 光标位置点（若已有）
                cursorPoint?.let { cp ->
                    overlays.add(Marker(this).apply {
                        position = cp; setDefaultIcon()
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); title = CURSOR_TITLE
                    })
                }

                post {
                    val box = boundingBoxOf(allPts)
                    zoomToBoundingBox(box, true, 64)
                }
            }
        },
        update = { map ->
            map.overlays.removeAll { it is Polyline }
            if (basePts.size >= 2) {
                map.overlays.add(Polyline().apply {
                    setPoints(basePts); setColor(baseColor.toAndroidColor()); setWidth(8f)
                })
            }
            if (trialPts.size >= 2) {
                map.overlays.add(Polyline().apply {
                    setPoints(trialPts); setColor(trialColor.toAndroidColor()); setWidth(8f)
                })
            }
            // 光标位置点（按里程插值的经纬度），高亮显示
            map.overlays.removeAll { it is Marker && it.title == CURSOR_TITLE }
            cursorPoint?.let { cp ->
                map.overlays.add(Marker(map).apply {
                    position = cp
                    setDefaultIcon()
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    title = CURSOR_TITLE
                })
            }
            map.invalidate()
        }
    )
}

private const val CURSOR_TITLE = "光标位置"

/** 计算 GPS 轨迹的包围盒（用于地图缩放适配） */
private fun boundingBoxOf(points: List<GeoPoint>): org.osmdroid.util.BoundingBox {
    var minLat = points[0].latitude; var maxLat = points[0].latitude
    var minLon = points[0].longitude; var maxLon = points[0].longitude
    for (p in points) {
        if (p.latitude < minLat) minLat = p.latitude
        if (p.latitude > maxLat) maxLat = p.latitude
        if (p.longitude < minLon) minLon = p.longitude
        if (p.longitude > maxLon) maxLon = p.longitude
    }
    return org.osmdroid.util.BoundingBox(maxLat, maxLon, minLat, minLon)
}

/**
 * 计算 GPS 轨迹总里程（米）：相邻点 haversine 累加。
 */
fun gpsDistanceMeters(fixes: List<GpsFix>): Double {
    val valid = fixes.filter { it.lat != 0.0 || it.lon != 0.0 }
    if (valid.size < 2) return 0.0
    var total = 0.0
    for (i in 1 until valid.size) {
        total += haversine(valid[i - 1].lat, valid[i - 1].lon, valid[i].lat, valid[i].lon)
    }
    return total
}

/**
 * 按累计里程在轨迹上插值出经纬度（用于把"光标里程"映射到地图位置点）。
 * 返回 null 表示轨迹点不足；里程超过轨迹总长时吸附到终点。
 */
fun interpolateGeoAtMeter(fixes: List<GpsFix>, meter: Double): GeoPoint? {
    val valid = fixes.filter { it.lat != 0.0 || it.lon != 0.0 }
    if (valid.size < 2) return null
    var cum = 0.0
    for (i in 1 until valid.size) {
        val segLen = haversine(valid[i - 1].lat, valid[i - 1].lon, valid[i].lat, valid[i].lon)
        if (meter <= cum + segLen) {
            val t = if (segLen <= 0.0) 0.0 else ((meter - cum) / segLen).coerceIn(0.0, 1.0)
            val lat = valid[i - 1].lat + (valid[i].lat - valid[i - 1].lat) * t
            val lon = valid[i - 1].lon + (valid[i].lon - valid[i - 1].lon) * t
            return GeoPoint(lat, lon)
        }
        cum += segLen
    }
    return GeoPoint(valid.last().lat, valid.last().lon)
}

private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371000.0 // 地球半径（米）
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
        Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
        Math.sin(dLon / 2) * Math.sin(dLon / 2)
    return 2 * r * Math.asin(Math.sqrt(a))
}

/**
 * 计算 DR 轨迹总里程（米）：相邻点欧氏距离累加（相对坐标，单位米）。
 */
fun trackDistanceMeters(points: List<TrackPoint>): Double {
    if (points.size < 2) return 0.0
    var total = 0.0
    for (i in 1 until points.size) {
        val dx = (points[i].x - points[i - 1].x).toDouble()
        val dy = (points[i].y - points[i - 1].y).toDouble()
        total += Math.sqrt(dx * dx + dy * dy)
    }
    return total
}

/** 读取 GPS fix 列表（供地图渲染 + 里程计算） */
fun readGpsFixes(gpsFile: String): List<GpsFix> {
    return try {
        com.keilz.testdrive.pipeline.GpsReader.read(File(gpsFile))
    } catch (_: Exception) { emptyList() }
}
