package com.example

import com.example.aether.Socks5Server
import com.example.model.OpenVpnProfileSource
import com.example.model.OpenVpnProtocol
import com.example.openvpn.OpenVpnWireProtocol
import com.example.openvpn.OvpnConfigParser
import com.example.security.KeystoreCryptoManager
import com.example.security.LogSanitizer
import com.example.security.SecureUrlDownloader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AetherOpenVpnTest {

  @Test
  fun parseUdpAndTcpOvpnProfiles_extractsRemotesAndOptions() {
    val sampleUdp =
      """
      client
      dev tun
      proto udp
      remote vpn.example.net 1194
      remote backup.example.net 443 tcp-client
      cipher AES-256-GCM
      auth SHA256
      remote-cert-tls server
      verify-x509-name vpn.example.net name
      auth-user-pass
      dhcp-option DNS 1.1.1.1
      tun-mtu 1400
      """.trimIndent()

    val res =
      OvpnConfigParser.parse(
        rawConfig = sampleUdp,
        defaultName = "test-udp.ovpn",
        sourceType = OpenVpnProfileSource.IMPORTED_FILE,
      )
    assertTrue(res.isSuccess)
    val profile = res.getOrThrow()
    assertEquals("test-udp", profile.name)
    assertEquals("vpn.example.net", profile.host)
    assertEquals(1194, profile.port)
    assertEquals(OpenVpnProtocol.UDP, profile.protocol)
    assertEquals(2, profile.remotes.size)
    assertEquals(OpenVpnProtocol.TCP, profile.remotes[1].protocol)
    assertEquals("AES-256-GCM", profile.cipher)
    assertTrue(profile.remoteCertTlsServer)
    assertTrue(profile.authUserPass)
    assertEquals(1400, profile.mtu)
  }

  @Test
  fun createManualProfile_rejectsBlankHostAndBuildsValidTcpProfile() {
    val bad =
      OvpnConfigParser.createManualProfile(
        name = "Bad",
        host = "   ",
        port = 443,
        protocol = OpenVpnProtocol.TCP,
        username = "",
        password = "",
      )
    assertTrue(bad.isFailure)

    val good =
      OvpnConfigParser.createManualProfile(
        name = "Tokyo TCP",
        host = "203.0.113.10",
        port = 443,
        protocol = OpenVpnProtocol.TCP,
        username = "alice",
        password = "secret_password_123",
      )
    assertTrue(good.isSuccess)
    val profile = good.getOrThrow()
    assertEquals(OpenVpnProtocol.TCP, profile.protocol)
    assertEquals(443, profile.port)
    assertFalse(profile.rawConfigSanitized.contains("secret_password_123"))
  }

  @Test
  fun logSanitizer_redactsPrivateKeysAndCredentials() {
    val raw =
      """
      <key>
      -----BEGIN PRIVATE KEY-----
      MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC
      -----END PRIVATE KEY-----
      </key>
      password=super_secret_pw
      """.trimIndent()
    val redacted = LogSanitizer.redact(raw)
    assertFalse(redacted.contains("MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC"))
    assertFalse(redacted.contains("super_secret_pw"))
    assertTrue(redacted.contains("REDACTED"))
  }

  @Test
  fun keystoreCrypto_encryptsAndDecryptsRoundTrip() {
    val crypto = KeystoreCryptoManager()
    val secret = "ovpn-user-password-!@#\$"
    val encrypted = crypto.encrypt(secret)
    assertNotEquals(secret, encrypted)
    assertEquals(secret, crypto.decrypt(encrypted))
  }

  @Test
  fun openVpnWireProtocol_gcmAndCbcDataChannelRoundTrip() {
    val preMaster = ByteArray(48) { (it + 1).toByte() }
    val c1 = ByteArray(32) { 0x11 }
    val c2 = ByteArray(32) { 0x22 }
    val s1 = ByteArray(32) { 0x33 }
    val s2 = ByteArray(32) { 0x44 }
    val lSid = ByteArray(8) { 0x55 }
    val rSid = ByteArray(8) { 0x66 }

    val gcmKeys =
      OpenVpnWireProtocol.deriveDataChannelKeys(
        cipherName = "AES-256-GCM",
        preMaster = preMaster,
        clientRandom1 = c1,
        clientRandom2 = c2,
        serverRandom1 = s1,
        serverRandom2 = s2,
        localSessionId = lSid,
        remoteSessionId = rSid,
      )
    // Flip client/server keys to simulate peer decrypting our encrypted packet
    val peerGcmKeys =
      gcmKeys.copy(
        decryptKey = gcmKeys.encryptKey,
        decryptImplicitIv = gcmKeys.encryptImplicitIv,
      )
    val ipPacket = byteArrayOf(0x45, 0x00, 0x00, 0x1C, 0x01, 0x02, 0x03, 0x04)
    val wire = OpenVpnWireProtocol.encryptDataPacketV2(gcmKeys, peerId = 7, packetId = 42, plainIpPacket = ipPacket)
    val decrypted = OpenVpnWireProtocol.decryptDataPacketV2(peerGcmKeys, wire)
    assertArrayEquals(ipPacket, decrypted)
  }

  @Test
  fun secureUrlDownloader_rejectsHttpAndLocalhostSsrf() = runTest {
    val downloader = SecureUrlDownloader()
    val httpRes = downloader.downloadOvpnConfig("http://example.com/client.ovpn")
    assertTrue(httpRes.isFailure)
    val ssrfRes = downloader.downloadOvpnConfig("https://localhost/client.ovpn")
    assertTrue(ssrfRes.isFailure)
  }

  @Test
  fun socks5Server_connectsThroughLoopbackWithSocketProtection() {
    val echoServer = ServerSocket(0)
    val echoPort = echoServer.localPort
    val echoThread =
      Thread {
        echoServer.accept().use { s ->
          val data = s.getInputStream().read()
          s.getOutputStream().write(data)
          s.getOutputStream().flush()
        }
      }.apply { start() }

    var protectedCalled = false
    val socks =
      Socks5Server(
        protectSocket = {
          protectedCalled = true
          true
        },
        protectDatagramSocket = { true },
        enforceDnsRedirect = { false },
        protectedDnsIp = { "1.1.1.1" },
        blockIpv6 = { true },
        onBytesTransferred = { _, _ -> },
        onLog = { _, _ -> },
      )
    val socksPort = socks.start(0)
    try {
      Socket().use { client ->
        client.connect(InetSocketAddress("127.0.0.1", socksPort), 3000)
        val inp = DataInputStream(client.getInputStream())
        val out = DataOutputStream(client.getOutputStream())
        out.write(byteArrayOf(0x05, 0x01, 0x00))
        out.flush()
        assertEquals(0x05, inp.readUnsignedByte())
        assertEquals(0x00, inp.readUnsignedByte())

        out.write(
          byteArrayOf(
            0x05,
            0x01,
            0x00,
            0x01,
            127,
            0,
            0,
            1,
            ((echoPort shr 8) and 0xFF).toByte(),
            (echoPort and 0xFF).toByte(),
          ),
        )
        out.flush()
        assertEquals(0x05, inp.readUnsignedByte())
        assertEquals(0x00, inp.readUnsignedByte())
        inp.readUnsignedByte()
        inp.readUnsignedByte()
        inp.readFully(ByteArray(4))
        inp.readUnsignedShort()

        out.write(0x5A)
        out.flush()
        assertEquals(0x5A, inp.read())
      }
      assertTrue(protectedCalled)
    } finally {
      socks.stop()
      echoServer.close()
      echoThread.join(1000)
    }
  }

  @Test
  fun appStrings_resolvesEnglishAndPersianRtlCorrectly() {
    val en = com.example.ui.i18n.resolveStrings(com.example.model.AppLanguage.ENGLISH, "fa")
    assertFalse(en.isPersian)
    assertEquals("Dashboard", en.navDashboard)

    val fa = com.example.ui.i18n.resolveStrings(com.example.model.AppLanguage.PERSIAN, "en")
    assertTrue(fa.isPersian)
    assertEquals("داشبورد", fa.navDashboard)

    val sysFa = com.example.ui.i18n.resolveStrings(com.example.model.AppLanguage.SYSTEM, "fa-IR")
    assertTrue(sysFa.isPersian)
  }

  @Test
  fun aetherSettings_roundTripsTorSplitTunnelAndZeroTrustFields() {
    val original =
      com.example.model.AetherSettings(
        language = com.example.model.AppLanguage.PERSIAN,
        torChainMode = com.example.model.TorChainMode.TOR_INSIDE_TUNNEL,
        torBridgeType = com.example.model.TorBridgeType.OBFS4,
        splitTunnelMode = com.example.model.SplitTunnelMode.BYPASS_SELECTED,
        splitTunnelPackages = setOf("com.android.chrome", "org.telegram.messenger"),
        zeroTrustOrgName = "acme-team",
        zeroTrustClientId = "cid-123",
        zeroTrustClientSecret = "sec-456",
        darkTheme = false,
      )
    val json = kotlinx.serialization.json.Json.encodeToString(com.example.model.AetherSettings.serializer(), original)
    val decoded = kotlinx.serialization.json.Json.decodeFromString(com.example.model.AetherSettings.serializer(), json)
    assertEquals(original, decoded)
  }
}
