package app.milewage.data.db

import androidx.room3.withWriteTransaction
import app.milewage.core.backup.BackupBundle
import app.milewage.core.format.DistanceUnit
import app.milewage.core.format.TimeFormat
import app.milewage.core.shift.Distances
import app.milewage.core.shift.EnrichmentState
import app.milewage.core.shift.OdometerKind
import app.milewage.core.shift.OdometerRecord
import app.milewage.core.shift.RoutePoint
import app.milewage.core.shift.ShiftRecord
import app.milewage.core.shift.ShiftStatus
import app.milewage.core.shift.StandaloneStore
import app.milewage.core.shift.TripKind
import app.milewage.core.shift.TripRecord
import app.milewage.core.shift.TripSource
import app.milewage.core.shift.UserProfile
import app.milewage.core.shift.VehicleRecord
import app.milewage.core.tracking.FixStore
import app.milewage.core.tracking.Interruption
import app.milewage.core.tracking.InterruptionLog
import app.milewage.core.tracking.InterruptionReason
import app.milewage.core.tracking.MovementRecord
import app.milewage.core.tracking.MovementStatus
import app.milewage.core.tracking.MovementStore
import app.milewage.core.tracking.RecordedFix
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import java.util.TimeZone

class RoomStandaloneStore(private val db: StandaloneDatabase) : StandaloneStore {
    val dao: StoreDao = db.dao()

    override suspend fun <T> transaction(block: suspend () -> T): T = db.withWriteTransaction { block() }

    // Profile ---------------------------------------------------------------------------------

    fun profileFlow(): Flow<UserProfile> = dao.kvFlow().map { rows ->
        profileFromMap(rows.associate { it.key to it.value })
    }

    override suspend fun profile(): UserProfile {
        val keys = listOf(
            K_ONBOARDING, K_UNIT, K_TIME_FMT, K_TZ, K_COUNTRY,
            K_WEEK_START, K_CURRENCY, K_RATE_MINOR, K_SNAP_ROADS, K_MAP_MATCH_URL, K_ODO_REMINDER,
        )
        val map = HashMap<String, String>()
        for (k in keys) dao.kvGet(k)?.let { map[k] = it }
        return profileFromMap(map)
    }

    override suspend fun saveProfile(profile: UserProfile) = transaction {
        dao.kvPut(KvEntity(K_ONBOARDING, profile.onboardingDone.toString()))
        dao.kvPut(KvEntity(K_UNIT, profile.distanceUnit.name))
        dao.kvPut(KvEntity(K_TIME_FMT, profile.timeFormat.name))
        dao.kvPut(KvEntity(K_TZ, profile.timezone))
        dao.kvPut(KvEntity(K_COUNTRY, profile.dateCountry))
        dao.kvPut(KvEntity(K_WEEK_START, profile.weekStart.toString()))
        dao.kvPut(KvEntity(K_CURRENCY, profile.currency))
        dao.kvPut(KvEntity(K_RATE_MINOR, profile.rateMinorPerUnit?.toString() ?: ""))
        dao.kvPut(KvEntity(K_SNAP_ROADS, profile.snapToRoads.toString()))
        dao.kvPut(KvEntity(K_MAP_MATCH_URL, profile.mapMatchUrl))
        dao.kvPut(KvEntity(K_ODO_REMINDER, profile.odometerReminder.toString()))
    }

