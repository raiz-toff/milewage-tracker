package app.milewage.phone.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.milewage.core.format.DistanceUnit
import app.milewage.core.format.formatMoney
import app.milewage.core.format.moneyInput
import app.milewage.core.format.parseMoney
import app.milewage.core.shift.UserProfile
import app.milewage.core.shift.VehicleRecord
import app.milewage.core.tracking.TrackingSettings
import app.milewage.data.StandaloneData
import app.milewage.data.prefs.Accent
import app.milewage.data.prefs.AppTheme
import app.milewage.data.prefs.UiPreferences
import app.milewage.phone.BuildConfig
import app.milewage.phone.R
import app.milewage.phone.logic.PermissionLadder
import app.milewage.phone.platform.ActivityPermissions
import app.milewage.phone.ui.Texts
import app.milewage.phone.ui.components.ListRow
import app.milewage.phone.ui.components.RowDivider
import app.milewage.phone.ui.components.Rows
import app.milewage.phone.ui.components.Screen
import app.milewage.phone.ui.export.ExportBackupDialog
import app.milewage.phone.ui.export.ExportReportDialog
import app.milewage.phone.ui.export.rememberBackupImporter
import app.milewage.phone.ui.icons.Icons
import app.milewage.phone.ui.theme.accentSwatch
import app.milewage.phone.ui.theme.surfaces
import app.milewage.phone.ui.theme.wallpaperColoursAvailable
import app.milewage.tracking.TrackingController
import kotlinx.coroutines.launch

