package tw.pat.carrottw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import tw.pat.carrottw.bridge.GoogleMapsParser

class GoogleMapsParserTest {
    @Test
    fun extract_prefersExactPinned3d4dOverViewportAtCoords() {
        val raw = "台北101\nhttps://maps.app.goo.gl/fake"
        val resolved = "https://www.google.com/maps/place/Taipei+101/@25.0300000,121.5600000,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d25.033964!4d121.564468"
        val parsed = GoogleMapsParser.extractFromTextAndUrl(raw, resolved, null)
        assertNotNull(parsed)
        assertEquals(25.033964, parsed!!.latitude, 1e-6)
        assertEquals(121.564468, parsed.longitude, 1e-6)
        assertEquals("台北101", parsed.placeName)
    }

    @Test
    fun extract_handlesGeoUri() {
        val parsed = GoogleMapsParser.extractFromTextAndUrl("geo:24.147736,120.673648?q=24.147736,120.673648(台中車站)", null, null)
        assertNotNull(parsed)
        assertEquals(24.147736, parsed!!.latitude, 1e-6)
        assertEquals(120.673648, parsed.longitude, 1e-6)
    }

    @Test
    fun extract_handlesRawCoordinatesAndPlacePathFallback() {
        val url = "https://www.google.com/maps/place/%E6%A1%83%E5%9C%92%E5%9C%8B%E9%9A%9B%E6%A9%9F%E5%A0%B4/@25.0797,121.2342,15z"
        val parsed = GoogleMapsParser.extractFromTextAndUrl(url, url, null)
        assertNotNull(parsed)
        assertEquals(25.0797, parsed!!.latitude, 1e-4)
        assertEquals(121.2342, parsed.longitude, 1e-4)
        assertEquals("桃園國際機場", parsed.placeName)
    }

    @Test
    fun extract_rejectsOutOfRangeOrZeroCoords() {
        assertNull(GoogleMapsParser.extractFromTextAndUrl("99.1234, 121.5000", null, null))
        assertNull(GoogleMapsParser.extractFromTextAndUrl("沒有座標的文字", null, null))
    }
}
