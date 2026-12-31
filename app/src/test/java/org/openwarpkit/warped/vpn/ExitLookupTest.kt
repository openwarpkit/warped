package org.openwarpkit.warped.vpn

import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.ExitLocation

class ExitLookupTest {
    @Test
    fun onlyConfirmedExitAddressesAreShown() {
        val ip = "ip=203.0.113.4"
        val good = "$ip\r\nloc=SE\r\nwarp=on\r\n"
        assertEquals(ExitLocation.Known("203.0.113.4", "SE"), parseExitTrace(good))
        assertEquals(
            ExitLocation.Known("2001:db8::3", "LV"),
            parseExitTrace("warp=plus\nip=2001:db8::3\nloc=LV"),
        )
        assertFalse(parseExitTrace(good).toString().contains("203.0.113.4"))
        for (bad in
            listOf(
                ip,
                "$ip\nwarp=off",
                "$good$ip",
                "${good}warp=off",
                "warp=on\nip=999.1.1.1",
                "warp=on\nip=example.org",
                "warp=on\nip=::%2",
                good + "x".repeat(4100),
            )) {
            assertNull(parseExitTrace(bad))
        }
    }

    @Test
    fun exitMetadataCanBeShownWithoutAnIp() {
        assertEquals(
            ExitLocation.Known("", "DE", "FRA"),
            parseExitTrace("warp=on\nloc=DE\ncolo=FRA"),
        )
        assertEquals(ExitLocation.Known("", null, "DME"), parseExitTrace("warp=plus\ncolo=DME"))
        assertEquals(ExitLocation.Known("", "SE"), parseExitTrace("warp=on\nloc=SE"))
        assertNull(parseExitTrace("warp=on\ncolo=XYZ123"))
        assertNull(parseExitTrace("warp=off\nloc=SE\ncolo=ARN"))
    }

    @Test
    fun unknownCountryNeverBecomesAnAssetPath() {
        for (loc in listOf("", "ZZ", "T1", "GB/../../", "SE\nloc=TR", "SE.svg")) {
            assertEquals(
                ExitLocation.Known("203.0.113.45", null),
                parseExitTrace("warp=on\nip=203.0.113.45\nloc=$loc"),
            )
        }
    }
}
