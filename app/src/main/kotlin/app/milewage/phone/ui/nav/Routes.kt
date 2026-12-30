package app.milewage.phone.ui.nav

import kotlinx.serialization.Serializable

@Serializable
data object OnboardingGraph

@Serializable
data object QuickSetupRoute

@Serializable
data object OnboardingPermissionsRoute

@Serializable
data object MainGraph

@Serializable
data object HomeRoute

@Serializable
data object ShiftsRoute

@Serializable
data class ShiftDetailRoute(val shiftId: String)

@Serializable
data object SettingsRoute

@Serializable
data object PermissionsRoute

@Serializable
data object LicencesRoute
