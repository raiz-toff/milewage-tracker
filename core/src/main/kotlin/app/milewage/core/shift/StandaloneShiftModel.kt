package app.milewage.core.shift

import app.milewage.core.format.dayOf
import app.milewage.core.ports.Clock
import app.milewage.core.tracking.CommandOutcome
import app.milewage.core.tracking.Interruption
import app.milewage.core.tracking.MovementRecord
import app.milewage.core.tracking.MovementStatus
import app.milewage.core.tracking.RecordedFix
import app.milewage.core.tracking.ShiftCommands
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface StartResult {
    data class Started(val shift: ShiftRecord) : StartResult
    data class AlreadyRunning(val shift: ShiftRecord) : StartResult
    data object NoVehicle : StartResult
    data object RecorderRefused : StartResult
}

sealed interface EndResult {
    data class Ended(val shift: ShiftRecord) : EndResult
    data object NotRunning : EndResult
}

sealed interface SaveMovementResult {
    data class Saved(val shift: ShiftRecord) : SaveMovementResult
    data object NoMovement : SaveMovementResult
    data object NoVehicle : SaveMovementResult
}

/**
 * Pure standalone shift lifecycle & trip/odometer/vehicle domain.
 * Runs 100% locally on the phone with zero server coupling.
 */
class StandaloneShiftModel(
    private val store: StandaloneStore,
    private val recorder: Recorder,
    private val clock: Clock,
    private val newId: () -> String = ::newClientId,
    private val onShiftReadyForEnrichment: (String) -> Unit = {},
) {
    private val lock = Mutex()

    suspend fun running(): ShiftRecord? = store.runningShift()

    suspend fun defaultVehicleId(): String? {
        val active = store.vehicles().filter { it.active }
        if (active.isEmpty()) return null
        val last = store.kvGet(K_LAST_VEHICLE)
        return active.firstOrNull { it.id == last }?.id ?: active.first().id
    }

    suspend fun selectDefaultVehicle(vehicleId: String) {
        if (store.vehicle(vehicleId)?.active == true) {
            store.kvPut(K_LAST_VEHICLE, vehicleId)
        }
    }

    suspend fun adoptableMovement(): MovementRecord? {
        if (store.runningShift() != null) return null
        val now = clock.nowMs()
        val list = store.movements.availableMovements()
        list.firstOrNull { it.recording && it.distanceM >= MIN_ADOPT_DISTANCE_M }?.let { return it }
        return list.firstOrNull { m ->
            m.status == MovementStatus.ENDED &&
                m.distanceM >= MIN_ADOPT_DISTANCE_M &&
                now - (m.endedAt ?: m.lastMovingAt) <= ADOPTABLE_WINDOW_MS
        }
    }

    suspend fun start(vehicleId: String? = null): StartResult = lock.withLock {
        store.runningShift()?.let { return@withLock StartResult.AlreadyRunning(it) }
        val chosenId = resolveVehicleId(vehicleId) ?: return@withLock StartResult.NoVehicle
        val profile = store.profile()
        val now = clock.nowMs()
        val id = newId()
        val shift = ShiftRecord(
            id = id,
            vehicleId = chosenId,
            status = ShiftStatus.RUNNING,
            startedAt = now,
            localDate = dayOf(now, profile.timezone).toString(),
            updatedAt = now,
        )
        if (!recorder.start(id, now)) return@withLock StartResult.RecorderRefused
        try {
            store.transaction {
                store.upsertShift(shift)
                store.kvPut(K_LAST_VEHICLE, chosenId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            recorder.stop()
            throw e
        }
        StartResult.Started(shift)
    }

    suspend fun startFromMovement(movementId: String, vehicleId: String? = null): StartResult = lock.withLock {
        store.runningShift()?.let { return@withLock StartResult.AlreadyRunning(it) }
        val chosenId = resolveVehicleId(vehicleId) ?: return@withLock StartResult.NoVehicle
        val current = store.movements.movement(movementId)
        if (current?.recording == true) recorder.detachMovement(movementId)
        val mov = store.movements.movement(movementId)?.takeIf { it.available } ?: return@withLock startUnlocked(chosenId)
        val movFixes = store.movements.fixesFor(movementId)
        if (movFixes.isEmpty()) return@withLock startUnlocked(chosenId)

        val profile = store.profile()
        val now = clock.nowMs()
        val startedAt = minOf(mov.startedAt, movFixes.first().recordedAt).coerceAtMost(now)
        val id = newId()
        val shift = ShiftRecord(
            id = id,
            vehicleId = chosenId,
            status = ShiftStatus.RUNNING,
            startedAt = startedAt,
            localDate = dayOf(startedAt, profile.timezone).toString(),
            updatedAt = now,
        )
        store.transaction {
            store.upsertShift(shift)
            store.fixes.append(id, movFixes)
        }
        if (!recorder.start(id, startedAt)) {
            store.deleteShift(id)
            return@withLock StartResult.RecorderRefused
        }
        store.transaction {
            store.kvPut(K_LAST_VEHICLE, chosenId)
            store.movements.upsertMovement(
                mov.copy(
                    status = MovementStatus.CLAIMED,
                    endedAt = mov.endedAt ?: now,
                    claimedShiftId = id,
                    updatedAt = now,
                ),
            )
            store.movements.deleteFixes(movementId)
        }
        StartResult.Started(shift)
    }

    private suspend fun startUnlocked(chosenId: String): StartResult {
        val profile = store.profile()
        val now = clock.nowMs()
        val id = newId()
        val shift = ShiftRecord(
            id = id,
            vehicleId = chosenId,
            status = ShiftStatus.RUNNING,
            startedAt = now,
            localDate = dayOf(now, profile.timezone).toString(),
            updatedAt = now,
        )
        if (!recorder.start(id, now)) return StartResult.RecorderRefused
        store.transaction {
            store.upsertShift(shift)
            store.kvPut(K_LAST_VEHICLE, chosenId)
        }
        return StartResult.Started(shift)
    }

    suspend fun end(): EndResult = lock.withLock {
        val cur = store.runningShift() ?: return@withLock EndResult.NotRunning
        recorder.stop()
        val now = maxOf(cur.startedAt, clock.nowMs())
        val fixes = store.fixes.fixesFor(cur.id)
        val interruptions = recorder.interruptions(cur.id)
        val ended = computeAndPersistShift(cur, endedAt = now, fixes = fixes, interruptions = interruptions, autoClosed = false)
        if (ended.rawPolyline != null) onShiftReadyForEnrichment(ended.id)
        EndResult.Ended(ended)
    }

    suspend fun discardRunning(): Boolean = lock.withLock {
        val cur = store.runningShift() ?: return@withLock false
        recorder.stop()
        store.transaction {
            store.deleteFixesForShift(cur.id)
            store.deleteShift(cur.id)
        }
        true
    }

    suspend fun closeUnfinishedIfStale(): EndResult? = lock.withLock {
        val cur = store.runningShift() ?: return@withLock null
        if (recorder.recording() == cur.id) return@withLock null
        val fixes = store.fixes.fixesFor(cur.id)
        val lastAt = fixes.maxOfOrNull { it.recordedAt } ?: cur.startedAt
        if (clock.nowMs() - lastAt < AUTO_CLOSE_AFTER_MS) return@withLock null
        val endedAt = ShiftRun.autoCloseEnd(cur.startedAt, fixes)
        val ended = computeAndPersistShift(cur, endedAt = endedAt, fixes = fixes, interruptions = recorder.interruptions(cur.id), autoClosed = true)
        if (ended.rawPolyline != null) onShiftReadyForEnrichment(ended.id)
        EndResult.Ended(ended)
    }

    suspend fun saveMovementsAsShift(movementIds: List<String>, vehicleId: String? = null): SaveMovementResult = lock.withLock {
        val ids = movementIds.distinct()
        if (ids.isEmpty()) return@withLock SaveMovementResult.NoMovement
        val chosenId = resolveVehicleId(vehicleId) ?: return@withLock SaveMovementResult.NoVehicle
        for (mid in ids) {
            if (store.movements.movement(mid)?.recording == true) recorder.detachMovement(mid)
        }
        val records = ids.mapNotNull { store.movements.movement(it)?.takeIf { m -> m.available } }
        if (records.isEmpty()) return@withLock SaveMovementResult.NoMovement
        val allFixes = records.flatMap { store.movements.fixesFor(it.movementId) }
            .sortedWith(compareBy<RecordedFix> { it.recordedAt }.thenBy { it.seq })
        if (allFixes.isEmpty()) return@withLock SaveMovementResult.NoMovement

        val profile = store.profile()
        val now = clock.nowMs()
        val startedAt = minOf(records.minOf { it.startedAt }, allFixes.first().recordedAt).coerceAtMost(now)
        val endedAt = maxOf(
            startedAt,
            maxOf(records.maxOf { it.endedAt ?: it.lastMovingAt }, allFixes.last().recordedAt).coerceAtMost(now),
        )
        val shiftId = newId()
        val draft = ShiftRecord(
            id = shiftId,
            vehicleId = chosenId,
            status = ShiftStatus.ENDED,
            startedAt = startedAt,
            endedAt = endedAt,
            localDate = dayOf(startedAt, profile.timezone).toString(),
            updatedAt = now,
        )
        var saved = draft
        store.transaction {
            store.upsertShift(draft)
            val storedFixes = store.fixes.append(shiftId, allFixes)
            val (computed, autoTrips) = computeShiftRecord(draft, endedAt, storedFixes, emptyList(), emptyList(), autoClosed = false)
            saved = computed
            store.upsertShift(computed)
            store.replaceAutoTrips(shiftId, autoTrips)
            store.kvPut(K_LAST_VEHICLE, chosenId)
            for (m in records) {
                store.movements.upsertMovement(
                    m.copy(
                        status = MovementStatus.CLAIMED,
                        endedAt = m.endedAt ?: endedAt,
                        claimedShiftId = shiftId,
                        updatedAt = now,
                    ),
                )
                store.movements.deleteFixes(m.movementId)
            }
        }
        if (saved.rawPolyline != null) onShiftReadyForEnrichment(shiftId)
        SaveMovementResult.Saved(saved)
    }

    suspend fun dismissMovements(movementIds: List<String>) = lock.withLock {
        val now = clock.nowMs()
        for (mid in movementIds.distinct()) {
            if (store.movements.movement(mid)?.recording == true) recorder.detachMovement(mid)
            val cur = store.movements.movement(mid) ?: continue
            if (!cur.available) continue
            store.transaction {
                store.movements.upsertMovement(cur.copy(status = MovementStatus.DISMISSED, endedAt = cur.endedAt ?: now, updatedAt = now))
                store.movements.deleteFixes(mid)
            }
        }
    }

    /** Adds a manual shift when the phone wasn't carried or had dead battery. */
    suspend fun addManualShift(
        vehicleId: String,
        startedAt: Long,
        endedAt: Long,
        distanceM: Long,
        kind: TripKind = TripKind.BUSINESS,
        notes: String? = null,
    ): ShiftRecord? = lock.withLock {
        if (endedAt < startedAt || distanceM <= 0L) return@withLock null
        if (store.vehicle(vehicleId) == null) return@withLock null
        val profile = store.profile()
        val now = clock.nowMs()
        val id = newId()
        val distances = if (kind == TripKind.PERSONAL) {
            Distances(totalM = distanceM, businessM = 0L, personalM = distanceM)
        } else {
            Distances(totalM = distanceM, businessM = distanceM, personalM = 0L)
        }
        val shift = ShiftRecord(
            id = id,
            vehicleId = vehicleId,
            status = ShiftStatus.ENDED,
            startedAt = startedAt,
            endedAt = endedAt,
            localDate = dayOf(startedAt, profile.timezone).toString(),
            distances = distances,
            notes = notes?.trim()?.takeIf { it.isNotEmpty() },
            updatedAt = now,
        )
        val trip = TripRecord(
            id = newId(),
            shiftId = id,
            kind = kind,
            source = TripSource.MANUAL,
            startedAt = startedAt,
            endedAt = endedAt,
            distanceM = distanceM,
            purpose = if (kind == TripKind.PERSONAL) "Personal" else "Business",
            editedAt = now,
        )
        store.transaction {
            store.upsertShift(shift)
            store.upsertTrip(trip)
            store.kvPut(K_LAST_VEHICLE, vehicleId)
        }
        shift
    }

    /** Edits an ended shift's start/end times and/or vehicle, recomputing from raw GNSS fixes if still on disk. */
    suspend fun editShiftTimesAndVehicle(
        shiftId: String,
        startedAt: Long,
        endedAt: Long,
        vehicleId: String,
    ): ShiftRecord? = lock.withLock {
        if (endedAt < startedAt) return@withLock null
        val cur = store.shift(shiftId)?.takeIf { !it.running } ?: return@withLock null
        if (store.vehicle(vehicleId) == null) return@withLock null
        val profile = store.profile()
        val now = clock.nowMs()
        val allFixes = store.fixes.fixesFor(shiftId)
            .filter { it.recordedAt in startedAt..endedAt }
        val base = cur.copy(
            vehicleId = vehicleId,
            startedAt = startedAt,
            endedAt = endedAt,
            localDate = dayOf(startedAt, profile.timezone).toString(),
            matchedPolyline = if (startedAt != cur.startedAt || endedAt != cur.endedAt) null else cur.matchedPolyline,
            enrichmentState = if (startedAt != cur.startedAt || endedAt != cur.endedAt) EnrichmentState.NONE else cur.enrichmentState,
            updatedAt = now,
        )
        if (allFixes.isNotEmpty()) {
            val existingTrips = store.trips(shiftId)
            val (updated, autoTrips) = computeShiftRecord(base, endedAt, allFixes, emptyList(), existingTrips, autoClosed = false)
            val manualTrips = existingTrips.filter { it.source == TripSource.MANUAL }
            val merged = mergeManualIntoDistances(updated, manualTrips)
            store.transaction {
                store.upsertShift(merged)
                store.replaceAutoTrips(shiftId, autoTrips)
            }
            if (merged.rawPolyline != null && merged.matchedPolyline == null) onShiftReadyForEnrichment(shiftId)
            return@withLock merged
        }
        store.upsertShift(base)
        base
    }

    suspend fun deleteShift(shiftId: String): Boolean = lock.withLock {
        val cur = store.shift(shiftId) ?: return@withLock false
        if (cur.running) return@withLock false
        store.transaction {
            store.deleteFixesForShift(shiftId)
            store.deleteShift(shiftId)
        }
        true
    }

    suspend fun setTripKind(tripId: String, shiftId: String, kind: TripKind, purpose: String? = null): Boolean = lock.withLock {
        val curShift = store.shift(shiftId)?.takeIf { !it.running } ?: return@withLock false
        val trips = store.trips(shiftId)
        val target = trips.firstOrNull { it.id == tripId } ?: return@withLock false
        val now = clock.nowMs()
        val updatedTrip = target.copy(
            kind = kind,
            purpose = purpose?.trim() ?: target.purpose,
            editedAt = now,
        )
        val newList = trips.map { if (it.id == tripId) updatedTrip else it }
        val updatedShift = recalculateShiftTotalsFromTrips(curShift, newList, now)
        store.transaction {
            store.upsertTrip(updatedTrip)
            store.upsertShift(updatedShift)
        }
        true
    }

    /** Toggles an entire single-leg shift between Business and Personal in 1 tap. */
    suspend fun setWholeShiftKind(shiftId: String, kind: TripKind): Boolean = lock.withLock {
        val curShift = store.shift(shiftId)?.takeIf { !it.running } ?: return@withLock false
        val trips = store.trips(shiftId)
        val now = clock.nowMs()
        if (trips.isEmpty()) {
            val totalM = curShift.distances?.totalM ?: 0L
            val distances = if (kind == TripKind.PERSONAL) Distances(totalM, 0L, totalM) else Distances(totalM, totalM, 0L)
            store.upsertShift(curShift.copy(distances = distances, updatedAt = now))
            return@withLock true
        }
        val updatedTrips = trips.map { it.copy(kind = kind, editedAt = now) }
        val updatedShift = recalculateShiftTotalsFromTrips(curShift, updatedTrips, now)
        store.transaction {
            for (t in updatedTrips) store.upsertTrip(t)
            store.upsertShift(updatedShift)
        }
        true
    }

    suspend fun addManualTrip(shiftId: String, distanceM: Long, kind: TripKind, purpose: String): Boolean = lock.withLock {
        if (distanceM <= 0L) return@withLock false
        val curShift = store.shift(shiftId)?.takeIf { !it.running } ?: return@withLock false
        val now = clock.nowMs()
        val end = curShift.endedAt ?: now
        val trip = TripRecord(
            id = newId(),
            shiftId = shiftId,
            kind = kind,
            source = TripSource.MANUAL,
            startedAt = end,
            endedAt = end,
            distanceM = distanceM,
            purpose = purpose.trim().ifEmpty { if (kind == TripKind.PERSONAL) "Personal" else "Business" },
            editedAt = now,
        )
        val allTrips = store.trips(shiftId) + trip
        val updatedShift = recalculateShiftTotalsFromTrips(curShift, allTrips, now)
        store.transaction {
            store.upsertTrip(trip)
            store.upsertShift(updatedShift)
        }
        true
    }

    suspend fun setOdometer(shiftId: String, kind: OdometerKind, readingM: Long?): Boolean = lock.withLock {
        val cur = store.shift(shiftId) ?: return@withLock false
        val now = clock.nowMs()
        store.transaction {
            if (readingM == null || readingM <= 0L) {
                store.deleteOdometer(shiftId, kind)
            } else {
                store.upsertOdometer(OdometerRecord(shiftId, kind, readingM, now))
            }
            store.upsertShift(cur.copy(updatedAt = now))
        }
        true
    }

    suspend fun setNotes(shiftId: String, notes: String): Boolean = lock.withLock {
        val cur = store.shift(shiftId) ?: return@withLock false
        val clean = notes.trim().take(1000).ifEmpty { null }
        store.upsertShift(cur.copy(notes = clean, updatedAt = clock.nowMs()))
        true
    }

    suspend fun addVehicle(name: String, kind: String = "car"): VehicleRecord? = lock.withLock {
        val clean = name.trim().take(60).ifEmpty { return@withLock null }
        val now = clock.nowMs()
        val v = VehicleRecord(id = newId(), name = clean, kind = kind, createdAt = now)
        store.transaction {
            store.upsertVehicle(v)
            if (store.kvGet(K_LAST_VEHICLE) == null) store.kvPut(K_LAST_VEHICLE, v.id)
        }
        v
    }

    suspend fun updateVehicle(id: String, name: String, kind: String, archived: Boolean): Boolean = lock.withLock {
        val cur = store.vehicle(id) ?: return@withLock false
        val clean = name.trim().take(60).ifEmpty { return@withLock false }
        val activeOthers = store.vehicles().count { it.active && it.id != id }
        // Never allow archiving the sole remaining active vehicle.
        val archivedAt = if (archived && activeOthers > 0) (cur.archivedAt ?: clock.nowMs()) else null
        store.upsertVehicle(cur.copy(name = clean, kind = kind, archivedAt = archivedAt))
        true
    }

    val commands: ShiftCommands = object : ShiftCommands {
        override suspend fun endShift(): CommandOutcome {
            end()
            return CommandOutcome.DONE
        }

        override suspend fun startShiftFromMovement(): CommandOutcome {
            if (running() != null) return CommandOutcome.DONE
            val vid = defaultVehicleId() ?: return CommandOutcome.OPEN_APP
            val mov = store.movements.recordingMovement() ?: adoptableMovement() ?: return CommandOutcome.OPEN_APP
            return when (startFromMovement(mov.movementId, vid)) {
                is StartResult.Started, is StartResult.AlreadyRunning -> CommandOutcome.DONE
                else -> CommandOutcome.OPEN_APP
            }
        }
    }

    private suspend fun resolveVehicleId(requested: String?): String? {
        if (requested != null && store.vehicle(requested)?.active == true) return requested
        return defaultVehicleId()
    }

    private suspend fun computeAndPersistShift(
        cur: ShiftRecord,
        endedAt: Long,
        fixes: List<RecordedFix>,
        interruptions: List<Interruption>,
        autoClosed: Boolean,
    ): ShiftRecord {
        val existingTrips = store.trips(cur.id)
        val (computed, autoTrips) = computeShiftRecord(cur, endedAt, fixes, interruptions, existingTrips, autoClosed)
        val manualTrips = existingTrips.filter { it.source == TripSource.MANUAL }
        val merged = mergeManualIntoDistances(computed, manualTrips)
        store.transaction {
            store.upsertShift(merged)
            store.replaceAutoTrips(cur.id, autoTrips)
        }
        return merged
    }

    private fun computeShiftRecord(
        cur: ShiftRecord,
        endedAt: Long,
        fixes: List<RecordedFix>,
        interruptions: List<Interruption>,
        existingTrips: List<TripRecord>,
        autoClosed: Boolean,
    ): Pair<ShiftRecord, List<TripRecord>> {
        val now = clock.nowMs()
        val result = ShiftRun.run(cur.id, cur.startedAt, endedAt, fixes, interruptions, existingTrips, autoClosed)
        if (result == null) {
            return cur.copy(
                status = ShiftStatus.ENDED,
                endedAt = endedAt,
                distances = Distances(0L, 0L, 0L),
                autoClosed = autoClosed,
                updatedAt = now,
            ) to emptyList()
        }
        val routePoints = result.route.map { RoutePoint(it.latE7.toLong(), it.lonE7.toLong(), it.t) }
        val encoded = Polyline.encode(routePoints).ifEmpty { null }
        val autoTrips = result.trips.map { t ->
            val prev = existingTrips.firstOrNull { it.id == t.tripKey }
            TripRecord(
                id = t.tripKey,
                shiftId = cur.id,
                kind = prev?.kind ?: ShiftRun.toTripKind(t.kind),
                source = TripSource.AUTO,
                startedAt = t.startedAt,
                endedAt = t.endedAt,
                startLatE7 = t.startLatE7.toLong(),
                startLonE7 = t.startLonE7.toLong(),
                endLatE7 = t.endLatE7.toLong(),
                endLonE7 = t.endLonE7.toLong(),
                startLabel = prev?.startLabel,
                endLabel = prev?.endLabel,
                distanceM = t.distanceM,
                purpose = prev?.purpose ?: "",
                editedAt = prev?.editedAt,
            )
        }
        val totalM = result.totals.totalM
        val personalM = autoTrips.filter { it.kind == TripKind.PERSONAL }.sumOf { it.distanceM }.coerceAtMost(totalM)
        val businessM = (totalM - personalM).coerceAtLeast(0L)
        val updated = cur.copy(
            status = ShiftStatus.ENDED,
            endedAt = endedAt,
            distances = Distances(totalM = totalM, businessM = businessM, personalM = personalM),
            rawPolyline = encoded,
            enrichmentState = if (encoded != null) EnrichmentState.PENDING else EnrichmentState.NONE,
            autoClosed = autoClosed,
            updatedAt = now,
        )
        return updated to autoTrips
    }

    private fun mergeManualIntoDistances(shift: ShiftRecord, manualTrips: List<TripRecord>): ShiftRecord {
        if (manualTrips.isEmpty()) return shift
        val base = shift.distances ?: Distances(0L, 0L, 0L)
        val addBiz = manualTrips.filter { it.kind == TripKind.BUSINESS }.sumOf { it.distanceM }
        val addPers = manualTrips.filter { it.kind == TripKind.PERSONAL }.sumOf { it.distanceM }
        return shift.copy(
            distances = Distances(
                totalM = base.totalM + addBiz + addPers,
                businessM = base.businessM + addBiz,
                personalM = base.personalM + addPers,
            ),
        )
    }

    private fun recalculateShiftTotalsFromTrips(shift: ShiftRecord, trips: List<TripRecord>, now: Long): ShiftRecord {
        val autoTotal = shift.distances?.let { d ->
            val oldManual = trips.filter { it.source == TripSource.MANUAL }
            // Recompute strictly from trips sum so manual + auto legs always add up cleanly.
            d.totalM.takeIf { oldManual.isEmpty() }
        }
        val sumM = trips.sumOf { it.distanceM }
        val totalM = maxOf(autoTotal ?: 0L, sumM)
        val personalM = trips.filter { it.kind == TripKind.PERSONAL }.sumOf { it.distanceM }.coerceAtMost(totalM)
        val businessM = (totalM - personalM).coerceAtLeast(0L)
        return shift.copy(
            distances = Distances(totalM = totalM, businessM = businessM, personalM = personalM),
            updatedAt = now,
        )
    }

    companion object {
        const val AUTO_CLOSE_AFTER_MS = 12 * 60 * 60_000L
        const val ADOPTABLE_WINDOW_MS = 25 * 60_000L
        const val MIN_ADOPT_DISTANCE_M = 150L
        const val K_LAST_VEHICLE = "shift.lastVehicle"
    }
}
