package app.milewage.core.shift

import app.milewage.core.tracking.ClockSkew
import app.milewage.core.tracking.Interruption
import app.milewage.core.tracking.RecordedFix
import app.milewage.engine.Fix
import app.milewage.engine.ShiftInput
import app.milewage.engine.ShiftResult
import app.milewage.engine.TripEdit
import app.milewage.engine.lastFixEnd
import app.milewage.engine.processShift
import app.milewage.engine.Interruption as EngineInterruption
import app.milewage.engine.Segmenter as EngineSegmenter
import app.milewage.engine.TripKind as EngineTripKind

/** Pure engine adapter: converts local GNSS fixes into trips, distances, and a simplified route. */
object ShiftRun {
    fun toFix(f: RecordedFix): Fix = Fix(
        seq = f.seq,
        recordedAt = f.recordedAt,
        latE7 = f.latE7.toInt(),
        lonE7 = f.lonE7.toInt(),
        accuracyM = f.accuracyM.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        speedDmps = f.speedDmps?.toInt(),
        bearingDeg = f.bearingDeg?.toInt(),
        altitudeM = f.altitudeM?.toInt(),
    )

    fun toTripKind(engineKind: EngineTripKind): TripKind =
        if (engineKind == EngineTripKind.PERSONAL) TripKind.PERSONAL else TripKind.BUSINESS

    fun toEngineKind(kind: TripKind): EngineTripKind =
        if (kind == TripKind.PERSONAL) EngineTripKind.PERSONAL else EngineTripKind.ACTIVE

    fun editsOf(trips: List<TripRecord>): List<TripEdit> = trips
        .filter { it.source == TripSource.AUTO && it.editedAt != null }
        .map { TripEdit(it.id, toEngineKind(it.kind), it.purpose.ifBlank { "Business" }) }

    fun run(
        shiftId: String,
        startedAt: Long,
        endedAt: Long,
        fixes: List<RecordedFix>,
        interruptions: List<Interruption> = emptyList(),
        existingTrips: List<TripRecord> = emptyList(),
        autoClosed: Boolean = false,
    ): ShiftResult? {
        if (fixes.isEmpty()) return null
        val input = ShiftInput(
            shiftClientId = shiftId,
            startedAt = startedAt,
            endedAt = endedAt,
            fixes = fixes.map(::toFix),
            segmenter = EngineSegmenter.STOPS,
            interruptions = interruptions.map { EngineInterruption(it.fromMs, it.toMs) },
            edits = editsOf(existingTrips),
            autoClosed = autoClosed,
            clockSkewMs = ClockSkew.medianPhoneMinusGnssMs(fixes),
        )
        return try {
            processShift(input)
        } catch (_: RuntimeException) {
            null
        }
    }

    fun autoCloseEnd(startedAt: Long, fixes: List<RecordedFix>): Long =
        lastFixEnd(fixes.map(::toFix), startedAt) ?: startedAt
}
