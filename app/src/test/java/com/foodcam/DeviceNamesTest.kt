package com.foodcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceNamesTest {

    @Test
    fun marketNameWinsOverCertificationModel() {
        assertEquals(
            "OPPO Reno4 SE 5G",
            DeviceNames.resolveModel("PEAM00", "OPPO Reno4 SE 5G")
        )
    }

    @Test
    fun blankMarketNameFallsBackToBuildModel() {
        assertEquals(
            "CPH2451",
            DeviceNames.resolveModel("CPH2451", "  ")
        )
    }

    @Test
    fun unknownMarketNameFallsBackToBuildModel() {
        assertEquals(
            "HD1910",
            DeviceNames.resolveModel("HD1910", "unknown")
        )
    }

    @Test
    fun picksXiaomiMarketPropertyFirst() {
        val values = mapOf(
            "ro.product.marketname" to "Xiaomi 14",
            "ro.vendor.oplus.market.name" to "Should not win"
        )
        assertEquals(
            "Xiaomi 14",
            DeviceNames.pickMarketValue { values[it] }
        )
    }

    @Test
    fun picksOplusMarketPropertyWhenXiaomiPropertyMissing() {
        val values = mapOf(
            "ro.vendor.oplus.market.name" to "OnePlus 11"
        )
        assertEquals(
            "OnePlus 11",
            DeviceNames.pickMarketValue { values[it] }
        )
    }

    @Test
    fun skipsBlankPropertiesAndUsesLegacyOppoProperty() {
        val values = mapOf(
            "ro.product.marketname" to "",
            "ro.vendor.oplus.market.name" to "   ",
            "ro.oplus.market.name" to null,
            "ro.oppo.market.name" to "OPPO Find N"
        )
        assertEquals(
            "OPPO Find N",
            DeviceNames.pickMarketValue { values[it] }
        )
    }

    @Test
    fun noMarketPropertyReturnsNull() {
        assertNull(DeviceNames.pickMarketValue { null })
    }

    @Test
    fun stripsSatelliteVariantSuffix() {
        assertEquals(
            "OPPO Find X8 Ultra",
            DeviceNames.resolveModel("PKU110", "OPPO Find X8 Ultra 卫星通信版")
        )
    }

    @Test
    fun keepsPlainModelWithoutSuffix() {
        assertEquals(
            "OPPO Find X8 Ultra",
            DeviceNames.stripVariantSuffix("OPPO Find X8 Ultra")
        )
    }

    @Test
    fun suffixAloneIsKeptInsteadOfBecomingEmpty() {
        assertEquals("卫星通信版", DeviceNames.stripVariantSuffix("卫星通信版"))
    }

    @Test
    fun chineseBrandBecomesLatinName() {
        // 一加国行市场名是「一加 13」，直接写进 EXIF 会变成「?? 13」
        assertEquals("OnePlus 13", DeviceNames.asciiModel("一加 13"))
        assertEquals("OnePlus 13", DeviceNames.asciiModel("一加13"))
        assertEquals("Xiaomi 15 Pro", DeviceNames.asciiModel("小米15 Pro"))
        assertEquals("HUAWEI Mate 60 Pro", DeviceNames.asciiModel("华为 Mate 60 Pro"))
    }

    @Test
    fun chineseColorWordingIsDropped() {
        assertEquals("OnePlus 13", DeviceNames.asciiModel("一加 13 绿野仙踪"))
    }

    @Test
    fun latinModelStaysUntouched() {
        assertEquals("OPPO Find X8 Ultra", DeviceNames.asciiModel("OPPO Find X8 Ultra"))
    }
}
