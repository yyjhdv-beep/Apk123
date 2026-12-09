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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.AetherProtocol
import com.example.model.OpenVpnChainMode
import com.example.model.TunnelStage
import com.example.ui.AetherUiState
import com.example.ui.components.ChainTopologyCard
import com.example.ui.components.IpVerificationCard
import com.example.ui.components.MetricTile
import com.example.ui.components.SpeedSparklineCard
import com.example.ui.components.TunnelPowerHero
import com.example.ui.components.statusColorForStage
import com.example.ui.i18n.LocalAppStrings
import java.util.Locale
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
  state: AetherUiState,
  onToggleConnect: () -> Unit,
  onSelectProtocol: (AetherProtocol) -> Unit,
  onSelectChainMode: (OpenVpnChainMode) -> Unit,
  onVerifyIp: () -> Unit,
  onOpenOpenVpnTab: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val strings = LocalAppStrings.current
  val telemetry = state.telemetry
  val selectedProfile = state.selectedOpenVpnProfile

  var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(telemetry.connectedSinceEpochMs) {
    while (telemetry.connectedSinceEpochMs != null) {
      nowMs = System.currentTimeMillis()
      delay(1_000)
    }
  }

  val durationText =
    telemetry.connectedSinceEpochMs?.let { start ->
      val secs = ((nowMs - start) / 1000L).coerceAtLeast(0L)
      val h = secs / 3600L
      val m = (secs % 3600L) / 60L
      val s = secs % 60L
      String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    } ?: "00:00:00"

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    item {
      Column(
        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        TunnelPowerHero(
          telemetry = telemetry,
          onToggleConnect = onToggleConnect,
        )

        if (!telemetry.errorMessage.isNullOrBlank() && telemetry.stage == TunnelStage.ERROR) {
          Card(
            colors =
              CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
              ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
          ) {
            Text(
              text = telemetry.errorMessage,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.error,
              modifier = Modifier.padding(14.dp),
            )
          }
        }

        ChainTopologyCard(
          telemetry = telemetry,
          selectedServerName = selectedProfile?.name,
        )

        // Speed & Duration Metrics Grid
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          MetricTile(
            label = strings.metricDuration,
            value = durationText,
            accent = statusColorForStage(telemetry.stage),
            modifier = Modifier.weight(1f),
          )
          MetricTile(
            label = strings.metricDownload,
            value = formatSpeed(telemetry.downloadBps),
            accent = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
          )
          MetricTile(
            label = strings.metricUpload,
            value = formatSpeed(telemetry.uploadBps),
            accent = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.weight(1f),
          )
        }

        SpeedSparklineCard(
          samples = telemetry.speedHistory,
          title = strings.liveTrafficChartTitle,
          downloadLabel = strings.metricDownload,
          uploadLabel = strings.metricUpload,
        )

        // Selected OpenVPN Server Summary
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = strings.selectedOpenVpnExitTitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Spacer(modifier = Modifier.height(4.dp))
              Text(
                text =
                  selectedProfile?.let {
                    "${it.name} (${it.host}:${it.port} • ${it.protocol.name})"
                  } ?: strings.noOpenVpnConfigured,
                style = MaterialTheme.typography.titleMedium,
              )
            }
            TextButton(
              onClick = onOpenOpenVpnTab,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("manage_ovpn_button"),
            ) {
              Text(if (selectedProfile == null) strings.addAction else strings.manageAction)
            }
          }
        }

        // Aether Core Outer Protocol Selector
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = strings.aetherTransportTitle,
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              AetherProtocol.entries.forEach { proto ->
                val selected = state.settings.activeProtocol == proto
                FilterChip(
                  selected = selected,
                  onClick = { onSelectProtocol(proto) },
                  label = { Text(proto.displayName) },
                  modifier = Modifier.testTag("protocol_chip_${proto.name.lowercase()}"),
                  colors =
                    FilterChipDefaults.filterChipColors(
                      selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                      selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                )
              }
            }
            Text(
              text = strings.protocolSubtitle(state.settings.activeProtocol),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        // OpenVPN Chain Mode Selector
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = strings.openVpnChainModeTitle,
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OpenVpnChainMode.entries.forEach { mode ->
                val selected = state.settings.openVpnMode == mode
                FilterChip(
                  selected = selected,
                  onClick = { onSelectChainMode(mode) },
                  label = { Text(mode.title) },
                  modifier = Modifier.testTag("chain_mode_chip_${mode.name.lowercase()}"),
                  colors =
                    FilterChipDefaults.filterChipColors(
                      selectedContainerColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.2f),
                      selectedLabelColor = MaterialTheme.colorScheme.tertiary,
                    ),
                )
              }
            }
            Text(
              text = strings.chainModeDesc(state.settings.openVpnMode),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        IpVerificationCard(
          verification = telemetry.ipVerification,
          currentIp = telemetry.currentPublicIp,
          currentCountry = telemetry.currentCountry,
          isVerifying = state.isVerifyingIp,
          onVerifyClick = onVerifyIp,
        )
      }
    }
  }
}

fun formatSpeed(bytesPerSec: Long): String {
  return when {
    bytesPerSec >= 1_048_576L -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_048_576.0)
    bytesPerSec >= 1_024L -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1_024.0)
    else -> "$bytesPerSec B/s"
  }
}
