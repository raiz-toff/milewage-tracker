package app.milewage.phone.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.milewage.core.format.TimeFormat
import app.milewage.core.format.formatDay
import app.milewage.phone.ui.theme.surfaces
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickerField(
    label: String,
    dateIso: String,
    country: String,
    onDateSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val display = remember(dateIso, country) {
        runCatching { formatDay(LocalDate.parse(dateIso), country) }.getOrDefault(dateIso)
    }

    PickerBox(label = label, value = display, onClick = { open = true }, modifier = modifier)

    if (open) {
        val initialUtcMs = remember(dateIso) {
            runCatching { LocalDate.parse(dateIso).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds() }.getOrNull()
        }
        val state = rememberDatePickerState(initialSelectedDateMillis = initialUtcMs)
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val ms = state.selectedDateMillis
                        if (ms != null) {
                            val picked = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC).date.toString()
                            onDateSelected(picked)
                        }
                        open = false
                    },
                ) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { open = false }) { Text("Cancel") }
            },
        ) {
            DatePicker(state = state)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickerField(
    label: String,
    timeHm: String,
    timeFormat: TimeFormat,
    onTimeSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val (hour, minute) = remember(timeHm) { parseHm(timeHm) }
    val display = remember(hour, minute, timeFormat) { formatHmDisplay(hour, minute, timeFormat) }

    PickerBox(label = label, value = display, onClick = { open = true }, modifier = modifier)

    if (open) {
        val state = rememberTimePickerState(
            initialHour = hour,
            initialMinute = minute,
            is24Hour = timeFormat == TimeFormat.H24,
        )
        AlertDialog(
            onDismissRequest = { open = false },
            containerColor = MaterialTheme.surfaces.popover,
            title = { Text(label) },
            text = {
                TimePicker(state = state)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val hh = state.hour.toString().padStart(2, '0')
                        val mm = state.minute.toString().padStart(2, '0')
                        onTimeSelected("$hh:$mm")
                        open = false
                    },
                ) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { open = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun PickerBox(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .clickable(role = Role.Button, onClick = onClick),
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.surfaces.popover,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyLarge.tabular(), color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

private fun parseHm(hm: String): Pair<Int, Int> {
    val parts = hm.trim().split(":")
    val h = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 9
    val m = parts.getOrNull(1)?.take(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
    return h to m
}

private fun formatHmDisplay(hour: Int, minute: Int, fmt: TimeFormat): String {
    val mm = minute.toString().padStart(2, '0')
    return if (fmt == TimeFormat.H24) {
        "${hour.toString().padStart(2, '0')}:$mm"
    } else {
        val h12 = if (hour % 12 == 0) 12 else hour % 12
        val amPm = if (hour < 12) "AM" else "PM"
        "$h12:$mm $amPm"
    }
}
