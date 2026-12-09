package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.AetherEndpoint
import com.example.model.AetherProtocol
import com.example.ui.AetherUiState
import com.example.ui.components.StatusPill
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.LocalAetherStatusColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScannerScreen(
  state: AetherUiState,
  onScanAll: () -> Unit,
  onSelectEndpoint: (AetherEndpoint) -> Unit,
  onAddCustomEndpoint: (label: String, address: String, port: String, protocol: AetherProtocol) -> Unit,
  modifier: Modifier = Modifier,
) {
  val strings = LocalAppStrings.current
  var showAddDialog by remember { mutableStateOf(false) }
  val statusColors = LocalAetherStatusColors.current

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Column(
        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = strings.scannerTitle,
          style = MaterialTheme.typography.headlineSmall,
        )
        Text(
          text = strings.scannerSubtitle,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Button(
            onClick = onScanAll,
            enabled = !state.isScanningEndpoints,
            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("scan_endpoints_button"),
          ) {
            if (state.isScanningEndpoints) {
              CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(strings.scanningLabel)
            } else {
              Icon(Icons.Filled.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(strings.scanEndpointsButton)
            }
          }
          OutlinedButton(
            onClick = { showAddDialog = true },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("add_endpoint_button"),
          ) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(strings.customEndpointButton)
          }
        }
      }
    }

    items(state.endpoints, key = { it.id }) { ep ->
      val selected = state.selectedEndpoint.id == ep.id
      Card(
        onClick = { onSelectEndpoint(ep) },
        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border =
          BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
          ),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(14.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = ep.label, style = MaterialTheme.typography.titleMedium)
            Text(
              text = "${ep.address}:${ep.port} • ${ep.protocol.displayName} • ${ep.region}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StatusPill(
              label =
                when {
                  ep.dataPlaneVerified && ep.latencyMs != null -> "${ep.latencyMs}ms ${strings.endpointVerified}"
                  ep.lastCheckedEpochMs != null -> strings.endpointUnreachable
                  else -> strings.endpointUntested
                },
              color =
                when {
                  ep.dataPlaneVerified -> statusColors.openVpnConnected
                  ep.lastCheckedEpochMs != null -> statusColors.connectionError
                  else -> statusColors.openVpnDisconnected
                },
            )
          }
        }
      }
    }
  }

  if (showAddDialog) {
    var label by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("443") }
    var protocol by remember { mutableStateOf(AetherProtocol.MASQUE) }

    AlertDialog(
      onDismissRequest = { showAddDialog = false },
      title = { Text(strings.addCustomEndpointTitle) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
            value = label,
            onValueChange = { label = it },
            label = { Text(strings.labelField) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text(strings.ipHostnameField) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
            value = port,
            onValueChange = { port = it.filter { c -> c.isDigit() } },
            label = { Text(strings.portLabel) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            AetherProtocol.entries.forEach { p ->
              FilterChip(
                selected = protocol == p,
                onClick = {
                  protocol = p
                  port = p.defaultPort.toString()
                },
                label = { Text(p.displayName) },
              )
            }
          }
        }
      },
      confirmButton = {
        Button(
          onClick = {
            onAddCustomEndpoint(label, address, port, protocol)
            showAddDialog = false
          },
          enabled = address.isNotBlank(),
        ) {
          Text(strings.probeAddButton)
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddDialog = false }) { Text(strings.cancelButton) }
      },
    )
  }
}
