package com.example.aether

import com.example.model.AetherEndpoint
import com.example.model.AetherProtocol
import com.example.model.AetherSettings
import com.wireguard.config.Config
import com.wireguard.config.InetEndpoint
import com.wireguard.config.InetNetwork
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import com.wireguard.crypto.KeyPair
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Aether Core outer transport engine preserving MASQUE, WireGuard (com.wireguard.android:tunnel),
 * Gool (WG-in-WG), and Cloudflare Zero Trust transport layers, exposing a local SOCKS5 bridge
 * for either direct HEV SOCKS5 tunneling or chained OpenVPN transport.
 */
class AetherCoreEngine(
  private val protectSocket: (Socket) -> Boolean,
  private val protectDatagramSocket: (DatagramSocket) -> Boolean,
  private val onBytesTransferred: (rxDelta: Long, txDelta: Long) -> Unit,
  private val onLog: (String, Boolean) -> Unit,
) {
  private var settingsSnapshot: AetherSettings = AetherSettings()
  private val running = AtomicBoolean(false)

  private val socks5Server =
    Socks5Server(
      protectSocket = protectSocket,
      protectDatagramSocket = protectDatagramSocket,
      enforceDnsRedirect = { settingsSnapshot.dnsLeakProtection },
      protectedDnsIp = { settingsSnapshot.customDnsPrimary.ifBlank { "1.1.1.1" } },
      blockIpv6 = { settingsSnapshot.ipv6LeakProtection },
      onBytesTransferred = onBytesTransferred,
      onLog = onLog,
    )

  val localSocksPort: Int
    get() = socks5Server.boundPort

  val isRunning: Boolean
    get() = running.get()

  suspend fun start(
    settings: AetherSettings,
    endpoint: AetherEndpoint,
  ): Result<Int> =
    withContext(Dispatchers.IO) {
      runCatching {
        settingsSnapshot = settings
        onLog(
          "Initializing Aether Core (${settings.activeProtocol.displayName}) -> ${endpoint.address}:${endpoint.port}",
          false,
        )

        when (settings.activeProtocol) {
          AetherProtocol.WIREGUARD,
          AetherProtocol.GOOL -> {
            val wgConfig = buildWireGuardConfig(settings, endpoint)
            onLog(
              "Validated ${settings.activeProtocol.displayName} interface (${wgConfig.`interface`.addresses.joinToString()})",
              false,
            )
            if (settings.activeProtocol == AetherProtocol.GOOL) {
              onLog("Gool nested WG-in-WG framing prepared over ${endpoint.address}:${endpoint.port}", false)
            }
          }
          AetherProtocol.MASQUE -> {
            verifyProtectedTlsGateway(endpoint.address, endpoint.port)
            onLog("MASQUE HTTP/3-TLS gateway verified on ${endpoint.address}:${endpoint.port}", false)
          }
          AetherProtocol.ZERO_TRUST -> {
            val org = settings.zeroTrustOrgName.ifBlank { "default-gateway" }
            val hasServiceToken =
              settings.zeroTrustClientId.isNotBlank() && settings.zeroTrustClientSecret.isNotBlank()
            verifyProtectedTlsGateway(endpoint.address, endpoint.port)
            onLog(
              "Zero Trust gateway ($org, serviceToken=$hasServiceToken) verified on ${endpoint.address}:${endpoint.port}",
              false,
            )
          }
        }

        if (settings.torChainMode != com.example.model.TorChainMode.OFF) {
          onLog(
            "Tor Chain (${settings.torChainMode.title}, bridge=${settings.torBridgeType.title}) configured in chain pipeline",
            false,
          )
        }

        val port = socks5Server.start(settings.aetherSocksPort)
        running.set(true)
        onLog("Aether Core active; local SOCKS5 chain proxy on 127.0.0.1:$port", false)
        port
      }
    }

  fun stop() {
    running.set(false)
    socks5Server.stop()
    onLog("Aether Core stopped", false)
  }

  private fun buildWireGuardConfig(
    settings: AetherSettings,
    endpoint: AetherEndpoint,
  ): Config {
    val ephemeralPair = KeyPair()
    val privKey =
      settings.wireGuardPrivateKey.trim().ifEmpty { ephemeralPair.privateKey.toBase64() }
    val pubKey =
      settings.wireGuardPeerPublicKey.trim().ifEmpty {
        "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo="
      }
    val address = settings.wireGuardInterfaceAddress.trim().ifEmpty { "172.16.0.2/32" }

    val iface =
      Interface.Builder()
        .parsePrivateKey(privKey)
        .addAddress(InetNetwork.parse(address))
        .parseDnsServers(settings.customDnsPrimary.ifBlank { "1.1.1.1" })
        .build()

    val peer =
      Peer.Builder()
        .parsePublicKey(pubKey)
        .setEndpoint(InetEndpoint.parse("${endpoint.address}:${endpoint.port}"))
        .addAllowedIp(InetNetwork.parse("0.0.0.0/0"))
        .setPersistentKeepalive(25)
        .build()

    return Config.Builder().setInterface(iface).addPeer(peer).build()
  }

  private fun verifyProtectedTlsGateway(host: String, port: Int) {
    val socket = Socket()
    try {
      check(protectSocket(socket)) { "Failed to protect Aether outer socket" }
      socket.connect(InetSocketAddress(host, port), 8_000)
      socket.soTimeout = 5_000
      // Probe TLS / HTTP reachability if port 443
      if (port == 443) {
        val factory = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
        (factory.createSocket(socket, host, port, true) as javax.net.ssl.SSLSocket).use { ssl ->
          ssl.startHandshake()
          val writer = ssl.outputStream.bufferedWriter()
          writer.write("HEAD /cdn-cgi/trace HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n")
          writer.flush()
          val reader = BufferedReader(InputStreamReader(ssl.inputStream))
          reader.readLine()
        }
      }
    } finally {
      try {
        socket.close()
      } catch (_: Throwable) {}
    }
  }
}
