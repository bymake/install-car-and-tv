package app.pwhs.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.pwhs.tv.ui.components.TouchBox
import app.pwhs.tv.presentation.advanced.CompactAdvancedScreen
import app.pwhs.tv.presentation.manage.ManageScreen
import app.pwhs.tv.presentation.receive.ReceiveScreen
import app.pwhs.tv.presentation.settings.SettingsScreen

/**
 * True when the window is narrow (portrait phone / small tablet). TV screens are >= 960dp wide,
 * so 720dp cleanly separates the 10-foot layout from the compact one.
 */
val LocalTvCompactLayout = compositionLocalOf { false }

/** Top-level destinations reachable from the side rail. */
private object TvRoute {
    const val RECEIVE = "receive"
    const val MANAGE = "manage"
    const val SETTINGS = "settings"
    const val ADVANCED = "advanced"
}

/**
 * Top-level TV shell: a static side Navigation Rail driving a Navigation Compose [NavHost].
 * On narrow / portrait windows the rail folds into a bottom navigation pill so the same TV app
 * stays usable at any resolution.
 */
@Composable
fun TvApp(modifier: Modifier = Modifier) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: TvRoute.RECEIVE

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
    ) {
        val compact = maxWidth <= 800.dp
        // Auto-scale the phone compact layout: designed at 360dp wide, enlarged uniformly on
        // wider portrait screens (capped at 2x) so fonts/buttons/cards grow with the display.
        val baseDensity = LocalDensity.current
        val compactScale = if (compact) (maxWidth.value / 360f).coerceIn(1f, 2f) else 1f
        val effectiveDensity = if (compact) {
            Density(baseDensity.density * compactScale, baseDensity.fontScale)
        } else {
            baseDensity
        }
        CompositionLocalProvider(
            LocalTvCompactLayout provides compact,
            LocalDensity provides effectiveDensity,
        ) {
            if (compact) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        CompactNavHost(navController, Modifier.fillMaxSize())
                    }
                    MobileBottomNav(
                        currentRoute = currentRoute,
                        onSelect = { navController.switchTab(it) },
                    )
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    // Static Side Navigation Rail (Icon only)
                    Column(
                        Modifier
                            .fillMaxHeight()
                            .width(100.dp)
                            .background(MaterialTheme.colorScheme.surface)
                            // Overscan-safe: the rail background bleeds to the edge
                            .padding(start = 32.dp, end = 12.dp, top = 28.dp, bottom = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // App Logo
                        Box(
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.logo),
                                contentDescription = null,
                                modifier = Modifier.size(32.dp),
                                tint = Color.Unspecified
                            )
                        }

                        Spacer(Modifier.height(32.dp))

                        NavigationItem(
                            selected = currentRoute == TvRoute.RECEIVE,
                            onClick = { navController.switchTab(TvRoute.RECEIVE) },
                            iconRes = R.drawable.ic_apk_install,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(12.dp))
                        NavigationItem(
                            selected = currentRoute == TvRoute.MANAGE,
                            onClick = { navController.switchTab(TvRoute.MANAGE) },
                            iconRes = R.drawable.ic_delete,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(12.dp))
                        NavigationItem(
                            selected = currentRoute == TvRoute.SETTINGS,
                            onClick = { navController.switchTab(TvRoute.SETTINGS) },
                            iconRes = R.drawable.ic_setting,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Content Area
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        TvNavHost(navController, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

@Composable
private fun TvNavHost(navController: NavHostController, modifier: Modifier = Modifier) {
    NavHost(
        navController = navController,
        startDestination = TvRoute.RECEIVE,
        modifier = modifier,
    ) {
        composable(TvRoute.RECEIVE) { ReceiveScreen(modifier = Modifier.fillMaxSize()) }
        composable(TvRoute.MANAGE) { ManageScreen(modifier = Modifier.fillMaxSize()) }
        composable(TvRoute.SETTINGS) { SettingsScreen(modifier = Modifier.fillMaxSize()) }
    }
}

/** Portrait-only nav graph: TV tabs plus the extra "高级" tab; the TV graph stays untouched. */
@Composable
private fun CompactNavHost(navController: NavHostController, modifier: Modifier = Modifier) {
    NavHost(
        navController = navController,
        startDestination = TvRoute.RECEIVE,
        modifier = modifier,
    ) {
        composable(TvRoute.RECEIVE) { ReceiveScreen(modifier = Modifier.fillMaxSize()) }
        composable(TvRoute.MANAGE) { ManageScreen(modifier = Modifier.fillMaxSize()) }
        composable(TvRoute.SETTINGS) { SettingsScreen(modifier = Modifier.fillMaxSize()) }
        composable(TvRoute.ADVANCED) { CompactAdvancedScreen(modifier = Modifier.fillMaxSize()) }
    }
}

/**
 * Bottom-nav style tab switch: single top-level entry per tab, with the leaving tab's state saved
 * and the entered tab's state restored so it comes back exactly as the user left it.
 */
private fun NavController.switchTab(route: String) {
    if (currentDestination?.route == route) return
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun NavigationItem(
    selected: Boolean,
    onClick: () -> Unit,
    iconRes: Int,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick,
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else Color.Transparent,
            focusedContainerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            pressedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            focusedContentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
        ),
        modifier = modifier
            .height(56.dp) // Fixed height to make it a square-like button
            .clip(shape)
    ) {
        Box(
            Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MobileBottomNav(
    currentRoute: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MobileNavItem(
            selected = currentRoute == TvRoute.RECEIVE,
            onClick = { onSelect(TvRoute.RECEIVE) },
            iconRes = R.drawable.ic_apk_install,
            label = stringResource(R.string.tv_nav_install),
            modifier = Modifier.weight(1f),
        )
        MobileNavItem(
            selected = currentRoute == TvRoute.MANAGE,
            onClick = { onSelect(TvRoute.MANAGE) },
            iconRes = R.drawable.ic_delete,
            label = stringResource(R.string.tv_nav_manage),
            modifier = Modifier.weight(1f),
        )
        MobileNavItem(
            selected = currentRoute == TvRoute.ADVANCED,
            onClick = { onSelect(TvRoute.ADVANCED) },
            iconRes = R.drawable.ic_advanced,
            label = "高级",
            modifier = Modifier.weight(1f),
        )
        MobileNavItem(
            selected = currentRoute == TvRoute.SETTINGS,
            onClick = { onSelect(TvRoute.SETTINGS) },
            iconRes = R.drawable.ic_setting,
            label = stringResource(R.string.tv_nav_settings),
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MobileNavItem(
    selected: Boolean,
    onClick: () -> Unit,
    iconRes: Int,
    label: String,
    modifier: Modifier = Modifier,
) {
    val fg = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    TouchBox(
        onClick = onClick,
        modifier = modifier.height(46.dp),
        shape = RoundedCornerShape(14.dp),
        backgroundColor = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = label,
                tint = fg,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = fg,
                maxLines = 1,
            )
        }
    }
}

