package app.milewage.data

import android.content.Context
import app.milewage.core.ports.Clock
import app.milewage.core.shift.EndResult
import app.milewage.core.shift.HomeSummary
import app.milewage.core.shift.LiveTotals
import app.milewage.core.shift.OdometerKind
import app.milewage.core.shift.OdometerRecord
import app.milewage.core.shift.Polyline
import app.milewage.core.shift.RateCalculator
import app.milewage.core.shift.Recorder
import app.milewage.core.shift.RoutePoint
import app.milewage.core.shift.SaveMovementResult
import app.milewage.core.shift.ShiftRecord
import app.milewage.core.shift.StandaloneShiftModel
import app.milewage.core.shift.StartResult
import app.milewage.core.shift.Summaries
import app.milewage.core.shift.TripKind
import app.milewage.core.shift.TripRecord
import app.milewage.core.shift.UserProfile
import app.milewage.core.shift.VehicleRecord
import app.milewage.core.tracking.FixStore
import app.milewage.core.tracking.InterruptionLog
import app.milewage.core.tracking.MovementRecord
import app.milewage.core.tracking.MovementStore
import app.milewage.core.tracking.ShiftCommands
import app.milewage.data.backup.BackupCodec
import app.milewage.data.backup.ImportOutcome
import app.milewage.data.db.RoomStandaloneStore
import app.milewage.data.db.RoomStandaloneStore.Companion.toOdometer
import app.milewage.data.db.RoomStandaloneStore.Companion.toShift
import app.milewage.data.db.RoomStandaloneStore.Companion.toTrip
import app.milewage.data.db.RoomStandaloneStore.Companion.toVehicle
import app.milewage.data.db.StandaloneDatabase
import app.milewage.data.gis.MapMatcherClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RunningShiftView(
    val shift: ShiftRecord,
    val distanceM: Long,
    val deductionMinor: Long?,
    val vehicle: VehicleRecord?,
)

data class ShiftListItem(
    val shift: ShiftRecord,
    val vehicle: VehicleRecord?,
    val deductionMinor: Long?,
)

data class ShiftDetailView(
    val shift: ShiftRecord,
    val vehicle: VehicleRecord?,
    val trips: List<TripRecord>,
    val route: List<RoutePoint>,
    val odometer: List<OdometerRecord>,
    val deductionMinor: Long?,
)

/**
 * Single process-wide data facade for the standalone MileWage app.
 * 100% local SQLite reads/writes, zero server/account requirement, plus `.milewage` portable backups
 * and optional anonymous road-snapping.
 */
