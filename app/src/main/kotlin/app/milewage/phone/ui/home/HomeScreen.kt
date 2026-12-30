package app.milewage.phone.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.milewage.core.format.formatClock
import app.milewage.core.format.formatDistance
import app.milewage.core.format.formatMoney
import app.milewage.core.shift.EndResult
import app.milewage.core.shift.HomeSummary
import app.milewage.core.shift.PeriodSummary
import app.milewage.core.shift.StartResult
import app.milewage.core.shift.UserProfile
import app.milewage.core.shift.VeryShortShift
import app.milewage.core.tracking.MovementRecord
import app.milewage.data.StandaloneData
import app.milewage.phone.R
import app.milewage.phone.logic.PermissionLadder
import app.milewage.phone.logic.RecordMode
import app.milewage.phone.platform.ActivityPermissions
import app.milewage.phone.ui.components.BigFigure
import app.milewage.phone.ui.components.BottomAction
import app.milewage.phone.ui.components.BrandButton
import app.milewage.phone.ui.components.BrandSize
import app.milewage.phone.ui.components.CardSurface
import app.milewage.phone.ui.components.ConfirmHost
import app.milewage.phone.ui.components.ConfirmRequest
import app.milewage.phone.ui.components.ElapsedFigure
import app.milewage.phone.ui.components.FigureRow
import app.milewage.phone.ui.components.LocalSnackbars
import app.milewage.phone.ui.components.NoticeCard
import app.milewage.phone.ui.components.Screen
import app.milewage.phone.ui.components.StatCell
import app.milewage.phone.ui.components.StatTone
import app.milewage.phone.ui.components.Tone
import app.milewage.phone.ui.components.rememberConfirmState
import app.milewage.phone.ui.components.rememberNotificationAsk
import app.milewage.phone.ui.icons.Icons
import app.milewage.phone.ui.theme.surfaces
import app.milewage.tracking.TrackingController
import kotlinx.coroutines.launch

