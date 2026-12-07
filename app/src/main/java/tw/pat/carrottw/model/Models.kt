package tw.pat.carrottw.model

enum class AlertSeverity(val rank: Int, val labelZh: String) {
    CRITICAL(3, "緊急"),
    WARNING(2, "注意"),
    INFO(1, "路況")
}

data class RoadAlert(
    val id: String,
    val sourceLabel: String,
    val title: String,
    val description: String,
    val roadName: String,
    val direction: String,
    val latitude: Double,
    val longitude: Double,
    val distanceMeters: Double,
    val severity: AlertSeverity,
    val updatedAt: String
)

data class ParkingSpot(
    val id: String,
    val name: String,
    val address: String,
    val fareDescription: String,
    val latitude: Double,
    val longitude: Double,
    val distanceMeters: Double,
    val totalSpaces: Int?,
    val availableSpaces: Int?,
    val hasEvCharger: Boolean,
    val sourceCategory: String,
    val updatedAt: String
)

data class CommaDestination(
    val latitude: Double,
    val longitude: Double,
    val placeName: String
)

data class CommaStatus(
    val reachable: Boolean,
    val destination: CommaDestination?,
    val mapReady: Boolean,
    val keyConfigured: Boolean,
    val message: String
)

data class ParsedDestination(
    val latitude: Double,
    val longitude: Double,
    val placeName: String,
    val sourceUrl: String?
)

data class LocationSnapshot(
    val latitude: Double,
    val longitude: Double,
    val bearingDeg: Float?,
    val speedKmh: Float,
    val accuracyMeters: Float,
    val timestampMs: Long
)

data class AlertRuntimeState(
    val serviceRunning: Boolean = false,
    val location: LocationSnapshot? = null,
    val cityCode: String = "Taipei",
    val cityNameZh: String = "臺北市",
    val alerts: List<RoadAlert> = emptyList(),
    val statusMessage: String = "預警服務尚未啟動",
    val backoffMessage: String? = null,
    val lastUpdatedEpochMs: Long = 0L
)