class StandaloneData(
    private val db: StandaloneDatabase,
    val store: RoomStandaloneStore,
    recorder: Recorder,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock { System.currentTimeMillis() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val matcher = MapMatcherClient(store)

    val shifts = StandaloneShiftModel(
        store = store,
        recorder = recorder,
        clock = clock,
        onShiftReadyForEnrichment = { shiftId ->
            scope.launch(io) { matcher.enrichShiftIfEnabled(shiftId) }
        },
    )

    val fixStore: FixStore get() = store.fixes
    val movementStore: MovementStore get() = store.movements
    val interruptionLog: InterruptionLog get() = store.interruptionLog
    val shiftCommands: ShiftCommands get() = shifts.commands

    fun profileFlow(): Flow<UserProfile> = store.profileFlow()

    suspend fun profile(): UserProfile = withContext(io) { store.profile() }

    suspend fun updateProfile(transform: (UserProfile) -> UserProfile): UserProfile = withContext(io) {
        val next = transform(store.profile())
        store.saveProfile(next)
        next
    }

    suspend fun completeOnboarding(
        unit: app.milewage.core.format.DistanceUnit,
        vehicleName: String,
        rateMinorPerUnit: Long?,
        currency: String,
    ) = withContext(io) {
        val cleanVehicle = vehicleName.trim().ifEmpty { "My car" }
        store.transaction {
            val cur = store.profile()
            store.saveProfile(
                cur.copy(
                    onboardingDone = true,
                    distanceUnit = unit,
                    rateMinorPerUnit = rateMinorPerUnit?.takeIf { it > 0L },
                    currency = currency.ifBlank { cur.currency },
                ),
            )
            if (store.vehicles().none { it.active }) {
                shifts.addVehicle(cleanVehicle, "car")
            }
        }
    }

    fun vehiclesFlow(): Flow<List<VehicleRecord>> =
        store.dao.vehiclesFlow().map { list -> list.map(::toVehicle) }.flowOn(io)

    suspend fun defaultVehicleId(): String? = withContext(io) { shifts.defaultVehicleId() }

    suspend fun selectVehicle(id: String) = withContext(io) { shifts.selectDefaultVehicle(id) }

    suspend fun addVehicle(name: String, kind: String = "car"): VehicleRecord? =
        withContext(io) { shifts.addVehicle(name, kind) }

    suspend fun updateVehicle(id: String, name: String, kind: String, archived: Boolean): Boolean =
        withContext(io) { shifts.updateVehicle(id, name, kind, archived) }

    fun summaryFlow(): Flow<HomeSummary> = combine(
        store.dao.allShiftsFlow(),
        store.profileFlow(),
    ) { rows, prof ->
        val today = Summaries.today(clock.nowMs(), prof.timezone)
        Summaries.summarize(rows.map(::toShift), today, prof)
    }.flowOn(io)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun runningShiftFlow(): Flow<RunningShiftView?> {
        val live = LiveTotals { id, after, limit -> store.readFixes(id, after, limit) }
        return store.dao.runningShiftFlow().flatMapLatest { row ->
            if (row == null) {
                flowOf(null)
            } else {
                val running = toShift(row)
                combine(
                    store.dao.fixCountFlow(running.id),
                    store.dao.vehiclesFlow(),
                    store.profileFlow(),
                ) { _, vehicles, prof ->
                    val distM = live.distanceM(running)
                    val ded = RateCalculator.deductionMinor(distM, prof.rateMinorPerUnit, prof.distanceUnit)
                    val v = vehicles.firstOrNull { it.id == running.vehicleId }?.let(::toVehicle)
                    RunningShiftView(running, distM, ded, v)
                }
            }
        }.flowOn(io)
    }

    fun movementsFlow(): Flow<List<MovementRecord>> =
        store.dao.availableMovementsFlow().map { rows -> rows.map(RoomStandaloneStore::toMovement) }.flowOn(io)

    fun shiftListFlow(): Flow<List<ShiftListItem>> = combine(
        store.dao.allShiftsFlow(),
        store.dao.vehiclesFlow(),
        store.profileFlow(),
    ) { shiftRows, vehicleRows, prof ->
        val vehiclesById = vehicleRows.associate { it.id to toVehicle(it) }
        shiftRows.map(::toShift).map { s ->
            val bizM = s.distances?.businessM ?: 0L
            val ded = if (s.running) null else RateCalculator.deductionMinor(bizM, prof.rateMinorPerUnit, prof.distanceUnit)
            ShiftListItem(s, vehiclesById[s.vehicleId], ded)
        }
    }.flowOn(io)

    fun shiftDetailFlow(shiftId: String): Flow<ShiftDetailView?> = combine(
        store.dao.shiftFlow(shiftId),
        store.dao.tripsFlow(shiftId),
        store.dao.odometerFlow(shiftId),
        store.dao.vehiclesFlow(),
        store.profileFlow(),
    ) { sRow, tripRows, odoRows, vehicleRows, prof ->
        val s = sRow?.let(::toShift) ?: return@combine null
        val v = vehicleRows.firstOrNull { it.id == s.vehicleId }?.let(::toVehicle)
        val trips = tripRows.map(::toTrip)
        val odo = odoRows.map(::toOdometer)
        val poly = s.effectivePolyline
        val route = if (!poly.isNullOrBlank()) Polyline.decode(poly) else emptyList()
        val ded = s.distances?.let { RateCalculator.deductionMinor(it.businessM, prof.rateMinorPerUnit, prof.distanceUnit) }
        ShiftDetailView(s, v, trips, route, odo, ded)
    }.flowOn(io)

    suspend fun adoptableMovement(): MovementRecord? = withContext(io) { shifts.adoptableMovement() }
    suspend fun startShift(vehicleId: String? = null): StartResult = withContext(io) { shifts.start(vehicleId) }
    suspend fun startShiftFromMovement(movementId: String, vehicleId: String? = null): StartResult =
        withContext(io) { shifts.startFromMovement(movementId, vehicleId) }
    suspend fun endShift(): EndResult = withContext(io) { shifts.end() }
    suspend fun discardRunningShift(): Boolean = withContext(io) { shifts.discardRunning() }
    suspend fun closeUnfinishedIfStale(): EndResult? = withContext(io) { shifts.closeUnfinishedIfStale() }

    suspend fun saveMovementsAsShift(movementIds: List<String>, vehicleId: String? = null): SaveMovementResult =
        withContext(io) { shifts.saveMovementsAsShift(movementIds, vehicleId) }
    suspend fun dismissMovements(movementIds: List<String>) = withContext(io) { shifts.dismissMovements(movementIds) }

    suspend fun addManualShift(
        vehicleId: String,
        startedAt: Long,
        endedAt: Long,
        distanceM: Long,
        kind: TripKind,
        notes: String?,
    ): ShiftRecord? = withContext(io) {
        shifts.addManualShift(vehicleId, startedAt, endedAt, distanceM, kind, notes)
    }

    suspend fun editShiftTimesAndVehicle(shiftId: String, startedAt: Long, endedAt: Long, vehicleId: String): ShiftRecord? =
        withContext(io) { shifts.editShiftTimesAndVehicle(shiftId, startedAt, endedAt, vehicleId) }

    suspend fun deleteShift(shiftId: String): Boolean = withContext(io) { shifts.deleteShift(shiftId) }

    suspend fun setTripKind(tripId: String, shiftId: String, kind: TripKind, purpose: String? = null): Boolean =
        withContext(io) { shifts.setTripKind(tripId, shiftId, kind, purpose) }

    suspend fun setWholeShiftKind(shiftId: String, kind: TripKind): Boolean =
        withContext(io) { shifts.setWholeShiftKind(shiftId, kind) }

    suspend fun addManualTrip(shiftId: String, distanceM: Long, kind: TripKind, purpose: String): Boolean =
        withContext(io) { shifts.addManualTrip(shiftId, distanceM, kind, purpose) }

    suspend fun setOdometer(shiftId: String, kind: OdometerKind, readingM: Long?): Boolean =
        withContext(io) { shifts.setOdometer(shiftId, kind, readingM) }

    suspend fun setNotes(shiftId: String, notes: String): Boolean =
        withContext(io) { shifts.setNotes(shiftId, notes) }

    suspend fun exportBackupBytes(password: String? = null): ByteArray =
        withContext(io) { BackupCodec.exportBytes(store, clock.nowMs(), password) }

    suspend fun importBackupBytes(bytes: ByteArray, password: String? = null): ImportOutcome =
        withContext(io) { BackupCodec.importBytes(store, bytes, password) }

    suspend fun pruneOldRawData() = withContext(io) {
        val cutoff30d = clock.nowMs() - 30L * 24 * 60 * 60_000L
        store.dao.pruneOldFixes(cutoff30d)
        val cutoff14d = clock.nowMs() - 14L * 24 * 60 * 60_000L
        store.dao.pruneMovementsBefore(cutoff14d)
    }

    fun close() = db.close()

    companion object {
        fun create(context: Context, recorder: Recorder, scope: CoroutineScope): StandaloneData {
            val db = StandaloneDatabase.open(context)
            val store = RoomStandaloneStore(db)
            return StandaloneData(db, store, recorder, scope)
        }
    }
}
