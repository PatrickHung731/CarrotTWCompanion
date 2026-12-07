package tw.pat.carrottw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.pat.carrottw.model.AlertSeverity
import tw.pat.carrottw.tdx.TdxClient

class TdxParserTest {
    @Test
    fun parseLiveEventsJson_parsesRealFreewaySample() {
        val json = """
            {
              "UpdateTime": "2026-12-07T19:02:19+08:00",
              "AuthorityCode": "NFB",
              "LiveEvents": [
                {
                  "EventID": "A15040100H-01-20261207142100000100090",
                  "EventTitle": "壅塞事件",
                  "Description": "國道一號高架 南向 32K+100 壅塞事件-出口壅塞",
                  "EventType": 3,
                  "Positions": "POINT(121.447396 25.071493)",
                  "Location": {
                    "FreeExpressHighway": {
                      "Road": "國道一號高架",
                      "Direction": "南向"
                    }
                  },
                  "Impact": { "Severity": 0 },
                  "LastUpdateTime": "2026-12-07T14:21:23+08:00"
                }
              ]
            }
        """.trimIndent()

        val events = TdxClient.parseLiveEventsJson(json, "國道", 25.0700, 121.4470)
        assertEquals(1, events.size)
        val e = events.first()
        assertEquals("壅塞事件", e.title)
        assertEquals(25.071493, e.latitude, 1e-6)
        assertEquals(121.447396, e.longitude, 1e-6)
        assertEquals(AlertSeverity.WARNING, e.severity)
        assertTrue(e.distanceMeters < 300.0)
    }

    @Test
    fun parseCmsStaticAndLiveJson_filtersHazardMessagesOnly() {
        val staticJson = """
            {
              "CMSs": [
                {"CMSID": "CMS-N1-S-0.000-M", "PositionLon": 121.7358071, "PositionLat": 25.1280, "RoadName": "國道1號"}
              ]
            }
        """.trimIndent()
        val liveJson = """
            {
              "CMSLives": [
                {
                  "CMSID": "CMS-N1-S-0.000-M",
                  "MessageStatus": 1,
                  "Messages": [{"Text": "前方3公里事故 佔用外側車道"}],
                  "DataCollectTime": "2026-12-07T19:00:00+08:00"
                }
              ]
            }
        """.trimIndent()

        val list = TdxClient.parseCmsStaticAndLiveJson(staticJson, liveJson, 25.1200, 121.7350)
        assertEquals(1, list.size)
        assertEquals(AlertSeverity.CRITICAL, list.first().severity)
        assertTrue(list.first().description.contains("事故"))
    }

    @Test
    fun parseParkingSpotsJson_mergesStaticAndAvailability() {
        val staticJson = """
            {
              "CarParks": [
                {
                  "CarParkID": "TPE0096",
                  "CarParkName": {"Zh_tw": "府前廣場地下停車場"},
                  "CarParkPosition": {"PositionLat": 25.0375, "PositionLon": 121.5637},
                  "Address": "臺北市信義區松壽路1號",
                  "FareDescription": "小型車：30元/時",
                  "EVRechargingAvailable": 1
                }
              ]
            }
        """.trimIndent()
        val availJson = """
            {
              "ParkingAvailabilities": [
                {
                  "CarParkID": "TPE0096",
                  "TotalSpaces": 1998,
                  "AvailableSpaces": 786,
                  "DataCollectTime": "2026-12-07T19:01:24+08:00"
                }
              ]
            }
        """.trimIndent()

        val spots = TdxClient.parseParkingSpotsJson(staticJson, availJson, "縣市路外", 25.0370, 121.5630)
        assertEquals(1, spots.size)
        assertEquals("府前廣場地下停車場", spots.first().name)
        assertEquals(1998, spots.first().totalSpaces)
        assertEquals(786, spots.first().availableSpaces)
        assertTrue(spots.first().hasEvCharger)
    }
}
