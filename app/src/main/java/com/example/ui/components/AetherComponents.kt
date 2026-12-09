package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.IpVerificationResult
import com.example.model.OpenVpnChainMode
import com.example.model.TunnelStage
import com.example.model.TunnelTelemetry
import com.example.ui.theme.LocalAetherStatusColors

@Composable
fun statusColorForStage(stage: TunnelStage): Color {
  val statusColors = LocalAetherStatusColors.current
  return when (stage) {
    TunnelStage.AETHER_CONNECTED -> statusColors.aetherConnected
    TunnelStage.AETHER_CONNECTING,
    TunnelStage.OPENVPN_CONNECTING,
    TunnelStage.RECONNECTING -> statusColors.openVpnConnecting
    TunnelStage.OPENVPN_CONNECTED -> statusColors.openVpnConnected
    TunnelStage.ERROR,
    TunnelStage.KILL_SWITCH_BLOCKING -> statusColors.connectionError
    TunnelStage.DISCONNECTED,
    TunnelStage.OPENVPN_DISCONNECTED -> statusColors.openVpnDisconnected
  }
}

@Composable
fun TunnelPowerHero(
  telemetry: TunnelTelemetry,
  onToggleConnect: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val accentColor by animateColorAsState(
    targetValue = statusColorForStage(telemetry.stage),
    animationSpec = tween(300),
    label = "heroAccent",
  )
  val isConnecting =
    telemetry.stage == TunnelStage.AETHER_CONNECTING ||
      telemetry.stage == TunnelStage.OPENVPN_CONNECTING ||
      telemetry.stage == TunnelStage.RECONNECTING
  val isActive =
    telemetry.stage == TunnelStage.AETHER_CONNECTED ||
      telemetry.stage == TunnelStage.OPENVPN_CONNECTED ||
      isConnecting ||
      telemetry.stage == TunnelStage.KILL_SWITCH_BLOCKING

  val infinite = rememberInfiniteTransition(label = "ringSpin")
  val sweepAngle by infinite.animateFloat(
    initialValue = 0f,
    targetValue = 360f,
    animationSpec =
      infiniteRepeatable(
        animation = tween(durationMillis = 1600, easing = LinearEasing),
        repeatMode = RepeatMode.Restart,
      ),
    label = "sweep",
  )

  val headlineText =
    when (telemetry.stage) {
      TunnelStage.DISCONNECTED -> "Tunnel Disconnected"
      TunnelStage.AETHER_CONNECTING -> "Connecting Aether Core"
      TunnelStage.AETHER_CONNECTED -> "Aether Connected"
      TunnelStage.OPENVPN_CONNECTING -> "Chaining OpenVPN..."
      TunnelStage.OPENVPN_CONNECTED -> "OpenVPN Chain Active"
      TunnelStage.OPENVPN_DISCONNECTED -> "OpenVPN Disconnected"
      TunnelStage.RECONNECTING -> "Reconnecting Chain..."
      TunnelStage.KILL_SWITCH_BLOCKING -> "Kill Switch Active"
      TunnelStage.ERROR -> "Connection Error"
    }

  Box(
    modifier = modifier.fillMaxWidth(),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Box(
        modifier =
          Modifier
            .size(168.dp)
            .clip(CircleShape)
            .clickable(onClick = onToggleConnect)
            .testTag("power_connect_button"),
        contentAlignment = Alignment.Center,
      ) {
        Canvas(modifier = Modifier.size(168.dp)) {
          val center = Offset(size.width / 2f, size.height / 2f)
          val outerRadius = size.minDimension / 2f - 8.dp.toPx()

          drawCircle(
            brush =
              Brush.radialGradient(
                colors = listOf(accentColor.copy(alpha = 0.22f), Color.Transparent),
                center = center,
                radius = outerRadius,
              ),
          )
          drawCircle(
            color = accentColor.copy(alpha = 0.25f),
            radius = outerRadius,
            style = Stroke(width = 4.dp.toPx()),
          )
          if (isConnecting) {
            drawArc(
              color = accentColor,
              startAngle = sweepAngle,
              sweepAngle = 110f,
              useCenter = false,
              style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
            )
          } else if (isActive) {
            drawCircle(
              color = accentColor,
              radius = outerRadius,
              style = Stroke(width = 4.5.dp.toPx()),
            )
          }
        }

        Surface(
          modifier = Modifier.size(126.dp),
          shape = CircleShape,
          color = MaterialTheme.colorScheme.surfaceVariant,
          border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
          tonalElevation = 6.dp,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
          ) {
            Icon(
              imageVector = Icons.Filled.PowerSettingsNew,
              contentDescription = if (isActive) "Disconnect VPN" else "Connect VPN",
              tint = accentColor,
              modifier = Modifier.size(40.dp),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = if (isActive) "DISCONNECT" else "CONNECT",
              style = MaterialTheme.typography.labelLarge,
              color = accentColor,
            )
          }
        }
      }

      Text(
        text = headlineText,
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onBackground,
      )

      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        StatusPill(
          label = "Aether: ${telemetry.mainTunnelStatus}",
          color =
            if (
              telemetry.stage == TunnelStage.AETHER_CONNECTED ||
                telemetry.stage == TunnelStage.OPENVPN_CONNECTING ||
                telemetry.stage == TunnelStage.OPENVPN_CONNECTED
            ) {
              LocalAetherStatusColors.current.aetherConnected
            } else {
              LocalAetherStatusColors.current.openVpnDisconnected
            },
        )
        StatusPill(
          label = "OVPN: ${telemetry.openVpnStatus}",
          color = accentColor,
        )
      }
    }
  }
}

