package tw.pat.carrottw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.pat.carrottw.cwa.CwaClient
import tw.pat.carrottw.model.AlertSeverity

class CwaParserTest {
    private val sampleW0033 = """
        {
          "success": "true",
          "records": {
            "location": [
              {
                "locationName": "新竹縣",
                "geocode": 10004.0,
                "hazardConditions": { "hazards": [] }
              },
              {
                "locationName": "新北市",
                "geocode": 65.0,
                "hazardConditions": {
                  "hazards": [
                    {
                      "info": {
                        "language": "zh-TW",
                        "phenomena": "大雨",
                        "significance": "特報"
                      },
                      "validTime": {
                        "startTime": "2026-12-07 21:15:00",
                        "endTime": "2026-12-08 07:00:00"
                      }
                    }
                  ]
                }
              },
              {
                "locationName": "臺北市",
                "geocode": 63.0,
                "hazardConditions": {
                  "hazards": [
                    {
                      "info": {
                        "language": "zh-TW",
                        "phenomena": "濃霧",
                        "significance": "特報"
                      },
                      "validTime": {
                        "startTime": "2026-12-07 22:00:00",
                        "endTime": "2026-12-08 06:00:00"
                      }
                    }
                  ]
                }
              }
            ]
          }
        }
    """.trimIndent()

    @Test
    fun parseCountyHazardsJson_parsesMatchingCountyAndNormalizesTaiVariant() {
        val nwt = CwaClient.parseCountyHazardsJson(sampleW0033, "新北市", 25.0123, 121.4657)
        assertEquals(1, nwt.size)
        assertEquals("新北市 大雨特報", nwt.first().title)
        assertEquals(AlertSeverity.WARNING, nwt.first().severity)
        assertTrue(nwt.first().id.startsWith("CWA-新北市-大雨"))

        val tpe = CwaClient.parseCountyHazardsJson(sampleW0033, "台北市", 25.0375, 121.5637)
        assertEquals(1, tpe.size)
        assertEquals(AlertSeverity.CRITICAL, tpe.first().severity)
        assertTrue(tpe.first().title.contains("濃霧特報"))
    }

    @Test
    fun parseCountyHazardsJson_returnsEmptyWhenNoHazards() {
        val hsinchu = CwaClient.parseCountyHazardsJson(sampleW0033, "新竹縣", 24.8387, 121.0177)
        assertTrue(hsinchu.isEmpty())
    }
}
