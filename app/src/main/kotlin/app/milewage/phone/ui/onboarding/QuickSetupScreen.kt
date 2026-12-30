package app.milewage.phone.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.milewage.core.format.DistanceUnit
import app.milewage.core.format.parseMoney
import app.milewage.core.shift.UserProfile
import app.milewage.data.StandaloneData
import app.milewage.phone.R
import app.milewage.phone.ui.components.BottomAction
import app.milewage.phone.ui.components.BrandButton
import app.milewage.phone.ui.components.CardSurface
import app.milewage.phone.ui.components.Screen
import app.milewage.phone.ui.export.rememberBackupImporter
import kotlinx.coroutines.launch

private val COMMON_CURRENCIES = listOf("CAD", "USD", "GBP", "EUR", "AUD")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickSetupScreen(
    data: StandaloneData,
    onContinue: () -> Unit,
    onBackupImported: () -> Unit,
) {
    val profile by remember { data.profileFlow() }.collectAsStateWithLifecycle(initialValue = UserProfile())
    var unit by rememberSaveable(profile.distanceUnit) { mutableStateOf(profile.distanceUnit) }
    var vehicleName by rememberSaveable { mutableStateOf("") }
    var rateInput by rememberSaveable { mutableStateOf("") }
    var currency by rememberSaveable(profile.currency) { mutableStateOf(profile.currency) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val importBackup = rememberBackupImporter(data = data, onImported = onBackupImported)

    Screen(
        title = stringResource(R.string.app_name),
        subtitle = stringResource(R.string.setup_subtitle),
        bottomBar = {
            BottomAction {
                BrandButton(
                    text = stringResource(R.string.next),
                    busy = saving,
                    onClick = {
                        if (saving) return@BrandButton
                        saving = true
                        val parsedRate = parseMoney(rateInput.trim(), currency)?.takeIf { it > 0L }
                        scope.launch {
                            data.completeOnboarding(
                                unit = unit,
                                vehicleName = vehicleName.trim().ifEmpty { "My car" },
                                rateMinorPerUnit = parsedRate,
                                currency = currency,
                            )
                            saving = false
                            onContinue()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    ) {
        item {
            CardSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.setup_unit_label), style = MaterialTheme.typography.titleSmall)
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            DistanceUnit.entries.forEachIndexed { idx, option ->
                                SegmentedButton(
                                    selected = unit == option,
                                    onClick = { unit = option },
                                    shape = SegmentedButtonDefaults.itemShape(idx, DistanceUnit.entries.size),
                                ) {
                                    Text(if (option == DistanceUnit.KM) stringResource(R.string.unit_km) else stringResource(R.string.unit_mi))
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = vehicleName,
                        onValueChange = { vehicleName = it },
                        label = { Text(stringResource(R.string.setup_vehicle_label)) },
                        placeholder = { Text(stringResource(R.string.setup_vehicle_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item {
            CardSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = rateInput,
                        onValueChange = { rateInput = it },
                        label = { Text("${stringResource(R.string.setup_rate_label)} · per ${unit.label}") },
                        placeholder = { Text("0.68") },
                        supportingText = { Text(stringResource(R.string.setup_rate_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (rateInput.isNotBlank()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val list = if (currency in COMMON_CURRENCIES) COMMON_CURRENCIES else listOf(currency) + COMMON_CURRENCIES
                            list.forEach { code ->
                                FilterChip(
                                    selected = currency == code,
                                    onClick = { currency = code },
                                    label = { Text(code) },
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            OutlinedButton(
                onClick = importBackup,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.setup_import_backup))
            }
        }
    }
}
