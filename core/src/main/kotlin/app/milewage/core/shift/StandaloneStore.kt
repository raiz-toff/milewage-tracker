package app.milewage.core.shift

import app.milewage.core.tracking.FixStore
import app.milewage.core.tracking.Interruption
import app.milewage.core.tracking.MovementStore
import app.milewage.core.tracking.RecordedFix

/** What the pure standalone shift model needs from the tracking service. */
interface Recorder {
    suspend fun start(shiftClientId: String, startedAt: Long): Boolean
    suspend fun stop()
    suspend fun recording(): String?
    suspend fun interruptions(shiftClientId: String): List<Interruption>
    fun gnssOffsetMs(): Long?
    suspend fun detachMovement(movementId: String) = Unit
}

/** Local storage port implemented by Room in `:data` (and in-memory fakes in unit tests). */
interface StandaloneStore {
    val fixes: FixStore
    val movements: MovementStore

    suspend fun readFixes(shiftId: String, afterSeq: Long, limit: Int): List<RecordedFix>
    suspend fun deleteFixesForShift(shiftId: String)

    suspend fun <T> transaction(block: suspend () -> T): T

    suspend fun profile(): UserProfile
    suspend fun saveProfile(profile: UserProfile)

    suspend fun vehicles(): List<VehicleRecord>
    suspend fun vehicle(id: String): VehicleRecord?
    suspend fun upsertVehicle(vehicle: VehicleRecord)

    suspend fun runningShift(): ShiftRecord?
    suspend fun shift(id: String): ShiftRecord?
    suspend fun allShifts(): List<ShiftRecord>
    suspend fun shiftsInDateRange(fromDate: String, toDate: String): List<ShiftRecord>
    suspend fun upsertShift(shift: ShiftRecord)
    suspend fun deleteShift(id: String)

    suspend fun trips(shiftId: String): List<TripRecord>
    suspend fun replaceAutoTrips(shiftId: String, trips: List<TripRecord>)
    suspend fun upsertTrip(trip: TripRecord)
    suspend fun deleteTrip(tripId: String)

    suspend fun odometer(shiftId: String): List<OdometerRecord>
    suspend fun allOdometer(): List<OdometerRecord>
    suspend fun upsertOdometer(record: OdometerRecord)
    suspend fun deleteOdometer(shiftId: String, kind: OdometerKind)

    suspend fun kvGet(key: String): String?
    suspend fun kvPut(key: String, value: String)
    suspend fun clearAllForRestore()
}