    private fun profileFromMap(m: Map<String, String>): UserProfile {
        val defaultZone = TimeZone.getDefault().id.ifBlank { "UTC" }
        val localeCountry = java.util.Locale.getDefault().country.uppercase().ifBlank { "CA" }
        val defaultUnit = if (localeCountry in setOf("US", "GB", "LR", "MM")) DistanceUnit.MI else DistanceUnit.KM
        val defaultCurrency = when (localeCountry) {
            "US" -> "USD"
            "GB" -> "GBP"
            "CA" -> "CAD"
            "AU" -> "AUD"
            else -> runCatching { java.util.Currency.getInstance(java.util.Locale.getDefault()).currencyCode }.getOrDefault("USD")
        }
        return UserProfile(
            onboardingDone = m[K_ONBOARDING]?.toBooleanStrictOrNull() ?: false,
            distanceUnit = m[K_UNIT]?.let { runCatching { DistanceUnit.valueOf(it) }.getOrNull() } ?: defaultUnit,
            timeFormat = m[K_TIME_FMT]?.let { runCatching { TimeFormat.valueOf(it) }.getOrNull() } ?: TimeFormat.H24,
            timezone = m[K_TZ]?.takeIf { it.isNotBlank() } ?: defaultZone,
            dateCountry = m[K_COUNTRY]?.takeIf { it.isNotBlank() } ?: localeCountry,
            weekStart = m[K_WEEK_START]?.toIntOrNull()?.takeIf { it in 0..1 } ?: 1,
            currency = m[K_CURRENCY]?.takeIf { it.isNotBlank() } ?: defaultCurrency,
            rateMinorPerUnit = m[K_RATE_MINOR]?.toLongOrNull()?.takeIf { it > 0L },
            snapToRoads = m[K_SNAP_ROADS]?.toBooleanStrictOrNull() ?: true,
            mapMatchUrl = m[K_MAP_MATCH_URL] ?: "",
            odometerReminder = m[K_ODO_REMINDER]?.toBooleanStrictOrNull() ?: false,
        )
    }

    // Vehicles --------------------------------------------------------------------------------

    override suspend fun vehicles(): List<VehicleRecord> = dao.vehicles().map(::toVehicle)

    override suspend fun vehicle(id: String): VehicleRecord? = dao.vehicle(id)?.let(::toVehicle)

    override suspend fun upsertVehicle(vehicle: VehicleRecord) = dao.upsertVehicle(vehicle.toEntity())

    // Shifts ----------------------------------------------------------------------------------

    override suspend fun runningShift(): ShiftRecord? = dao.runningShift()?.let(::toShift)

    override suspend fun shift(id: String): ShiftRecord? = dao.shift(id)?.let(::toShift)

    override suspend fun allShifts(): List<ShiftRecord> = dao.allShifts().map(::toShift)

    override suspend fun shiftsInDateRange(fromDate: String, toDate: String): List<ShiftRecord> =
        dao.shiftsInDateRange(fromDate, toDate).map(::toShift)

    override suspend fun upsertShift(shift: ShiftRecord) = dao.upsertShift(shift.toEntity())

    override suspend fun deleteShift(id: String) = dao.deleteShift(id)

    // Trips -----------------------------------------------------------------------------------

    override suspend fun trips(shiftId: String): List<TripRecord> = dao.trips(shiftId).map(::toTrip)

    override suspend fun replaceAutoTrips(shiftId: String, trips: List<TripRecord>) = transaction {
        dao.deleteAutoTrips(shiftId)
        if (trips.isNotEmpty()) dao.upsertTrips(trips.map { it.toEntity() })
    }

    override suspend fun upsertTrip(trip: TripRecord) = dao.upsertTrip(trip.toEntity())

    override suspend fun deleteTrip(tripId: String) = dao.deleteTrip(tripId)

    // Odometer --------------------------------------------------------------------------------

    override suspend fun odometer(shiftId: String): List<OdometerRecord> = dao.odometer(shiftId).map(::toOdometer)

    override suspend fun allOdometer(): List<OdometerRecord> = dao.allOdometer().map(::toOdometer)

    override suspend fun upsertOdometer(record: OdometerRecord) =
        dao.upsertOdometer(OdometerEntity(record.shiftId, record.kind.wire, record.readingM, record.recordedAt))

    override suspend fun deleteOdometer(shiftId: String, kind: OdometerKind) =
        dao.deleteOdometer(shiftId, kind.wire)

