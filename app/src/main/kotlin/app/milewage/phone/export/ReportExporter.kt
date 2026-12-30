package app.milewage.phone.export

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import app.milewage.core.format.formatClock
import app.milewage.core.format.formatDay
import app.milewage.core.format.formatDistance
import app.milewage.core.format.formatDuration
import app.milewage.core.format.formatMoney
import app.milewage.core.shift.OdometerKind
import app.milewage.core.shift.OdometerRecord
import app.milewage.core.shift.RateCalculator
import app.milewage.core.shift.ShiftRecord
import app.milewage.core.shift.StandaloneStore
import app.milewage.core.shift.UserProfile
import app.milewage.core.shift.VehicleRecord
import kotlinx.datetime.LocalDate
import java.io.ByteArrayOutputStream
import java.io.File

data class ReportRow(
    val shift: ShiftRecord,
    val vehicleName: String,
    val odoStartM: Long?,
    val odoEndM: Long?,
    val deductionMinor: Long?,
)

data class MileageReportData(
    val fromDate: String,
    val toDate: String,
    val vehicleFilterLabel: String,
    val profile: UserProfile,
    val rows: List<ReportRow>,
    val totalM: Long,
    val businessM: Long,
    val personalM: Long,
    val deductionMinor: Long?,
)

/**
 * Generates audit-ready on-device PDF and RFC 4180 CSV mileage logs directly from SQLite.
 * Zero server, zero watermark, zero paywall.
 */
object ReportExporter {

    suspend fun loadReport(
        store: StandaloneStore,
        fromDate: String,
        toDate: String,
        vehicleId: String? = null,
    ): MileageReportData {
        val profile = store.profile()
        val vehicles = store.vehicles().associateBy(VehicleRecord::id)
        val odoByShift = store.allOdometer().groupBy(OdometerRecord::shiftId)
        val shifts = store.shiftsInDateRange(fromDate, toDate)
            .filter { !it.running && it.endedAt != null && (vehicleId == null || it.vehicleId == vehicleId) }
            .sortedBy { it.startedAt }

        val rows = shifts.map { s ->
            val odo = odoByShift[s.id].orEmpty()
            val bizM = s.distances?.businessM ?: 0L
            ReportRow(
                shift = s,
                vehicleName = vehicles[s.vehicleId]?.name ?: "Vehicle",
                odoStartM = odo.firstOrNull { it.kind == OdometerKind.SHIFT_START }?.readingM,
                odoEndM = odo.firstOrNull { it.kind == OdometerKind.SHIFT_END }?.readingM,
                deductionMinor = RateCalculator.deductionMinor(bizM, profile.rateMinorPerUnit, profile.distanceUnit),
            )
        }
        val totalM = rows.sumOf { it.shift.distances?.totalM ?: 0L }
        val businessM = rows.sumOf { it.shift.distances?.businessM ?: 0L }
        val personalM = rows.sumOf { it.shift.distances?.personalM ?: 0L }
        val deductionMinor = RateCalculator.deductionMinor(businessM, profile.rateMinorPerUnit, profile.distanceUnit)
        val vehicleLabel = if (vehicleId == null) "All vehicles" else (vehicles[vehicleId]?.name ?: "Selected vehicle")
        return MileageReportData(
            fromDate = fromDate,
            toDate = toDate,
            vehicleFilterLabel = vehicleLabel,
            profile = profile,
            rows = rows,
            totalM = totalM,
            businessM = businessM,
            personalM = personalM,
            deductionMinor = deductionMinor,
        )
    }

