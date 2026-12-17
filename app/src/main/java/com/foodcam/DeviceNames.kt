package com.foodcam

import android.os.Build

/**
 * 机型展示名解析。
 *
 * 很多国行 ROM 的 `Build.MODEL` 是入网型号/内部型号（例如 PEAM00），不是设置页里的发售名。
 * 各厂商把市场名放在独立系统属性里：
 * - 小米/Redmi：`ro.product.marketname`（小米官方适配文档给出）
 * - OPPO/一加/realme（OPlus/ColorOS）：`ro.vendor.oplus.market.name`
 * - 旧 OPPO：`ro.oppo.market.name`
 *
 * 这里只读取系统已经提供的字符串，不维护几百条入网型号映射；读不到就诚实回退 [Build.MODEL]。
 */
object DeviceNames {

    private val MARKET_PROPERTIES = listOf(
        "ro.product.marketname",
        "ro.vendor.oplus.market.name",
        "ro.oplus.market.name",
        "ro.oppo.market.name",
        "ro.vendor.oppo.market.name"
    )

    /** 供 EXIF 写入和关于页使用的当前机型名。 */
    fun currentModel(): String =
        resolveModel(Build.MODEL, readMarketName()).ifBlank { Build.UNKNOWN }

    /** 纯选择逻辑，方便 JVM 单测：市场名非空时优先，否则用系统 MODEL。 */
    fun resolveModel(rawModel: String?, marketName: String?): String {
        val market = clean(marketName)
        if (market != null) return market
        return clean(rawModel).orEmpty()
    }

    internal fun pickMarketValue(reader: (String) -> String?): String? {
        for (key in MARKET_PROPERTIES) {
            val value = clean(runCatching { reader(key) }.getOrNull())
            if (value != null) return value
        }
        return null
    }

    private fun readMarketName(): String? = pickMarketValue(::readSystemProperty)

    private fun readSystemProperty(key: String): String? {
        readViaReflection(key)?.let { return it }
        return readViaGetprop(key)
    }

    /**
     * 小米官方文档示例走隐藏类 `android.os.SystemProperties`。
     * 部分系统版本会限制隐藏 API，因此失败后再用 getprop 命令兜底。
     */
    private fun readViaReflection(key: String): String? = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val method = clazz.getMethod("get", String::class.java, String::class.java)
        method.invoke(null, key, "") as? String
    }.getOrNull()

    private fun readViaGetprop(key: String): String? = runCatching {
        val process = ProcessBuilder("getprop", key)
            .redirectErrorStream(true)
            .start()
        try {
            process.inputStream.bufferedReader().use { it.readText() }
                .trim()
                .takeIf { it.isNotBlank() }
        } finally {
            process.waitFor()
        }
    }.getOrNull()

    private fun clean(value: String?): String? =
        value?.trim()?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
}
