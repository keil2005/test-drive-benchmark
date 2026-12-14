package com.keilz.testdrive.data

/**
 * 噪声频谱（1/3 倍频程，base 与 trial 成对）。
 * JSON 格式：
 * {"bands":[{"fc":20.0,"baseDb":-45.2,"trialDb":-47.1}, ...]}
 * fc 为 1/3 倍频程中心频率（Hz），baseDb/trialDb 为相对声压级（dB）。
 */
object NoiseSpectrumJson {

    data class Band(
        val fc: Double,       // 中心频率 Hz
        val baseDb: Double,   // 基准车 dB
        val trialDb: Double   // 试驾车 dB
    )

    fun serialize(bands: List<Band>): String {
        val sb = StringBuilder("{\"bands\":[")
        bands.forEachIndexed { i, b ->
            if (i > 0) sb.append(",")
            sb.append("{\"fc\":${b.fc},\"baseDb\":${b.baseDb},\"trialDb\":${b.trialDb}}")
        }
        sb.append("]}")
        return sb.toString()
    }

    fun parse(json: String): List<Band> {
        val out = mutableListOf<Band>()
        if (json.isBlank()) return out
        val start = json.indexOf('[')
        val end = json.lastIndexOf(']')
        if (start < 0 || end <= start) return out
        val inner = json.substring(start + 1, end).trim()
        if (inner.isBlank()) return out
        for (item in inner.split("},{")) {
            val obj = item.removePrefix("{").removeSuffix("}")
            val fields = parseFields(obj)
            val fc = fields["fc"]?.toDoubleOrNull() ?: continue
            out.add(Band(
                fc = fc,
                baseDb = fields["baseDb"]?.toDoubleOrNull() ?: -120.0,
                trialDb = fields["trialDb"]?.toDoubleOrNull() ?: -120.0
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
