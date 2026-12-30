package app.milewage.core.shift

import app.milewage.core.format.DistanceUnit
import app.milewage.core.format.dayOf
import app.milewage.core.tracking.RecordedFix
import app.milewage.engine.LiveAccumulator
import app.milewage.engine.createLiveAccumulator
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlin.math.roundToLong

data class PeriodSummary(
    val from: String,
    val to: String,
    val shifts: Int,
    val totalM: Long,
    val businessM: Long,
    val personalM: Long,
    /** Null when the user has not set a mileage rate (UI hides money cells cleanly). */
    val deductionMinor: Long?,
)

data class HomeSummary(
    val day: PeriodSummary,
    val week: PeriodSummary,
    val month: PeriodSummary,
    val year: PeriodSummary,
)

/** Universal rate calculator: optional flat rate in minor currency units per km or mile. */
object RateCalculator {
    fun deductionMinor(businessM: Long, rateMinorPerUnit: Long?, unit: DistanceUnit): Long? {
        val rate = rateMinorPerUnit?.takeIf { it > 0L } ?: return null
        if (businessM <= 0L) return 0L
        return (businessM.toDouble() / unit.metres * rate.toDouble()).roundToLong()
    }
}

object Summaries {
    fun weekStart(date: String, weekStart: Int = 1): String {
        val d = LocalDate.parse(date)
        val first = if (weekStart == 0) DayOfWeek.SUNDAY else DayOfWeek.MONDAY
        val back = (d.dayOfWeek.isoDayNumber - first.isoDayNumber + 7) % 7
        return d.minus(DatePeriod(days = back)).toString()
    }

    fun summarize(
        rows: List<ShiftRecord>,
        today: String,
        profile: UserProfile,
    ): HomeSummary {
        val done = rows.filter { !it.running && it.distances != null }
        fun period(from: String, to: String = today): PeriodSummary {
            val inside = done.filter { it.localDate in from..to }
            val totalM = inside.sumOf { it.distances!!.totalM }
            val businessM = inside.sumOf { it.distances!!.businessM }
            val personalM = inside.sumOf { it.distances!!.personalM }
            return PeriodSummary(
                from = from,
                to = to,
                shifts = inside.size,
                totalM = totalM,
                businessM = businessM,
                personalM = personalM,
                deductionMinor = RateCalculator.deductionMinor(businessM, profile.rateMinorPerUnit, profile.distanceUnit),
            )
        }
        return HomeSummary(
            day = period(today),
            week = period(weekStart(today, profile.weekStart)),
            month = period("${today.take(7)}-01"),
            year = period("${today.take(4)}-01-01"),
        )
    }

    fun today(nowMs: Long, timezone: String): String = dayOf(nowMs, timezone).toString()
}

/** Incremental live distance accumulator for a running shift. */
class LiveTotals(private val read: suspend (shiftId: String, afterSeq: Long, limit: Int) -> List<RecordedFix>) {
    private var shiftId: String? = null
    private var acc: LiveAccumulator? = null
    private var lastSeq = 0L

    suspend fun distanceM(running: ShiftRecord): Long {
        if (shiftId != running.id) {
            shiftId = running.id
            acc = createLiveAccumulator(running.startedAt)
            lastSeq = 0L
        }
        val a = acc!!
        while (true) {
            val page = read(running.id, lastSeq, PAGE)
            for (f in page) a.push(ShiftRun.toFix(f))
            lastSeq = page.lastOrNull()?.seq ?: lastSeq
            if (page.size < PAGE) break
        }
        return a.runningTotalM()
    }

    private companion object {
        const val PAGE = 2_000
    }
}
