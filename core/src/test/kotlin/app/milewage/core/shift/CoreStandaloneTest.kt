package app.milewage.core.shift

import app.milewage.core.format.DistanceUnit
import app.milewage.core.ports.Clock
import app.milewage.core.tracking.FixStore
import app.milewage.core.tracking.InMemoryFixStore
import app.milewage.core.tracking.InMemoryMovementStore
import app.milewage.core.tracking.Interruption
import app.milewage.core.tracking.MovementRecord
import app.milewage.core.tracking.MovementStatus
import app.milewage.core.tracking.MovementStore
import app.milewage.core.tracking.RecordedFix
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreStandaloneTest {
    @Test
    fun polylineEncodesAndDecodesNegativeCoordinatesWithin1e5Precision() {
        val points = listOf(
            RoutePoint(latE7 = 436_532_200L, lonE7 = -793_831_800L, t = 1_000L),
            RoutePoint(latE7 = 436_610_500L, lonE7 = -793_950_100L, t = 2_000L),
            RoutePoint(latE7 = 436_701_900L, lonE7 = -794_102_400L, t = 3_000L),
        )
        val encoded = Polyline.encode(points)
        assertTrue(encoded.isNotBlank())
        val decoded = Polyline.decode(encoded)
        assertEquals(points.size, decoded.size)
        points.zip(decoded).forEach { (orig, dec) ->
            assertTrue(abs(orig.latE7 - dec.latE7) <= 100L, "lat within 1e-5 deg")
            assertTrue(abs(orig.lonE7 - dec.lonE7) <= 100L, "lon within 1e-5 deg")
        }
    }

    @Test
    fun rateCalculatorHidesMoneyWhenUnsetAndCalculatesAccuratelyWhenSet() {
        assertNull(RateCalculator.deductionMinor(10_000L, null, DistanceUnit.KM))
        assertNull(RateCalculator.deductionMinor(10_000L, 0L, DistanceUnit.KM))
        assertEquals(680L, RateCalculator.deductionMinor(10_000L, 68L, DistanceUnit.KM))
        assertEquals(670L, RateCalculator.deductionMinor(16_093L, 67L, DistanceUnit.MI))
    }

    @Test
    fun standaloneShiftModelLifecycleAdoptCombineAndClassification() = runBlocking {
        var now = 1_760_000_000_000L
        val store = FakeStandaloneStore()
        val recorder = FakeStandaloneRecorder()
        var enrichedId: String? = null
        val model = StandaloneShiftModel(
            store = store,
            recorder = recorder,
            clock = Clock { now },
            onShiftReadyForEnrichment = { enrichedId = it },
        )

        val car = model.addVehicle("Civic")
        assertNotNull(car)
        assertTrue(model.updateVehicle(car.id, "Honda Civic", "car", archived = true))
        assertTrue(store.vehicle(car.id)!!.active)

        val started = model.start()
        assertIs<StartResult.Started>(started)
        val fixes = sampleDrive(started.shift.id, now, count = 30)
        store.fixes.append(started.shift.id, fixes)
        now = fixes.last().recordedAt + 10_000L

        val ended = model.end()
        assertIs<EndResult.Ended>(ended)
        assertTrue((ended.shift.distances?.totalM ?: 0L) > 500L)
        assertEquals(ended.shift.distances?.totalM, ended.shift.distances?.businessM)
        assertEquals(0L, ended.shift.distances?.personalM)
        assertEquals(ended.shift.id, enrichedId)

        assertTrue(model.setWholeShiftKind(ended.shift.id, TripKind.PERSONAL))
        val afterPersonal = store.shift(ended.shift.id)!!
        assertEquals(afterPersonal.distances!!.totalM, afterPersonal.distances.personalM)
        assertEquals(0L, afterPersonal.distances.businessM)

        assertTrue(model.setWholeShiftKind(ended.shift.id, TripKind.BUSINESS))
        val afterBusiness = store.shift(ended.shift.id)!!
        assertEquals(afterBusiness.distances!!.totalM, afterBusiness.distances.businessM)

        now += 60_000L
        val m1Fixes = sampleDrive("m1", now, count = 20)
        val m2Fixes = sampleDrive("m2", now + 120_000L, count = 20, startLat = 43.67)
        store.movements.upsertMovement(
            MovementRecord("m1", MovementStatus.ENDED, now, now + 40_000L, now + 40_000L, 600L, m1Fixes.size, emptyList(), null, now),
        )
        store.movements.appendFixes("m1", m1Fixes)
        store.movements.upsertMovement(
            MovementRecord("m2", MovementStatus.ENDED, now + 120_000L, now + 160_000L, now + 160_000L, 600L, m2Fixes.size, emptyList(), null, now),
        )
        store.movements.appendFixes("m2", m2Fixes)
        now += 200_000L

        val combined = model.saveMovementsAsShift(listOf("m1", "m2"))
        assertIs<SaveMovementResult.Saved>(combined)
        assertTrue((combined.shift.distances?.totalM ?: 0L) > 800L)
        assertTrue(store.movements.availableMovements().isEmpty())

        val manual = model.addManualShift(
            vehicleId = car.id,
            startedAt = now - 3_600_000L,
            endedAt = now - 1_800_000L,
            distanceM = 12_500L,
            kind = TripKind.BUSINESS,
            notes = "Airport run",
        )
        assertNotNull(manual)
        assertEquals(12_500L, manual.distances?.businessM)
        assertFalse(manual.running)
    }

    private fun sampleDrive(id: String, startMs: Long, count: Int, startLat: Double = 43.65): List<RecordedFix> =
        (0 until count).map { i ->
            RecordedFix(
                seq = (i + 1).toLong(),
                shiftClientId = id,
                recordedAt = startMs + i * 2_000L,
                latE7 = ((startLat + i * 0.00045) * 1e7).roundToLong(),
                lonE7 = (-79.38 * 1e7).roundToLong(),
                accuracyM = 5L,
                speedDmps = 140L,
                bearingDeg = 0L,
                altitudeM = 100L,
                provider = "gps",
                elapsedRealtimeMs = 10_000L + i * 2_000L,
                phoneTimeMs = startMs + i * 2_000L,
            )
        }
}

