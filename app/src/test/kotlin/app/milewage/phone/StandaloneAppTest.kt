package app.milewage.phone

import app.milewage.core.format.DistanceUnit
import app.milewage.core.shift.Distances
import app.milewage.core.shift.ShiftRecord
import app.milewage.core.shift.ShiftStatus
import app.milewage.core.shift.UserProfile
import app.milewage.phone.export.MileageReportData
import app.milewage.phone.export.ReportExporter
import app.milewage.phone.export.ReportRow
import app.milewage.phone.logic.RouteProjection
import app.milewage.phone.ui.shifts.parseLocalWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StandaloneAppTest {
    @Test
    fun csvReportOmitsDeductionColumnsWhenRateIsNullAndIncludesThemWhenSet() {
        val shift = ShiftRecord(
            id = "s-1",
            vehicleId = "v-1",
            status = ShiftStatus.ENDED,
            startedAt = 1_765_000_000_000L,
            endedAt = 1_765_003_600_000L,
            localDate = "2026-12-06",
            distances = Distances(totalM = 20_000L, businessM = 15_000L, personalM = 5_000L),
            startLabel = "Queen St W",
            endLabel = "Front St W",
            notes = "Client drop, #1",
            updatedAt = 1_765_003_600_000L,
        )

        val noRateProfile = UserProfile(onboardingDone = true, distanceUnit = DistanceUnit.KM, rateMinorPerUnit = null)
        val noRateCsv = ReportExporter.buildCsv(
            MileageReportData(
                fromDate = "2026-12-01",
                toDate = "2026-12-31",
                vehicleFilterLabel = "All vehicles",
                profile = noRateProfile,
                rows = listOf(ReportRow(shift, "My car", 10_000_000L, 10_020_000L, null)),
                totalM = 20_000L,
                businessM = 15_000L,
                personalM = 5_000L,
                deductionMinor = null,
            ),
        ).decodeToString()
        assertFalse(noRateCsv.contains("deduction"))
        assertTrue(noRateCsv.contains("\"Client drop, #1\""))
        assertTrue(noRateCsv.contains("15.0,5.0,20.0"))

        val withRateProfile = noRateProfile.copy(rateMinorPerUnit = 68L, currency = "CAD")
        val withRateCsv = ReportExporter.buildCsv(
            MileageReportData(
                fromDate = "2026-12-01",
                toDate = "2026-12-31",
                vehicleFilterLabel = "All vehicles",
                profile = withRateProfile,
                rows = listOf(ReportRow(shift, "My car", null, null, 1_020L)),
                totalM = 20_000L,
                businessM = 15_000L,
                personalM = 5_000L,
                deductionMinor = 1_020L,
            ),
        ).decodeToString()
        assertTrue(withRateCsv.contains("deduction,currency"))
        assertTrue(withRateCsv.contains("$10.20,CAD"))
    }

    @Test
    fun parseLocalWindowHandlesSameDayAndOvernightMidnightCrossings() {
        val day = parseLocalWindow("2026-12-29", "09:00", "11:30", "America/Toronto")
        assertNotNull(day)
        assertEquals(150 * 60_000L, day.second - day.first)

        val overnight = parseLocalWindow("2026-12-29", "23:00", "01:00", "America/Toronto")
        assertNotNull(overnight)
        assertEquals(120 * 60_000L, overnight.second - overnight.first)
    }

    @Test
    fun routeProjectionFitsTwoOrMoreCoordinatesSafely() {
        val proj = RouteProjection.fit(
            listOf(436_532_200L to -793_831_800L, 436_701_900L to -794_102_400L),
            width = 300f,
            height = 200f,
            pad = 20f,
        )
        assertNotNull(proj)
    }
}
