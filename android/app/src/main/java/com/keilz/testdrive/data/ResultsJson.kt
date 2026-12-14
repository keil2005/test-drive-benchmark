package com.keilz.testdrive.data

/**
 * 对比结果 JSON 序列化/反序列化。
 * 与 ProcessingWorker.serializeResults 手写格式对称，避免引入 Gson。
 * 格式：[{"dimension":"FILTER","metric":"rms_vertical","base":..,"trial":..,
 *          "delta":..,"sigma":..,"significant":true,"better":true}, ...]
 */
object ResultsJson {

    fun serialize(results: List<ComparisonResult>): String {
        val sb = StringBuilder("[")
        results.forEachIndexed { i, r ->
            if (i > 0) sb.append(",")
            sb.append("{\"dimension\":\"${r.dimension}\",\"metric\":\"${r.metric}\",")
            sb.append("\"base\":${r.base},\"trial\":${r.trial},\"delta\":${r.delta},")
            sb.append("\"sigma\":${r.sigma},\"significant\":${r.significant},")
            sb.append("\"better\":${r.better}}")
        }
        sb.append("]")
        return sb.toString()
    }

    fun parse(json: String): List<ComparisonResult> {
        val results = mutableListOf<ComparisonResult>()
        if (json.isBlank()) return results
        // 逐对象切分：按 "},{" 分割
        val trimmed = json.trim().removePrefix("[").removeSuffix("]")
        if (trimmed.isBlank()) return results
        val items = trimmed.split("},{")
        for (item in items) {
            val obj = item.removePrefix("{").removeSuffix("}")
            val fields = parseFields(obj)
            val metric = fields["metric"] ?: continue
            val dimension = dimensionOf(fields["dimension"])
            val base = fields["base"]?.toFloatOrNull() ?: continue
            val trial = fields["trial"]?.toFloatOrNull() ?: continue
            val delta = fields["delta"]?.toFloatOrNull() ?: continue
            val sigma = fields["sigma"]?.toFloatOrNull() ?: continue
            val significant = fields["significant"] ?: continue
            results.add(ComparisonResult(
                dimension = dimension,
                metric = metric,
                base = base,
                trial = trial,
                delta = delta,
                sigma = sigma,
                significant = significant == "true",
                better = when (fields["better"]) {
                    "true" -> true
                    "false" -> false
                    else -> null
                }
            ))
        }
        return results
    }

    /** 解析一个对象内的 "key":"value" 或 "key":value 对 */
    private fun parseFields(obj: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        // 按逗号切，但 value 里没有嵌套逗号（本格式保证），可安全 split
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

    private fun dimensionOf(s: String?): Dimension = when (s) {
        "NVH" -> Dimension.NVH
        "ACCEL" -> Dimension.ACCEL
        else -> Dimension.FILTER
    }
}
