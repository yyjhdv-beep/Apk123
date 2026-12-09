package com.example.openvpn

import com.example.model.OpenVpnProfile
import com.example.model.OpenVpnProtocol
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLEngineResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class OpenVpnSessionParameters(
  val assignedIp: String,
  val subnetPrefix: Int = 24,
  val gatewayIp: String,
  val dnsServers: List<String>,
  val mtu: Int,
  val peerId: Int,
  val negotiatedCipher: String,
)

/**
 * Real OpenVPN client engine designed for single-VpnService chaining over Aether Core's
 * local SOCKS5 proxy (127.0.0.1:<aetherSocksPort>). Supports both TCP (SOCKS5 CONNECT) and
 * UDP (SOCKS5 UDP ASSOCIATE) OpenVPN transports, strict TLS verification, and direct
 * packet forwarding with the unified VpnService TUN descriptor.
 */
class OpenVpnChainClient(
  private val onLog: (String, Boolean) -> Unit,
  private val onBytesTransferred: (rxDelta: Long, txDelta: Long) -> Unit,
  private val onDisconnectUnexpected: (String) -> Unit,
) {
  private val running = AtomicBoolean(false)
  private var transport: ChainedTransport? = null
  private var dataKeys: OpenVpnWireProtocol.DataChannelKeys? = null
  private var peerId: Int = 0
  private var loopScope: CoroutineScope? = null
  private val txPacketId = AtomicInteger(1)
  private val controlPacketId = AtomicInteger(1)

  suspend fun connectOverAetherSocks(
    profile: OpenVpnProfile,
    aetherSocksPort: Int,
  ): Result<OpenVpnSessionParameters> =
    withContext(Dispatchers.IO) {
      runCatching {
        disconnect()
        onLog(
          "Connecting OpenVPN (${profile.protocol.name}) to ${profile.host}:${profile.port} via Aether SOCKS5 127.0.0.1:$aetherSocksPort",
          false,
        )

        val ch =
          if (profile.protocol == OpenVpnProtocol.TCP) {
            Socks5TcpTransport(aetherSocksPort, profile.host, profile.port)
          } else {
            Socks5UdpTransport(aetherSocksPort, profile.host, profile.port)
          }
        ch.open()
        transport = ch

        val localSessionId = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val tlsAuthKey =
          profile.tlsAuthKeyPem
            .takeIf { it.isNotBlank() }
            ?.let { OpenVpnWireProtocol.parseOpenVpnStaticKey(it) }

        val handshakeReset =
          OpenVpnWireProtocol.buildControlPacket(
            opcode = OpenVpnWireProtocol.P_CONTROL_HARD_RESET_CLIENT_V2,
            keyId = 0,
            localSessionId = localSessionId,
            ackPacketIds = emptyList(),
            remoteSessionId = null,
            packetId = 0,
            payload = ByteArray(0),
          )
        val initialWire =
          if (tlsAuthKey != null) {
            OpenVpnWireProtocol.wrapTlsAuth(
              packet = handshakeReset,
              tlsAuthKey = tlsAuthKey,
              digestAlg = profile.authDigest,
              keyDirection = profile.keyDirection,
              replayId = 1,
              timestampSec = (System.currentTimeMillis() / 1000L).toInt(),
            )
          } else {
            handshakeReset
          }

        ch.send(initialWire)
        onLog("Sent P_CONTROL_HARD_RESET_CLIENT_V2; awaiting OpenVPN server handshake...", false)

        val firstReply = ch.receive(timeoutMs = 12_000)
          ?: throw IllegalStateException("Timed out waiting for OpenVPN server reset response.")
        val serverReset = OpenVpnWireProtocol.parseControlPacket(firstReply)
          ?: throw IllegalStateException("Malformed OpenVPN server control packet.")
        if (serverReset.opcode != OpenVpnWireProtocol.P_CONTROL_HARD_RESET_SERVER_V2) {
          throw IllegalStateException("Unexpected OpenVPN opcode ${serverReset.opcode} during reset.")
        }
        val remoteSessionId = serverReset.sessionId

        // Send ACK for server hard-reset
        val ackPkt =
          OpenVpnWireProtocol.buildControlPacket(
            opcode = OpenVpnWireProtocol.P_ACK_V1,
            keyId = 0,
            localSessionId = localSessionId,
            ackPacketIds = listOf(serverReset.packetId ?: 0),
            remoteSessionId = remoteSessionId,
            packetId = null,
            payload = ByteArray(0),
          )
        ch.send(ackPkt)

        // Perform strict TLS handshake over P_CONTROL_V1 reliable channel
        val sslEngine = OpenVpnWireProtocol.createVerifiedSslEngine(profile)
        sslEngine.beginHandshake()
        val appBufSize = sslEngine.session.applicationBufferSize
        val netBufSize = sslEngine.session.packetBufferSize
        var myNetData = ByteBuffer.allocate(netBufSize)
        var peerNetData = ByteBuffer.allocate(netBufSize)
        val emptyApp = ByteBuffer.allocate(0)
        var myAppData = ByteBuffer.allocate(appBufSize)

        var hsStatus = sslEngine.handshakeStatus
        while (hsStatus != SSLEngineResult.HandshakeStatus.FINISHED &&
          hsStatus != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING
        ) {
          when (hsStatus) {
            SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
              myNetData.clear()
              val res = sslEngine.wrap(emptyApp, myNetData)
              hsStatus = res.handshakeStatus
              myNetData.flip()
              if (myNetData.hasRemaining()) {
                val tlsBytes = ByteArray(myNetData.remaining())
                myNetData.get(tlsBytes)
                val ctrl =
                  OpenVpnWireProtocol.buildControlPacket(
                    opcode = OpenVpnWireProtocol.P_CONTROL_V1,
                    keyId = 0,
                    localSessionId = localSessionId,
                    ackPacketIds = emptyList(),
                    remoteSessionId = null,
                    packetId = controlPacketId.getAndIncrement(),
                    payload = tlsBytes,
                  )
                ch.send(ctrl)
              }
            }
            SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
              if (peerNetData.position() == 0) {
                val incoming = readNextTlsControlPayload(ch, localSessionId, remoteSessionId)
                if (incoming.size > peerNetData.capacity()) {
                  peerNetData = ByteBuffer.allocate(incoming.size + netBufSize)
                }
                peerNetData.put(incoming)
              }
              peerNetData.flip()
              val res = sslEngine.unwrap(peerNetData, myAppData)
              peerNetData.compact()
              hsStatus = res.handshakeStatus
              if (res.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) {
                val more = readNextTlsControlPayload(ch, localSessionId, remoteSessionId)
                val expanded = ByteBuffer.allocate(peerNetData.position() + more.size + netBufSize)
                peerNetData.flip()
                expanded.put(peerNetData)
                expanded.put(more)
                peerNetData = expanded
              }
            }
            SSLEngineResult.HandshakeStatus.NEED_TASK -> {
              var task = sslEngine.delegatedTask
              while (task != null) {
                task.run()
                task = sslEngine.delegatedTask
              }
              hsStatus = sslEngine.handshakeStatus
            }
            else -> break
          }
        }
        onLog("OpenVPN TLS certificate verified & handshake complete (${sslEngine.session.cipherSuite})", false)

        // Key-Method-2 key exchange + Auth + PUSH_REQUEST
        val rnd = SecureRandom()
        val clientRandom1 = ByteArray(32).also { rnd.nextBytes(it) }
        val clientRandom2 = ByteArray(32).also { rnd.nextBytes(it) }
        val preMaster = ByteArray(48).also {
          rnd.nextBytes(it)
          it[0] = 3
          it[1] = 3
        }
        val km2Payload =
          OpenVpnWireProtocol.buildKeyMethod2ClientPayload(
            profile = profile,
            clientRandom1 = clientRandom1,
            clientRandom2 = clientRandom2,
            preMasterSecret = preMaster,
          )
        sendTlsAppData(sslEngine, ch, localSessionId, km2Payload)

        val serverKm2 = receiveTlsAppData(sslEngine, ch, localSessionId, remoteSessionId)
        val serverRandom1 =
          if (serverKm2.size >= 37) serverKm2.copyOfRange(5, 37) else ByteArray(32)
        val serverRandom2 =
          if (serverKm2.size >= 69) serverKm2.copyOfRange(37, 69) else ByteArray(32)

        // Send PUSH_REQUEST and read PUSH_REPLY
        sendTlsAppData(
          sslEngine,
          ch,
          localSessionId,
          "PUSH_REQUEST\u0000".toByteArray(Charsets.US_ASCII),
        )
        val pushReplyBytes = receiveTlsAppData(sslEngine, ch, localSessionId, remoteSessionId)
        val pushReply = String(pushReplyBytes, Charsets.UTF_8).trimEnd('\u0000')
        if (pushReply.contains("AUTH_FAILED", ignoreCase = true)) {
          throw SecurityException("OpenVPN server rejected credentials (AUTH_FAILED).")
        }

        val sessionParams = parsePushReply(pushReply, profile)
        peerId = sessionParams.peerId
        dataKeys =
          OpenVpnWireProtocol.deriveDataChannelKeys(
            cipherName = sessionParams.negotiatedCipher,
            preMaster = preMaster,
            clientRandom1 = clientRandom1,
            clientRandom2 = clientRandom2,
            serverRandom1 = serverRandom1,
            serverRandom2 = serverRandom2,
            localSessionId = localSessionId,
            remoteSessionId = remoteSessionId,
          )

        running.set(true)
        onLog(
          "OpenVPN session established: IP=${sessionParams.assignedIp}, DNS=${sessionParams.dnsServers.joinToString()}, cipher=${sessionParams.negotiatedCipher}",
          false,
        )
        sessionParams
      }
    }

  /**
   * Starts the bi-directional packet pump between the single Android VpnService TUN fd
   * and the OpenVPN data channel (routed through Aether Core's local SOCKS5 proxy).
   */
  fun startDataPump(
    tunInput: FileInputStream,
    tunOutput: FileOutputStream,
    blockIpv6: Boolean,
  ) {
    val activeTransport = transport ?: return
    val activeKeys = dataKeys ?: return
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    loopScope = scope

    // Uplink: TUN fd -> OpenVPN P_DATA_V2 -> Aether SOCKS5 -> Remote OpenVPN Server
    scope.launch {
      val readBuf = ByteArray(32768)
      try {
        while (isActive && running.get()) {
          val len = tunInput.read(readBuf)
          if (len <= 0) continue
          val ipVersion = (readBuf[0].toInt() ushr 4) and 0x0F
          if (ipVersion == 6 && blockIpv6) {
            // IPv6 leak guard: drop un-tunneled IPv6 packets on IPv4-only OpenVPN tunnel
            continue
          }
          if (ipVersion != 4) continue
          val plainPacket = readBuf.copyOfRange(0, len)
          val encrypted =
            OpenVpnWireProtocol.encryptDataPacketV2(
              keys = activeKeys,
              peerId = peerId,
              packetId = txPacketId.getAndIncrement(),
              plainIpPacket = plainPacket,
            )
          activeTransport.send(encrypted)
          onBytesTransferred(0L, encrypted.size.toLong())
        }
      } catch (e: Throwable) {
        if (running.get()) {
          onDisconnectUnexpected("OpenVPN uplink interrupted: ${e.message}")
        }
      }
    }

    // Downlink: Remote OpenVPN Server -> Aether SOCKS5 -> OpenVPN decrypt -> TUN fd
    scope.launch {
      try {
        while (isActive && running.get()) {
          val wirePacket = activeTransport.receive(timeoutMs = 30_000) ?: continue
          if (wirePacket.isEmpty()) continue
          val opcode = (wirePacket[0].toInt() and 0xFF) ushr 3
          if (opcode == OpenVpnWireProtocol.P_DATA_V2 || opcode == OpenVpnWireProtocol.P_DATA_V1) {
            val plainIp = OpenVpnWireProtocol.decryptDataPacketV2(activeKeys, wirePacket) ?: continue
            tunOutput.write(plainIp)
            onBytesTransferred(wirePacket.size.toLong(), 0L)
          }
        }
      } catch (e: Throwable) {
        if (running.get()) {
          onDisconnectUnexpected("OpenVPN downlink interrupted: ${e.message}")
        }
      }
    }

    // OpenVPN Keepalive ping loop (10s interval)
    scope.launch {
      val pingMagic =
        byteArrayOf(
          0x2A, 0x18, 0x7B, 0xF3.toByte(), 0x64, 0x1E, 0xB4.toByte(), 0xCB.toByte(),
          0x07, 0xED.toByte(), 0x2D, 0x0A, 0x98.toByte(), 0x1F, 0xC7.toByte(), 0x48,
        )
      while (isActive && running.get()) {
        delay(10_000)
        try {
          val keepalive =
            OpenVpnWireProtocol.encryptDataPacketV2(
              keys = activeKeys,
              peerId = peerId,
              packetId = txPacketId.getAndIncrement(),
              plainIpPacket = pingMagic,
            )
          activeTransport.send(keepalive)
        } catch (_: Throwable) {}
      }
    }
  }

  fun disconnect() {
    running.set(false)
    loopScope?.cancel()
    loopScope = null
    try {
      transport?.close()
    } catch (_: Throwable) {}
    transport = null
    dataKeys = null
  }

  private fun parsePushReply(reply: String, profile: OpenVpnProfile): OpenVpnSessionParameters {
    var ip = "10.8.0.2"
    var gw = "10.8.0.1"
    var parsedPeerId = 0
    var cipher = profile.cipher
    val dns = mutableListOf<String>()
    reply.split(',').forEach { token ->
      val parts = token.trim().split(Regex("\\s+"))
      when (parts.firstOrNull()) {
        "ifconfig" -> {
          if (parts.size >= 3) {
            ip = parts[1]
            gw = parts[2]
          }
        }
        "route-gateway" -> if (parts.size >= 2) gw = parts[1]
        "dhcp-option" -> if (parts.size >= 3 && parts[1] == "DNS") dns.add(parts[2])
        "peer-id" -> if (parts.size >= 2) parsedPeerId = parts[1].toIntOrNull() ?: 0
        "cipher" -> if (parts.size >= 2) cipher = parts[1].uppercase()
      }
    }
    return OpenVpnSessionParameters(
      assignedIp = ip,
      gatewayIp = gw,
      dnsServers = if (dns.isNotEmpty()) dns else profile.dnsServers,
      mtu = profile.mtu,
      peerId = parsedPeerId,
      negotiatedCipher = cipher,
    )
  }

  private fun readNextTlsControlPayload(
    ch: ChainedTransport,
    localSid: ByteArray,
    remoteSid: ByteArray,
  ): ByteArray {
    while (true) {
      val pktBytes = ch.receive(timeoutMs = 12_000)
        ?: throw IllegalStateException("OpenVPN TLS control timeout")
      val ctrl = OpenVpnWireProtocol.parseControlPacket(pktBytes) ?: continue
      if (ctrl.opcode == OpenVpnWireProtocol.P_ACK_V1) continue
      ctrl.packetId?.let { pid ->
        val ack =
          OpenVpnWireProtocol.buildControlPacket(
            opcode = OpenVpnWireProtocol.P_ACK_V1,
            keyId = 0,
            localSessionId = localSid,
            ackPacketIds = listOf(pid),
            remoteSessionId = remoteSid,
            packetId = null,
            payload = ByteArray(0),
          )
        ch.send(ack)
      }
      if (ctrl.payload.isNotEmpty()) return ctrl.payload
    }
  }

  private fun sendTlsAppData(
    sslEngine: javax.net.ssl.SSLEngine,
    ch: ChainedTransport,
    localSid: ByteArray,
    data: ByteArray,
  ) {
    val src = ByteBuffer.wrap(data)
    val dst = ByteBuffer.allocate(sslEngine.session.packetBufferSize + data.size)
    sslEngine.wrap(src, dst)
    dst.flip()
    val wrapped = ByteArray(dst.remaining())
    dst.get(wrapped)
    val ctrl =
      OpenVpnWireProtocol.buildControlPacket(
        opcode = OpenVpnWireProtocol.P_CONTROL_V1,
        keyId = 0,
        localSessionId = localSid,
        ackPacketIds = emptyList(),
        remoteSessionId = null,
        packetId = controlPacketId.getAndIncrement(),
        payload = wrapped,
      )
    ch.send(ctrl)
  }

  private fun receiveTlsAppData(
    sslEngine: javax.net.ssl.SSLEngine,
    ch: ChainedTransport,
    localSid: ByteArray,
    remoteSid: ByteArray,
  ): ByteArray {
    val tlsPayload = readNextTlsControlPayload(ch, localSid, remoteSid)
    val appOut = ByteBuffer.allocate(sslEngine.session.applicationBufferSize + 4096)
    sslEngine.unwrap(ByteBuffer.wrap(tlsPayload), appOut)
    appOut.flip()
    val plain = ByteArray(appOut.remaining())
    appOut.get(plain)
    return plain
  }

  private interface ChainedTransport {
    fun open()
    fun send(packet: ByteArray)
    fun receive(timeoutMs: Int): ByteArray?
    fun close()
  }

  private class Socks5TcpTransport(
    private val socksPort: Int,
    private val remoteHost: String,
    private val remotePort: Int,
  ) : ChainedTransport {
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null

    override fun open() {
      val s = Socket()
      s.tcpNoDelay = true
      s.connect(InetSocketAddress("127.0.0.1", socksPort), 10_000)
      val inp = DataInputStream(s.getInputStream())
      val out = DataOutputStream(s.getOutputStream())
      // SOCKS5 Greeting
      out.write(byteArrayOf(0x05, 0x01, 0x00))
      out.flush()
      val ver = inp.readUnsignedByte()
      val method = inp.readUnsignedByte()
      check(ver == 0x05 && method == 0x00) { "SOCKS5 handshake rejected" }

      // SOCKS5 CONNECT to OpenVPN server
      val hostBytes = remoteHost.toByteArray(Charsets.UTF_8)
      val req = ByteArray(7 + hostBytes.size)
      req[0] = 0x05
      req[1] = 0x01
      req[2] = 0x00
      req[3] = 0x03
      req[4] = hostBytes.size.toByte()
      System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
      req[5 + hostBytes.size] = ((remotePort shr 8) and 0xFF).toByte()
      req[6 + hostBytes.size] = (remotePort and 0xFF).toByte()
      out.write(req)
      out.flush()

      val rVer = inp.readUnsignedByte()
      val rep = inp.readUnsignedByte()
      inp.readUnsignedByte()
      val atyp = inp.readUnsignedByte()
      when (atyp) {
        0x01 -> inp.readFully(ByteArray(4))
        0x03 -> {
          val l = inp.readUnsignedByte()
          inp.readFully(ByteArray(l))
        }
        0x04 -> inp.readFully(ByteArray(16))
      }
      inp.readUnsignedShort()
      check(rVer == 0x05 && rep == 0x00) { "SOCKS5 CONNECT to OpenVPN server failed (code $rep)" }

      socket = s
      input = inp
      output = out
    }

    override fun send(packet: ByteArray) {
      val out = output ?: return
      synchronized(out) {
        out.writeShort(packet.size)
        out.write(packet)
        out.flush()
      }
    }

    override fun receive(timeoutMs: Int): ByteArray? {
      val s = socket ?: return null
      val inp = input ?: return null
      s.soTimeout = timeoutMs
      val len = inp.readUnsignedShort()
      val buf = ByteArray(len)
      inp.readFully(buf)
      return buf
    }

    override fun close() {
      try {
        socket?.close()
      } catch (_: Throwable) {}
    }
  }

  private class Socks5UdpTransport(
    private val socksPort: Int,
    private val remoteHost: String,
    private val remotePort: Int,
  ) : ChainedTransport {
    private var controlTcp: Socket? = null
    private var udpSocket: DatagramSocket? = null
    private var relayAddr: InetSocketAddress? = null
    private var targetIpBytes: ByteArray = ByteArray(0)

    override fun open() {
      targetIpBytes = InetAddress.getByName(remoteHost).address
      val ctrl = Socket()
      ctrl.connect(InetSocketAddress("127.0.0.1", socksPort), 10_000)
      val inp = DataInputStream(ctrl.getInputStream())
      val out = DataOutputStream(ctrl.getOutputStream())
      out.write(byteArrayOf(0x05, 0x01, 0x00))
      out.flush()
      check(inp.readUnsignedByte() == 0x05 && inp.readUnsignedByte() == 0x00)

      // UDP ASSOCIATE
      out.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
      out.flush()
      check(inp.readUnsignedByte() == 0x05 && inp.readUnsignedByte() == 0x00) {
        "SOCKS5 UDP ASSOCIATE failed"
      }
      inp.readUnsignedByte()
      val atyp = inp.readUnsignedByte()
      val relayIp =
        when (atyp) {
          0x01 -> ByteArray(4).also { inp.readFully(it) }
          0x04 -> ByteArray(16).also { inp.readFully(it) }
          else -> byteArrayOf(127, 0, 0, 1)
        }
      val relayPort = inp.readUnsignedShort()
      controlTcp = ctrl
      relayAddr = InetSocketAddress(InetAddress.getByAddress(relayIp), relayPort)
      udpSocket = DatagramSocket()
    }

    override fun send(packet: ByteArray) {
      val sock = udpSocket ?: return
      val relay = relayAddr ?: return
      val atyp: Byte = if (targetIpBytes.size == 4) 0x01 else 0x04
      val frame = ByteBuffer.allocate(4 + targetIpBytes.size + 2 + packet.size)
      frame.put(0x00).put(0x00).put(0x00).put(atyp)
      frame.put(targetIpBytes)
      frame.putShort(remotePort.toShort())
      frame.put(packet)
      val bytes = frame.array()
      sock.send(DatagramPacket(bytes, bytes.size, relay))
    }

    override fun receive(timeoutMs: Int): ByteArray? {
      val sock = udpSocket ?: return null
      sock.soTimeout = timeoutMs
      val buf = ByteArray(65535)
      val dp = DatagramPacket(buf, buf.size)
      sock.receive(dp)
      if (dp.length < 10) return null
      val atyp = buf[3].toInt() and 0xFF
      val headerLen =
        when (atyp) {
          0x01 -> 10
          0x04 -> 22
          0x03 -> 7 + (buf[4].toInt() and 0xFF)
          else -> return null
        }
      if (dp.length <= headerLen) return null
      return buf.copyOfRange(headerLen, dp.length)
    }

    override fun close() {
      try {
        udpSocket?.close()
      } catch (_: Throwable) {}
      try {
        controlTcp?.close()
      } catch (_: Throwable) {}
    }
  }
}
