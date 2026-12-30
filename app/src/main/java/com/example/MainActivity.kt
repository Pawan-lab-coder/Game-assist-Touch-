package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.CommandHubScreen
import com.example.ui.MainViewModel
import com.example.ui.MultiTouchLabScreen
import com.example.ui.PermissionDashboardScreen
import com.example.ui.theme.GameAssistTouchTheme

// [BLOCK: MAIN_ACTIVITY_NAVIGATION]
object AppRoutes {
    const val ROUTE_HUB = "command_hub"
    const val ROUTE_LAB = "multitouch_lab"
    const val ROUTE_PERMISSIONS = "permission_dashboard"
}

private data class NavDestinationItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GameAssistTouchTheme {
                GameAssistRootApp()
            }
        }
    }
}

@Composable
fun GameAssistRootApp(viewModel: MainViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: AppRoutes.ROUTE_HUB

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshDiagnostics()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshDiagnostics()
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !uiState.permissionStatus.postNotificationsGranted
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            runCatching {
                val json = viewModel.exportAllPresetsJson()
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                viewModel.showBanner("Exported presets to JSON backup.")
            }.onFailure { err ->
                viewModel.showBanner("Export failed: ${err.message}")
            }
        }
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: ""
            }.onSuccess { raw ->
                if (raw.isNotBlank()) viewModel.importPresetsJson(raw)
            }
        }
    }

    LaunchedEffect(uiState.statusBanner) {
        val msg = uiState.statusBanner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    val destinations = remember {
        listOf(
            NavDestinationItem(AppRoutes.ROUTE_HUB, "Dashboard", Icons.Default.Dashboard, "nav_hub"),
            NavDestinationItem(AppRoutes.ROUTE_LAB, "Lab", Icons.Default.TouchApp, "nav_lab"),
            NavDestinationItem(AppRoutes.ROUTE_PERMISSIONS, "Engine", Icons.Default.Security, "nav_permissions")
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        destinations.forEach { dest ->
                            NavigationBarItem(
                                selected = currentRoute == dest.route,
                                onClick = {
                                    navController.navigate(dest.route) {
                                        popUpTo(AppRoutes.ROUTE_HUB) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(dest.icon, contentDescription = dest.label) },
                                label = { Text(dest.label, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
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
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        destinations.forEach { dest ->
                            NavigationRailItem(
                                selected = currentRoute == dest.route,
                                onClick = {
                                    navController.navigate(dest.route) {
                                        popUpTo(AppRoutes.ROUTE_HUB) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(dest.icon, contentDescription = dest.label) },
                                label = { Text(dest.label, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = AppRoutes.ROUTE_HUB,
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp)
                    ) {
                        composable(AppRoutes.ROUTE_HUB) {
                            CommandHubScreen(
                                uiState = uiState,
                                onToggleOverlay = { viewModel.toggleOverlayService() },
                                onOpenVisualCanvas = { viewModel.openOnScreenCanvasOverlay() },
                                onSpawnTrigger = { viewModel.spawnTriggerOnActivePreset() },
                                onToggleMasterEnabled = { viewModel.toggleMasterEnabled(it) },
                                onTestMacro = { viewModel.testSelectedSimulation() },
                                onExportJsonClick = {
                                    exportJsonLauncher.launch("game_assist_presets_backup.json")
                                },
                                onImportJsonClick = {
                                    importJsonLauncher.launch(arrayOf("application/json", "text/plain"))
                                },
                                onNavigatePermissions = {
                                    navController.navigate(AppRoutes.ROUTE_PERMISSIONS) {
                                        launchSingleTop = true
                                    }
                                },
                                onRelinkTrigger = { triggerId, simId ->
                                    viewModel.relinkTrigger(triggerId, simId)
                                },
                                onAutoFixPreset = {
                                    viewModel.autoFixActivePreset()
                                },
                                onToggleShowConnections = { enabled ->
                                    viewModel.setShowConnections(enabled)
                                }
                            )
                        }
                        composable(AppRoutes.ROUTE_LAB) {
                            MultiTouchLabScreen(
                                uiState = uiState,
                                inspectJsonProvider = { viewModel.exportTriggersInspectJson() },
                                onLabDispatchRelease = { triggerId, label, action, mode, reason ->
                                    viewModel.runLabReleaseDispatch(triggerId, label, action, mode, reason)
                                },
                                onReleaseAll = { viewModel.releaseAllRouterPointers() },
                                onExportJsonClick = {
                                    exportJsonLauncher.launch("game_assist_presets_backup.json")
                                },
                                onNotify = { msg -> viewModel.showBanner(msg) }
                            )
                        }
                        composable(AppRoutes.ROUTE_PERMISSIONS) {
                            PermissionDashboardScreen(
                                uiState = uiState,
                                permissionManager = viewModel.permissionManager,
                                systemControlManager = viewModel.systemControlManager,
                                onRefresh = { viewModel.refreshDiagnostics() },
                                onSelectEnginePreference = { viewModel.setDispatchEnginePreference(it) },
                                onLaunchIntent = { viewModel.launchSystemIntent(it) },
                                onRequestShizuku = { viewModel.permissionManager.requestShizukuPermission() },
                                onFixUntrustedTouches = { viewModel.fixUntrustedTouchesViaShizuku() }
                            )
                        }
                    }
                }
            }
        }
    }
}