    // KV & Restore ----------------------------------------------------------------------------

    override suspend fun kvGet(key: String): String? = dao.kvGet(key)

    override suspend fun kvPut(key: String, value: String) = dao.kvPut(KvEntity(key, value))

    override suspend fun clearAllForRestore() = transaction {
        dao.clearFixes()
        dao.clearShifts()
        dao.clearVehicles()
    }

    // FixStore & InterruptionLog & MovementStore ----------------------------------------------

    override suspend fun readFixes(shiftId: String, afterSeq: Long, limit: Int): List<RecordedFix> =
        dao.readFixes(shiftId, afterSeq, limit).map(::toFix)

    override suspend fun deleteFixesForShift(shiftId: String) =
        dao.deleteFixesForShift(shiftId)

    override val fixes: FixStore = object : FixStore {
        override suspend fun append(shiftClientId: String, fixes: List<RecordedFix>): List<RecordedFix> {
            if (fixes.isEmpty()) return emptyList()
            val entities = fixes.map { f ->
                FixEntity(
                    shiftClientId = shiftClientId,
                    recordedAt = f.recordedAt,
                    latE7 = f.latE7,
                    lonE7 = f.lonE7,
                    accuracyM = f.accuracyM,
                    speedDmps = f.speedDmps,
                    bearingDeg = f.bearingDeg,
                    altitudeM = f.altitudeM,
                    provider = f.provider,
                    elapsedRealtimeMs = f.elapsedRealtimeMs,
                    phoneTimeMs = f.phoneTimeMs,
                )
            }
            val ids = dao.insertFixes(entities)
            return fixes.mapIndexed { idx, f -> f.copy(seq = ids[idx], shiftClientId = shiftClientId) }
        }

        override suspend fun fixesFor(shiftClientId: String): List<RecordedFix> =
            dao.allFixes(shiftClientId).map(::toFix)

        override suspend fun lastSeq(shiftClientId: String): Long? =
            dao.lastFixSeq(shiftClientId)
    }

    val interruptionLog: InterruptionLog = object : InterruptionLog {
        override suspend fun record(shiftClientId: String, interruption: Interruption) {
            dao.insertInterruption(
                InterruptionEntity(
                    shiftClientId = shiftClientId,
                    fromMs = interruption.fromMs,
                    toMs = interruption.toMs,
                    reason = interruption.reason.name,
                ),
            )
        }

        override suspend fun list(shiftClientId: String): List<Interruption> =
            dao.interruptions(shiftClientId).map {
                val r = InterruptionReason.entries.firstOrNull { e -> e.name.equals(it.reason, ignoreCase = true) }
                    ?: InterruptionReason.SERVICE_RESTARTED
                Interruption(it.fromMs, it.toMs, r)
            }

        override suspend fun clear(shiftClientId: String) = dao.deleteInterruptions(shiftClientId)
    }

