package app.milewage.phone.ui.export

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.milewage.core.shift.Summaries
import app.milewage.core.shift.VehicleRecord
import app.milewage.data.StandaloneData
import app.milewage.data.backup.ImportOutcome
import app.milewage.phone.export.ReportExporter
import app.milewage.phone.ui.components.DatePickerField
import app.milewage.phone.ui.components.LocalSnackbars
import app.milewage.phone.ui.theme.surfaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

/**
 * Reusable `.milewage` backup importer launcher with automatic password dialog when a file
 * is AES-256-GCM encrypted.
 */
@Composable
fun rememberBackupImporter(
    data: StandaloneData,
    onImported: () -> Unit = {},
): () -> Unit {
    val context = LocalContext.current
    val snackbars = LocalSnackbars.current
    val scope = rememberCoroutineScope()
    var pendingEncryptedBytes by remember { mutableStateOf<ByteArray?>(null) }
    var password by remember { mutableStateOf("") }
    var wrongPassword by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            if (bytes == null || bytes.isEmpty()) {
                snackbars.show("Could not read backup file.")
                return@launch
            }
            when (val res = data.importBackupBytes(bytes, password = null)) {
                is ImportOutcome.Imported -> {
                    onImported()
                    snackbars.show("Imported ${res.shifts} shifts.")
                }
                ImportOutcome.NeedsPassword -> {
                    password = ""
                    wrongPassword = false
                    pendingEncryptedBytes = bytes
                }
                ImportOutcome.WrongPassword -> {
                    wrongPassword = true
                    pendingEncryptedBytes = bytes
                }
                ImportOutcome.InvalidFile -> {
                    snackbars.show("Not a valid .milewage backup file.")
                }
            }
        }
    }

    val encBytes = pendingEncryptedBytes
    if (encBytes != null) {
        AlertDialog(
            onDismissRequest = { pendingEncryptedBytes = null },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text("Unlock backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This backup is protected with a password.")
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            wrongPassword = false
                        },
                        label = { Text("Password") },
                        singleLine = true,
                        isError = wrongPassword,
                        visualTransformation = PasswordVisualTransformation(),
                        supportingText = if (wrongPassword) {
                            { Text("Incorrect password.") }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = password.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            when (val res = data.importBackupBytes(encBytes, password)) {
                                is ImportOutcome.Imported -> {
                                    pendingEncryptedBytes = null
                                    onImported()
                                    snackbars.show("Imported ${res.shifts} shifts.")
                                }
                                ImportOutcome.WrongPassword, ImportOutcome.NeedsPassword -> {
                                    wrongPassword = true
                                }
                                ImportOutcome.InvalidFile -> {
                                    pendingEncryptedBytes = null
                                    snackbars.show("Backup file is corrupted.")
                                }
                            }
                        }
                    },
                ) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { pendingEncryptedBytes = null }) { Text("Cancel") }
            },
        )
    }

    return remember(picker) {
        { picker.launch(arrayOf("*/*")) }
    }
}

