package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.aether.AetherCoreEngine
import com.example.model.AetherEndpoint
import com.example.model.AetherSettings
import com.example.model.OpenVpnChainMode
import com.example.model.OpenVpnProfile
import com.example.model.SpeedSample
import com.example.model.SplitTunnelMode
import com.example.model.TunnelStage
import com.example.openvpn.OpenVpnChainClient
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Single Android VpnService owning the sole system TUN descriptor (tunFd).
 * Integrates Aether Core (MASQUE / WireGuard / Gool / Zero Trust) + HEV SOCKS5 +
 * OpenVPN Chain without creating a second conflicting VpnService.
 */
class AetherVpnService : VpnService() {
  companion object {
    const val ACTION_CONNECT = "com.example.vpn.ACTION_CONNECT"
    const val ACTION_DISCONNECT = "com.example.vpn.ACTION_DISCONNECT"
    private const val NOTIFICATION_CHANNEL_ID = "aetherst_vpn_channel"
    private const val NOTIFICATION_ID = 4107
  }

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val activeFlag = AtomicBoolean(false)
  private val rxBytesTotal = AtomicLong(0L)
  private val txBytesTotal = AtomicLong(0L)

  private var tunInterface: ParcelFileDescriptor? = null
  private var connectJob: Job? = null
  private var speedTickerJob: Job? = null
  private var networkCallback: ConnectivityManager.NetworkCallback? = null

  private val aetherCore =
    AetherCoreEngine(
      protectSocket = { sock -> protect(sock) },
      protectDatagramSocket = { sock -> protect(sock) },
      onBytesTransferred = { rx, tx ->
        rxBytesTotal.addAndGet(rx)
        txBytesTotal.addAndGet(tx)
      },
      onLog = { msg, err -> TunnelController.addLog("AETHER", msg, err) },
    )

  private val openVpnClient =
    OpenVpnChainClient(
      onLog = { msg, err -> TunnelController.addLog("OPENVPN", msg, err) },
      onBytesTransferred = { rx, tx ->
        rxBytesTotal.addAndGet(rx)
        txBytesTotal.addAndGet(tx)
      },
      onDisconnectUnexpected = { reason ->
        handleUnexpectedDrop(reason)
      },
    )

  private val hevBridge by lazy {
    HevSocks5TunnelBridge(applicationContext) { msg, err ->
      TunnelController.addLog("HEV-TUN", msg, err)
    }
  }

  private val ipVerifier = IpLeakVerifier()

