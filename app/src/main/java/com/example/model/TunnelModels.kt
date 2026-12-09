package com.example.model

import kotlinx.serialization.Serializable

@Serializable
enum class AppLanguage(val code: String, val nativeLabel: String) {
  SYSTEM("system", "System / خودکار"),
  ENGLISH("en", "English"),
  PERSIAN("fa", "فارسی"),
}

@Serializable
enum class AetherProtocol(
  val displayName: String,
  val subtitle: String,
  val defaultPort: Int,
) {
  MASQUE(
    displayName = "MASQUE",
    subtitle = "HTTP/3 & HTTP/2 over QUIC/TLS",
    defaultPort = 443,
  ),
  WIREGUARD(
    displayName = "WireGuard",
    subtitle = "Modern UDP Noise_IK tunnel",
    defaultPort = 2408,
  ),
  GOOL(
    displayName = "Gool",
    subtitle = "Nested WG-in-WG anti-DPI tunnel",
    defaultPort = 2408,
  ),
  ZERO_TRUST(
    displayName = "Zero Trust",
    subtitle = "Cloudflare Gateway / WARP Teams",
    defaultPort = 443,
  ),
}

@Serializable
enum class OpenVpnChainMode(
  val title: String,
  val description: String,
) {
  OFF(
    title = "OFF",
    description = "OpenVPN disabled — route directly via Aether Core",
  ),
  AUTO(
    title = "AUTO",
    description = "Automatically chain saved OpenVPN profile over Aether",
  ),
  ALWAYS(
    title = "ALWAYS",
    description = "Require OpenVPN second tunnel with strict Kill Switch",
  ),
  MANUAL(
    title = "MANUAL",
    description = "Manually choose an OpenVPN exit server before connecting",
  ),
}

@Serializable
enum class TorChainMode(val title: String) {
  OFF("OFF"),
  TOR_INSIDE_TUNNEL("Tor-inside-tunnel"),
  TUNNEL_THROUGH_TOR("Tunnel-through-Tor"),
  TOR_ONLY("Tor-only"),
}

@Serializable
enum class TorBridgeType(val title: String) {
  NONE("Direct"),
  OBFS4("BridgeDB obfs4"),
  SNOWFLAKE("Snowflake"),
  CUSTOM("Custom Bridges"),
}

@Serializable
enum class SplitTunnelMode(val title: String) {
  DISABLED("Disabled (All Apps)"),
  BYPASS_SELECTED("Bypass Selected Apps"),
  ONLY_SELECTED("Only Selected Apps"),
}

@Serializable
enum class OpenVpnProtocol(val directive: String) {
  UDP("udp"),
  TCP("tcp-client"),
}

@Serializable
enum class OpenVpnProfileSource {
  IMPORTED_FILE,
  URL,
  MANUAL,
}

@Serializable
data class OpenVpnRemote(
  val host: String,
  val port: Int,
  val protocol: OpenVpnProtocol,
)

@Serializable
data class OpenVpnProfile(
  val id: String,
  val name: String,
  val sourceType: OpenVpnProfileSource,
  val sourceUrl: String? = null,
  val host: String,
  val port: Int = 1194,
  val protocol: OpenVpnProtocol = OpenVpnProtocol.UDP,
  val remotes: List<OpenVpnRemote> = emptyList(),
  val cipher: String = "AES-256-GCM",
  val authDigest: String = "SHA256",
  val keyDirection: Int? = null,
  val caCertPem: String = "",
  val clientCertPem: String = "",
  val clientKeyPem: String = "",
  val tlsAuthKeyPem: String = "",
  val tlsCryptKeyPem: String = "",
  val pkcs12Base64: String = "",
  val externalCertUri: String? = null,
  val externalKeyUri: String? = null,
  val externalCaUri: String? = null,
  val verifyX509Name: String? = null,
  val remoteCertTlsServer: Boolean = true,
  val authUserPass: Boolean = false,
  val username: String = "",
  val password: String = "",
  val dnsServers: List<String> = listOf("1.1.1.1", "9.9.9.9"),
  val mtu: Int = 1420,
  val rawConfigSanitized: String = "",
  val lastLatencyMs: Long? = null,
  val detectedCountry: String? = null,
  val resolvedIp: String? = null,
  val lastTestSuccess: Boolean? = null,
  val lastTestedEpochMs: Long? = null,
  val createdAtEpochMs: Long = 0L,
)

