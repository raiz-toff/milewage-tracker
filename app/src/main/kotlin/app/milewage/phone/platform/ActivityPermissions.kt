package app.milewage.phone.platform

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.milewage.phone.logic.PermStepId
import app.milewage.phone.logic.PermissionFacts
import app.milewage.phone.logic.Runtime
import app.milewage.tracking.TrackingPermissions

object ActivityPermissions {
    const val PREFS = "app_permissions"
    private const val NOTIFICATIONS_ASKED = "notifications_asked"

    fun rationale(context: Context, permission: String): Boolean {
        val activity = context.activity() ?: return false
        return ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }

    private fun askedKey(step: PermStepId) = when (step) {
        PermStepId.NOTIFICATIONS -> NOTIFICATIONS_ASKED
        else -> "asked_${step.name.lowercase()}"
    }

    fun markAsked(context: Context, step: PermStepId) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(askedKey(step), true) }
    }

    fun permissionsFor(step: PermStepId): Array<String> = when (step) {
        PermStepId.LOCATION -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        PermStepId.ALL_THE_TIME -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else emptyArray()
        PermStepId.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        PermStepId.LOCAL_NETWORK, PermStepId.LOCATION_SWITCH, PermStepId.BATTERY -> emptyArray()
    }

    @SuppressLint("InlinedApi")
    fun facts(context: Context): PermissionFacts {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun runtime(step: PermStepId, permission: String?): Runtime {
            if (permission == null) return Runtime(granted = true)
            return Runtime(
                granted = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED,
                asked = prefs.getBoolean(askedKey(step), false),
                rationale = rationale(context, permission),
            )
        }
        val t = TrackingPermissions.state(context)
        val sdk = Build.VERSION.SDK_INT
        return PermissionFacts(
            sdk = sdk,
            locationSwitch = t.locationEnabled,
            precise = runtime(PermStepId.LOCATION, Manifest.permission.ACCESS_FINE_LOCATION),
            approximateOnly = t.approximateOnly,
            background = runtime(PermStepId.ALL_THE_TIME, if (sdk >= Build.VERSION_CODES.Q) Manifest.permission.ACCESS_BACKGROUND_LOCATION else null),
            notificationsPermission = runtime(PermStepId.NOTIFICATIONS, if (sdk >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null),
            notificationsOn = t.notifications,
            batteryExempt = t.ignoringBatteryOptimizations,
            localNetworkNeeded = false,
            localNetwork = Runtime(granted = true),
            maker = Build.MANUFACTURER ?: "",
        )
    }

    fun allTheTimeLabel(context: Context): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) context.packageManager.backgroundPermissionOptionLabel.toString().takeIf { it.isNotBlank() } else null

    fun canPostNotifications(context: Context): Boolean {
        val nm = androidx.core.app.NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    private tailrec fun Context.activity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }
}