    override val movements: MovementStore = object : MovementStore {
        override suspend fun upsertMovement(movement: MovementRecord) {
            val routeJson = movement.route.takeIf { it.isNotEmpty() }?.let {
                BackupBundle.json.encodeToString(ListSerializer(RoutePoint.serializer()), it)
            }
            dao.upsertMovement(
                MovementEntity(
                    movementId = movement.movementId,
                    status = movement.status.wire,
                    startedAt = movement.startedAt,
                    endedAt = movement.endedAt,
                    lastMovingAt = movement.lastMovingAt,
                    distanceM = movement.distanceM,
                    fixCount = movement.fixCount,
                    routeJson = routeJson,
                    claimedShiftId = movement.claimedShiftId,
                    updatedAt = movement.updatedAt,
                ),
            )
        }

        override suspend fun movement(movementId: String): MovementRecord? =
            dao.movement(movementId)?.let(::toMovement)

        override suspend fun recordingMovement(): MovementRecord? =
            dao.recordingMovement()?.let(::toMovement)

        override suspend fun availableMovements(limit: Int): List<MovementRecord> =
            dao.availableMovements(limit).map(::toMovement)

        override suspend fun appendFixes(movementId: String, fixes: List<RecordedFix>): List<RecordedFix> {
            if (fixes.isEmpty()) return emptyList()
            val entities = fixes.map { f ->
                MovementFixEntity(
                    movementId = movementId,
                    recordedAt = f.recordedAt,
                    latE7 = f.latE7,
                    lonE7 = f.lonE7,
                    accuracyM = f.accuracyM,
                    speedDmps = f.speedDmps,
                    bearingDeg = f.bearingDeg,
                    altitudeM = f.altitudeM,
                    provider = f.provider,
                    elapsedRealtimeMs = f.elapsedRealtimeMs,
                    phoneTimeMs = f.phoneTimeMs,
                )
            }
            val seqs = dao.insertMovementFixes(entities)
            return fixes.mapIndexed { idx, f -> f.copy(seq = seqs[idx], shiftClientId = movementId) }
        }

        override suspend fun fixesFor(movementId: String): List<RecordedFix> =
            dao.movementFixes(movementId).map {
                RecordedFix(
                    seq = it.seq,
                    shiftClientId = it.movementId,
                    recordedAt = it.recordedAt,
                    latE7 = it.latE7,
                    lonE7 = it.lonE7,
                    accuracyM = it.accuracyM,
                    speedDmps = it.speedDmps,
                    bearingDeg = it.bearingDeg,
                    altitudeM = it.altitudeM,
                    provider = it.provider,
                    elapsedRealtimeMs = it.elapsedRealtimeMs,
                    phoneTimeMs = it.phoneTimeMs,
                )
            }

        override suspend fun trimFixesAfter(movementId: String, maxTimestampMs: Long) =
            dao.trimMovementFixesAfter(movementId, maxTimestampMs)

        override suspend fun deleteFixes(movementId: String) = dao.deleteMovementFixes(movementId)

        override suspend fun deleteMovement(movementId: String) = dao.deleteMovement(movementId)

        override suspend fun pruneOld(endedBeforeMs: Long, keepAtMost: Int): Int {
            val rows = dao.nonRecordingMovements()
            var removed = 0
            rows.forEachIndexed { idx, m ->
                val endedAt = m.endedAt ?: m.updatedAt
                val st = MovementStatus.of(m.status)
                if (endedAt < endedBeforeMs || st == MovementStatus.CLAIMED || st == MovementStatus.DISMISSED || idx >= keepAtMost) {
                    dao.deleteMovementFixes(m.movementId)
                    dao.deleteMovement(m.movementId)
                    removed++
                }
            }
            return removed
        }
    }

