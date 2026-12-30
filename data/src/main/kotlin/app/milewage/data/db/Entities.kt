package app.milewage.data.db

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

@Entity(tableName = "vehicles")
data class VehicleEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: String,
    @ColumnInfo(name = "archived_at") val archivedAt: Long?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
    tableName = "shifts",
    indices = [
        Index(value = ["started_at"]),
        Index(value = ["status"]),
        Index(value = ["local_date"]),
        Index(value = ["vehicle_id"]),
    ],
)
data class ShiftEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "vehicle_id") val vehicleId: String,
    val status: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long?,
    @ColumnInfo(name = "local_date") val localDate: String,
    @ColumnInfo(name = "total_m") val totalM: Long?,
    @ColumnInfo(name = "business_m") val businessM: Long?,
    @ColumnInfo(name = "personal_m") val personalM: Long?,
    @ColumnInfo(name = "raw_polyline") val rawPolyline: String?,
    @ColumnInfo(name = "matched_polyline") val matchedPolyline: String?,
    @ColumnInfo(name = "start_label") val startLabel: String?,
    @ColumnInfo(name = "end_label") val endLabel: String?,
    @ColumnInfo(name = "enrichment_state") val enrichmentState: String,
    @ColumnInfo(name = "auto_closed") val autoClosed: Boolean,
    val notes: String?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
    tableName = "trips",
    foreignKeys = [
        ForeignKey(
            entity = ShiftEntity::class,
            parentColumns = ["id"],
            childColumns = ["shift_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["shift_id", "started_at"])],
)
data class TripEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "shift_id") val shiftId: String,
    val kind: String,
    val source: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long,
    @ColumnInfo(name = "start_lat_e7") val startLatE7: Long?,
    @ColumnInfo(name = "start_lon_e7") val startLonE7: Long?,
    @ColumnInfo(name = "end_lat_e7") val endLatE7: Long?,
    @ColumnInfo(name = "end_lon_e7") val endLonE7: Long?,
    @ColumnInfo(name = "start_label") val startLabel: String?,
    @ColumnInfo(name = "end_label") val endLabel: String?,
    @ColumnInfo(name = "distance_m") val distanceM: Long,
    val purpose: String,
    @ColumnInfo(name = "edited_at") val editedAt: Long?,
)

@Entity(
    tableName = "odometer_readings",
    primaryKeys = ["shift_id", "kind"],
    foreignKeys = [
        ForeignKey(
            entity = ShiftEntity::class,
            parentColumns = ["id"],
            childColumns = ["shift_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class OdometerEntity(
    @ColumnInfo(name = "shift_id") val shiftId: String,
    val kind: String,
    @ColumnInfo(name = "reading_m") val readingM: Long,
    @ColumnInfo(name = "recorded_at") val recordedAt: Long,
)

@Entity(
    tableName = "fixes",
    indices = [Index(value = ["shift_client_id", "seq"])],
)
data class FixEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    @ColumnInfo(name = "shift_client_id") val shiftClientId: String,
    @ColumnInfo(name = "recorded_at") val recordedAt: Long,
    @ColumnInfo(name = "lat_e7") val latE7: Long,
    @ColumnInfo(name = "lon_e7") val lonE7: Long,
    @ColumnInfo(name = "accuracy_m") val accuracyM: Long,
    @ColumnInfo(name = "speed_dmps") val speedDmps: Long?,
    @ColumnInfo(name = "bearing_deg") val bearingDeg: Long?,
    @ColumnInfo(name = "altitude_m") val altitudeM: Long?,
    val provider: String?,
    @ColumnInfo(name = "elapsed_realtime_ms") val elapsedRealtimeMs: Long?,
    @ColumnInfo(name = "phone_time_ms") val phoneTimeMs: Long?,
)

@Entity(
    tableName = "interruptions",
    indices = [Index(value = ["shift_client_id"])],
)
data class InterruptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "shift_client_id") val shiftClientId: String,
    @ColumnInfo(name = "from_ms") val fromMs: Long,
    @ColumnInfo(name = "to_ms") val toMs: Long,
    val reason: String,
)

@Entity(
    tableName = "movements",
    indices = [
        Index(value = ["status"]),
        Index(value = ["started_at"]),
    ],
)
data class MovementEntity(
    @PrimaryKey @ColumnInfo(name = "movement_id") val movementId: String,
    val status: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long?,
    @ColumnInfo(name = "last_moving_at") val lastMovingAt: Long,
    @ColumnInfo(name = "distance_m") val distanceM: Long,
    @ColumnInfo(name = "fix_count") val fixCount: Int,
    @ColumnInfo(name = "route_json") val routeJson: String?,
    @ColumnInfo(name = "claimed_shift_id") val claimedShiftId: String?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
    tableName = "movement_fixes",
    foreignKeys = [
        ForeignKey(
            entity = MovementEntity::class,
            parentColumns = ["movement_id"],
            childColumns = ["movement_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["movement_id", "seq"])],
)
data class MovementFixEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    @ColumnInfo(name = "movement_id") val movementId: String,
    @ColumnInfo(name = "recorded_at") val recordedAt: Long,
    @ColumnInfo(name = "lat_e7") val latE7: Long,
    @ColumnInfo(name = "lon_e7") val lonE7: Long,
    @ColumnInfo(name = "accuracy_m") val accuracyM: Long,
    @ColumnInfo(name = "speed_dmps") val speedDmps: Long?,
    @ColumnInfo(name = "bearing_deg") val bearingDeg: Long?,
    @ColumnInfo(name = "altitude_m") val altitudeM: Long?,
    val provider: String?,
    @ColumnInfo(name = "elapsed_realtime_ms") val elapsedRealtimeMs: Long?,
    @ColumnInfo(name = "phone_time_ms") val phoneTimeMs: Long?,
)

@Entity(tableName = "kv")
data class KvEntity(
    @PrimaryKey val key: String,
    val value: String,
)
