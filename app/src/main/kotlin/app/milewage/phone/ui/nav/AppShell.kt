package app.milewage.phone.ui.nav

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.milewage.phone.AppGraph
import app.milewage.phone.ui.components.LocalSnackbars
import app.milewage.phone.ui.components.MileWageSnackbarHost
import app.milewage.phone.ui.components.Snackbars
import app.milewage.phone.ui.detail.ShiftDetailScreenRoute
import app.milewage.phone.ui.home.HomeScreenRoute
import app.milewage.phone.ui.onboarding.QuickSetupScreen
import app.milewage.phone.ui.permissions.PermissionsScreenRoute
import app.milewage.phone.ui.settings.LicencesScreenRoute
import app.milewage.phone.ui.settings.SettingsScreenRoute
import app.milewage.phone.ui.shifts.ShiftsScreenRoute
import app.milewage.phone.ui.theme.fadeThroughIn
import app.milewage.phone.ui.theme.fadeThroughOut
import app.milewage.phone.ui.theme.sharedAxisXIn
import app.milewage.phone.ui.theme.sharedAxisXOut
import kotlin.reflect.KClass

@Composable
fun AppShell(
    graph: AppGraph,
    onboardingDone: Boolean,
    darkTheme: Boolean,
) {
    val nav = rememberNavController()
    val snackbars = remember { Snackbars() }
    val entry by nav.currentBackStackEntryAsState()
    val destination = entry?.destination
    val showBar = TopLevel.entries.any { top -> destination?.hierarchy?.any { it.hasRoute(top.routeClass) } == true }
    val start: Any = remember { if (onboardingDone) MainGraph else OnboardingGraph }

    CompositionLocalProvider(LocalSnackbars provides snackbars) {
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            snackbarHost = { MileWageSnackbarHost(snackbars) },
            bottomBar = {
                if (showBar) {
                    val selected = TopLevel.entries.firstOrNull { top ->
                        destination?.hierarchy?.any { it.hasRoute(top.routeClass) } == true
                    }
                    MainNavigationBar(selected) { goTo(nav, it.route) }
                }
            },
        ) { padding ->
            NavHost(
                navController = nav,
                startDestination = start,
                modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                enterTransition = { if (peers()) fadeThroughIn() else sharedAxisXIn(forward = true) },
                exitTransition = { if (peers()) fadeThroughOut() else sharedAxisXOut(forward = true) },
                popEnterTransition = { if (peers()) fadeThroughIn() else sharedAxisXIn(forward = false) },
                popExitTransition = { if (peers()) fadeThroughOut() else sharedAxisXOut(forward = false) },
            ) {
                navigation<OnboardingGraph>(startDestination = QuickSetupRoute) {
                    composable<QuickSetupRoute> {
                        QuickSetupScreen(
                            data = graph.data,
                            onContinue = { nav.navigate(OnboardingPermissionsRoute) },
                            onBackupImported = {
                                nav.navigate(MainGraph) {
                                    popUpTo(nav.graph.id) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable<OnboardingPermissionsRoute> {
                        PermissionsScreenRoute(
                            setup = true,
                            onBack = { nav.popBackStack() },
                            onDone = {
                                nav.navigate(MainGraph) {
                                    popUpTo(nav.graph.id) { inclusive = true }
                                }
                            },
                        )
                    }
                }

                navigation<MainGraph>(startDestination = HomeRoute) {
                    composable<HomeRoute> {
                        HomeScreenRoute(
                            data = graph.data,
                            tracking = graph.tracking,
                            onOpenShift = { nav.navigate(ShiftDetailRoute(it)) },
                            onOpenShifts = { goTo(nav, ShiftsRoute) },
                            onOpenPermissions = { nav.navigate(PermissionsRoute) { launchSingleTop = true } },
                        )
                    }
                    composable<ShiftsRoute> {
                        ShiftsScreenRoute(
                            data = graph.data,
                            onOpenShift = { nav.navigate(ShiftDetailRoute(it)) },
                            onGoHome = { goTo(nav, HomeRoute) },
                        )
                    }
                    composable<ShiftDetailRoute> { backStack ->
                        ShiftDetailScreenRoute(
                            shiftId = backStack.toRoute<ShiftDetailRoute>().shiftId,
                            data = graph.data,
                            darkTheme = darkTheme,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable<SettingsRoute> {
                        SettingsScreenRoute(
                            data = graph.data,
                            uiPreferences = graph.uiPreferences,
                            tracking = graph.tracking,
                            onOpenPermissions = { nav.navigate(PermissionsRoute) { launchSingleTop = true } },
                            onOpenLicences = { nav.navigate(LicencesRoute) },
                        )
                    }
                    composable<PermissionsRoute> {
                        PermissionsScreenRoute(
                            setup = false,
                            onBack = { nav.popBackStack() },
                            onDone = { nav.popBackStack() },
                        )
                    }
                    composable<LicencesRoute> {
                        LicencesScreenRoute(onBack = { nav.popBackStack() })
                    }
                }
            }
        }
    }
}

private fun graphClass(entry: NavBackStackEntry): KClass<*>? =
    listOf(OnboardingGraph::class, MainGraph::class)
        .firstOrNull { g -> entry.destination.hierarchy.any { it.hasRoute(g) } }

private fun isTopLevel(entry: NavBackStackEntry): Boolean =
    TopLevel.entries.any { top -> entry.destination.hierarchy.any { it.hasRoute(top.routeClass) } }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.peers(): Boolean =
    (isTopLevel(initialState) && isTopLevel(targetState)) || graphClass(initialState) != graphClass(targetState)

private fun goTo(nav: NavHostController, route: Any) {
    nav.navigate(route) {
        popUpTo<HomeRoute> { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
