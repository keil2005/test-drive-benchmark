package com.keilz.testdrive.data

/**
 * 沿距离分窗特征序列（"数据沿路段分布"）。
 * 匹配路段按固定距离（50m）切成窗口，每窗算 base/trial 各 4 项核心特征，
 * 横轴为里程（米），纵轴为特征值，用于观察数据在路段上的分布。
 *
 * JSON 格式：
 * [{"m":25.0,"baseRms":0.5,"trialRms":0.4,"basePp":1.2,"trialPp":1.0,
 *   "baseE12":0.01,"trialE12":0.02,"baseE1015":0.03,"trialE1015":0.02}, ...]
 */
object ProfileJson {

    /** 一个里程窗口的特征（base 与 trial 成对） */
    data class ProfilePoint(
        val meter: Double,      // 窗口中心里程（米）
        val baseRms: Float,
        val trialRms: Float,
        val basePp: Float,
        val trialPp: Float,
        val baseE12: Float,
        val trialE12: Float,
        val baseE1015: Float,
        val trialE1015: Float
    )

    fun serialize(points: List<ProfilePoint>): String {
        val sb = StringBuilder("[")
        points.forEachIndexed { i, p ->
            if (i > 0) sb.append(",")
            sb.append("{\"m\":${p.meter},")
            sb.append("\"baseRms\":${p.baseRms},\"trialRms\":${p.trialRms},")
            sb.append("\"basePp\":${p.basePp},\"trialPp\":${p.trialPp},")
            sb.append("\"baseE12\":${p.baseE12},\"trialE12\":${p.trialE12},")
            sb.append("\"baseE1015\":${p.baseE1015},\"trialE1015\":${p.trialE1015}}")
        }
        sb.append("]")
        return sb.toString()
    }

    fun parse(json: String): List<ProfilePoint> {
        val out = mutableListOf<ProfilePoint>()
        if (json.isBlank()) return out
        val trimmed = json.trim().removePrefix("[").removeSuffix("]")
        if (trimmed.isBlank()) return out
        for (item in trimmed.split("},{")) {
            val obj = item.removePrefix("{").removeSuffix("}")
            val fields = parseFields(obj)
            val meter = fields["m"]?.toDoubleOrNull() ?: continue
            out.add(ProfilePoint(
                meter = meter,
                baseRms = fields["baseRms"]?.toFloatOrNull() ?: 0f,
                trialRms = fields["trialRms"]?.toFloatOrNull() ?: 0f,
                basePp = fields["basePp"]?.toFloatOrNull() ?: 0f,
                trialPp = fields["trialPp"]?.toFloatOrNull() ?: 0f,
                baseE12 = fields["baseE12"]?.toFloatOrNull() ?: 0f,
                trialE12 = fields["trialE12"]?.toFloatOrNull() ?: 0f,
                baseE1015 = fields["baseE1015"]?.toFloatOrNull() ?: 0f,
                trialE1015 = fields["trialE1015"]?.toFloatOrNull() ?: 0f
            ))
        }
        return out
    }

    private fun parseFields(obj: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (kv in obj.split(",")) {
            val idx = kv.indexOf(':')
            if (idx < 0) continue
            val key = kv.substring(0, idx).trim().trim('"')
            var value = kv.substring(idx + 1).trim()
            if (value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length - 1)
            }
            map[key] = value
        }
        return map
    }
}