private class FakeStandaloneRecorder : Recorder {
    var activeId: String? = null
    override suspend fun start(shiftClientId: String, startedAt: Long): Boolean {
        activeId = shiftClientId
        return true
    }

    override suspend fun stop() {
        activeId = null
    }

    override suspend fun recording(): String? = activeId
    override suspend fun interruptions(shiftClientId: String): List<Interruption> = emptyList()
    override fun gnssOffsetMs(): Long? = 0L
}

private class FakeStandaloneStore : StandaloneStore {
    override val fixes: FixStore = InMemoryFixStore()
    override val movements: MovementStore = InMemoryMovementStore()
    private var prof = UserProfile(onboardingDone = true, timezone = "America/Toronto")
    private val vehiclesMap = LinkedHashMap<String, VehicleRecord>()
    private val shiftsMap = LinkedHashMap<String, ShiftRecord>()
    private val tripsMap = LinkedHashMap<String, TripRecord>()
    private val odoList = ArrayList<OdometerRecord>()
    private val kv = HashMap<String, String>()

    override suspend fun readFixes(shiftId: String, afterSeq: Long, limit: Int): List<RecordedFix> =
        fixes.fixesFor(shiftId).filter { it.seq > afterSeq }.take(limit)

    override suspend fun deleteFixesForShift(shiftId: String) = Unit

    override suspend fun <T> transaction(block: suspend () -> T): T = block()
    override suspend fun profile(): UserProfile = prof
    override suspend fun saveProfile(profile: UserProfile) {
        prof = profile
    }

    override suspend fun vehicles(): List<VehicleRecord> = vehiclesMap.values.toList()
    override suspend fun vehicle(id: String): VehicleRecord? = vehiclesMap[id]
    override suspend fun upsertVehicle(vehicle: VehicleRecord) {
        vehiclesMap[vehicle.id] = vehicle
    }

    override suspend fun runningShift(): ShiftRecord? = shiftsMap.values.firstOrNull { it.running }
    override suspend fun shift(id: String): ShiftRecord? = shiftsMap[id]
    override suspend fun allShifts(): List<ShiftRecord> = shiftsMap.values.sortedByDescending { it.startedAt }
    override suspend fun shiftsInDateRange(fromDate: String, toDate: String): List<ShiftRecord> =
        allShifts().filter { it.localDate in fromDate..toDate }

    override suspend fun upsertShift(shift: ShiftRecord) {
        shiftsMap[shift.id] = shift
    }

    override suspend fun deleteShift(id: String) {
        shiftsMap.remove(id)
        tripsMap.entries.removeIf { it.value.shiftId == id }
        odoList.removeIf { it.shiftId == id }
    }

    override suspend fun trips(shiftId: String): List<TripRecord> =
        tripsMap.values.filter { it.shiftId == shiftId }.sortedBy { it.startedAt }

    override suspend fun replaceAutoTrips(shiftId: String, trips: List<TripRecord>) {
        tripsMap.entries.removeIf { it.value.shiftId == shiftId && it.value.source == TripSource.AUTO }
        for (t in trips) tripsMap[t.id] = t
    }

    override suspend fun upsertTrip(trip: TripRecord) {
        tripsMap[trip.id] = trip
    }

    override suspend fun deleteTrip(tripId: String) {
        tripsMap.remove(tripId)
    }

    override suspend fun odometer(shiftId: String): List<OdometerRecord> = odoList.filter { it.shiftId == shiftId }
    override suspend fun allOdometer(): List<OdometerRecord> = odoList.toList()
    override suspend fun upsertOdometer(record: OdometerRecord) {
        odoList.removeIf { it.shiftId == record.shiftId && it.kind == record.kind }
        odoList += record
    }

    override suspend fun deleteOdometer(shiftId: String, kind: OdometerKind) {
        odoList.removeIf { it.shiftId == shiftId && it.kind == kind }
    }

    override suspend fun kvGet(key: String): String? = kv[key]
    override suspend fun kvPut(key: String, value: String) {
        kv[key] = value
    }

    override suspend fun clearAllForRestore() {
        vehiclesMap.clear()
        shiftsMap.clear()
        tripsMap.clear()
        odoList.clear()
        kv.clear()
    }
}