    companion object {
        private const val K_ONBOARDING = "profile.onboardingDone"
        private const val K_UNIT = "profile.unit"
        private const val K_TIME_FMT = "profile.timeFormat"
        private const val K_TZ = "profile.timezone"
        private const val K_COUNTRY = "profile.dateCountry"
        private const val K_WEEK_START = "profile.weekStart"
        private const val K_CURRENCY = "profile.currency"
        private const val K_RATE_MINOR = "profile.rateMinor"
        private const val K_SNAP_ROADS = "profile.snapToRoads"
        private const val K_MAP_MATCH_URL = "profile.mapMatchUrl"
        private const val K_ODO_REMINDER = "profile.odometerReminder"

        fun toVehicle(e: VehicleEntity) = VehicleRecord(e.id, e.name, e.kind, e.archivedAt, e.createdAt)
        fun VehicleRecord.toEntity() = VehicleEntity(id, name, kind, archivedAt, createdAt)

        fun toShift(e: ShiftEntity) = ShiftRecord(
            id = e.id,
            vehicleId = e.vehicleId,
            status = ShiftStatus.of(e.status),
            startedAt = e.startedAt,
            endedAt = e.endedAt,
            localDate = e.localDate,
            distances = if (e.totalM != null) Distances(e.totalM, e.businessM ?: e.totalM, e.personalM ?: 0L) else null,
            rawPolyline = e.rawPolyline,
            matchedPolyline = e.matchedPolyline,
            startLabel = e.startLabel,
            endLabel = e.endLabel,
            enrichmentState = EnrichmentState.of(e.enrichmentState),
            autoClosed = e.autoClosed,
            notes = e.notes,
            updatedAt = e.updatedAt,
        )

        fun ShiftRecord.toEntity() = ShiftEntity(
            id = id,
            vehicleId = vehicleId,
            status = status.wire,
            startedAt = startedAt,
            endedAt = endedAt,
            localDate = localDate,
            totalM = distances?.totalM,
            businessM = distances?.businessM,
            personalM = distances?.personalM,
            rawPolyline = rawPolyline,
            matchedPolyline = matchedPolyline,
            startLabel = startLabel,
            endLabel = endLabel,
            enrichmentState = enrichmentState.wire,
            autoClosed = autoClosed,
            notes = notes,
            updatedAt = updatedAt,
        )

        fun toTrip(e: TripEntity) = TripRecord(
            id = e.id,
            shiftId = e.shiftId,
            kind = TripKind.of(e.kind),
            source = TripSource.of(e.source),
            startedAt = e.startedAt,
            endedAt = e.endedAt,
            startLatE7 = e.startLatE7,
            startLonE7 = e.startLonE7,
            endLatE7 = e.endLatE7,
            endLonE7 = e.endLonE7,
            startLabel = e.startLabel,
            endLabel = e.endLabel,
            distanceM = e.distanceM,
            purpose = e.purpose,
            editedAt = e.editedAt,
        )

        fun TripRecord.toEntity() = TripEntity(
            id = id,
            shiftId = shiftId,
            kind = kind.wire,
            source = source.wire,
            startedAt = startedAt,
            endedAt = endedAt,
            startLatE7 = startLatE7,
            startLonE7 = startLonE7,
            endLatE7 = endLatE7,
            endLonE7 = endLonE7,
            startLabel = startLabel,
            endLabel = endLabel,
            distanceM = distanceM,
            purpose = purpose,
            editedAt = editedAt,
        )

        fun toOdometer(e: OdometerEntity) = OdometerRecord(
            shiftId = e.shiftId,
            kind = OdometerKind.of(e.kind) ?: OdometerKind.SHIFT_START,
            readingM = e.readingM,
            recordedAt = e.recordedAt,
        )

        fun toFix(e: FixEntity) = RecordedFix(
            seq = e.seq,
            shiftClientId = e.shiftClientId,
            recordedAt = e.recordedAt,
            latE7 = e.latE7,
            lonE7 = e.lonE7,
            accuracyM = e.accuracyM,
            speedDmps = e.speedDmps,
            bearingDeg = e.bearingDeg,
            altitudeM = e.altitudeM,
            provider = e.provider,
            elapsedRealtimeMs = e.elapsedRealtimeMs,
            phoneTimeMs = e.phoneTimeMs,
        )

        fun toMovement(e: MovementEntity): MovementRecord {
            val route = e.routeJson?.takeIf { it.isNotBlank() }?.let {
                runCatching { BackupBundle.json.decodeFromString(ListSerializer(RoutePoint.serializer()), it) }.getOrNull()
            } ?: emptyList()
            return MovementRecord(
                movementId = e.movementId,
                status = MovementStatus.of(e.status),
                startedAt = e.startedAt,
                endedAt = e.endedAt,
                lastMovingAt = e.lastMovingAt,
                distanceM = e.distanceM,
                fixCount = e.fixCount,
                route = route,
                claimedShiftId = e.claimedShiftId,
                updatedAt = e.updatedAt,
            )
        }
    }
}
