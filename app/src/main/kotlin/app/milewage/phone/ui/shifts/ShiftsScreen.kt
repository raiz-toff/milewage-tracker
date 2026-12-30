package app.milewage.phone.ui.shifts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.milewage.core.format.dayOf
import app.milewage.core.format.formatClock
import app.milewage.core.format.formatDay
import app.milewage.core.format.formatDistance
import app.milewage.core.format.formatDuration
import app.milewage.core.format.formatMoney
import app.milewage.core.format.parseDistance
import app.milewage.core.format.zoneOf
import app.milewage.core.shift.SaveMovementResult
import app.milewage.core.shift.Summaries
import app.milewage.core.shift.TripKind
import app.milewage.core.shift.UserProfile
import app.milewage.core.shift.VehicleRecord
import app.milewage.core.tracking.MovementRecord
import app.milewage.data.ShiftListItem
import app.milewage.data.StandaloneData
import app.milewage.phone.R
import app.milewage.phone.ui.components.CardSurface
import app.milewage.phone.ui.components.DatePickerField
import app.milewage.phone.ui.components.EmptyState
import app.milewage.phone.ui.components.ListRow
import app.milewage.phone.ui.components.LocalSnackbars
import app.milewage.phone.ui.components.RowDivider
import app.milewage.phone.ui.components.Rows
import app.milewage.phone.ui.components.Screen
import app.milewage.phone.ui.components.SectionLabel
import app.milewage.phone.ui.components.TimePickerField
import app.milewage.phone.ui.components.tabular
import app.milewage.phone.ui.export.ExportReportDialog
import app.milewage.phone.ui.icons.Icons
import app.milewage.phone.ui.theme.surfaces
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.toInstant

