package app.milewage.core.shift

import app.milewage.core.format.DistanceUnit
import app.milewage.core.format.TimeFormat
import kotlinx.serialization.Serializable
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

enum class ShiftStatus(val wire: String) {
    RUNNING("running"),
    ENDED("ended"),
    ;

    companion object {
        fun of(wire: String): ShiftStatus = if (wire == "running" || wire == "active") RUNNING else ENDED
    }
}

/** Pure Business vs. Personal trip classification (active and deadhead miles are both business). */
enum class TripKind(val wire: String) {
    BUSINESS("business"),
    PERSONAL("personal"),
    ;

    companion object {
        fun of(wire: String): TripKind = if (wire == "personal") PERSONAL else BUSINESS
    }
}

enum class TripSource(val wire: String) {
    AUTO("auto"),
    MANUAL("manual"),
    ;

    companion object {
        fun of(wire: String): TripSource = if (wire == "manual") MANUAL else AUTO
    }
}

enum class EnrichmentState(val wire: String) {
    NONE("none"),
    PENDING("pending"),
    MATCHED("matched"),
    ;

    companion object {
        fun of(wire: String?): EnrichmentState = entries.firstOrNull { it.wire == wire } ?: NONE
    }
}

@Serializable
data class Distances(
    val totalM: Long,
    val businessM: Long,
    val personalM: Long,
)

@Serializable
data class RoutePoint(
    val latE7: Long,
    val lonE7: Long,
    val t: Long = 0L,
)

enum class OdometerKind(val wire: String) {
    SHIFT_START("shift_start"),
    SHIFT_END("shift_end"),
    ;

    companion object {
        fun of(wire: String): OdometerKind? = entries.firstOrNull { it.wire == wire }
    }
}

data class OdometerRecord(
    val shiftId: String,
    val kind: OdometerKind,
    val readingM: Long,
    val recordedAt: Long,
)

data class VehicleRecord(
    val id: String,
    val name: String,
    /** car, motorcycle, bicycle */
    val kind: String = "car",
    val archivedAt: Long? = null,
    val createdAt: Long = 0L,
) {
    val active: Boolean get() = archivedAt == null
}

data class TripRecord(
    val id: String,
    val shiftId: String,
    val kind: TripKind,
    val source: TripSource,
    val startedAt: Long,
    val endedAt: Long,
    val startLatE7: Long? = null,
    val startLonE7: Long? = null,
    val endLatE7: Long? = null,
    val endLonE7: Long? = null,
    val startLabel: String? = null,
    val endLabel: String? = null,
    val distanceM: Long,
    val purpose: String = "",
    val editedAt: Long? = null,
)

data class ShiftRecord(
    val id: String,
    val vehicleId: String,
    val status: ShiftStatus,
    val startedAt: Long,
    val endedAt: Long? = null,
    /** YYYY-MM-DD in the user's configured time zone. */
    val localDate: String,
    val distances: Distances? = null,
    /** Encoded polyline (precision 1e5) from local GNSS fixes. */
    val rawPolyline: String? = null,
    /** Road-snapped encoded polyline (precision 1e5) from optional map-matching. */
    val matchedPolyline: String? = null,
    val startLabel: String? = null,
    val endLabel: String? = null,
    val enrichmentState: EnrichmentState = EnrichmentState.NONE,
    val autoClosed: Boolean = false,
    val notes: String? = null,
    val updatedAt: Long,
) {
    val running: Boolean get() = status == ShiftStatus.RUNNING
    val effectivePolyline: String? get() = matchedPolyline ?: rawPolyline
}

/** User settings stored locally on the phone (and carried inside `.milewage` backups). */
data class UserProfile(
    val onboardingDone: Boolean = false,
    val distanceUnit: DistanceUnit = DistanceUnit.KM,
    val timeFormat: TimeFormat = TimeFormat.H24,
    /** IANA zone id, e.g. "America/Toronto". */
    val timezone: String = "UTC",
    /** 2-letter country hint used only for date formatting order (Month Day vs Day Month). */
    val dateCountry: String = "CA",
    /** 1 = Monday, 0 = Sunday. */
    val weekStart: Int = 1,
    val currency: String = "CAD",
    /** Optional cents (minor currency units) per km or mile; null hides deduction figures everywhere. */
    val rateMinorPerUnit: Long? = null,
    /** Optional stateless road-snapping switch (on by default). */
    val snapToRoads: Boolean = true,
    /** Optional stateless map-matcher URL (blank disables remote road-snapping gracefully). */
    val mapMatchUrl: String = "",
    /** Optional odometer reminder switch (off by default so Start shift stays 1-tap instant). */
    val odometerReminder: Boolean = false,
)

@OptIn(ExperimentalUuidApi::class)
fun newClientId(): String = Uuid.random().toString()
