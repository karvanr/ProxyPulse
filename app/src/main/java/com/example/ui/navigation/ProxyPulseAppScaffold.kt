package com.example.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.data.preferences.UserSettings
import com.example.ui.home.HomeRouteScreen
import com.example.ui.servers.AddConfigRouteScreen
import com.example.ui.servers.RepositoriesRouteScreen
import com.example.ui.servers.ServerDetailRouteScreen
import com.example.ui.servers.ServersRouteScreen
import com.example.ui.servers.ServersViewModel
import com.example.ui.servers.TestingRouteScreen
import com.example.ui.settings.SettingsRouteScreen
import kotlin.reflect.KClass

private data class TopLevelDestination(
    val route: TopLevelRoute,
    val routeClass: KClass<out TopLevelRoute>,
    @StringRes val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val TOP_LEVEL_DESTINATIONS = listOf(
    TopLevelDestination(
        route = HomeRoute,
        routeClass = HomeRoute::class,
        labelRes = R.string.nav_home,
        selectedIcon = Icons.Rounded.Home,
        unselectedIcon = Icons.Outlined.Home,
        testTag = "nav_home"
    ),
    TopLevelDestination(
        route = ServersRoute,
        routeClass = ServersRoute::class,
        labelRes = R.string.nav_servers,
        selectedIcon = Icons.Rounded.Dns,
        unselectedIcon = Icons.Outlined.Dns,
        testTag = "nav_servers"
    ),
    TopLevelDestination(
        route = SettingsRoute,
        routeClass = SettingsRoute::class,
        labelRes = R.string.nav_settings,
        selectedIcon = Icons.Rounded.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_settings"
    )
)

@Composable
fun ProxyPulseAppScaffold(
    settings: UserSettings,
    onRequestVpnPermission: () -> Unit,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    sharedServersViewModel: ServersViewModel = hiltViewModel()
) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    val isTopLevel = currentDestination == null || TOP_LEVEL_DESTINATIONS.any { dest ->
        currentDestination.hierarchy.any { it.hasRoute(dest.routeClass) }
    }

    fun navigateTopLevel(route: TopLevelRoute) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (isTopLevel && !useNavigationRail) {
                    NavigationBar(
                        modifier = Modifier.testTag("bottom_navigation_bar")
                    ) {
                        TOP_LEVEL_DESTINATIONS.forEach { dest ->
                            val selected = currentDestination?.hierarchy?.any {
                                it.hasRoute(dest.routeClass)
                            } ?: (dest.route == HomeRoute)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTopLevel(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(dest.labelRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isTopLevel && useNavigationRail) {
                    NavigationRail(
                        modifier = Modifier
                            .fillMaxHeight()
                            .testTag("navigation_rail")
                    ) {
                        Spacer(modifier = Modifier.weight(1f))
                        TOP_LEVEL_DESTINATIONS.forEach { dest ->
                            val selected = currentDestination?.hierarchy?.any {
                                it.hasRoute(dest.routeClass)
                            } ?: (dest.route == HomeRoute)
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTopLevel(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(dest.labelRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    NavHost(
                        navController = navController,
                        startDestination = HomeRoute
                    ) {
                        composable<HomeRoute> {
                            HomeRouteScreen(
                                onNavigateToServers = { navigateTopLevel(ServersRoute) },
                                onNavigateToServerDetail = { id ->
                                    navController.navigate(ServerDetailRoute(id))
                                },
                                onNavigateToSources = { navController.navigate(RepositoriesRoute) },
                                onNavigateToTesting = { navController.navigate(TestingRoute) },
                                onRequestVpnPermission = onRequestVpnPermission
                            )
                        }
                        composable<ServersRoute> {
                            ServersRouteScreen(
                                onOpenServerDetail = { id ->
                                    navController.navigate(ServerDetailRoute(id))
                                },
                                onRequestVpnPermission = onRequestVpnPermission,
                                onNavigateToRepositories = { navController.navigate(RepositoriesRoute) },
                                onNavigateToAddConfig = { navController.navigate(AddConfigRoute) },
                                onNavigateToTesting = { navController.navigate(TestingRoute) },
                                viewModel = sharedServersViewModel,
                                settings = settings
                            )
                        }
                        composable<RepositoriesRoute> {
                            RepositoriesRouteScreen(
                                onNavigateBack = { navController.popBackStack() },
                                viewModel = sharedServersViewModel,
                                settings = settings
                            )
                        }
                        composable<AddConfigRoute> {
                            AddConfigRouteScreen(
                                onNavigateBack = { navController.popBackStack() },
                                viewModel = sharedServersViewModel,
                                settings = settings
                            )
                        }
                        composable<TestingRoute> {
                            TestingRouteScreen(
                                onNavigateBack = { navController.popBackStack() },
                                onRequestVpnPermission = onRequestVpnPermission,
                                viewModel = sharedServersViewModel,
                                settings = settings
                            )
                        }
                        composable<SettingsRoute> {
                            SettingsRouteScreen()
                        }
                        composable<ServerDetailRoute> {
                            ServerDetailRouteScreen(
                                onNavigateBack = { navController.popBackStack() },
                                onRequestVpnPermission = onRequestVpnPermission,
                                settings = settings
                            )
                        }
                    }
                }
            }
        }
    }
}
