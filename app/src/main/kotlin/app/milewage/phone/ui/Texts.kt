package app.milewage.phone.ui

import androidx.annotation.StringRes
import app.milewage.data.prefs.AppTheme
import app.milewage.phone.R
import app.milewage.phone.logic.PermAction
import app.milewage.phone.logic.PermState
import app.milewage.phone.logic.PermStepId

object Texts {
    @StringRes
    fun permTitle(id: PermStepId): Int = when (id) {
        PermStepId.LOCATION_SWITCH -> R.string.perm_switch
        PermStepId.LOCATION -> R.string.perm_location
        PermStepId.ALL_THE_TIME -> R.string.perm_always
        PermStepId.NOTIFICATIONS -> R.string.perm_notifications
        PermStepId.BATTERY -> R.string.perm_battery
        PermStepId.LOCAL_NETWORK -> R.string.perm_local_network
    }

    @StringRes
    fun permPurpose(id: PermStepId): Int = when (id) {
        PermStepId.LOCATION_SWITCH -> R.string.perm_switch_purpose
        PermStepId.LOCATION -> R.string.perm_location_purpose
        PermStepId.ALL_THE_TIME -> R.string.perm_always_purpose
        PermStepId.NOTIFICATIONS -> R.string.perm_notifications_purpose
        PermStepId.BATTERY -> R.string.perm_battery_purpose
        PermStepId.LOCAL_NETWORK -> R.string.perm_local_network_purpose
    }

    @StringRes
    fun permState(id: PermStepId, s: PermState): Int = when {
        id == PermStepId.LOCATION_SWITCH -> if (s == PermState.DONE) R.string.perm_state_on else R.string.perm_state_off
        id == PermStepId.BATTERY -> if (s == PermState.DONE) R.string.perm_state_unlimited else R.string.perm_state_limited
        else -> when (s) {
            PermState.DONE -> R.string.perm_state_done
            PermState.TODO -> R.string.perm_state_todo
            PermState.APPROXIMATE -> R.string.perm_state_approximate
            PermState.BLOCKED -> R.string.perm_state_blocked
            PermState.WAITING -> R.string.perm_state_waiting
        }
    }

    @StringRes
    fun permAction(id: PermStepId, a: PermAction): Int = when (a) {
        PermAction.NONE -> R.string.perm_state_done
        PermAction.APP_SETTINGS -> R.string.open_app_settings
        PermAction.LOCATION_SETTINGS -> R.string.fix_location_settings
        PermAction.BATTERY_LIST -> R.string.fix_battery_settings
        PermAction.NOTIFICATION_SETTINGS -> R.string.perm_open_notification_settings
        PermAction.REQUEST -> when (id) {
            PermStepId.LOCATION -> R.string.perm_allow_location
            PermStepId.ALL_THE_TIME -> R.string.perm_all_the_time_option
            PermStepId.NOTIFICATIONS -> R.string.fix_notifications
            PermStepId.LOCAL_NETWORK -> R.string.perm_allow_local
            PermStepId.LOCATION_SWITCH -> R.string.fix_location_settings
            PermStepId.BATTERY -> R.string.fix_battery_settings
        }
    }

    @StringRes
    fun theme(t: AppTheme): Int = when (t) {
        AppTheme.SYSTEM -> R.string.theme_system
        AppTheme.LIGHT -> R.string.theme_light
        AppTheme.DARK -> R.string.theme_dark
    }
}