    fun buildCsv(report: MileageReportData): ByteArray {
        val p = report.profile
        val rateMinor = p.rateMinorPerUnit
        val hasRate = rateMinor != null && rateMinor > 0L
        val sb = StringBuilder()
        val headers = buildList {
            add("date")
            add("start_time")
            add("end_time")
            add("duration")
            add("vehicle")
            add("business_${p.distanceUnit.label}")
            add("personal_${p.distanceUnit.label}")
            add("total_${p.distanceUnit.label}")
            add("odometer_start_${p.distanceUnit.label}")
            add("odometer_end_${p.distanceUnit.label}")
            if (hasRate) {
                add("deduction")
                add("currency")
            }
            add("start_location")
            add("end_location")
            add("notes")
        }
        sb.appendLine(headers.joinToString(",") { csvCell(it) })

        for (r in report.rows) {
            val s = r.shift
            val d = s.distances
            val cells = buildList {
                add(s.localDate)
                add(formatClock(s.startedAt, p.timezone, p.timeFormat))
                add(s.endedAt?.let { formatClock(it, p.timezone, p.timeFormat) } ?: "")
                add(formatDuration(s.startedAt, s.endedAt))
                add(r.vehicleName)
                add(plainUnit(d?.businessM ?: 0L, p))
                add(plainUnit(d?.personalM ?: 0L, p))
                add(plainUnit(d?.totalM ?: 0L, p))
                add(r.odoStartM?.let { plainUnit(it, p) } ?: "")
                add(r.odoEndM?.let { plainUnit(it, p) } ?: "")
                if (hasRate) {
                    add(r.deductionMinor?.let { formatMoney(it, p.currency) } ?: "")
                    add(p.currency)
                }
                add(s.startLabel.orEmpty())
                add(s.endLabel.orEmpty())
                add(s.notes.orEmpty())
            }
            sb.appendLine(cells.joinToString(",") { csvCell(it) })
        }
        return sb.toString().encodeToByteArray()
    }

