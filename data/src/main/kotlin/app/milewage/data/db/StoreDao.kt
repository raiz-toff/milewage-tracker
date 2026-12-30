package app.milewage.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface StoreDao {
    // KV & Profile (Update-else-Insert avoids JVM Android SQLException stub message drop & preserves FKs)
    @Query("SELECT value FROM kv WHERE key = :key")
    suspend fun kvGet(key: String): String?

    @Query("SELECT * FROM kv")
    fun kvFlow(): Flow<List<KvEntity>>

    @Insert
    suspend fun insertKv(row: KvEntity)

    @Update
    suspend fun updateKv(row: KvEntity): Int

    @Transaction
    suspend fun kvPut(row: KvEntity) {
        if (updateKv(row) == 0) insertKv(row)
    }

    @Query("DELETE FROM kv")
    suspend fun clearKv()

    // Vehicles
    @Query("SELECT * FROM vehicles ORDER BY created_at ASC, name ASC")
    suspend fun vehicles(): List<VehicleEntity>

    @Query("SELECT * FROM vehicles ORDER BY created_at ASC, name ASC")
    fun vehiclesFlow(): Flow<List<VehicleEntity>>

    @Query("SELECT * FROM vehicles WHERE id = :id LIMIT 1")
    suspend fun vehicle(id: String): VehicleEntity?

    @Insert
    suspend fun insertVehicle(vehicle: VehicleEntity)

    @Update
    suspend fun updateVehicleRow(vehicle: VehicleEntity): Int

    @Transaction
    suspend fun upsertVehicle(vehicle: VehicleEntity) {
        if (updateVehicleRow(vehicle) == 0) insertVehicle(vehicle)
    }

    @Query("DELETE FROM vehicles")
    suspend fun clearVehicles()

    // Shifts
    @Query("SELECT * FROM shifts WHERE status = 'running' ORDER BY started_at DESC LIMIT 1")
    suspend fun runningShift(): ShiftEntity?

    @Query("SELECT * FROM shifts WHERE status = 'running' ORDER BY started_at DESC LIMIT 1")
    fun runningShiftFlow(): Flow<ShiftEntity?>

    @Query("SELECT * FROM shifts WHERE id = :id LIMIT 1")
    suspend fun shift(id: String): ShiftEntity?

    @Query("SELECT * FROM shifts WHERE id = :id LIMIT 1")
    fun shiftFlow(id: String): Flow<ShiftEntity?>

    @Query("SELECT * FROM shifts ORDER BY started_at DESC")
    suspend fun allShifts(): List<ShiftEntity>

    @Query("SELECT * FROM shifts ORDER BY started_at DESC")
    fun allShiftsFlow(): Flow<List<ShiftEntity>>

    @Query("SELECT * FROM shifts WHERE local_date >= :fromDate AND local_date <= :toDate ORDER BY started_at ASC")
    suspend fun shiftsInDateRange(fromDate: String, toDate: String): List<ShiftEntity>

    @Query("SELECT * FROM shifts WHERE enrichment_state = 'pending' AND status = 'ended' ORDER BY started_at DESC LIMIT :limit")
    suspend fun pendingEnrichmentShifts(limit: Int = 5): List<ShiftEntity>

    @Insert
    suspend fun insertShift(shift: ShiftEntity)

    @Update
    suspend fun updateShiftRow(shift: ShiftEntity): Int

    @Transaction
    suspend fun upsertShift(shift: ShiftEntity) {
        if (updateShiftRow(shift) == 0) insertShift(shift)
    }

    @Query("DELETE FROM shifts WHERE id = :id")
    suspend fun deleteShift(id: String)

    @Query("DELETE FROM shifts")
    suspend fun clearShifts()

    // Trips
    @Query("SELECT * FROM trips WHERE shift_id = :shiftId ORDER BY started_at ASC")
    suspend fun trips(shiftId: String): List<TripEntity>

    @Query("SELECT * FROM trips WHERE shift_id = :shiftId ORDER BY started_at ASC")
    fun tripsFlow(shiftId: String): Flow<List<TripEntity>>

    @Query("DELETE FROM trips WHERE shift_id = :shiftId AND source = 'auto'")
    suspend fun deleteAutoTrips(shiftId: String)

    @Insert
    suspend fun insertTrip(trip: TripEntity)

    @Update
    suspend fun updateTripRow(trip: TripEntity): Int

    @Transaction
    suspend fun upsertTrip(trip: TripEntity) {
        if (updateTripRow(trip) == 0) insertTrip(trip)
    }

    @Transaction
    suspend fun upsertTrips(trips: List<TripEntity>) {
        for (t in trips) upsertTrip(t)
    }

    @Query("DELETE FROM trips WHERE id = :tripId")
    suspend fun deleteTrip(tripId: String)

    // Odometer
    @Query("SELECT * FROM odometer_readings WHERE shift_id = :shiftId ORDER BY kind ASC")
    suspend fun odometer(shiftId: String): List<OdometerEntity>

    @Query("SELECT * FROM odometer_readings WHERE shift_id = :shiftId ORDER BY kind ASC")
    fun odometerFlow(shiftId: String): Flow<List<OdometerEntity>>

    @Query("SELECT * FROM odometer_readings ORDER BY recorded_at ASC")
    suspend fun allOdometer(): List<OdometerEntity>

    @Insert
    suspend fun insertOdometer(row: OdometerEntity)

    @Update
    suspend fun updateOdometerRow(row: OdometerEntity): Int

    @Transaction
    suspend fun upsertOdometer(row: OdometerEntity) {
        if (updateOdometerRow(row) == 0) insertOdometer(row)
    }

    @Query("DELETE FROM odometer_readings WHERE shift_id = :shiftId AND kind = :kind")
    suspend fun deleteOdometer(shiftId: String, kind: String)

    // Fixes
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFixes(rows: List<FixEntity>): List<Long>

    @Query("SELECT * FROM fixes WHERE shift_client_id = :shiftId AND seq > :afterSeq ORDER BY seq ASC LIMIT :limit")
    suspend fun readFixes(shiftId: String, afterSeq: Long, limit: Int): List<FixEntity>

    @Query("SELECT * FROM fixes WHERE shift_client_id = :shiftId ORDER BY seq ASC")
    suspend fun allFixes(shiftId: String): List<FixEntity>

    @Query("SELECT MAX(seq) FROM fixes WHERE shift_client_id = :shiftId")
    suspend fun lastFixSeq(shiftId: String): Long?

    @Query("SELECT COUNT(*) FROM fixes WHERE shift_client_id = :shiftId")
    fun fixCountFlow(shiftId: String): Flow<Long>

    @Query("DELETE FROM fixes WHERE shift_client_id = :shiftId")
    suspend fun deleteFixesForShift(shiftId: String)

    @Query("DELETE FROM fixes WHERE recorded_at < :beforeMs AND shift_client_id NOT IN (SELECT id FROM shifts WHERE status = 'running')")
    suspend fun pruneOldFixes(beforeMs: Long)

    @Query("DELETE FROM fixes")
    suspend fun clearFixes()

    // Interruptions
    @Insert
    suspend fun insertInterruption(row: InterruptionEntity)

    @Query("SELECT * FROM interruptions WHERE shift_client_id = :shiftId ORDER BY from_ms ASC")
    suspend fun interruptions(shiftId: String): List<InterruptionEntity>

    @Query("DELETE FROM interruptions WHERE shift_client_id = :shiftId")
    suspend fun deleteInterruptions(shiftId: String)

    // Movements (forgotten-drive pre-buffer)
    @Insert
    suspend fun insertMovement(row: MovementEntity)

    @Update
    suspend fun updateMovementRow(row: MovementEntity): Int

    @Transaction
    suspend fun upsertMovement(row: MovementEntity) {
        if (updateMovementRow(row) == 0) insertMovement(row)
    }

    @Query("SELECT * FROM movements WHERE movement_id = :id LIMIT 1")
    suspend fun movement(id: String): MovementEntity?

    @Query("SELECT * FROM movements WHERE status = 'recording' ORDER BY started_at DESC LIMIT 1")
    suspend fun recordingMovement(): MovementEntity?

    @Query("SELECT * FROM movements WHERE status IN ('recording', 'ended') ORDER BY started_at DESC LIMIT :limit")
    suspend fun availableMovements(limit: Int = 100): List<MovementEntity>

    @Query("SELECT * FROM movements WHERE status IN ('recording', 'ended') ORDER BY started_at DESC")
    fun availableMovementsFlow(): Flow<List<MovementEntity>>

    @Query("SELECT * FROM movements WHERE status != 'recording' ORDER BY started_at DESC")
    suspend fun nonRecordingMovements(): List<MovementEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMovementFixes(rows: List<MovementFixEntity>): List<Long>

    @Query("SELECT * FROM movement_fixes WHERE movement_id = :id ORDER BY seq ASC")
    suspend fun movementFixes(id: String): List<MovementFixEntity>

    @Query("DELETE FROM movement_fixes WHERE movement_id = :id AND COALESCE(phone_time_ms, recorded_at) > :maxTimestampMs")
    suspend fun trimMovementFixesAfter(id: String, maxTimestampMs: Long)

    @Query("DELETE FROM movement_fixes WHERE movement_id = :id")
    suspend fun deleteMovementFixes(id: String)

    @Query("DELETE FROM movements WHERE movement_id = :id")
    suspend fun deleteMovement(id: String)

    @Query("DELETE FROM movements WHERE status != 'recording' AND started_at < :beforeMs")
    suspend fun pruneMovementsBefore(beforeMs: Long)
}