  override fun onCreate() {
    super.onCreate()
    createNotificationChannel()
    registerNetworkMonitor()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_DISCONNECT -> {
        disconnectAndStop()
        return START_NOT_STICKY
      }
      else -> {
        val settings = TunnelController.pendingSettings
        val endpoint = TunnelController.pendingEndpoint
        val profile = TunnelController.pendingOpenVpnProfile
        if (endpoint == null) {
          stopSelf()
          return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification("Initializing AetherST Tunnel..."))
        startChainedConnection(settings, endpoint, profile)
        return START_STICKY
      }
    }
  }

  override fun onDestroy() {
    unregisterNetworkMonitor()
    teardownTunnels()
    serviceScope.cancel()
    super.onDestroy()
  }

  override fun onRevoke() {
    TunnelController.addLog("VPN", "System revoked VPN permission; tearing down tunnels", true)
    disconnectAndStop()
  }

  private fun startChainedConnection(
    settings: AetherSettings,
    endpoint: AetherEndpoint,
    openVpnProfile: OpenVpnProfile?,
  ) {
    connectJob?.cancel()
    connectJob =
      serviceScope.launch {
        teardownTunnels()
        activeFlag.set(true)
        rxBytesTotal.set(0L)
        txBytesTotal.set(0L)

        val chainRequired =
          when (settings.openVpnMode) {
            OpenVpnChainMode.OFF -> false
            OpenVpnChainMode.AUTO -> openVpnProfile != null
            OpenVpnChainMode.ALWAYS,
            OpenVpnChainMode.MANUAL -> true
          }

        // In ALWAYS mode, activate Kill Switch blackhole TUN immediately so zero packets leak
        if (settings.openVpnMode == OpenVpnChainMode.ALWAYS) {
          establishKillSwitchBlackholeTun(settings)
          TunnelController.updateTelemetry {
            it.copy(
              stage = TunnelStage.KILL_SWITCH_BLOCKING,
              killSwitchActive = true,
              mainTunnelStatus = "Connecting (${settings.activeProtocol.displayName})",
              openVpnStatus = "Waiting for Aether",
              activeProtocol = settings.activeProtocol,
              openVpnMode = settings.openVpnMode,
              torChainMode = settings.torChainMode,
              activeEndpoint = endpoint,
              selectedOpenVpnProfile = openVpnProfile,
              errorMessage = null,
            )
          }
        } else {
          TunnelController.updateTelemetry {
            it.copy(
              stage = TunnelStage.AETHER_CONNECTING,
              killSwitchActive = false,
              mainTunnelStatus = "Connecting (${settings.activeProtocol.displayName})",
              openVpnStatus = if (chainRequired) "Pending" else "Disabled (OFF)",
              activeProtocol = settings.activeProtocol,
              openVpnMode = settings.openVpnMode,
              torChainMode = settings.torChainMode,
              activeEndpoint = endpoint,
              selectedOpenVpnProfile = openVpnProfile,
              errorMessage = null,
            )
          }
        }

        // Step 1: Start Aether Core outer transport & local SOCKS5 bridge
        val aetherResult = aetherCore.start(settings, endpoint)
        if (aetherResult.isFailure) {
          val msg = aetherResult.exceptionOrNull()?.message ?: "Aether Core failed to start"
          handleStartupFailure(settings, msg)
          return@launch
        }
        val socksPort = aetherResult.getOrThrow()

        TunnelController.updateTelemetry {
          it.copy(
            stage = TunnelStage.AETHER_CONNECTED,
            mainTunnelStatus = "Connected (${settings.activeProtocol.displayName})",
            openVpnStatus = if (chainRequired) "Connecting..." else "Disabled (OFF)",
          )
        }
        updateNotification("Aether ${settings.activeProtocol.displayName} connected")

        // Step 2: Either run Aether + HEV SOCKS5 directly (OFF) or chain OpenVPN over Aether
        if (!chainRequired || openVpnProfile == null) {
          if (settings.openVpnMode == OpenVpnChainMode.ALWAYS || settings.openVpnMode == OpenVpnChainMode.MANUAL) {
            handleStartupFailure(settings, "OpenVPN server profile is required in ${settings.openVpnMode.title} mode.")
            return@launch
          }
          val tun = establishUnifiedTun(
            localIp = "10.88.0.2",
            prefix = 24,
            dnsServers = listOf(settings.customDnsPrimary, settings.customDnsSecondary),
            mtu = 1420,
            settings = settings,
          )
          if (tun == null) {
            handleStartupFailure(settings, "Unable to establish Android VpnService TUN interface.")
            return@launch
          }
          tunInterface = tun
          hevBridge.start(
            tunPfd = tun,
            socksPort = socksPort,
            mtu = 1420,
            dnsPrimary = settings.customDnsPrimary,
            blockIpv6 = settings.ipv6LeakProtection,
          )
          val verification =
            ipVerifier.verify(
              expectedOpenVpnProfile = null,
              ipv6ProtectionEnabled = settings.ipv6LeakProtection,
              configuredDns = listOf(settings.customDnsPrimary, settings.customDnsSecondary),
            )
          TunnelController.updateTelemetry {
            it.copy(
              stage = TunnelStage.AETHER_CONNECTED,
              mainTunnelStatus = "Connected (${settings.activeProtocol.displayName})",
              openVpnStatus = "Disconnected (OFF)",
              connectedSinceEpochMs = System.currentTimeMillis(),
              currentPublicIp = verification.publicIp,
              currentCountry = verification.country,
              ipVerification = verification,
              latencyMs = endpoint.latencyMs,
            )
          }
          startSpeedTicker()
          return@launch
        }

        // Step 3: Connect OpenVPN strictly through Aether Core's SOCKS5 proxy
        TunnelController.updateTelemetry {
          it.copy(
            stage = TunnelStage.OPENVPN_CONNECTING,
            openVpnStatus = "Connecting to ${openVpnProfile.name}...",
          )
        }
        updateNotification("Chaining OpenVPN (${openVpnProfile.host}) over Aether...")

        val ovpnResult = openVpnClient.connectOverAetherSocks(openVpnProfile, socksPort)
        if (ovpnResult.isFailure) {
          val reason = ovpnResult.exceptionOrNull()?.message ?: "OpenVPN handshake failed"
          // Critical requirement: do NOT silently fall back to direct internet or Aether-only when OpenVPN is required!
          handleStartupFailure(settings, reason)
          return@launch
        }

        val sessionParams = ovpnResult.getOrThrow()

        // Step 4: Replace blackhole/previous TUN with unified TUN bound to OpenVPN's pushed IP/DNS
        tunInterface?.close()
        val tun =
          establishUnifiedTun(
            localIp = sessionParams.assignedIp,
            prefix = sessionParams.subnetPrefix,
            dnsServers = sessionParams.dnsServers,
            mtu = sessionParams.mtu,
            settings = settings,
          )
        if (tun == null) {
          handleStartupFailure(settings, "Failed to establish TUN interface for OpenVPN Chain.")
          return@launch
        }
        tunInterface = tun

        val tunIn = FileInputStream(tun.fileDescriptor)
        val tunOut = FileOutputStream(tun.fileDescriptor)
        openVpnClient.startDataPump(
          tunInput = tunIn,
          tunOutput = tunOut,
          blockIpv6 = settings.ipv6LeakProtection,
        )

        // Step 5: Verify public IP, DNS leak, and IPv6 leak BEFORE reporting Connected!
        TunnelController.addLog("VERIFY", "Verifying chained OpenVPN exit IP and leak protection...", false)
        val verification =
          ipVerifier.verify(
            expectedOpenVpnProfile = openVpnProfile,
            ipv6ProtectionEnabled = settings.ipv6LeakProtection,
            configuredDns = sessionParams.dnsServers,
          )

        if (!verification.verified && settings.openVpnMode == OpenVpnChainMode.ALWAYS) {
          handleStartupFailure(
            settings,
            verification.errorMessage ?: "IP & leak verification failed; blocking traffic via Kill Switch.",
          )
          return@launch
        }

        TunnelController.updateTelemetry {
          it.copy(
            stage = TunnelStage.OPENVPN_CONNECTED,
            mainTunnelStatus = "Connected (${settings.activeProtocol.displayName})",
            openVpnStatus = "Connected (${openVpnProfile.name})",
            killSwitchActive = settings.openVpnMode == OpenVpnChainMode.ALWAYS,
            connectedSinceEpochMs = System.currentTimeMillis(),
            currentPublicIp = verification.publicIp,
            currentCountry = verification.country,
            ipVerification = verification,
            latencyMs = openVpnProfile.lastLatencyMs ?: endpoint.latencyMs,
            errorMessage = null,
          )
        }
        updateNotification("Chained: ${settings.activeProtocol.displayName} → ${openVpnProfile.name}")
        startSpeedTicker()
      }
  }

  private fun establishUnifiedTun(
    localIp: String,
    prefix: Int,
    dnsServers: List<String>,
    mtu: Int,
    settings: AetherSettings,
  ): ParcelFileDescriptor? {
    val builder =
      Builder()
        .setSession("AetherST OpenVPN Chain")
        .setMtu(mtu)
        .addAddress(localIp, prefix)
        .addRoute("0.0.0.0", 0)
        .apply {
          when (settings.splitTunnelMode) {
            SplitTunnelMode.ONLY_SELECTED -> {
              val targets = settings.splitTunnelPackages.filter { it != packageName }
              if (targets.isNotEmpty()) {
                targets.forEach { pkg -> runCatching { addAllowedApplication(pkg) } }
              } else {
                runCatching { addDisallowedApplication(packageName) }
              }
            }
            SplitTunnelMode.BYPASS_SELECTED -> {
              runCatching { addDisallowedApplication(packageName) }
              settings.splitTunnelPackages.forEach { pkg ->
                runCatching { addDisallowedApplication(pkg) }
              }
            }
            SplitTunnelMode.DISABLED -> {
              runCatching { addDisallowedApplication(packageName) }
            }
          }
        }

    if (settings.ipv6LeakProtection) {
      // Capture IPv6 traffic into the TUN interface so zero IPv6 packets escape over the ISP interface
      builder.addAddress("fd00:88::2", 64)
      builder.addRoute("::", 0)
    }

    val effectiveDns = dnsServers.filter { it.isNotBlank() }.ifEmpty { listOf("1.1.1.1") }
    effectiveDns.forEach { dns ->
      runCatching { builder.addDnsServer(dns) }
    }

    return builder.establish()
  }

  private fun establishKillSwitchBlackholeTun(settings: AetherSettings) {
    try {
      tunInterface?.close()
      val builder =
        Builder()
          .setSession("AetherST Kill Switch")
          .setMtu(1420)
          .addAddress("10.88.254.2", 30)
          .addRoute("0.0.0.0", 0)
          .addDnsServer(settings.customDnsPrimary.ifBlank { "1.1.1.1" })
      if (settings.ipv6LeakProtection) {
        builder.addAddress("fd00:88:ff::2", 126)
        builder.addRoute("::", 0)
      }
      tunInterface = builder.establish()
      TunnelController.addLog("KILL-SWITCH", "ALWAYS-mode kill switch blocking non-OpenVPN traffic", false)
    } catch (e: Throwable) {
      TunnelController.addLog("KILL-SWITCH", "Kill switch TUN warning: ${e.message}", true)
    }
  }

  private fun handleStartupFailure(settings: AetherSettings, message: String) {
    openVpnClient.disconnect()
    hevBridge.stop()
    aetherCore.stop()

    if (settings.openVpnMode == OpenVpnChainMode.ALWAYS) {
      establishKillSwitchBlackholeTun(settings)
      TunnelController.updateTelemetry {
        it.copy(
          stage = TunnelStage.ERROR,
          killSwitchActive = true,
          openVpnStatus = "Error (Kill Switch Active)",
          errorMessage = message,
        )
      }
      updateNotification("Kill Switch Active — $message")
    } else {
      teardownTunnels()
      TunnelController.updateError(message)
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
    }
  }

  private fun handleUnexpectedDrop(reason: String) {
    val settings = TunnelController.pendingSettings
    val endpoint = TunnelController.pendingEndpoint
    val profile = TunnelController.pendingOpenVpnProfile
    TunnelController.addLog("RECONNECT", reason, true)

    if (activeFlag.get() && settings.autoReconnectOnNetworkChange && endpoint != null) {
      TunnelController.updateTelemetry {
        it.copy(
          stage = TunnelStage.RECONNECTING,
          openVpnStatus = "Reconnecting...",
          errorMessage = reason,
        )
      }
      startChainedConnection(settings, endpoint, profile)
    } else {
      handleStartupFailure(settings, reason)
    }
  }

  private fun startSpeedTicker() {
    speedTickerJob?.cancel()
    speedTickerJob =
      serviceScope.launch {
        var lastRx = rxBytesTotal.get()
        var lastTx = txBytesTotal.get()
        while (isActive && activeFlag.get()) {
          delay(1_000)
          val curRx = rxBytesTotal.get()
          val curTx = txBytesTotal.get()
          val downBps = (curRx - lastRx).coerceAtLeast(0L)
          val upBps = (curTx - lastTx).coerceAtLeast(0L)
          lastRx = curRx
          lastTx = curTx
          TunnelController.updateTelemetry {
            val nextHistory = (it.speedHistory + SpeedSample(downBps, upBps)).takeLast(30)
            it.copy(
              downloadBps = downBps,
              uploadBps = upBps,
              totalDownloadBytes = curRx,
              totalUploadBytes = curTx,
              speedHistory = nextHistory,
            )
          }
        }
      }
  }

  private fun teardownTunnels() {
    speedTickerJob?.cancel()
    speedTickerJob = null
    openVpnClient.disconnect()
    hevBridge.stop()
    aetherCore.stop()
    try {
      tunInterface?.close()
    } catch (_: Throwable) {}
    tunInterface = null
  }

  private fun disconnectAndStop() {
    activeFlag.set(false)
    connectJob?.cancel()
    teardownTunnels()
    TunnelController.addLog("VPN", "All tunnels disconnected and cleaned up", false)
    TunnelController.updateTelemetry {
      it.copy(
        stage = TunnelStage.DISCONNECTED,
        mainTunnelStatus = "Disconnected",
        openVpnStatus = "Disconnected",
        killSwitchActive = false,
        connectedSinceEpochMs = null,
        downloadBps = 0L,
        uploadBps = 0L,
        speedHistory = emptyList(),
        currentPublicIp = "—",
        currentCountry = "—",
        ipVerification = null,
        errorMessage = null,
      )
    }
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  private fun registerNetworkMonitor() {
    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    val request =
      NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()
    val callback =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
          val caps = cm.getNetworkCapabilities(network)
          val typeLabel =
            when {
              caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
              caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Cellular"
              caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
              else -> "Network"
            }
          val previousType = TunnelController.telemetry.value.networkType
          TunnelController.updateTelemetry { it.copy(networkType = typeLabel) }

          if (
            activeFlag.get() &&
              previousType != typeLabel &&
              previousType != "System Default" &&
              TunnelController.pendingSettings.autoReconnectOnNetworkChange
          ) {
            val endpoint = TunnelController.pendingEndpoint ?: return
            TunnelController.addLog(
              "NET",
              "Underlying network transitioned $previousType -> $typeLabel; re-establishing tunnel",
              false,
            )
            startChainedConnection(
              TunnelController.pendingSettings,
              endpoint,
              TunnelController.pendingOpenVpnProfile,
            )
          }
        }
      }
    networkCallback = callback
    runCatching { cm.registerNetworkCallback(request, callback) }
  }

  private fun unregisterNetworkMonitor() {
    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    networkCallback?.let { cb -> runCatching { cm.unregisterNetworkCallback(cb) } }
    networkCallback = null
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(NotificationManager::class.java)
      val channel =
        NotificationChannel(
          NOTIFICATION_CHANNEL_ID,
          getString(R.string.vpn_notification_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          description = getString(R.string.vpn_notification_channel_desc)
        }
      manager.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(statusText: String): Notification {
    val openAppIntent =
      PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
    val disconnectIntent =
      PendingIntent.getService(
        this,
        1,
        Intent(this, AetherVpnService::class.java).apply { action = ACTION_DISCONNECT },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
    return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
      .setContentTitle(getString(R.string.app_name))
      .setContentText(statusText)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentIntent(openAppIntent)
      .addAction(0, getString(R.string.action_disconnect), disconnectIntent)
      .setOngoing(true)
      .build()
  }

  private fun updateNotification(statusText: String) {
    val manager = getSystemService(NotificationManager::class.java)
    manager.notify(NOTIFICATION_ID, buildNotification(statusText))
  }
}
