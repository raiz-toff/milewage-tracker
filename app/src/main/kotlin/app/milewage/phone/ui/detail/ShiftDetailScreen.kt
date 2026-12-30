package app.milewage.phone.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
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
import app.milewage.core.format.formatClock
import app.milewage.core.format.formatDay
import app.milewage.core.format.formatDistance
import app.milewage.core.format.formatDuration
import app.milewage.core.format.formatMoney
import app.milewage.core.format.parseDistance
import app.milewage.core.shift.OdometerKind
import app.milewage.core.shift.TripKind
import app.milewage.core.shift.UserProfile
import app.milewage.core.shift.VehicleRecord
import app.milewage.data.StandaloneData
import app.milewage.phone.R
import app.milewage.phone.ui.components.BigFigure
import app.milewage.phone.ui.components.CardSurface
import app.milewage.phone.ui.components.ConfirmHost
import app.milewage.phone.ui.components.ConfirmRequest
import app.milewage.phone.ui.components.DatePickerField
import app.milewage.phone.ui.components.ListRow
import app.milewage.phone.ui.components.LocalSnackbars
import app.milewage.phone.ui.components.RowDivider
import app.milewage.phone.ui.components.Rows
import app.milewage.phone.ui.components.Screen
import app.milewage.phone.ui.components.TimePickerField
import app.milewage.phone.ui.components.rememberConfirmState
import app.milewage.phone.ui.components.tabular
import app.milewage.phone.ui.icons.Icons
import app.milewage.phone.ui.shifts.parseLocalWindow
import app.milewage.phone.ui.theme.surfaces
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