@Composable
fun ExportBackupDialog(
    data: StandaloneData,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val snackbars = LocalSnackbars.current
    val scope = rememberCoroutineScope()
    var usePassword by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var pendingSaveBytes by remember { mutableStateOf<ByteArray?>(null) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = pendingSaveBytes
        pendingSaveBytes = null
        if (uri != null && bytes != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null }.getOrDefault(false)
                }
                onDismiss()
                snackbars.show(if (ok) "Backup saved." else "Could not save backup.")
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.surfaces.popover,
        title = { Text("Export backup (.milewage)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Saves all shifts, routes, vehicles, odometer readings, and settings in one portable file.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = usePassword, onCheckedChange = { usePassword = it })
                    Text("Protect with password", style = MaterialTheme.typography.bodyMedium)
                }
                if (usePassword) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Backup password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !usePassword || password.length >= 4,
                    onClick = {
                        scope.launch {
                            val prof = data.profile()
                            val today = Summaries.today(System.currentTimeMillis(), prof.timezone)
                            val bytes = data.exportBackupBytes(if (usePassword) password else null)
                            val f = withContext(Dispatchers.IO) {
                                ReportExporter.writeTempExport(context, "milewage-$today.milewage", bytes)
                            }
                            onDismiss()
                            if (!ReportExporter.shareFile(context, f, "application/octet-stream", "Share MileWage backup")) {
                                snackbars.show("No app available to share file.")
                            }
                        }
                    },
                ) { Text("Share") }

                FilledTonalButton(
                    enabled = !usePassword || password.length >= 4,
                    onClick = {
                        scope.launch {
                            val prof = data.profile()
                            val today = Summaries.today(System.currentTimeMillis(), prof.timezone)
                            pendingSaveBytes = data.exportBackupBytes(if (usePassword) password else null)
                            saver.launch("milewage-$today.milewage")
                        }
                    },
                ) { Text("Save file") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private enum class RangePreset(val label: String) {
    THIS_MONTH("This month"),
    LAST_MONTH("Last month"),
    THIS_YEAR("This year"),
    ALL("All time"),
    CUSTOM("Custom"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportReportDialog(
    data: StandaloneData,
    vehicles: List<VehicleRecord>,
    timezone: String,
    dateCountry: String = "CA",
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val snackbars = LocalSnackbars.current
    val scope = rememberCoroutineScope()
    val todayIso = remember(timezone) { Summaries.today(System.currentTimeMillis(), timezone) }
    var preset by remember { mutableStateOf(RangePreset.THIS_MONTH) }
    var customFrom by remember { mutableStateOf("${todayIso.take(7)}-01") }
    var customTo by remember { mutableStateOf(todayIso) }
    var selectedVehicleId by remember { mutableStateOf<String?>(null) }
    var pendingSaveBytes by remember { mutableStateOf<ByteArray?>(null) }

    val pdfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val bytes = pendingSaveBytes
        pendingSaveBytes = null
        if (uri != null && bytes != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null }.getOrDefault(false)
                }
                onDismiss()
                snackbars.show(if (ok) "PDF report saved." else "Could not save PDF.")
            }
        }
    }

    val csvSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val bytes = pendingSaveBytes
        pendingSaveBytes = null
        if (uri != null && bytes != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null }.getOrDefault(false)
                }
                onDismiss()
                snackbars.show(if (ok) "CSV report saved." else "Could not save CSV.")
            }
        }
    }

    fun dateBounds(): Pair<String, String> {
        val today = LocalDate.parse(Summaries.today(System.currentTimeMillis(), timezone))
        return when (preset) {
            RangePreset.THIS_MONTH -> "${today.toString().take(7)}-01" to today.toString()
            RangePreset.LAST_MONTH -> {
                val firstThisMonth = LocalDate.parse("${today.toString().take(7)}-01")
                val lastPrev = firstThisMonth.minus(DatePeriod(days = 1))
                "${lastPrev.toString().take(7)}-01" to lastPrev.toString()
            }
            RangePreset.THIS_YEAR -> "${today.year}-01-01" to today.toString()
            RangePreset.ALL -> "2000-01-01" to "2099-12-31"
            RangePreset.CUSTOM -> if (customFrom <= customTo) customFrom to customTo else customTo to customFrom
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.surfaces.popover,
        title = { Text("Export mileage report") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Period", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RangePreset.entries.forEach { p ->
                        FilterChip(
                            selected = preset == p,
                            onClick = { preset = p },
                            label = { Text(p.label) },
                        )
                    }
                }
                if (preset == RangePreset.CUSTOM) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DatePickerField(
                            label = "From",
                            dateIso = customFrom,
                            country = dateCountry,
                            onDateSelected = { customFrom = it },
                            modifier = Modifier.weight(1f),
                        )
                        DatePickerField(
                            label = "To",
                            dateIso = customTo,
                            country = dateCountry,
                            onDateSelected = { customTo = it },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (vehicles.size > 1) {
                    Text("Vehicle", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(
                            selected = selectedVehicleId == null,
                            onClick = { selectedVehicleId = null },
                            label = { Text("All vehicles") },
                        )
                        vehicles.forEach { v ->
                            FilterChip(
                                selected = selectedVehicleId == v.id,
                                onClick = { selectedVehicleId = v.id },
                                label = { Text(v.name) },
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                val (from, to) = dateBounds()
                                val rep = withContext(Dispatchers.IO) { ReportExporter.loadReport(data.store, from, to, selectedVehicleId) }
                                val pdf = withContext(Dispatchers.IO) { ReportExporter.buildPdf(rep) }
                                pendingSaveBytes = pdf
                                pdfSaver.launch("milewage-report-$from-to-$to.pdf")
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text("Save PDF") }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val (from, to) = dateBounds()
                                val rep = withContext(Dispatchers.IO) { ReportExporter.loadReport(data.store, from, to, selectedVehicleId) }
                                val pdf = withContext(Dispatchers.IO) { ReportExporter.buildPdf(rep) }
                                val file = withContext(Dispatchers.IO) { ReportExporter.writeTempExport(context, "milewage-report-$from-to-$to.pdf", pdf) }
                                onDismiss()
                                ReportExporter.shareFile(context, file, "application/pdf", "Share PDF mileage report")
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text("Share PDF") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                val (from, to) = dateBounds()
                                val rep = withContext(Dispatchers.IO) { ReportExporter.loadReport(data.store, from, to, selectedVehicleId) }
                                val csv = withContext(Dispatchers.IO) { ReportExporter.buildCsv(rep) }
                                pendingSaveBytes = csv
                                csvSaver.launch("milewage-report-$from-to-$to.csv")
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text("Save CSV") }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val (from, to) = dateBounds()
                                val rep = withContext(Dispatchers.IO) { ReportExporter.loadReport(data.store, from, to, selectedVehicleId) }
                                val csv = withContext(Dispatchers.IO) { ReportExporter.buildCsv(rep) }
                                val file = withContext(Dispatchers.IO) { ReportExporter.writeTempExport(context, "milewage-report-$from-to-$to.csv", csv) }
                                onDismiss()
                                ReportExporter.shareFile(context, file, "text/csv", "Share CSV mileage report")
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text("Share CSV") }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