private enum class HomePeriod { TODAY, WEEK, MONTH }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreenRoute(
    data: StandaloneData,
    tracking: TrackingController,
    onOpenShift: (String) -> Unit,
    onOpenShifts: () -> Unit,
    onOpenPermissions: () -> Unit,
) {
    val context = LocalContext.current
    val snackbars = LocalSnackbars.current
    val scope = rememberCoroutineScope()
    val confirm = rememberConfirmState()
    val notificationAsk = rememberNotificationAsk()

    val profile by remember { data.profileFlow() }.collectAsStateWithLifecycle(initialValue = UserProfile(onboardingDone = true))
    val vehicles by remember { data.vehiclesFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeVehicles = remember(vehicles) { vehicles.filter { it.active } }
    val running by remember { data.runningShiftFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val summary by remember { data.summaryFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val movements by remember { data.movementsFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val trackingStatus by tracking.status.collectAsStateWithLifecycle()

    var period by rememberSaveable { mutableStateOf(HomePeriod.WEEK) }
    var selectedVehicleId by rememberSaveable { mutableStateOf<String?>(null) }
    var recordMode by remember { mutableStateOf(PermissionLadder.mode(ActivityPermissions.facts(context))) }
    var adoptPrompt by remember { mutableStateOf<MovementRecord?>(null) }
    var busy by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        recordMode = PermissionLadder.mode(ActivityPermissions.facts(context))
        scope.launch {
            val def = data.defaultVehicleId()
            if (selectedVehicleId == null || activeVehicles.none { it.id == selectedVehicleId }) {
                selectedVehicleId = def ?: activeVehicles.firstOrNull()?.id
            }
        }
    }

    val chosenVehicle = activeVehicles.firstOrNull { it.id == selectedVehicleId } ?: activeVehicles.firstOrNull()
    val rateMinor = profile.rateMinorPerUnit
    val hasRate = rateMinor != null && rateMinor > 0L

    fun performStart(movementToAdopt: MovementRecord?) {
        if (busy) return
        if (recordMode == RecordMode.NONE) {
            onOpenPermissions()
            return
        }
        notificationAsk.askOnce()
        busy = true
        scope.launch {
            val vid = chosenVehicle?.id
            val res = if (movementToAdopt != null) {
                data.startShiftFromMovement(movementToAdopt.movementId, vid)
            } else {
                data.startShift(vid)
            }
            busy = false
            when (res) {
                is StartResult.Started, is StartResult.AlreadyRunning -> Unit
                StartResult.NoVehicle -> snackbars.show("Add a vehicle in Settings first.")
                StartResult.RecorderRefused -> snackbars.show("Allow location access to start a shift.", "Permissions", onOpenPermissions)
            }
        }
    }

    fun onStartClicked() {
        if (recordMode == RecordMode.NONE) {
            onOpenPermissions()
            return
        }
        scope.launch {
            val adoptable = data.adoptableMovement()
            if (adoptable != null) {
                adoptPrompt = adoptable
            } else {
                performStart(null)
            }
        }
    }

    fun finishShift() {
        if (busy) return
        busy = true
        scope.launch {
            val res = data.endShift()
            busy = false
            if (res is EndResult.Ended) {
                val msg = if (profile.odometerReminder) "Shift saved. Tap View to enter odometer." else "Shift saved."
                snackbars.show(msg, "View") { onOpenShift(res.shift.id) }
            }
        }
    }

    ConfirmHost(confirm)

    adoptPrompt?.let { mov ->
        val distLbl = formatDistance(mov.distanceM, profile.distanceUnit)
        val timeLbl = formatClock(mov.startedAt, profile.timezone, profile.timeFormat)
        AlertDialog(
            onDismissRequest = { adoptPrompt = null },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text("Include drive so far?") },
            text = { Text("A drive of $distLbl started at $timeLbl. Include those miles in this shift, or start fresh from now?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        adoptPrompt = null
                        performStart(mov)
                    },
                ) { Text("Include · $distLbl") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        adoptPrompt = null
                        performStart(null)
                    },
                ) { Text("Start from now") }
            },
        )
    }

    val curRunning = running
    Screen(
        title = stringResource(R.string.app_name),
        bottomBar = {
            BottomAction {
                if (curRunning != null) {
                    OutlinedButton(
                        enabled = !busy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            val elapsedMs = maxOf(0L, System.currentTimeMillis() - curRunning.shift.startedAt)
                            if (VeryShortShift.of(elapsedMs, curRunning.distanceM)) {
                                confirm.ask(
                                    ConfirmRequest(
                                        title = "Discard short shift?",
                                        text = "This shift is under 2 minutes (${formatDistance(curRunning.distanceM, profile.distanceUnit)}).",
                                        confirmLabel = "Discard",
                                        destructive = true,
                                        dismissLabel = "Save anyway",
                                        onDismiss = ::finishShift,
                                        onConfirm = {
                                            scope.launch {
                                                data.discardRunningShift()
                                                snackbars.show("Short shift discarded.")
                                            }
                                        },
                                    ),
                                )
                            } else {
                                finishShift()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    ) {
                        Text(stringResource(R.string.end_shift), style = MaterialTheme.typography.titleMedium)
                    }
                } else {
                    val label = if (chosenVehicle != null) {
                        stringResource(R.string.start_shift_vehicle, chosenVehicle.name)
                    } else {
                        stringResource(R.string.start_shift)
                    }
                    BrandButton(
                        text = label,
                        icon = Icons.Play,
                        busy = busy,
                        size = BrandSize.VEHICLE,
                        onClick = ::onStartClicked,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    ) {
        if (curRunning != null) {
            item(key = "running") {
                CardSurface(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        val vName = curRunning.vehicle?.name
                        val statusText = when {
                            trackingStatus.problem != null -> "Location paused — check permissions"
                            vName != null -> stringResource(R.string.running_recording_vehicle, vName)
                            else -> stringResource(R.string.running_recording)
                        }
                        Text(
                            statusText,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (trackingStatus.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(R.string.running_time), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                ElapsedFigure(
                                    startMs = curRunning.shift.startedAt,
                                    style = MaterialTheme.typography.displaySmall,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(R.string.stat_distance), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                BigFigure(
                                    text = formatDistance(curRunning.distanceM, profile.distanceUnit),
                                    style = MaterialTheme.typography.displaySmall,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        if (hasRate && curRunning.deductionMinor != null) {
                            Text(
                                "${stringResource(R.string.stat_deduction)}: ${formatMoney(curRunning.deductionMinor, profile.currency)}",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (recordMode == RecordMode.NONE) {
            item(key = "perm-warn") {
                NoticeCard(
                    title = stringResource(R.string.perm_mode_none),
                    body = stringResource(R.string.perm_mode_none_detail),
                    icon = Icons.LocationOff,
                    tone = Tone.PROBLEM,
                    actionLabel = stringResource(R.string.perm_title),
                    onAction = onOpenPermissions,
                )
            }
        }

        if (curRunning == null && movements.isNotEmpty()) {
            item(key = "caught-drives") {
                val totalCaughtM = movements.sumOf { it.distanceM }
                val title = if (movements.size == 1) {
                    "Drive recorded · ${formatDistance(totalCaughtM, profile.distanceUnit)}"
                } else {
                    "${movements.size} drives recorded · ${formatDistance(totalCaughtM, profile.distanceUnit)}"
                }
                NoticeCard(
                    title = title,
                    body = "Caught automatically while no shift was running.",
                    icon = Icons.Route,
                    tone = Tone.NEUTRAL,
                    actionLabel = "Review",
                    onAction = onOpenShifts,
                )
            }
        }

        if (curRunning == null && activeVehicles.size > 1) {
            item(key = "vehicles") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    activeVehicles.forEach { v ->
                        FilterChip(
                            selected = chosenVehicle?.id == v.id,
                            onClick = {
                                selectedVehicleId = v.id
                                scope.launch { data.selectVehicle(v.id) }
                            },
                            label = { Text(v.name) },
                        )
                    }
                }
            }
        }

        item(key = "period-selector") {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                HomePeriod.entries.forEachIndexed { idx, p ->
                    val label = when (p) {
                        HomePeriod.TODAY -> stringResource(R.string.period_today)
                        HomePeriod.WEEK -> stringResource(R.string.period_week)
                        HomePeriod.MONTH -> stringResource(R.string.period_month)
                    }
                    SegmentedButton(
                        selected = period == p,
                        onClick = { period = p },
                        shape = SegmentedButtonDefaults.itemShape(idx, HomePeriod.entries.size),
                    ) {
                        Text(label)
                    }
                }
            }
        }

        item(key = "summary-card") {
            val s = pickPeriod(summary, period)
            SummaryCard(periodSummary = s, profile = profile, hasRate = hasRate)
        }
    }
}

private fun pickPeriod(summary: HomeSummary?, period: HomePeriod): PeriodSummary =
    when (period) {
        HomePeriod.TODAY -> summary?.day
        HomePeriod.WEEK -> summary?.week
        HomePeriod.MONTH -> summary?.month
    } ?: PeriodSummary("", "", 0, 0L, 0L, 0L, null)

@Composable
private fun SummaryCard(
    periodSummary: PeriodSummary,
    profile: UserProfile,
    hasRate: Boolean,
) {
    val personalCaption = if (periodSummary.personalM > 0L) {
        "+ ${formatDistance(periodSummary.personalM, profile.distanceUnit)} personal"
    } else {
        null
    }
    CardSurface(Modifier.fillMaxWidth()) {
        if (hasRate && periodSummary.deductionMinor != null) {
            FigureRow(
                cells = listOf(
                    { mod ->
                        StatCell(
                            label = stringResource(R.string.stat_business),
                            value = formatDistance(periodSummary.businessM, profile.distanceUnit),
                            caption = personalCaption,
                            modifier = mod,
                        )
                    },
                    { mod ->
                        StatCell(
                            label = stringResource(R.string.stat_deduction),
                            value = formatMoney(periodSummary.deductionMinor, profile.currency),
                            tone = StatTone.EARNED,
                            modifier = mod,
                        )
                    },
                ),
            )
        } else {
            FigureRow(
                cells = listOf(
                    { mod ->
                        StatCell(
                            label = stringResource(R.string.stat_distance),
                            value = formatDistance(periodSummary.businessM, profile.distanceUnit),
                            caption = personalCaption,
                            modifier = mod,
                        )
                    },
                    { mod ->
                        StatCell(
                            label = stringResource(R.string.stat_shifts),
                            value = periodSummary.shifts.toString(),
                            modifier = mod,
                        )
                    },
                ),
            )
        }
    }
}