@Composable
fun ShiftsScreenRoute(
    data: StandaloneData,
    onOpenShift: (String) -> Unit,
    onGoHome: () -> Unit,
) {
    val snackbars = LocalSnackbars.current
    val scope = rememberCoroutineScope()

    val profile by remember { data.profileFlow() }.collectAsStateWithLifecycle(initialValue = UserProfile(onboardingDone = true))
    val vehicles by remember { data.vehiclesFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val shifts by remember { data.shiftListFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val movements by remember { data.movementsFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())

    var showExportDialog by remember { mutableStateOf(false) }
    var showAddManualDialog by remember { mutableStateOf(false) }
    var combineMode by remember { mutableStateOf(false) }
    var selectedMovementIds by remember { mutableStateOf(setOf<String>()) }

    if (showExportDialog) {
        ExportReportDialog(
            data = data,
            vehicles = vehicles,
            timezone = profile.timezone,
            dateCountry = profile.dateCountry,
            onDismiss = { showExportDialog = false },
        )
    }

    if (showAddManualDialog) {
        AddManualShiftDialog(
            profile = profile,
            vehicles = vehicles.filter { it.active },
            onDismiss = { showAddManualDialog = false },
            onSave = { vid, startMs, endMs, distM, kind, notes ->
                scope.launch {
                    val created = data.addManualShift(vid, startMs, endMs, distM, kind, notes)
                    showAddManualDialog = false
                    if (created != null) {
                        snackbars.show("Manual shift added.", "View") { onOpenShift(created.id) }
                    } else {
                        snackbars.show("Check date, time, and distance.")
                    }
                }
            },
        )
    }

    val rateMinor = profile.rateMinorPerUnit
    val hasRate = rateMinor != null && rateMinor > 0L
    val grouped = remember(shifts, profile.weekStart) {
        shifts.groupBy { Summaries.weekStart(it.shift.localDate, profile.weekStart) }
    }

    Screen(
        title = stringResource(R.string.nav_shifts),
        actions = {
            if (shifts.isNotEmpty()) {
                TextButton(onClick = { showExportDialog = true }) { Text("Export") }
            }
            IconButton(onClick = { showAddManualDialog = true }) {
                Icon(Icons.Add, contentDescription = "Add manual shift")
            }
        },
    ) {
        if (movements.isNotEmpty()) {
            item(key = "to-review") {
                ToReviewSection(
                    movements = movements,
                    profile = profile,
                    combineMode = combineMode,
                    selectedIds = selectedMovementIds,
                    onToggleCombineMode = {
                        combineMode = !combineMode
                        selectedMovementIds = emptySet()
                    },
                    onToggleSelect = { id ->
                        selectedMovementIds = if (id in selectedMovementIds) selectedMovementIds - id else selectedMovementIds + id
                    },
                    onSaveIds = { ids ->
                        scope.launch {
                            when (val res = data.saveMovementsAsShift(ids)) {
                                is SaveMovementResult.Saved -> {
                                    combineMode = false
                                    selectedMovementIds = emptySet()
                                    snackbars.show("Saved as shift.", "View") { onOpenShift(res.shift.id) }
                                }
                                else -> snackbars.show("Could not save drive.")
                            }
                        }
                    },
                    onDismissIds = { ids ->
                        scope.launch {
                            data.dismissMovements(ids)
                            selectedMovementIds = selectedMovementIds - ids.toSet()
                            if (movements.size <= ids.size) combineMode = false
                        }
                    },
                )
            }
        }

        if (shifts.isEmpty() && movements.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    title = "No shifts yet",
                    body = "Start a shift on Home, or tap + to log a past drive.",
                    icon = Icons.Shifts,
                    actionLabel = stringResource(R.string.start_shift),
                    onAction = onGoHome,
                )
            }
        } else {
            grouped.forEach { (weekIso, weekItems) ->
                val weekBizM = weekItems.sumOf { it.shift.distances?.businessM ?: 0L }
                val weekLabel = runCatching { formatDay(LocalDate.parse(weekIso), profile.dateCountry) }.getOrDefault(weekIso)
                item(key = "week-$weekIso") {
                    Rows(label = "Week of $weekLabel · ${formatDistance(weekBizM, profile.distanceUnit)}") {
                        weekItems.forEachIndexed { idx, item ->
                            if (idx > 0) RowDivider()
                            ShiftRow(item = item, profile = profile, hasRate = hasRate, onClick = {
                                if (item.shift.running) onGoHome() else onOpenShift(item.shift.id)
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShiftRow(
    item: ShiftListItem,
    profile: UserProfile,
    hasRate: Boolean,
    onClick: () -> Unit,
) {
    val s = item.shift
    val dayText = runCatching { formatDay(LocalDate.parse(s.localDate), profile.dateCountry) }.getOrDefault(s.localDate)
    val startClock = formatClock(s.startedAt, profile.timezone, profile.timeFormat)
    val headline = "$dayText · $startClock"
    val subParts = buildList {
        item.vehicle?.name?.let(::add)
        add(if (s.running) "In progress" else formatDuration(s.startedAt, s.endedAt))
        if (!s.running && (s.distances?.personalM ?: 0L) > 0L && (s.distances?.businessM ?: 0L) == 0L) {
            add("Personal")
        }
    }
    ListRow(
        headline = headline,
        supporting = subParts.joinToString(" · "),
        trailing = {
            Column(horizontalAlignment = Alignment.End) {
                val distText = if (s.running) {
                    "Recording"
                } else {
                    formatDistance(s.distances?.totalM ?: 0L, profile.distanceUnit)
                }
                Text(
                    distText,
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    color = if (s.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                if (hasRate && item.deductionMinor != null && !s.running) {
                    Text(
                        formatMoney(item.deductionMinor, profile.currency),
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        onClick = onClick,
    )
}

@Composable
private fun ToReviewSection(
    movements: List<MovementRecord>,
    profile: UserProfile,
    combineMode: Boolean,
    selectedIds: Set<String>,
    onToggleCombineMode: () -> Unit,
    onToggleSelect: (String) -> Unit,
    onSaveIds: (List<String>) -> Unit,
    onDismissIds: (List<String>) -> Unit,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel("To review (${movements.size})", Modifier.weight(1f))
            if (movements.size > 1) {
                TextButton(onClick = onToggleCombineMode) {
                    Text(if (combineMode) "Done" else "Combine")
                }
            }
        }
        CardSurface(Modifier.fillMaxWidth()) {
            Column {
                movements.forEachIndexed { idx, m ->
                    if (idx > 0) RowDivider()
                    val dayText = formatDay(dayOf(m.startedAt, profile.timezone), profile.dateCountry)
                    val startClock = formatClock(m.startedAt, profile.timezone, profile.timeFormat)
                    val endClock = m.endedAt?.let { formatClock(it, profile.timezone, profile.timeFormat) } ?: "Active"
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (combineMode) {
                                Checkbox(checked = m.movementId in selectedIds, onCheckedChange = { onToggleSelect(m.movementId) })
                            }
                            Column(Modifier.weight(1f)) {
                                Text("$dayText · $startClock – $endClock", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    formatDistance(m.distanceM, profile.distanceUnit),
                                    style = MaterialTheme.typography.bodyMedium.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!combineMode) {
                                FilledTonalButton(
                                    onClick = { onSaveIds(listOf(m.movementId)) },
                                    modifier = Modifier.heightIn(min = 40.dp),
                                ) { Text("Save as shift") }
                                TextButton(
                                    onClick = { onDismissIds(listOf(m.movementId)) },
                                    modifier = Modifier.heightIn(min = 40.dp),
                                ) { Text("Dismiss") }
                            }
                        }
                    }
                }
                if (combineMode && selectedIds.isNotEmpty()) {
                    RowDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        TextButton(onClick = { onDismissIds(selectedIds.toList()) }) { Text("Dismiss (${selectedIds.size})") }
                        FilledTonalButton(onClick = { onSaveIds(selectedIds.toList()) }) {
                            Text("Combine into shift (${selectedIds.size})")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddManualShiftDialog(
    profile: UserProfile,
    vehicles: List<VehicleRecord>,
    onDismiss: () -> Unit,
    onSave: (vehicleId: String, startedAt: Long, endedAt: Long, distanceM: Long, kind: TripKind, notes: String?) -> Unit,
) {
    val todayIso = remember(profile.timezone) { Summaries.today(System.currentTimeMillis(), profile.timezone) }
    var dateText by remember { mutableStateOf(todayIso) }
    var startText by remember { mutableStateOf("09:00") }
    var endText by remember { mutableStateOf("10:00") }
    var distanceText by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(TripKind.BUSINESS) }
    var vehicleId by remember { mutableStateOf(vehicles.firstOrNull()?.id.orEmpty()) }
    var notes by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.surfaces.popover,
        title = { Text("Add manual shift") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (vehicles.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        vehicles.forEach { v ->
                            FilterChip(
                                selected = vehicleId == v.id,
                                onClick = { vehicleId = v.id },
                                label = { Text(v.name) },
                            )
                        }
                    }
                }
                DatePickerField(
                    label = "Date",
                    dateIso = dateText,
                    country = profile.dateCountry,
                    onDateSelected = { dateText = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimePickerField(
                        label = "Start",
                        timeHm = startText,
                        timeFormat = profile.timeFormat,
                        onTimeSelected = { startText = it },
                        modifier = Modifier.weight(1f),
                    )
                    TimePickerField(
                        label = "End",
                        timeHm = endText,
                        timeFormat = profile.timeFormat,
                        onTimeSelected = { endText = it },
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = distanceText,
                    onValueChange = { distanceText = it },
                    label = { Text("Distance (${profile.distanceUnit.label})") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    TripKind.entries.forEachIndexed { idx, k ->
                        SegmentedButton(
                            selected = kind == k,
                            onClick = { kind = k },
                            shape = SegmentedButtonDefaults.itemShape(idx, TripKind.entries.size),
                        ) {
                            Text(if (k == TripKind.BUSINESS) "Business" else "Personal")
                        }
                    }
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = vehicleId.isNotEmpty() && distanceText.isNotBlank(),
                onClick = {
                    val distM = parseDistance(distanceText, profile.distanceUnit) ?: 0L
                    val times = parseLocalWindow(dateText.trim(), startText.trim(), endText.trim(), profile.timezone)
                    if (times != null && distM > 0L) {
                        onSave(vehicleId, times.first, times.second, distM, kind, notes.ifBlank { null })
                    }
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

internal fun parseLocalWindow(dateIso: String, startHm: String, endHm: String, tzId: String): Pair<Long, Long>? = runCatching {
    val d = LocalDate.parse(dateIso)
    val sParts = startHm.split(":")
    val eParts = endHm.split(":")
    val sTime = LocalTime(sParts[0].toInt(), sParts.getOrElse(1) { "0" }.toInt())
    val eTime = LocalTime(eParts[0].toInt(), eParts.getOrElse(1) { "0" }.toInt())
    val zone = zoneOf(tzId)
    val startMs = LocalDateTime(d, sTime).toInstant(zone).toEpochMilliseconds()
    var endMs = LocalDateTime(d, eTime).toInstant(zone).toEpochMilliseconds()
    if (endMs < startMs) endMs += 24 * 3_600_000L // Overnight shift crossing midnight
    startMs to endMs
}.getOrNull()
