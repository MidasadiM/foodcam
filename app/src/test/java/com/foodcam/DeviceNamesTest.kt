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
}