@Composable
fun StatusPill(
  label: String,
  color: Color,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(999.dp),
    color = color.copy(alpha = 0.14f),
    border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Box(
        modifier =
          Modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(color),
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
fun ChainTopologyCard(
  telemetry: TunnelTelemetry,
  selectedServerName: String?,
  modifier: Modifier = Modifier,
) {
  val statusColors = LocalAetherStatusColors.current
  val aetherActive =
    telemetry.stage == TunnelStage.AETHER_CONNECTED ||
      telemetry.stage == TunnelStage.OPENVPN_CONNECTING ||
      telemetry.stage == TunnelStage.OPENVPN_CONNECTED
  val ovpnActive = telemetry.stage == TunnelStage.OPENVPN_CONNECTED
  val ovpnEnabled = telemetry.openVpnMode != OpenVpnChainMode.OFF

  Card(
    modifier = modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "MULTI-HOP TUNNEL TOPOLOGY",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (telemetry.killSwitchActive) {
          StatusPill(
            label = "KILL SWITCH",
            color = statusColors.connectionError,
          )
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        TopologyNode(
          title = "Device",
          subtitle = telemetry.networkType,
          icon = Icons.Filled.Shield,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.weight(1f),
        )
        Icon(
          imageVector = Icons.AutoMirrored.Filled.ArrowForward,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(16.dp),
        )
        TopologyNode(
          title = telemetry.activeProtocol.displayName,
          subtitle = if (aetherActive) "Active" else "Standby",
          icon = Icons.Filled.Lock,
          color = if (aetherActive) statusColors.aetherConnected else statusColors.openVpnDisconnected,
          modifier = Modifier.weight(1f),
        )
        Icon(
          imageVector = Icons.AutoMirrored.Filled.ArrowForward,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(16.dp),
        )
        TopologyNode(
          title = if (ovpnEnabled) "OpenVPN" else "Direct Exit",
          subtitle =
            if (!ovpnEnabled) "Bypassed"
            else selectedServerName ?: "No Server",
          icon = Icons.Filled.Public,
          color =
            when {
              !ovpnEnabled -> statusColors.openVpnDisconnected
              ovpnActive -> statusColors.openVpnConnected
              telemetry.stage == TunnelStage.OPENVPN_CONNECTING -> statusColors.openVpnConnecting
              telemetry.stage == TunnelStage.ERROR -> statusColors.connectionError
              else -> statusColors.openVpnDisconnected
            },
          modifier = Modifier.weight(1f),
        )
      }
    }
  }
}

@Composable
private fun TopologyNode(
  title: String,
  subtitle: String,
  icon: ImageVector,
  color: Color,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.padding(horizontal = 4.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Surface(
      shape = CircleShape,
      color = color.copy(alpha = 0.14f),
      border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
      modifier = Modifier.size(38.dp),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = icon,
          contentDescription = title,
          tint = color,
          modifier = Modifier.size(18.dp),
        )
      }
    }
    Text(
      text = title,
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.onSurface,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Text(
      text = subtitle,
      style = MaterialTheme.typography.labelSmall,
      color = color,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
fun MetricTile(
  label: String,
  value: String,
  accent: Color = MaterialTheme.colorScheme.primary,
  modifier: Modifier = Modifier,
) {
  Card(
    modifier = modifier,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = value,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        color = accent,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
fun IpVerificationCard(
  verification: IpVerificationResult?,
  currentIp: String,
  currentCountry: String,
  isVerifying: Boolean,
  onVerifyClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val statusColors = LocalAetherStatusColors.current
  Card(
    modifier = modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Filled.VerifiedUser,
            contentDescription = "IP Verification",
            tint = MaterialTheme.colorScheme.primary,
          )
          Text(
            text = "Exit IP & Leak Verification",
            style = MaterialTheme.typography.titleMedium,
          )
        }
        Button(
          onClick = onVerifyClick,
          enabled = !isVerifying,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("verify_ip_button"),
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
        ) {
          if (isVerifying) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(modifier = Modifier.width(6.dp))
          }
          Text("Verify")
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column {
          Text(
            text = "Public Exit IP",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = currentIp,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
        Column(horizontalAlignment = Alignment.End) {
          Text(
            text = "Country / Region",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = currentCountry,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }

      if (verification != null) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          LeakBadge(
            text = if (verification.dnsLeakDetected) "DNS Leak!" else "DNS Protected",
            ok = !verification.dnsLeakDetected,
            okColor = statusColors.openVpnConnected,
            errColor = statusColors.connectionError,
            modifier = Modifier.weight(1f),
          )
          LeakBadge(
            text = if (verification.ipv6LeakDetected) "IPv6 Leak!" else "IPv6 Protected",
            ok = !verification.ipv6LeakDetected,
            okColor = statusColors.openVpnConnected,
            errColor = statusColors.connectionError,
            modifier = Modifier.weight(1f),
          )
        }
        if (verification.matchesOpenVpnServer) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.CheckCircle,
              contentDescription = null,
              tint = statusColors.openVpnConnected,
              modifier = Modifier.size(16.dp),
            )
            Text(
              text = "Exit IP matches selected OpenVPN server",
              style = MaterialTheme.typography.bodyMedium,
              color = statusColors.openVpnConnected,
            )
          }
        } else if (!verification.errorMessage.isNullOrBlank()) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.ErrorOutline,
              contentDescription = null,
              tint = statusColors.connectionError,
              modifier = Modifier.size(16.dp),
            )
            Text(
              text = verification.errorMessage,
              style = MaterialTheme.typography.bodyMedium,
              color = statusColors.connectionError,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun LeakBadge(
  text: String,
  ok: Boolean,
  okColor: Color,
  errColor: Color,
  modifier: Modifier = Modifier,
) {
  val color = if (ok) okColor else errColor
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(10.dp),
    color = color.copy(alpha = 0.12f),
    border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(
        imageVector = if (ok) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(14.dp),
      )
      Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
      )
    }
  }
}