@Serializable
data class AetherEndpoint(
  val id: String,
  val label: String,
  val address: String,
  val port: Int,
  val protocol: AetherProtocol,
  val region: String,
  val latencyMs: Long? = null,
  val dataPlaneVerified: Boolean = false,
  val lastCheckedEpochMs: Long? = null,
)

enum class TunnelStage {
  DISCONNECTED,
  AETHER_CONNECTING,
  AETHER_CONNECTED,
  OPENVPN_CONNECTING,
  OPENVPN_CONNECTED,
  OPENVPN_DISCONNECTED,
  RECONNECTING,
  KILL_SWITCH_BLOCKING,
  ERROR,
}

@Serializable
data class IpVerificationResult(
  val verified: Boolean = false,
  val publicIp: String = "—",
  val country: String = "Unknown",
  val countryCode: String = "",
  val isp: String = "",
  val dnsServersDetected: List<String> = emptyList(),
  val dnsLeakDetected: Boolean = false,
  val ipv6LeakDetected: Boolean = false,
  val matchesOpenVpnServer: Boolean = false,
  val verifiedAtEpochMs: Long = 0L,
  val errorMessage: String? = null,
)

@Serializable
data class AetherSettings(
  val language: AppLanguage = AppLanguage.SYSTEM,
  val activeProtocol: AetherProtocol = AetherProtocol.MASQUE,
  val openVpnMode: OpenVpnChainMode = OpenVpnChainMode.AUTO,
  val selectedOpenVpnProfileId: String? = null,
  val selectedEndpointId: String? = null,
  val wireGuardPrivateKey: String = "",
  val wireGuardPeerPublicKey: String = "",
  val wireGuardInterfaceAddress: String = "172.16.0.2/32",
  val zeroTrustOrgName: String = "",
  val zeroTrustClientId: String = "",
  val zeroTrustClientSecret: String = "",
  val torChainMode: TorChainMode = TorChainMode.OFF,
  val torBridgeType: TorBridgeType = TorBridgeType.OBFS4,
  val torCustomBridges: String = "",
  val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.DISABLED,
  val splitTunnelPackages: Set<String> = emptySet(),
  val dnsLeakProtection: Boolean = true,
  val ipv6LeakProtection: Boolean = true,
  val autoReconnectOnNetworkChange: Boolean = true,
  val customDnsPrimary: String = "1.1.1.1",
  val customDnsSecondary: String = "9.9.9.9",
  val aetherSocksPort: Int = 10808,
  val darkTheme: Boolean = true,
)

data class InstalledAppInfo(
  val packageName: String,
  val label: String,
)

data class SpeedSample(
  val downloadBps: Long,
  val uploadBps: Long,
)

data class LogEntry(
  val timestampMs: Long,
  val tag: String,
  val message: String,
  val isError: Boolean = false,
)

data class TunnelTelemetry(
  val stage: TunnelStage = TunnelStage.DISCONNECTED,
  val mainTunnelStatus: String = "Disconnected",
  val openVpnStatus: String = "Disconnected",
  val activeProtocol: AetherProtocol = AetherProtocol.MASQUE,
  val openVpnMode: OpenVpnChainMode = OpenVpnChainMode.AUTO,
  val torChainMode: TorChainMode = TorChainMode.OFF,
  val selectedOpenVpnProfile: OpenVpnProfile? = null,
  val activeEndpoint: AetherEndpoint? = null,
  val currentPublicIp: String = "—",
  val currentCountry: String = "—",
  val connectedSinceEpochMs: Long? = null,
  val downloadBps: Long = 0L,
  val uploadBps: Long = 0L,
  val totalDownloadBytes: Long = 0L,
  val totalUploadBytes: Long = 0L,
  val speedHistory: List<SpeedSample> = emptyList(),
  val latencyMs: Long? = null,
  val killSwitchActive: Boolean = false,
  val networkType: String = "System Default",
  val ipVerification: IpVerificationResult? = null,
  val errorMessage: String? = null,
  val logs: List<LogEntry> = emptyList(),
)
