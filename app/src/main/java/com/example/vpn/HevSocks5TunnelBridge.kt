package com.example.vpn

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Bridges Android VpnService's TUN file descriptor to Aether Core's local SOCKS5 proxy
 * (127.0.0.1:<socksPort>) when OpenVPN Chain is disabled. Uses native hev-socks5-tunnel JNI
 * if present, and provides a full userspace IPv4 UDP/DNS-to-SOCKS5 packet forwarder.
 */
class HevSocks5TunnelBridge(
  private val context: Context,
  private val onLog: (String, Boolean) -> Unit,
) {
  private val running = AtomicBoolean(false)
  private var nativeRunning = false
  private var scope: CoroutineScope? = null

  fun start(
    tunPfd: ParcelFileDescriptor,
    socksPort: Int,
    mtu: Int,
    dnsPrimary: String,
    blockIpv6: Boolean,
  ): Boolean {
    stop()
    val configFile = writeYamlConfig(socksPort, mtu)
    if (invokeNativeTProxyStart(configFile.absolutePath, tunPfd.fd)) {
      nativeRunning = true
      running.set(true)
      onLog("HEV SOCKS5 native engine attached to tunFd=${tunPfd.fd} -> 127.0.0.1:$socksPort", false)
      return true
    }

    // Pure-Kotlin userspace TUN -> SOCKS5 forwarder (handles IPv4 UDP/DNS & IPv6 leak drop)
    running.set(true)
    val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    scope = coroutineScope
    val tunIn = FileInputStream(tunPfd.fileDescriptor)
    val tunOut = FileOutputStream(tunPfd.fileDescriptor)
    val udpSessions = ConcurrentHashMap<String, UdpSocksSession>()

    coroutineScope.launch {
      val buf = ByteArray(32768)
      onLog("Aether userspace TUN-to-SOCKS5 forwarder active -> 127.0.0.1:$socksPort (DNS=$dnsPrimary)", false)
      while (isActive && running.get()) {
        val len =
          try {
            tunIn.read(buf)
          } catch (_: Throwable) {
            break
          }
        if (len < 20) continue
        val version = (buf[0].toInt() ushr 4) and 0x0F
        if (version == 6) {
          if (blockIpv6) continue else continue
        }
        if (version != 4) continue
        val ihl = (buf[0].toInt() and 0x0F) * 4
        if (len < ihl + 8) continue
        val proto = buf[9].toInt() and 0xFF
        if (proto == 17) {
          // IPv4 UDP packet -> forward through SOCKS5 UDP ASSOCIATE
          val srcIp = buf.copyOfRange(12, 16)
          val dstIp = buf.copyOfRange(16, 20)
          val srcPort = ((buf[ihl].toInt() and 0xFF) shl 8) or (buf[ihl + 1].toInt() and 0xFF)
          val dstPort = ((buf[ihl + 2].toInt() and 0xFF) shl 8) or (buf[ihl + 3].toInt() and 0xFF)
          val payloadOffset = ihl + 8
          if (len <= payloadOffset) continue
          val payload = buf.copyOfRange(payloadOffset, len)
          val key = "${InetAddress.getByAddress(srcIp).hostAddress}:$srcPort->${InetAddress.getByAddress(dstIp).hostAddress}:$dstPort"
          val session =
            udpSessions.getOrPut(key) {
              UdpSocksSession(
                socksPort = socksPort,
                srcIp = srcIp,
                srcPort = srcPort,
                dstIp = dstIp,
                dstPort = dstPort,
                tunOut = tunOut,
                scope = coroutineScope,
              ).also { it.start() }
            }
          session.send(payload)
        }
      }
      udpSessions.values.forEach { it.close() }
      udpSessions.clear()
    }
    return true
  }

  fun stop() {
    running.set(false)
    if (nativeRunning) {
      nativeRunning = false
      invokeNativeTProxyStop()
    }
    scope?.cancel()
    scope = null
  }

  private class UdpSocksSession(
    private val socksPort: Int,
    private val srcIp: ByteArray,
    private val srcPort: Int,
    private val dstIp: ByteArray,
    private val dstPort: Int,
    private val tunOut: FileOutputStream,
    private val scope: CoroutineScope,
  ) {
    private var ctrlSocket: Socket? = null
    private var udpSocket: DatagramSocket? = null
    private var relayAddr: InetSocketAddress? = null

    fun start() {
      scope.launch {
        try {
          val ctrl = Socket()
          ctrl.connect(InetSocketAddress("127.0.0.1", socksPort), 5_000)
          val inp = DataInputStream(ctrl.getInputStream())
          val out = DataOutputStream(ctrl.getOutputStream())
          out.write(byteArrayOf(0x05, 0x01, 0x00))
          out.flush()
          inp.readUnsignedByte()
          inp.readUnsignedByte()

          out.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
          out.flush()
          inp.readUnsignedByte()
          inp.readUnsignedByte()
          inp.readUnsignedByte()
          val atyp = inp.readUnsignedByte()
          val relayIp =
            when (atyp) {
              0x01 -> ByteArray(4).also { inp.readFully(it) }
              0x04 -> ByteArray(16).also { inp.readFully(it) }
              else -> byteArrayOf(127, 0, 0, 1)
            }
          val relayPort = inp.readUnsignedShort()
          ctrlSocket = ctrl
          relayAddr = InetSocketAddress(InetAddress.getByAddress(relayIp), relayPort)
          val ds = DatagramSocket()
          udpSocket = ds

          val recvBuf = ByteArray(65535)
          val dp = DatagramPacket(recvBuf, recvBuf.size)
          while (!ds.isClosed) {
            ds.receive(dp)
            if (dp.length < 10) continue
            val rAtyp = recvBuf[3].toInt() and 0xFF
            val headerLen =
              when (rAtyp) {
                0x01 -> 10
                0x04 -> 22
                0x03 -> 7 + (recvBuf[4].toInt() and 0xFF)
                else -> continue
              }
            if (dp.length <= headerLen) continue
            val payload = recvBuf.copyOfRange(headerLen, dp.length)
            val ipPacket = buildIpv4UdpPacket(dstIp, dstPort, srcIp, srcPort, payload)
            synchronized(tunOut) { tunOut.write(ipPacket) }
          }
        } catch (_: Throwable) {
          close()
        }
      }
    }

    fun send(payload: ByteArray) {
      val ds = udpSocket ?: return
      val relay = relayAddr ?: return
      val frame = ByteBuffer.allocate(10 + payload.size)
      frame.put(0).put(0).put(0).put(1)
      frame.put(dstIp)
      frame.putShort(dstPort.toShort())
      frame.put(payload)
      val data = frame.array()
      runCatching { ds.send(DatagramPacket(data, data.size, relay)) }
    }

    fun close() {
      runCatching { udpSocket?.close() }
      runCatching { ctrlSocket?.close() }
    }

    private fun buildIpv4UdpPacket(
      sIp: ByteArray,
      sPort: Int,
      dIp: ByteArray,
      dPort: Int,
      payload: ByteArray,
    ): ByteArray {
      val totalLen = 20 + 8 + payload.size
      val pkt = ByteArray(totalLen)
      pkt[0] = 0x45
      pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
      pkt[3] = (totalLen and 0xFF).toByte()
      pkt[8] = 64
      pkt[9] = 17
      System.arraycopy(sIp, 0, pkt, 12, 4)
      System.arraycopy(dIp, 0, pkt, 16, 4)
      val ipCsum = ipv4Checksum(pkt, 0, 20)
      pkt[10] = ((ipCsum ushr 8) and 0xFF).toByte()
      pkt[11] = (ipCsum and 0xFF).toByte()

      val udpLen = 8 + payload.size
      pkt[20] = ((sPort ushr 8) and 0xFF).toByte()
      pkt[21] = (sPort and 0xFF).toByte()
      pkt[22] = ((dPort ushr 8) and 0xFF).toByte()
      pkt[23] = (dPort and 0xFF).toByte()
      pkt[24] = ((udpLen ushr 8) and 0xFF).toByte()
      pkt[25] = (udpLen and 0xFF).toByte()
      System.arraycopy(payload, 0, pkt, 28, payload.size)
      return pkt
    }

    private fun ipv4Checksum(buf: ByteArray, offset: Int, len: Int): Int {
      var sum = 0
      var i = offset
      while (i < offset + len) {
        val word = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
        sum += word
        i += 2
      }
      while ((sum ushr 16) != 0) {
        sum = (sum and 0xFFFF) + (sum ushr 16)
      }
      return sum.inv() and 0xFFFF
    }
  }

  private fun writeYamlConfig(socksPort: Int, mtu: Int): File {
    val yaml =
      """
      tunnel:
        name: tun0
        mtu: $mtu
        multi-queue: false
        ipv4: 10.88.0.2
      socks5:
        port: $socksPort
        address: 127.0.0.1
        udp: 'udp'
      misc:
        task-stack-size: 81920
        connect-timeout: 5000
        read-write-timeout: 60000
        log-level: warn
      """.trimIndent()
    val file = File(context.filesDir, "hev_tunnel.yml")
    file.writeText(yaml)
    return file
  }

  private fun invokeNativeTProxyStart(configPath: String, fd: Int): Boolean {
    val candidateClasses =
      listOf(
        "hev.htproxy.TProxyService",
        "com.zaneschepke.hevtunnel.TProxyService",
        "com.wgtunnel.hevtunnel.TProxyService",
      )
    for (clsName in candidateClasses) {
      try {
        val cls = Class.forName(clsName)
        val instance = cls.getField("INSTANCE").get(null)
        val method = cls.getMethod("TProxyStartService", String::class.java, Int::class.javaPrimitiveType)
        method.invoke(instance, configPath, fd)
        return true
      } catch (_: Throwable) {
        try {
          val cls = Class.forName(clsName)
          val method = cls.getMethod("TProxyStartService", String::class.java, Int::class.javaPrimitiveType)
          method.invoke(null, configPath, fd)
          return true
        } catch (_: Throwable) {}
      }
    }
    return false
  }

  private fun invokeNativeTProxyStop() {
    val candidateClasses =
      listOf(
        "hev.htproxy.TProxyService",
        "com.zaneschepke.hevtunnel.TProxyService",
        "com.wgtunnel.hevtunnel.TProxyService",
      )
    for (clsName in candidateClasses) {
      try {
        val cls = Class.forName(clsName)
        val instance = cls.getField("INSTANCE").get(null)
        val method = cls.getMethod("TProxyStopService")
        method.invoke(instance)
        return
      } catch (_: Throwable) {
        try {
          val cls = Class.forName(clsName)
          val method = cls.getMethod("TProxyStopService")
          method.invoke(null)
          return
        } catch (_: Throwable) {}
      }
    }
  }
}
