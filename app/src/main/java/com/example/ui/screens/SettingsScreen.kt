package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.model.AetherSettings
import com.example.model.AppLanguage
import com.example.model.InstalledAppInfo
import com.example.model.OpenVpnChainMode
import com.example.model.SplitTunnelMode
import com.example.model.TorBridgeType
import com.example.model.TorChainMode
import com.example.ui.AetherUiState
import com.example.ui.i18n.LocalAppStrings

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  state: AetherUiState,
  onUpdateSettings: ((AetherSettings) -> AetherSettings) -> Unit,
  modifier: Modifier = Modifier,
) {
  val strings = LocalAppStrings.current
  val settings = state.settings
  var showSplitAppsDialog by remember { mutableStateOf(false) }

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Column(
        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(
          text = strings.settingsTitle,
          style = MaterialTheme.typography.headlineSmall,
        )

        // Bilingual Language Selector (English / Persian RTL / System)
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Language,
                contentDescription = strings.languageSectionTitle,
                tint = MaterialTheme.colorScheme.primary,
              )
              Text(
                text = strings.languageSectionTitle,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
              )
            }
            Text(
              text = strings.languageSectionSubtitle,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              AppLanguage.entries.forEach { lang ->
                FilterChip(
                  selected = settings.language == lang,
                  onClick = { onUpdateSettings { it.copy(language = lang) } },
                  label = { Text(lang.nativeLabel) },
                  modifier = Modifier.testTag("language_chip_${lang.code}"),
                )
              }
            }
          }
        }

        // OpenVPN Chain Settings Section
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = strings.openVpnChainSettingsHeader,
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = "${strings.activeModeLabel}: ${settings.openVpnMode.title} — ${strings.chainModeDesc(settings.openVpnMode)}",
              style = MaterialTheme.typography.bodyMedium,
            )
            SettingsToggleRow(
              title = strings.dnsLeakProtectionTitle,
              subtitle = strings.dnsLeakProtectionSub,
              checked = settings.dnsLeakProtection,
              testTag = "toggle_dns_leak",
              onCheckedChange = { enabled ->
                onUpdateSettings { it.copy(dnsLeakProtection = enabled) }
              },
            )
            SettingsToggleRow(
              title = strings.ipv6LeakProtectionTitle,
              subtitle = strings.ipv6LeakProtectionSub,
              checked = settings.ipv6LeakProtection,
              testTag = "toggle_ipv6_leak",
              onCheckedChange = { enabled ->
                onUpdateSettings { it.copy(ipv6LeakProtection = enabled) }
              },
            )
            SettingsToggleRow(
              title = strings.autoReconnectTitle,
              subtitle = strings.autoReconnectSub,
              checked = settings.autoReconnectOnNetworkChange,
              testTag = "toggle_auto_reconnect",
              onCheckedChange = { enabled ->
                onUpdateSettings { it.copy(autoReconnectOnNetworkChange = enabled) }
              },
            )
            SettingsToggleRow(
              title = strings.killSwitchAlwaysTitle,
              subtitle = strings.killSwitchAlwaysSub,
              checked = settings.openVpnMode == OpenVpnChainMode.ALWAYS,
              testTag = "toggle_kill_switch",
              onCheckedChange = { enabled ->
                onUpdateSettings {
                  it.copy(openVpnMode = if (enabled) OpenVpnChainMode.ALWAYS else OpenVpnChainMode.AUTO)
                }
              },
            )
            SettingsToggleRow(
              title = strings.darkThemeTitle,
              subtitle = strings.darkThemeSub,
              checked = settings.darkTheme,
              testTag = "toggle_dark_theme",
              onCheckedChange = { enabled ->
                onUpdateSettings { it.copy(darkTheme = enabled) }
              },
            )
          }
        }

        // Tor & BridgeDB Integration (from AetherST)
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = strings.torChainHeader,
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              TorChainMode.entries.forEach { mode ->
                FilterChip(
                  selected = settings.torChainMode == mode,
                  onClick = { onUpdateSettings { it.copy(torChainMode = mode) } },
                  label = { Text(strings.torModeLabel(mode)) },
                  modifier = Modifier.testTag("tor_mode_${mode.name.lowercase()}"),
                )
              }
            }
            Text(
              text = strings.torBridgeTypeLabel,
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              TorBridgeType.entries.forEach { bridge ->
                FilterChip(
                  selected = settings.torBridgeType == bridge,
                  onClick = { onUpdateSettings { it.copy(torBridgeType = bridge) } },
                  label = { Text(strings.torBridgeLabel(bridge)) },
                  modifier = Modifier.testTag("tor_bridge_${bridge.name.lowercase()}"),
                )
              }
            }
            if (settings.torBridgeType == TorBridgeType.CUSTOM) {
              OutlinedTextField(
                value = settings.torCustomBridges,
                onValueChange = { v -> onUpdateSettings { it.copy(torCustomBridges = v) } },
                label = { Text(strings.torCustomBridgesLabel) },
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
              )
            }
          }
        }

        // Split Tunneling (Per-App Routing)
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = strings.splitTunnelHeader,
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = strings.splitTunnelSubtitle,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              SplitTunnelMode.entries.forEach { mode ->
                FilterChip(
                  selected = settings.splitTunnelMode == mode,
                  onClick = { onUpdateSettings { it.copy(splitTunnelMode = mode) } },
                  label = { Text(strings.splitModeLabel(mode)) },
                  modifier = Modifier.testTag("split_mode_${mode.name.lowercase()}"),
                )
              }
            }
            if (settings.splitTunnelMode != SplitTunnelMode.DISABLED) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = strings.splitTunnelAppsCount(settings.splitTunnelPackages.size),
                  style = MaterialTheme.typography.labelLarge,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedButton(
                  onClick = { showSplitAppsDialog = true },
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("split_select_apps_button"),
                ) {
                  Icon(Icons.Filled.Apps, contentDescription = null)
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(strings.splitTunnelSelectApps)
                }
              }
            }
          }
        }

        // Core DNS & Zero Trust Parameters
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = strings.aetherCoreDnsHeader,
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            OutlinedTextField(
              value = settings.customDnsPrimary,
              onValueChange = { v -> onUpdateSettings { it.copy(customDnsPrimary = v) } },
              label = { Text(strings.primaryDnsLabel) },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
              value = settings.customDnsSecondary,
              onValueChange = { v -> onUpdateSettings { it.copy(customDnsSecondary = v) } },
              label = { Text(strings.secondaryDnsLabel) },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
              value = settings.zeroTrustOrgName,
              onValueChange = { v -> onUpdateSettings { it.copy(zeroTrustOrgName = v) } },
              label = { Text(strings.zeroTrustOrgLabel) },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
              value = settings.zeroTrustClientId,
              onValueChange = { v -> onUpdateSettings { it.copy(zeroTrustClientId = v) } },
              label = { Text(strings.zeroTrustClientIdLabel) },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
              value = settings.zeroTrustClientSecret,
              onValueChange = { v -> onUpdateSettings { it.copy(zeroTrustClientSecret = v) } },
              label = { Text(strings.zeroTrustSecretLabel) },
              visualTransformation = PasswordVisualTransformation(),
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
              value = settings.wireGuardPeerPublicKey,
              onValueChange = { v -> onUpdateSettings { it.copy(wireGuardPeerPublicKey = v) } },
              label = { Text(strings.wireGuardPubKeyLabel) },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }

        // Redacted Diagnostic Logs Header
        Text(
          text = strings.redactedLogsHeader,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    if (state.telemetry.logs.isEmpty()) {
      item {
        Card(
          modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Text(
            text = strings.noLogsYet,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp),
          )
        }
      }
    } else {
      items(state.telemetry.logs.reversed().take(40)) { entry ->
        Card(
          modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
          Text(
            text = "[${entry.tag}] ${entry.message}",
            style = MaterialTheme.typography.labelSmall,
            color =
              if (entry.isError) MaterialTheme.colorScheme.error
              else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
          )
        }
      }
    }

    item {
      Card(
        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      ) {
        Column(
          modifier = Modifier.padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text(
            text = strings.architectureAttributionTitle,
            style = MaterialTheme.typography.titleMedium,
          )
          Text(
            text = strings.architectureAttributionBody,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }

  if (showSplitAppsDialog) {
    SplitTunnelAppsDialog(
      installedApps = state.installedApps,
      selectedPackages = settings.splitTunnelPackages,
      title = strings.splitAppsDialogTitle,
      doneLabel = strings.doneButton,
      onTogglePackage = { pkg ->
        onUpdateSettings { cur ->
          val next =
            if (cur.splitTunnelPackages.contains(pkg)) {
              cur.splitTunnelPackages - pkg
            } else {
              cur.splitTunnelPackages + pkg
            }
          cur.copy(splitTunnelPackages = next)
        }
      },
      onDismiss = { showSplitAppsDialog = false },
    )
  }
}

@Composable
private fun SplitTunnelAppsDialog(
  installedApps: List<InstalledAppInfo>,
  selectedPackages: Set<String>,
  title: String,
  doneLabel: String,
  onTogglePackage: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var query by remember { mutableStateOf("") }
  val filtered =
    remember(installedApps, query) {
      if (query.isBlank()) installedApps
      else {
        val q = query.trim().lowercase()
        installedApps.filter {
          it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
      }
    }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = query,
          onValueChange = { query = it },
          label = { Text("Filter") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
          items(filtered, key = { it.packageName }) { app ->
            val checked = selectedPackages.contains(app.packageName)
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .clickable { onTogglePackage(app.packageName) }
                  .padding(vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Checkbox(
                checked = checked,
                onCheckedChange = { onTogglePackage(app.packageName) },
              )
              Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
                Text(text = app.label, style = MaterialTheme.typography.bodyMedium)
                Text(
                  text = app.packageName,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(onClick = onDismiss) {
        Text(doneLabel)
      }
    },
  )
}

@Composable
private fun SettingsToggleRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  testTag: String,
  onCheckedChange: (Boolean) -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
      Text(text = title, style = MaterialTheme.typography.titleMedium)
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      modifier = Modifier.testTag(testTag),
    )
  }
}
