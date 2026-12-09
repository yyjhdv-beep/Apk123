package com.example

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.model.AppLanguage
import com.example.model.OpenVpnProfile
import com.example.model.TunnelStage
import com.example.ui.MainViewModel
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.i18n.resolveStrings
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.OpenVpnManagerScreen
import com.example.ui.screens.ScannerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AetherStTheme
import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable data object DashboardRoute
@Serializable data object OpenVpnRoute
@Serializable data object ScannerRoute
@Serializable data object SettingsRoute

private data class NavDestinationItem(
  val route: Any,
  val label: String,
  val icon: ImageVector,
  val testTag: String,
)

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      val viewModel: MainViewModel = viewModel()
      val state by viewModel.uiState.collectAsStateWithLifecycle()
      val strings = resolveStrings(state.settings.language, Locale.getDefault().language)
      AetherStTheme(
        darkTheme = state.settings.darkTheme,
        strings = strings,
      ) {
        AetherStAppShell(viewModel = viewModel)
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AetherStAppShell(viewModel: MainViewModel) {
  val strings = LocalAppStrings.current
  val context = LocalContext.current
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val navController = rememberNavController()
  val snackbarHostState = remember { SnackbarHostState() }
  var pendingProfileConnect by remember { mutableStateOf<OpenVpnProfile?>(null) }

  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

  val vpnConsentLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
      if (res.resultCode == Activity.RESULT_OK) {
        val specific = pendingProfileConnect
        pendingProfileConnect = null
        if (specific != null) {
          viewModel.connectWithSpecificProfile(context, specific)
        } else {
          viewModel.startTunnel(context)
        }
      } else {
        pendingProfileConnect = null
      }
    }

  fun launchVpnFlow(specificProfile: OpenVpnProfile? = null) {
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
          PackageManager.PERMISSION_GRANTED
    ) {
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val prepIntent = VpnService.prepare(context)
    if (prepIntent != null) {
      pendingProfileConnect = specificProfile
      vpnConsentLauncher.launch(prepIntent)
    } else if (specificProfile != null) {
      viewModel.connectWithSpecificProfile(context, specificProfile)
    } else {
      viewModel.startTunnel(context)
    }
  }

  LaunchedEffect(state.statusBanner) {
    val msg = state.statusBanner ?: return@LaunchedEffect
    snackbarHostState.showSnackbar(msg)
    viewModel.clearBanner()
  }

  val navItems =
    listOf(
      NavDestinationItem(DashboardRoute, strings.navDashboard, Icons.Filled.Dashboard, "nav_dashboard"),
      NavDestinationItem(OpenVpnRoute, strings.navOpenVpn, Icons.Filled.VpnKey, "nav_openvpn"),
      NavDestinationItem(ScannerRoute, strings.navScanner, Icons.Filled.Radar, "nav_scanner"),
      NavDestinationItem(SettingsRoute, strings.navSettings, Icons.Filled.Settings, "nav_settings"),
    )

  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDest = backStackEntry?.destination

  fun navigateTab(route: Any) {
    navController.navigate(route) {
      popUpTo(navController.graph.findStartDestination().id) { saveState = true }
      launchSingleTop = true
      restoreState = true
    }
  }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val useRail = maxWidth >= 600.dp

    Scaffold(
      contentWindowInsets = WindowInsets.safeDrawing,
      snackbarHost = { SnackbarHost(snackbarHostState) },
      topBar = {
        TopAppBar(
          title = {
            Text(
              text = strings.appTitle,
              style = MaterialTheme.typography.titleLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          },
          actions = {
            TextButton(
              onClick = {
                val nextLang =
                  if (strings.isPersian) AppLanguage.ENGLISH else AppLanguage.PERSIAN
                viewModel.selectLanguage(nextLang)
              },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("quick_language_toggle"),
            ) {
              Text(
                text = if (strings.isPersian) "EN" else "فارسی",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
              )
            }
          },
          colors =
            TopAppBarDefaults.topAppBarColors(
              containerColor = MaterialTheme.colorScheme.background,
            ),
        )
      },
      bottomBar = {
        if (!useRail) {
          NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
            navItems.forEach { item ->
              val selected = currentDest?.hasRoute(item.route::class) == true
              NavigationBarItem(
                selected = selected,
                onClick = { navigateTab(item.route) },
                icon = { Icon(item.icon, contentDescription = item.label) },
                label = { Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag(item.testTag),
              )
            }
          }
        }
      },
    ) { innerPadding ->
      Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
        if (useRail) {
          NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
            navItems.forEach { item ->
              val selected = currentDest?.hasRoute(item.route::class) == true
              NavigationRailItem(
                selected = selected,
                onClick = { navigateTab(item.route) },
                icon = { Icon(item.icon, contentDescription = item.label) },
                label = { Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag(item.testTag),
              )
            }
          }
        }

        Box(modifier = Modifier.weight(1f).fillMaxSize()) {
          NavHost(
            navController = navController,
            startDestination = DashboardRoute,
          ) {
            composable<DashboardRoute> {
              DashboardScreen(
                state = state,
                onToggleConnect = {
                  val isRunning =
                    state.telemetry.stage != TunnelStage.DISCONNECTED &&
                      state.telemetry.stage != TunnelStage.OPENVPN_DISCONNECTED &&
                      state.telemetry.stage != TunnelStage.ERROR
                  if (isRunning) {
                    viewModel.stopTunnel(context)
                  } else {
                    launchVpnFlow(null)
                  }
                },
                onSelectProtocol = viewModel::selectProtocol,
                onSelectChainMode = viewModel::selectOpenVpnMode,
                onVerifyIp = viewModel::verifyIpAndLeaks,
                onOpenOpenVpnTab = { navigateTab(OpenVpnRoute) },
              )
            }
            composable<OpenVpnRoute> {
              OpenVpnManagerScreen(
                state = state,
                onImportFile = viewModel::importOvpnFileContent,
                onImportUrl = viewModel::importOvpnFromUrl,
                onSaveManual = viewModel::saveManualProfile,
                onAttachCert = viewModel::attachExternalCertificate,
                onSelectProfile = viewModel::selectOpenVpnProfile,
                onConnectProfile = { profile -> launchVpnFlow(profile) },
                onDisconnect = { viewModel.stopTunnel(context) },
                onTestProfile = viewModel::testProfileConnectivity,
                onRenameProfile = viewModel::renameProfile,
                onDeleteProfile = viewModel::deleteProfile,
              )
            }
            composable<ScannerRoute> {
              ScannerScreen(
                state = state,
                onScanAll = viewModel::scanEndpoints,
                onSelectEndpoint = viewModel::selectEndpoint,
                onAddCustomEndpoint = viewModel::addCustomEndpoint,
              )
            }
            composable<SettingsRoute> {
              SettingsScreen(
                state = state,
                onUpdateSettings = viewModel::updateSettings,
              )
            }
          }
        }
      }
    }
  }
}