private val CURRENCIES = listOf("CAD", "USD", "GBP", "EUR", "AUD", "INR")
private val NUDGE_MINUTES = listOf(0, 15, 30, 60)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreenRoute(
    data: StandaloneData,
    uiPreferences: UiPreferences,
    tracking: TrackingController,
    onOpenPermissions: () -> Unit,
    onOpenLicences: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val profile by remember { data.profileFlow() }.collectAsStateWithLifecycle(initialValue = UserProfile(onboardingDone = true))
    val vehicles by remember { data.vehiclesFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val theme by remember { uiPreferences.theme }.collectAsStateWithLifecycle(initialValue = AppTheme.SYSTEM)
    val accent by remember { uiPreferences.accent }.collectAsStateWithLifecycle(initialValue = Accent.LANE)
    val wallpaper by remember { uiPreferences.useWallpaperColours }.collectAsStateWithLifecycle(initialValue = false)

    var trackingSettings by remember { mutableStateOf(TrackingSettings()) }
    var permsReady by remember { mutableStateOf(true) }

    var showVehiclesDialog by remember { mutableStateOf(false) }
    var showRateDialog by remember { mutableStateOf(false) }
    var showNudgeDialog by remember { mutableStateOf(false) }
    var showMapServerDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showExportReport by remember { mutableStateOf(false) }
    var showExportBackup by remember { mutableStateOf(false) }

    val importBackup = rememberBackupImporter(data = data)

    LaunchedEffect(Unit) {
        trackingSettings = tracking.settings()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val steps = PermissionLadder.steps(ActivityPermissions.facts(context))
        permsReady = PermissionLadder.next(steps) == null
        scope.launch { trackingSettings = tracking.settings() }
    }

    if (showVehiclesDialog) {
        VehiclesDialog(
            vehicles = vehicles,
            onDismiss = { showVehiclesDialog = false },
            onAdd = { name, kind -> scope.launch { data.addVehicle(name, kind) } },
            onUpdate = { id, name, kind, archived -> scope.launch { data.updateVehicle(id, name, kind, archived) } },
        )
    }

    if (showRateDialog) {
        RateDialog(
            profile = profile,
            onDismiss = { showRateDialog = false },
            onSave = { newRate, newCurrency ->
                scope.launch {
                    data.updateProfile { it.copy(rateMinorPerUnit = newRate, currency = newCurrency) }
                    showRateDialog = false
                }
            },
        )
    }

    if (showNudgeDialog) {
        val curMins = (trackingSettings.nudgeAfterMs / 60_000L).toInt()
        AlertDialog(
            onDismissRequest = { showNudgeDialog = false },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text("\"Still on shift?\" reminder") },
            text = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    NUDGE_MINUTES.forEach { mins ->
                        FilterChip(
                            selected = curMins == mins,
                            onClick = {
                                val next = trackingSettings.copy(nudgeAfterMs = if (mins == 0) 0L else mins * 60_000L)
                                trackingSettings = next
                                scope.launch { tracking.updateSettings(next) }
                                showNudgeDialog = false
                            },
                            label = { Text(if (mins == 0) "Off" else "$mins min") },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showNudgeDialog = false }) { Text("Close") } },
        )
    }

    if (showMapServerDialog) {
        var urlDraft by remember(profile.mapMatchUrl) { mutableStateOf(profile.mapMatchUrl) }
        AlertDialog(
            onDismissRequest = { showMapServerDialog = false },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text("Road-snapping endpoint") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Optional stateless Valhalla map-matcher HTTPS URL. Leave blank when offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        placeholder = { Text("https://gis.example.com") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            data.updateProfile { it.copy(mapMatchUrl = urlDraft.trim()) }
                            showMapServerDialog = false
                        }
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showMapServerDialog = false }) { Text("Cancel") } },
        )
    }

    if (showThemeDialog) {
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text("Theme") },
            text = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppTheme.entries.forEach { t ->
                        FilterChip(
                            selected = theme == t,
                            onClick = {
                                scope.launch { uiPreferences.setTheme(t) }
                                showThemeDialog = false
                            },
                            label = { Text(stringResource(Texts.theme(t))) },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showThemeDialog = false }) { Text("Close") } },
        )
    }

    if (showExportReport) {
        ExportReportDialog(
            data = data,
            vehicles = vehicles,
            timezone = profile.timezone,
            dateCountry = profile.dateCountry,
            onDismiss = { showExportReport = false },
        )
    }

    if (showExportBackup) {
        ExportBackupDialog(
            data = data,
            onDismiss = { showExportBackup = false },
        )
    }

    Screen(title = stringResource(R.string.nav_settings)) {
        // 1. Vehicles & Rate
        item(key = "vehicles-rate") {
            val activeNames = vehicles.filter { it.active }.joinToString(", ") { it.name }.ifEmpty { "None" }
            val rateValue = profile.rateMinorPerUnit?.takeIf { it > 0L }?.let {
                "${formatMoney(it, profile.currency)} / ${profile.distanceUnit.label}"
            } ?: "Off"
            Rows(label = "Vehicles & rate") {
                ListRow(
                    headline = "Vehicles",
                    supporting = activeNames,
                    onClick = { showVehiclesDialog = true },
                )
                RowDivider()
                ListRow(
                    headline = "Mileage rate",
                    trailing = { Text(rateValue, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { showRateDialog = true },
                )
                RowDivider()
                ListRow(
                    headline = "Distance unit",
                    trailing = {
                        Text(
                            if (profile.distanceUnit == DistanceUnit.KM) "Kilometres" else "Miles",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = {
                        val next = if (profile.distanceUnit == DistanceUnit.KM) DistanceUnit.MI else DistanceUnit.KM
                        scope.launch { data.updateProfile { it.copy(distanceUnit = next) } }
                    },
                )
            }
        }

        // 2. Tracking
        item(key = "tracking") {
            val nudgeMins = (trackingSettings.nudgeAfterMs / 60_000L).toInt()
            Rows(label = "Tracking") {
                ListRow(
                    headline = "Permissions",
                    trailing = {
                        Text(
                            if (permsReady) "All allowed" else "Action needed",
                            color = if (permsReady) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = onOpenPermissions,
                )
                RowDivider()
                ListRow(
                    headline = "Auto-record drives",
                    trailing = {
                        Switch(
                            checked = trackingSettings.movementLogEnabled,
                            onCheckedChange = { on ->
                                val next = trackingSettings.copy(movementLogEnabled = on)
                                trackingSettings = next
                                scope.launch { tracking.updateSettings(next) }
                            },
                        )
                    },
                    role = Role.Switch,
                    onClick = {
                        val next = trackingSettings.copy(movementLogEnabled = !trackingSettings.movementLogEnabled)
                        trackingSettings = next
                        scope.launch { tracking.updateSettings(next) }
                    },
                )
                RowDivider()
                ListRow(
                    headline = "Snap routes to roads",
                    supporting = profile.mapMatchUrl.takeIf { it.isNotBlank() },
                    trailing = {
                        Switch(
                            checked = profile.snapToRoads,
                            onCheckedChange = { on ->
                                scope.launch { data.updateProfile { it.copy(snapToRoads = on) } }
                            },
                        )
                    },
                    onClick = { showMapServerDialog = true },
                )
                RowDivider()
                ListRow(
                    headline = "\"Still on shift?\" reminder",
                    trailing = {
                        Text(if (nudgeMins <= 0) "Off" else "$nudgeMins min", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    onClick = { showNudgeDialog = true },
                )
                RowDivider()
                ListRow(
                    headline = "Odometer reminder",
                    trailing = {
                        Switch(
                            checked = profile.odometerReminder,
                            onCheckedChange = { on ->
                                scope.launch { data.updateProfile { it.copy(odometerReminder = on) } }
                            },
                        )
                    },
                    role = Role.Switch,
                    onClick = {
                        scope.launch { data.updateProfile { it.copy(odometerReminder = !it.odometerReminder) } }
                    },
                )
            }
        }

        // 3. Export & Backup
        item(key = "export-backup") {
            Rows(label = "Export & backup") {
                ListRow(
                    headline = "Export mileage report (PDF / CSV)",
                    onClick = { showExportReport = true },
                )
                RowDivider()
                ListRow(
                    headline = "Export backup (.milewage)",
                    onClick = { showExportBackup = true },
                )
                RowDivider()
                ListRow(
                    headline = "Import backup (.milewage)",
                    onClick = importBackup,
                )
            }
        }

        // 4. Appearance & About
        item(key = "appearance-about") {
            Rows(label = "Appearance & about") {
                ListRow(
                    headline = "Theme",
                    trailing = { Text(stringResource(Texts.theme(theme)), color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { showThemeDialog = true },
                )
                RowDivider()
                ListRow(
                    headline = "Accent colour",
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Accent.entries.forEach { a ->
                                val (fill, check) = accentSwatch(a)
                                val chosen = !wallpaper && accent == a
                                Box(
                                    Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(fill)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                        .clickable {
                                            scope.launch {
                                                uiPreferences.setUseWallpaperColours(false)
                                                uiPreferences.setAccent(a)
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (chosen) Icon(Icons.Check, contentDescription = null, tint = check, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    },
                )
                if (wallpaperColoursAvailable) {
                    RowDivider()
                    ListRow(
                        headline = "Wallpaper colours",
                        trailing = {
                            Switch(
                                checked = wallpaper,
                                onCheckedChange = { on -> scope.launch { uiPreferences.setUseWallpaperColours(on) } },
                            )
                        },
                        role = Role.Switch,
                        onClick = { scope.launch { uiPreferences.setUseWallpaperColours(!wallpaper) } },
                    )
                }
                RowDivider()
                ListRow(
                    headline = stringResource(R.string.settings_licences),
                    onClick = onOpenLicences,
                )
                RowDivider()
                ListRow(
                    headline = "Version",
                    trailing = { Text(BuildConfig.VERSION_NAME, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
            }
        }
    }
}

private val VEHICLE_KINDS = listOf("car" to "Car", "motorcycle" to "Motorcycle", "bicycle" to "Bicycle")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VehiclesDialog(
    vehicles: List<VehicleRecord>,
    onDismiss: () -> Unit,
    onAdd: (String, String) -> Unit,
    onUpdate: (String, String, String, Boolean) -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    var newKind by remember { mutableStateOf("car") }
    var editing by remember { mutableStateOf<VehicleRecord?>(null) }
    val activeCount = vehicles.count { it.active }

    val editTarget = editing
    if (editTarget != null) {
        var draftName by remember(editTarget.id) { mutableStateOf(editTarget.name) }
        var draftKind by remember(editTarget.id) { mutableStateOf(editTarget.kind) }
        AlertDialog(
            onDismissRequest = { editing = null },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text("Edit vehicle") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = draftName,
                        onValueChange = { draftName = it },
                        label = { Text("Vehicle name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VEHICLE_KINDS.forEach { (code, lbl) ->
                            FilterChip(
                                selected = draftKind == code,
                                onClick = { draftKind = code },
                                label = { Text(lbl) },
                            )
                        }
                    }
                    if (editTarget.active && activeCount > 1) {
                        TextButton(
                            onClick = {
                                onUpdate(editTarget.id, draftName.trim().ifEmpty { editTarget.name }, draftKind, true)
                                editing = null
                            },
                        ) { Text("Archive vehicle", color = MaterialTheme.colorScheme.error) }
                    } else if (!editTarget.active) {
                        TextButton(
                            onClick = {
                                onUpdate(editTarget.id, draftName.trim().ifEmpty { editTarget.name }, draftKind, false)
                                editing = null
                            },
                        ) { Text("Restore vehicle") }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = draftName.isNotBlank(),
                    onClick = {
                        onUpdate(editTarget.id, draftName.trim(), draftKind, !editTarget.active)
                        editing = null
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) { Text("Cancel") }
            },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.surfaces.popover,
        title = { Text("Vehicles") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                vehicles.forEach { v ->
                    val kindLabel = VEHICLE_KINDS.firstOrNull { it.first == v.kind }?.second ?: "Car"
                    Row(
                        Modifier.fillMaxWidth().clickable { editing = v }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(v.name, style = MaterialTheme.typography.bodyLarge)
                            val meta = if (!v.active) "$kindLabel · Archived" else kindLabel
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { editing = v }) { Text("Edit") }
                    }
                }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Add vehicle") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (newName.isNotBlank()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            VEHICLE_KINDS.forEach { (code, lbl) ->
                                FilterChip(
                                    selected = newKind == code,
                                    onClick = { newKind = code },
                                    label = { Text(lbl) },
                                )
                            }
                        }
                        TextButton(
                            onClick = {
                                onAdd(newName.trim(), newKind)
                                newName = ""
                            },
                        ) { Text("Add") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RateDialog(
    profile: UserProfile,
    onDismiss: () -> Unit,
    onSave: (Long?, String) -> Unit,
) {
    var rateText by remember {
        mutableStateOf(profile.rateMinorPerUnit?.takeIf { it > 0L }?.let { moneyInput(it, profile.currency) }.orEmpty())
    }
    var currency by remember { mutableStateOf(profile.currency) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.surfaces.popover,
        title = { Text("Mileage rate") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = rateText,
                    onValueChange = { rateText = it },
                    label = { Text("Rate per ${profile.distanceUnit.label}") },
                    placeholder = { Text("0.68") },
                    supportingText = { Text("Leave blank to hide dollar deduction figures") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val list = if (currency in CURRENCIES) CURRENCIES else listOf(currency) + CURRENCIES
                    list.forEach { code ->
                        FilterChip(
                            selected = currency == code,
                            onClick = { currency = code },
                            label = { Text(code) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val minor = if (rateText.isBlank()) null else parseMoney(rateText, currency)?.takeIf { it > 0L }
                    onSave(minor, currency)
                },
            ) { Text("Save") }
        },
        dismissButton = {
            if (profile.rateMinorPerUnit != null) {
                TextButton(onClick = { onSave(null, currency) }) { Text("Clear rate") }
            } else {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
