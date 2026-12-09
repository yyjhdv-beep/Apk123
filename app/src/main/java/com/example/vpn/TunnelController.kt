package com.example.vpn

import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.model.AetherEndpoint
import com.example.model.AetherSettings
import com.example.model.IpVerificationResult
import com.example.model.LogEntry
import com.example.model.OpenVpnChainMode
import com.example.model.OpenVpnProfile
import com.example.model.TunnelStage
import com.example.model.TunnelTelemetry
import com.example.security.LogSanitizer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Shared state holder and command dispatcher bridging the Jetpack Compose UI
 * and the single Android VpnService (AetherVpnService).
 */
object TunnelController {
  private val _telemetry = MutableStateFlow(TunnelTelemetry())
  val telemetry: StateFlow<TunnelTelemetry> = _telemetry.asStateFlow()

  @Volatile var pendingSettings: AetherSettings = AetherSettings()
  @Volatile var pendingEndpoint: AetherEndpoint? = null
  @Volatile var pendingOpenVpnProfile: OpenVpnProfile? = null

  fun startTunnel(
    context: Context,
    settings: AetherSettings,
    endpoint: AetherEndpoint,
    openVpnProfile: OpenVpnProfile?,
  ) {
    if (
      (settings.openVpnMode == OpenVpnChainMode.ALWAYS ||
        settings.openVpnMode == OpenVpnChainMode.MANUAL ||
        settings.openVpnMode == OpenVpnChainMode.AUTO) &&
        openVpnProfile == null
    ) {
      if (settings.openVpnMode == OpenVpnChainMode.ALWAYS) {
        updateError("ALWAYS mode requires an OpenVPN profile. Import or add a server first.")
        return
      }
      if (settings.openVpnMode == OpenVpnChainMode.MANUAL) {
        updateError("MANUAL mode requires selecting an OpenVPN server first.")
        return
      }
    }

    pendingSettings = settings
    pendingEndpoint = endpoint
    pendingOpenVpnProfile = openVpnProfile

    val intent =
      Intent(context, AetherVpnService::class.java).apply {
        action = AetherVpnService.ACTION_CONNECT
      }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      context.startForegroundService(intent)
    } else {
      context.startService(intent)
    }
  }

  fun stopTunnel(context: Context) {
    val intent =
      Intent(context, AetherVpnService::class.java).apply {
        action = AetherVpnService.ACTION_DISCONNECT
      }
    context.startService(intent)
  }

  suspend fun testOpenVpnServerConnectivity(profile: OpenVpnProfile): OpenVpnProfile =
    withContext(Dispatchers.IO) {
      val now = System.currentTimeMillis()
      val startNs = System.nanoTime()
      var resolvedIp: String? = null
      var latency: Long? = null
      var reachable = false
      try {
        val addrs = InetAddress.getAllByName(profile.host)
        val ipv4 = addrs.firstOrNull { it.address.size == 4 } ?: addrs.firstOrNull()
        resolvedIp = ipv4?.hostAddress
        if (ipv4 != null) {
          Socket().use { sock ->
            sock.connect(InetSocketAddress(ipv4, profile.port), 4_500)
            latency = (System.nanoTime() - startNs) / 1_000_000L
            reachable = true
          }
        }
      } catch (_: Throwable) {
        // UDP-only OpenVPN servers may refuse TCP SYN; record resolved IP & DNS RTT
        if (resolvedIp != null) {
          latency = (System.nanoTime() - startNs) / 1_000_000L
        }
      }
      addLog(
        "OVPN-TEST",
        if (reachable) {
          "Server ${profile.name} (${resolvedIp ?: profile.host}:${profile.port}) reachable in ${latency}ms"
        } else if (resolvedIp != null) {
          "Resolved ${profile.host} -> $resolvedIp (${profile.protocol.name}:${profile.port})"
        } else {
          "Unable to resolve OpenVPN host ${profile.host}"
        },
        isError = resolvedIp == null,
      )
      profile.copy(
        resolvedIp = resolvedIp,
        lastLatencyMs = latency,
        lastTestSuccess = reachable || (resolvedIp != null && profile.protocol.name == "UDP"),
        lastTestedEpochMs = now,
      )
    }

  internal fun updateTelemetry(transform: (TunnelTelemetry) -> TunnelTelemetry) {
    _telemetry.update(transform)
  }

  internal fun updateError(message: String) {
    addLog("ERROR", message, isError = true)
    _telemetry.update {
      it.copy(
        stage = TunnelStage.ERROR,
        errorMessage = message,
        openVpnStatus = "Error",
      )
    }
  }

  internal fun setVerificationResult(result: IpVerificationResult) {
    _telemetry.update {
      it.copy(
        ipVerification = result,
        currentPublicIp = result.publicIp,
        currentCountry = result.country,
      )
    }
  }

  internal fun addLog(tag: String, rawMessage: String, isError: Boolean = false) {
    val sanitized = LogSanitizer.redact(rawMessage)
    val entry =
      LogEntry(
        timestampMs = System.currentTimeMillis(),
        tag = tag,
        message = sanitized,
        isError = isError,
      )
    _telemetry.update { state ->
      state.copy(logs = (state.logs + entry).takeLast(120))
    }
  }
}
