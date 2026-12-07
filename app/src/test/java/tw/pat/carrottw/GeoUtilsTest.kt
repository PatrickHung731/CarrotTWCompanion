package tw.pat.carrottw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.pat.carrottw.geo.GeoUtils
import tw.pat.carrottw.geo.TaiwanCityResolver

class GeoUtilsTest {
    @Test
    fun parseWktPoint_swapsLonLatCorrectly() {
        val parsed = GeoUtils.parseWktPosition("POINT(121.447396 25.071493)")
        assertNotNull(parsed)
        assertEquals(25.071493, parsed!!.first, 1e-6)
        assertEquals(121.447396, parsed.second, 1e-6)
    }

    @Test
    fun parseWktLinestring_usesFirstCoordinatePair() {
        val parsed = GeoUtils.parseWktPosition("LINESTRING(121.5637 25.0375, 121.5700 25.0400)")
        assertNotNull(parsed)
        assertEquals(25.0375, parsed!!.first, 1e-6)
        assertEquals(121.5637, parsed.second, 1e-6)
    }

    @Test
    fun parseWktInvalid_returnsNull() {
        assertNull(GeoUtils.parseWktPosition("POINT(999.0 25.0)"))
        assertNull(GeoUtils.parseWktPosition(""))
        assertNull(GeoUtils.parseWktPosition(null))
    }

    @Test
    fun haversineMeters_taipeiToTaoyuanReasonable() {
        val dist = GeoUtils.haversineMeters(25.0375, 121.5637, 24.9936, 121.3010)
        assertTrue("Expected ~26.9km, got $dist", dist in 24_000.0..30_000.0)
    }

    @Test
    fun isAheadOrNearby_respectsForwardConeWhenMovingFast() {
        // User at Taipei 101 heading North (0 deg) at 80 km/h
        val userLat = 25.0339
        val userLon = 121.5644
        // Event 2km North -> should include
        assertTrue(GeoUtils.isAheadOrNearby(userLat, userLon, 0f, 80f, 25.0520, 121.5644, 5000.0))
        // Event 2km South (behind) -> should exclude
        assertFalse(GeoUtils.isAheadOrNearby(userLat, userLon, 0f, 80f, 25.0150, 121.5644, 5000.0))
        // Event 250m South (immediate proximity <= 400m) -> should include
        assertTrue(GeoUtils.isAheadOrNearby(userLat, userLon, 0f, 80f, 25.0317, 121.5644, 5000.0))
        // Stationary (5 km/h) -> includes all within radius
        assertTrue(GeoUtils.isAheadOrNearby(userLat, userLon, 0f, 5f, 25.0150, 121.5644, 5000.0))
    }

    @Test
    fun taiwanCityResolver_resolvesUrbanAndCountyCodes() {
        assertEquals("Taipei", TaiwanCityResolver.resolve(25.0375, 121.5637).code)
        assertEquals("NewTaipei", TaiwanCityResolver.resolve(25.0123, 121.4450).code)
        assertEquals("Taichung", TaiwanCityResolver.resolve(24.1477, 120.6736).code)
        assertEquals("Kaohsiung", TaiwanCityResolver.resolve(22.6273, 120.3014).code)
    }

    @Test
    fun isDirectionCompatible_filtersOppositeDirectionButKeepsSameOrUnknown() {
        // Heading North (0 deg) at 100 km/h
        assertTrue(GeoUtils.isDirectionCompatible(0f, 100f, "北向", "國道1號北上事故"))
        assertFalse(GeoUtils.isDirectionCompatible(0f, 100f, "南向", "國道1號南下事故"))
        // Heading South (180 deg) at 90 km/h
        assertTrue(GeoUtils.isDirectionCompatible(180f, 90f, "南下"))
        assertFalse(GeoUtils.isDirectionCompatible(180f, 90f, "北上"))
        // Bidirectional or unknown direction must fail-open (retain)
        assertTrue(GeoUtils.isDirectionCompatible(0f, 100f, "雙向", "雙向施工"))
        assertTrue(GeoUtils.isDirectionCompatible(0f, 100f, "", "散落物阻礙車道"))
        // Stationary / slow -> retain all
        assertTrue(GeoUtils.isDirectionCompatible(0f, 5f, "南向"))
        // CMS ID suffix fallback
        assertFalse(GeoUtils.isDirectionCompatible(0f, 90f, "", "事故回堵", "CMS-CMS-N1-S-12.500-M"))
        assertTrue(GeoUtils.isDirectionCompatible(0f, 90f, "", "事故回堵", "CMS-CMS-N1-N-12.500-M"))
    }
}