@Composable
fun ShiftDetailScreenRoute(
    shiftId: String,
    data: StandaloneData,
    darkTheme: Boolean,
    onBack: () -> Unit,
) {
    val snackbars = LocalSnackbars.current
    val scope = rememberCoroutineScope()
    val confirm = rememberConfirmState()

    val profile by remember { data.profileFlow() }.collectAsStateWithLifecycle(initialValue = UserProfile(onboardingDone = true))
    val vehicles by remember { data.vehiclesFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val detail by remember(shiftId) { data.shiftDetailFlow(shiftId) }.collectAsStateWithLifecycle(initialValue = null)

    var showOdometerDialog by remember { mutableStateOf(false) }
    var showNotesDialog by remember { mutableStateOf(false) }
    var showEditShiftDialog by remember { mutableStateOf(false) }
    var showAddTripDialog by remember { mutableStateOf(false) }

    ConfirmHost(confirm)

    val view = detail
    if (view == null) {
        Screen(title = "Shift", onBack = onBack) {}
        return
    }

    val s = view.shift
    val rateMinor = profile.rateMinorPerUnit
    val hasRate = rateMinor != null && rateMinor > 0L
    val dayTitle = runCatching { formatDay(LocalDate.parse(s.localDate), profile.dateCountry) }.getOrDefault(s.localDate)
    val startClock = formatClock(s.startedAt, profile.timezone, profile.timeFormat)
    val endClock = s.endedAt?.let { formatClock(it, profile.timezone, profile.timeFormat) } ?: "In progress"
    val subtitle = listOfNotNull(view.vehicle?.name, "$startClock – $endClock").joinToString(" · ")

    val odoStart = view.odometer.firstOrNull { it.kind == OdometerKind.SHIFT_START }?.readingM
    val odoEnd = view.odometer.firstOrNull { it.kind == OdometerKind.SHIFT_END }?.readingM

    if (showOdometerDialog) {
        OdometerDialog(
            profile = profile,
            initialStartM = odoStart,
            initialEndM = odoEnd,
            onDismiss = { showOdometerDialog = false },
            onSave = { startM, endM ->
                scope.launch {
                    data.setOdometer(shiftId, OdometerKind.SHIFT_START, startM)
                    data.setOdometer(shiftId, OdometerKind.SHIFT_END, endM)
                    showOdometerDialog = false
                }
            },
        )
    }

    if (showNotesDialog) {
        var draft by remember(s.notes) { mutableStateOf(s.notes.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showNotesDialog = false },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text("Shift notes") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Optional notes for your records") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            data.setNotes(shiftId, draft)
                            showNotesDialog = false
                        }
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showNotesDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showEditShiftDialog && !s.running) {
        EditShiftDialog(
            shiftDate = s.localDate,
            startHm = formatClock(s.startedAt, profile.timezone),
            endHm = formatClock(s.endedAt ?: s.startedAt, profile.timezone),
            currentVehicleId = s.vehicleId,
            vehicles = vehicles.filter { it.active || it.id == s.vehicleId },
            profile = profile,
            onDismiss = { showEditShiftDialog = false },
            onSave = { newStart, newEnd, newVid ->
                scope.launch {
                    val updated = data.editShiftTimesAndVehicle(shiftId, newStart, newEnd, newVid)
                    showEditShiftDialog = false
                    if (updated == null) snackbars.show("Could not update shift times.")
                }
            },
        )
    }

    if (showAddTripDialog) {
        var distText by remember { mutableStateOf("") }
        var kind by remember { mutableStateOf(TripKind.BUSINESS) }
        var purpose by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddTripDialog = false },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text("Add manual trip") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = distText,
                        onValueChange = { distText = it },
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
                        value = purpose,
                        onValueChange = { purpose = it },
                        label = { Text("Label (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val m = parseDistance(distText, profile.distanceUnit) ?: 0L
                        if (m > 0L) {
                            scope.launch {
                                data.addManualTrip(shiftId, m, kind, purpose)
                                showAddTripDialog = false
                            }
                        }
                    },
                ) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { showAddTripDialog = false }) { Text("Cancel") }
            },
        )
    }

    val deleteLabel = stringResource(R.string.delete)
    Screen(
        title = dayTitle,
        subtitle = subtitle,
        onBack = onBack,
        actions = {
            if (!s.running) {
                IconButton(onClick = { showEditShiftDialog = true }) {
                    Icon(Icons.Edit, contentDescription = stringResource(R.string.edit))
                }
                IconButton(
                    onClick = {
                        confirm.ask(
                            ConfirmRequest(
                                title = "Delete shift?",
                                text = "This permanently removes this shift and its route from your phone.",
                                confirmLabel = deleteLabel,
                                destructive = true,
                                onConfirm = {
                                    scope.launch {
                                        if (data.deleteShift(shiftId)) onBack()
                                    }
                                },
                            ),
                        )
                    },
                ) {
                    Icon(Icons.Delete, contentDescription = deleteLabel)
                }
            }
        },
    ) {
        // 1. Unified Summary & Street Map Card
        item(key = "summary-map") {
            CardSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Total distance", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            BigFigure(
                                text = formatDistance(s.distances?.totalM ?: 0L, profile.distanceUnit),
                                style = MaterialTheme.typography.displaySmall,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(formatDuration(s.startedAt, s.endedAt), style = MaterialTheme.typography.titleMedium.tabular())
                            if (hasRate && view.deductionMinor != null) {
                                Text(
                                    formatMoney(view.deductionMinor, profile.currency),
                                    style = MaterialTheme.typography.titleMedium.tabular(),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }

                    if (view.route.size >= 2) {
                        ShiftMapView(route = view.route, darkTheme = darkTheme)
                    }

                    val routeLabels = listOfNotNull(s.startLabel, s.endLabel).takeIf { it.isNotEmpty() }?.joinToString(" → ")
                    if (routeLabels != null) {
                        Text(routeLabels, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    // Single-leg shift: clean 1-tap Business / Personal segmented toggle right here.
                    if (!s.running && view.trips.size <= 1) {
                        val wholeKind = if ((s.distances?.personalM ?: 0L) > (s.distances?.businessM ?: 0L)) {
                            TripKind.PERSONAL
                        } else {
                            TripKind.BUSINESS
                        }
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            TripKind.entries.forEachIndexed { idx, k ->
                                SegmentedButton(
                                    selected = wholeKind == k,
                                    onClick = { scope.launch { data.setWholeShiftKind(shiftId, k) } },
                                    shape = SegmentedButtonDefaults.itemShape(idx, TripKind.entries.size),
                                ) {
                                    Text(if (k == TripKind.BUSINESS) stringResource(R.string.kind_business) else stringResource(R.string.kind_personal))
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Multi-trip list ONLY when 2+ trips exist (or user adds a manual leg)
        if (!s.running && view.trips.size > 1) {
            item(key = "trips") {
                val bizLbl = formatDistance(s.distances?.businessM ?: 0L, profile.distanceUnit)
                val persLbl = formatDistance(s.distances?.personalM ?: 0L, profile.distanceUnit)
                Rows(label = "Trips · $bizLbl business · $persLbl personal") {
                    view.trips.forEachIndexed { idx, t ->
                        if (idx > 0) RowDivider()
                        val tClock = "${formatClock(t.startedAt, profile.timezone, profile.timeFormat)} – ${formatClock(t.endedAt, profile.timezone, profile.timeFormat)}"
                        val tStreets = listOfNotNull(t.startLabel, t.endLabel).takeIf { it.isNotEmpty() }?.joinToString(" → ")
                        val sub = listOfNotNull(
                            formatDistance(t.distanceM, profile.distanceUnit),
                            tStreets,
                            t.purpose.takeIf { it.isNotBlank() && it != "Business" && it != "Personal" },
                        ).joinToString(" · ")
                        ListRow(
                            headline = tClock,
                            supporting = sub,
                            trailing = {
                                FilterChip(
                                    selected = t.kind == TripKind.BUSINESS,
                                    onClick = {
                                        val next = if (t.kind == TripKind.BUSINESS) TripKind.PERSONAL else TripKind.BUSINESS
                                        scope.launch { data.setTripKind(t.id, shiftId, next) }
                                    },
                                    label = { Text(if (t.kind == TripKind.BUSINESS) "Business" else "Personal") },
                                )
                            },
                        )
                    }
                    RowDivider()
                    ListRow(
                        headline = "Add manual trip",
                        onClick = { showAddTripDialog = true },
                    )
                }
            }
        } else if (!s.running) {
            // Quiet option to split / add manual leg when needed, grouped cleanly with Odometer & Notes below.
        }

        // 3. Odometer & Notes (clean rows, zero decorative leading icons)
        item(key = "records") {
            val odoSummary = when {
                odoStart != null && odoEnd != null ->
                    "${plainReading(odoStart, profile)} → ${plainReading(odoEnd, profile)} ${profile.distanceUnit.label}"
                odoStart != null -> "Start: ${plainReading(odoStart, profile)} ${profile.distanceUnit.label}"
                odoEnd != null -> "End: ${plainReading(odoEnd, profile)} ${profile.distanceUnit.label}"
                else -> "Add start and end readings"
            }
            Rows(label = "Details") {
                ListRow(
                    headline = "Odometer",
                    supporting = odoSummary,
                    onClick = { showOdometerDialog = true },
                )
                RowDivider()
                ListRow(
                    headline = "Notes",
                    supporting = s.notes ?: "Add notes",
                    onClick = { showNotesDialog = true },
                )
                if (!s.running && view.trips.size <= 1) {
                    RowDivider()
                    ListRow(
                        headline = "Add manual trip leg",
                        onClick = { showAddTripDialog = true },
                    )
                }
            }
        }
    }
}

private fun plainReading(metres: Long, p: UserProfile): String {
    val units = kotlin.math.round(metres.toDouble() / p.distanceUnit.metres * 10.0) / 10.0
    return if (units % 1.0 == 0.0) units.toLong().toString() else units.toString()
}

@Composable
private fun OdometerDialog(
    profile: UserProfile,
    initialStartM: Long?,
    initialEndM: Long?,
    onDismiss: () -> Unit,
    onSave: (Long?, Long?) -> Unit,
) {
    var startText by remember { mutableStateOf(initialStartM?.let { plainReading(it, profile) }.orEmpty()) }
    var endText by remember { mutableStateOf(initialEndM?.let { plainReading(it, profile) }.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.surfaces.popover,
        title = { Text("Odometer (${profile.distanceUnit.label})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it },
                    label = { Text("Start reading") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = endText,
                    onValueChange = { endText = it },
                    label = { Text("End reading") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val sM = if (startText.isBlank()) null else parseDistance(startText, profile.distanceUnit)
                    val eM = if (endText.isBlank()) null else parseDistance(endText, profile.distanceUnit)
                    onSave(sM, eM)
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditShiftDialog(
    shiftDate: String,
    startHm: String,
    endHm: String,
    currentVehicleId: String,
    vehicles: List<VehicleRecord>,
    profile: UserProfile,
    onDismiss: () -> Unit,
    onSave: (Long, Long, String) -> Unit,
) {
    var dateText by remember { mutableStateOf(shiftDate) }
    var startText by remember { mutableStateOf(startHm) }
    var endText by remember { mutableStateOf(endHm) }
    var vehicleId by remember { mutableStateOf(currentVehicleId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.surfaces.popover,
        title = { Text("Edit shift") },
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
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val window = parseLocalWindow(dateText.trim(), startText.trim(), endText.trim(), profile.timezone)
                    if (window != null) onSave(window.first, window.second, vehicleId)
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
