package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AetherSettings
import com.example.model.OpenVpnChainMode
import com.example.ui.AetherUiState

@Composable
fun SettingsScreen(
  state: AetherUiState,
  onUpdateSettings: ((AetherSettings) -> AetherSettings) -> Unit,
  modifier: Modifier = Modifier,
) {
  val settings = state.settings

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
          text = "OpenVPN Chain & Security",
          style = MaterialTheme.typography.headlineSmall,
        )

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
              text = "OPENVPN CHAIN SETTINGS",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = "Active Mode: ${settings.openVpnMode.title} — ${settings.openVpnMode.description}",
              style = MaterialTheme.typography.bodyMedium,
            )
            SettingsToggleRow(
              title = "DNS Leak Protection",
              subtitle = "Force all DNS queries inside tunnel & block un-tunneled UDP/53",
              checked = settings.dnsLeakProtection,
              testTag = "toggle_dns_leak",
              onCheckedChange = { enabled ->
                onUpdateSettings { it.copy(dnsLeakProtection = enabled) }
              },
            )
            SettingsToggleRow(
              title = "IPv6 Leak Protection",
              subtitle = "Capture ::/0 in TUN and drop un-tunneled IPv6 packets",
              checked = settings.ipv6LeakProtection,
              testTag = "toggle_ipv6_leak",
              onCheckedChange = { enabled ->
                onUpdateSettings { it.copy(ipv6LeakProtection = enabled) }
              },
            )
            SettingsToggleRow(
              title = "Auto-Reconnect on Network Change",
              subtitle = "Re-establish Aether + OpenVPN chain across Wi-Fi / Cellular shifts",
              checked = settings.autoReconnectOnNetworkChange,
              testTag = "toggle_auto_reconnect",
              onCheckedChange = { enabled ->
                onUpdateSettings { it.copy(autoReconnectOnNetworkChange = enabled) }
              },
            )
            SettingsToggleRow(
              title = "Require OpenVPN Kill Switch (ALWAYS)",
              subtitle = "Block all non-OpenVPN traffic whenever second-layer tunnel drops",
              checked = settings.openVpnMode == OpenVpnChainMode.ALWAYS,
              testTag = "toggle_kill_switch",
              onCheckedChange = { enabled ->
                onUpdateSettings {
                  it.copy(openVpnMode = if (enabled) OpenVpnChainMode.ALWAYS else OpenVpnChainMode.AUTO)
                }
              },
            )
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
              text = "AETHER CORE & DNS PARAMETERS",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            OutlinedTextField(
              value = settings.customDnsPrimary,
              onValueChange = { v -> onUpdateSettings { it.copy(customDnsPrimary = v) } },
              label = { Text("Primary Tunnel DNS") },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
              value = settings.zeroTrustOrgName,
              onValueChange = { v -> onUpdateSettings { it.copy(zeroTrustOrgName = v) } },
              label = { Text("Cloudflare Zero Trust Org (Optional)") },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
              value = settings.wireGuardPeerPublicKey,
              onValueChange = { v -> onUpdateSettings { it.copy(wireGuardPeerPublicKey = v) } },
              label = { Text("WireGuard / Gool Peer Public Key (Optional)") },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }

        // Redacted Diagnostic Logs Header
        Text(
          text = "REDACTED TUNNEL LOGS",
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
            text = "No connection logs yet. Credentials and private keys are automatically redacted.",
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
            text = "Architecture & Attribution",
            style = MaterialTheme.typography.titleMedium,
          )
          Text(
            text = stringResource(R.string.attribution_notice),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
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