    fun buildPdf(report: MileageReportData): ByteArray {
        val doc = PdfDocument()
        val pageWidth = 612 // US Letter 8.5x11 in points (72 dpi)
        val pageHeight = 792
        val margin = 36f
        val p = report.profile
        val rateMinor = p.rateMinorPerUnit
        val hasRate = rateMinor != null && rateMinor > 0L

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(16, 18, 20)
            textSize = 18f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(95, 99, 105)
            textSize = 10f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(95, 99, 105)
            textSize = 9f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(16, 18, 20)
            textSize = 13f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(24, 26, 29)
            textSize = 9f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val linePaint = Paint().apply {
            color = Color.rgb(220, 222, 226)
            strokeWidth = 0.8f
        }
        val accentPaint = Paint().apply {
            color = Color.rgb(255, 194, 31) // Lane yellow header bar
            strokeWidth = 3f
        }

        var pageNumber = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
        var canvas = page.canvas
        var y = margin

        // Header
        canvas.drawLine(margin, y, margin + 32f, y, accentPaint)
        y += 20f
        canvas.drawText("MileWage Mileage Report", margin, y, titlePaint)
        y += 16f
        val rangeLabel = "${prettyDate(report.fromDate, p.dateCountry)} – ${prettyDate(report.toDate, p.dateCountry)}  ·  ${report.vehicleFilterLabel}"
        canvas.drawText(rangeLabel, margin, y, subPaint)
        y += 20f
        canvas.drawLine(margin, y, pageWidth - margin, y, linePaint)
        y += 18f

        // Summary metrics row
        val summaryCols = buildList {
            add("BUSINESS" to formatDistance(report.businessM, p.distanceUnit))
            add("PERSONAL" to formatDistance(report.personalM, p.distanceUnit))
            add("TOTAL DISTANCE" to formatDistance(report.totalM, p.distanceUnit))
            add("SHIFTS" to report.rows.size.toString())
            if (hasRate && report.deductionMinor != null) {
                add("EST. DEDUCTION" to "${formatMoney(report.deductionMinor, p.currency)} (${formatMoney(rateMinor, p.currency)}/${p.distanceUnit.label})")
            }
        }
        val colWidth = (pageWidth - 2 * margin) / summaryCols.size
        summaryCols.forEachIndexed { idx, (lbl, v) ->
            val x = margin + idx * colWidth
            canvas.drawText(lbl, x, y, labelPaint)
            canvas.drawText(trunc(v, 22), x, y + 15f, valuePaint)
        }
        y += 30f
        canvas.drawLine(margin, y, pageWidth - margin, y, linePaint)
        y += 18f

        fun drawTableHeader(c: Canvas, topY: Float): Float {
            c.drawText("DATE & TIME", margin, topY, labelPaint)
            c.drawText("VEHICLE", margin + 125f, topY, labelPaint)
            c.drawText("ROUTE / NOTES", margin + 205f, topY, labelPaint)
            c.drawText("BUSINESS", margin + 365f, topY, labelPaint)
            c.drawText("PERSONAL", margin + 425f, topY, labelPaint)
            c.drawText(if (hasRate) "DEDUCTION" else "TOTAL", margin + 485f, topY, labelPaint)
            c.drawLine(margin, topY + 6f, pageWidth - margin, topY + 6f, linePaint)
            return topY + 20f
        }

        y = drawTableHeader(canvas, y)

        if (report.rows.isEmpty()) {
            canvas.drawText("No completed shifts in this date range.", margin, y + 8f, subPaint)
        } else {
            for (r in report.rows) {
                if (y > pageHeight - 56f) {
                    canvas.drawText("Page $pageNumber", pageWidth - margin - 42f, pageHeight - 20f, subPaint)
                    doc.finishPage(page)
                    pageNumber++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
                    canvas = page.canvas
                    y = drawTableHeader(canvas, margin + 10f)
                }
                val s = r.shift
                val dateTime = "${s.localDate}  ${formatClock(s.startedAt, p.timezone, p.timeFormat)}"
                val routeNote = listOfNotNull(
                    listOfNotNull(s.startLabel, s.endLabel).takeIf { it.isNotEmpty() }?.joinToString(" → "),
                    s.notes,
                ).joinToString(" · ").ifBlank { "—" }

                canvas.drawText(trunc(dateTime, 22), margin, y, cellPaint)
                canvas.drawText(trunc(r.vehicleName, 14), margin + 125f, y, cellPaint)
                canvas.drawText(trunc(routeNote, 28), margin + 205f, y, cellPaint)
                canvas.drawText(formatDistance(s.distances?.businessM ?: 0L, p.distanceUnit), margin + 365f, y, cellPaint)
                canvas.drawText(formatDistance(s.distances?.personalM ?: 0L, p.distanceUnit), margin + 425f, y, cellPaint)
                val lastCol = if (hasRate) {
                    r.deductionMinor?.let { formatMoney(it, p.currency) } ?: "—"
                } else {
                    formatDistance(s.distances?.totalM ?: 0L, p.distanceUnit)
                }
                canvas.drawText(trunc(lastCol, 12), margin + 485f, y, cellPaint)
                canvas.drawLine(margin, y + 6f, pageWidth - margin, y + 6f, linePaint)
                y += 18f
            }
        }

        canvas.drawText("Page $pageNumber", pageWidth - margin - 42f, pageHeight - 20f, subPaint)
        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }

    fun writeTempExport(context: Context, fileName: String, bytes: ByteArray): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val target = File(dir, fileName)
        target.writeBytes(bytes)
        return target
    }

    fun shareFile(context: Context, file: File, mimeType: String, chooserTitle: String): Boolean {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exportprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(Intent.createChooser(send, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    private fun plainUnit(metres: Long, p: UserProfile): String {
        val v = metres.toDouble() / p.distanceUnit.metres
        val tenths = kotlin.math.round(v * 10.0).toLong()
        return "${tenths / 10}.${kotlin.math.abs(tenths % 10)}"
    }

    private fun prettyDate(iso: String, country: String): String =
        runCatching { formatDay(LocalDate.parse(iso), country) }.getOrDefault(iso)

    private fun trunc(s: String, max: Int): String =
        if (s.length <= max) s else s.take(max - 1) + "…"

    private fun csvCell(raw: String): String {
        if (raw.none { it == ',' || it == '"' || it == '\n' || it == '\r' }) return raw
        return "\"${raw.replace("\"", "\"\"")}\""
    }
}
