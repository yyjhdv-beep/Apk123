package com.example.aether

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * RFC 1928 local SOCKS5 server (127.0.0.1:<port>) supporting CONNECT (TCP) and
 * UDP ASSOCIATE (UDP) with VpnService socket protection to prevent routing loops.
 */
class Socks5Server(
  private val protectSocket: (Socket) -> Boolean,
  private val protectDatagramSocket: (DatagramSocket) -> Boolean,
  private val enforceDnsRedirect: () -> Boolean,
  private val protectedDnsIp: () -> String,
  private val blockIpv6: () -> Boolean,
  private val onBytesTransferred: (rxDelta: Long, txDelta: Long) -> Unit,
  private val onLog: (String, Boolean) -> Unit,
) {
  private val running = AtomicBoolean(false)
  private var scope: CoroutineScope? = null
  private var acceptJob: Job? = null
  private var serverSocket: ServerSocket? = null
  private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
  private val activeUdpSockets = ConcurrentHashMap.newKeySet<DatagramSocket>()
  private val totalRx = AtomicLong(0L)
  private val totalTx = AtomicLong(0L)

  @Volatile var boundPort: Int = 0
    private set

  fun start(preferredPort: Int = 10808): Int {
    if (running.get() && boundPort > 0) return boundPort
    stop()

    val server =
      try {
        ServerSocket().apply {
          reuseAddress = true
          bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), preferredPort))
        }
      } catch (_: IOException) {
        ServerSocket().apply {
          reuseAddress = true
          bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
      }

    serverSocket = server
    boundPort = server.localPort
    running.set(true)
    val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    scope = coroutineScope

    acceptJob =
      coroutineScope.launch {
        onLog("Aether local SOCKS5 listener bound to 127.0.0.1:$boundPort", false)
        while (isActive && running.get()) {
          try {
            val client = server.accept()
            activeSockets.add(client)
            launch { handleClient(client) }
          } catch (_: IOException) {
            if (running.get()) {
              break
            }
          }
        }
      }
    return boundPort
  }

  fun stop() {
    running.set(false)
    boundPort = 0
    try {
      serverSocket?.close()
    } catch (_: Throwable) {}
    serverSocket = null
    activeSockets.forEach {
      try {
        it.close()
      } catch (_: Throwable) {}
    }
    activeSockets.clear()
    activeUdpSockets.forEach {
      try {
        it.close()
      } catch (_: Throwable) {}
    }
    activeUdpSockets.clear()
    acceptJob?.cancel()
    acceptJob = null
    scope?.cancel()
    scope = null
  }

  private fun handleClient(client: Socket) {
    try {
      client.tcpNoDelay = true
      client.soTimeout = 30_000
      val input = DataInputStream(BufferedInputStream(client.getInputStream()))
      val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))

      val ver = input.readUnsignedByte()
      if (ver != 0x05) {
        client.close()
        return
      }
      val nMethods = input.readUnsignedByte()
      val methods = ByteArray(nMethods)
      input.readFully(methods)
      if (!methods.contains(0x00.toByte())) {
        output.write(byteArrayOf(0x05, 0xFF.toByte()))
        output.flush()
        client.close()
        return
      }
      // Select NO AUTHENTICATION REQUIRED
      output.write(byteArrayOf(0x05, 0x00))
      output.flush()

      val reqVer = input.readUnsignedByte()
      val cmd = input.readUnsignedByte()
      input.readUnsignedByte() // RSV
      val atyp = input.readUnsignedByte()

      val destHost =
        when (atyp) {
          0x01 -> {
            val addr = ByteArray(4)
            input.readFully(addr)
            InetAddress.getByAddress(addr).hostAddress ?: "0.0.0.0"
          }
          0x03 -> {
            val len = input.readUnsignedByte()
            val domain = ByteArray(len)
            input.readFully(domain)
            String(domain, Charsets.UTF_8)
          }
          0x04 -> {
            val addr = ByteArray(16)
            input.readFully(addr)
            if (blockIpv6()) {
              sendReply(output, 0x02) // Connection not allowed by ruleset (IPv6 leak guard)
              return
            }
            InetAddress.getByAddress(addr).hostAddress ?: "::"
          }
          else -> {
            sendReply(output, 0x08) // Address type not supported
            return
          }
        }
      val destPort = input.readUnsignedShort()

      when (cmd) {
        0x01 -> handleTcpConnect(client, input, output, destHost, destPort)
        0x03 -> handleUdpAssociate(client, input, output)
        else -> sendReply(output, 0x07) // Command not supported
      }
    } catch (_: EOFException) {
      // Clean client disconnect
    } catch (_: Throwable) {
      // Handled by socket cleanup
    } finally {
      activeSockets.remove(client)
      try {
        client.close()
      } catch (_: Throwable) {}
    }
  }

  private fun handleTcpConnect(
    client: Socket,
    clientIn: DataInputStream,
    clientOut: DataOutputStream,
    rawHost: String,
    rawPort: Int,
  ) {
    val targetHost =
      if (enforceDnsRedirect() && rawPort == 53) protectedDnsIp() else rawHost

    val resolvedAddress =
      try {
        val all = InetAddress.getAllByName(targetHost)
        if (blockIpv6()) {
          all.firstOrNull { it.address.size == 4 }
            ?: run {
              sendReply(clientOut, 0x02)
              return
            }
        } else {
          all.firstOrNull()
        }
      } catch (_: Throwable) {
        null
      }

    if (resolvedAddress == null) {
      sendReply(clientOut, 0x04) // Host unreachable
      return
    }

    val remote = Socket()
    activeSockets.add(remote)
    try {
      remote.tcpNoDelay = true
      if (!protectSocket(remote)) {
        sendReply(clientOut, 0x01)
        return
      }
      remote.connect(InetSocketAddress(resolvedAddress, rawPort), 15_000)
      remote.soTimeout = 0
      client.soTimeout = 0

      val localBound = remote.localAddress.address
      val reply = ByteArray(6 + localBound.size)
      reply[0] = 0x05
      reply[1] = 0x00
      reply[2] = 0x00
      reply[3] = if (localBound.size == 4) 0x01 else 0x04
      System.arraycopy(localBound, 0, reply, 4, localBound.size)
      reply[4 + localBound.size] = ((remote.localPort shr 8) and 0xFF).toByte()
      reply[5 + localBound.size] = (remote.localPort and 0xFF).toByte()
      clientOut.write(reply)
      clientOut.flush()

      val remoteIn = remote.getInputStream()
      val remoteOut = remote.getOutputStream()

      val upJob =
        scope?.launch {
          val buf = ByteArray(16384)
          try {
            while (running.get()) {
              val n = clientIn.read(buf)
              if (n <= 0) break
              remoteOut.write(buf, 0, n)
              remoteOut.flush()
              totalTx.addAndGet(n.toLong())
              onBytesTransferred(0L, n.toLong())
            }
          } catch (_: Throwable) {} finally {
            try {
              remote.shutdownOutput()
            } catch (_: Throwable) {}
          }
        }

      val downBuf = ByteArray(16384)
      while (running.get()) {
        val n = remoteIn.read(downBuf)
        if (n <= 0) break
        clientOut.write(downBuf, 0, n)
        clientOut.flush()
        totalRx.addAndGet(n.toLong())
        onBytesTransferred(n.toLong(), 0L)
      }
      upJob?.cancel()
    } catch (_: Throwable) {
      try {
        sendReply(clientOut, 0x05)
      } catch (_: Throwable) {}
    } finally {
      activeSockets.remove(remote)
      try {
        remote.close()
      } catch (_: Throwable) {}
    }
  }

  private fun handleUdpAssociate(
    controlSocket: Socket,
    controlIn: DataInputStream,
    controlOut: DataOutputStream,
  ) {
    val clientRelaySocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    val outboundSocket = DatagramSocket()
    if (!protectDatagramSocket(outboundSocket)) {
      clientRelaySocket.close()
      outboundSocket.close()
      sendReply(controlOut, 0x01)
      return
    }
    activeUdpSockets.add(clientRelaySocket)
    activeUdpSockets.add(outboundSocket)

    val lastClientEndpoint = AtomicReference<InetSocketAddress?>(null)
    val udpMap = ConcurrentHashMap<InetSocketAddress, InetSocketAddress>()

    try {
      val relayPort = clientRelaySocket.localPort
      val reply =
        byteArrayOf(
          0x05,
          0x00,
          0x00,
          0x01,
          127,
          0,
          0,
          1,
          ((relayPort shr 8) and 0xFF).toByte(),
          (relayPort and 0xFF).toByte(),
        )
      controlOut.write(reply)
      controlOut.flush()

      val upstreamJob =
        scope?.launch {
          val buffer = ByteArray(65535)
          val packet = DatagramPacket(buffer, buffer.size)
          while (running.get() && !clientRelaySocket.isClosed) {
            try {
              clientRelaySocket.receive(packet)
              lastClientEndpoint.set(InetSocketAddress(packet.address, packet.port))
              val parsed = unwrapSocks5Udp(packet.data, packet.length) ?: continue
              val targetIp =
                if (enforceDnsRedirect() && parsed.port == 53) {
                  InetAddress.getByName(protectedDnsIp())
                } else {
                  InetAddress.getByName(parsed.host)
                }
              if (blockIpv6() && targetIp.address.size == 16) continue
              val targetAddr = InetSocketAddress(targetIp, parsed.port)
              udpMap[targetAddr] = targetAddr
              outboundSocket.send(DatagramPacket(parsed.payload, parsed.payload.size, targetAddr))
              totalTx.addAndGet(parsed.payload.size.toLong())
              onBytesTransferred(0L, parsed.payload.size.toLong())
            } catch (_: Throwable) {
              if (clientRelaySocket.isClosed) break
            }
          }
        }

      val downstreamJob =
        scope?.launch {
          val buffer = ByteArray(65535)
          val packet = DatagramPacket(buffer, buffer.size)
          while (running.get() && !outboundSocket.isClosed) {
            try {
              outboundSocket.receive(packet)
              val clientEp = lastClientEndpoint.get() ?: continue
              val wrapped =
                wrapSocks5Udp(
                  packet.address,
                  packet.port,
                  packet.data,
                  packet.length,
                )
              clientRelaySocket.send(DatagramPacket(wrapped, wrapped.size, clientEp))
              totalRx.addAndGet(packet.length.toLong())
              onBytesTransferred(packet.length.toLong(), 0L)
            } catch (_: Throwable) {
              if (outboundSocket.isClosed) break
            }
          }
        }

      // Keep UDP association open until TCP control socket closes
      controlSocket.soTimeout = 0
      while (running.get()) {
        if (controlIn.read() == -1) break
      }
      upstreamJob?.cancel()
      downstreamJob?.cancel()
    } catch (_: Throwable) {
      // Closed cleanly
    } finally {
      activeUdpSockets.remove(clientRelaySocket)
      activeUdpSockets.remove(outboundSocket)
      try {
        clientRelaySocket.close()
      } catch (_: Throwable) {}
      try {
        outboundSocket.close()
      } catch (_: Throwable) {}
    }
  }

  private fun sendReply(output: DataOutputStream, replyCode: Int) {
    output.write(byteArrayOf(0x05, replyCode.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0))
    output.flush()
  }

  private data class ParsedUdp(val host: String, val port: Int, val payload: ByteArray)

  private fun unwrapSocks5Udp(data: ByteArray, length: Int): ParsedUdp? {
    if (length < 10) return null
    val frag = data[2].toInt() and 0xFF
    if (frag != 0) return null
    val atyp = data[3].toInt() and 0xFF
    var offset = 4
    val host =
      when (atyp) {
        0x01 -> {
          if (length < offset + 6) return null
          val ip = InetAddress.getByAddress(data.copyOfRange(offset, offset + 4)).hostAddress ?: return null
          offset += 4
          ip
        }
        0x03 -> {
          val len = data[offset].toInt() and 0xFF
          offset += 1
          if (length < offset + len + 2) return null
          val domain = String(data, offset, len, Charsets.UTF_8)
          offset += len
          domain
        }
        0x04 -> {
          if (length < offset + 18) return null
          val ip = InetAddress.getByAddress(data.copyOfRange(offset, offset + 16)).hostAddress ?: return null
          offset += 16
          ip
        }
        else -> return null
      }
    val port = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    offset += 2
    val payload = data.copyOfRange(offset, length)
    return ParsedUdp(host, port, payload)
  }

  private fun wrapSocks5Udp(
    address: InetAddress,
    port: Int,
    data: ByteArray,
    length: Int,
  ): ByteArray {
    val rawAddr = address.address
    val atyp: Byte = if (rawAddr.size == 4) 0x01 else 0x04
    val buffer = ByteBuffer.allocate(4 + rawAddr.size + 2 + length)
    buffer.put(0x00)
    buffer.put(0x00)
    buffer.put(0x00)
    buffer.put(atyp)
    buffer.put(rawAddr)
    buffer.putShort(port.toShort())
    buffer.put(data, 0, length)
    return buffer.array()
  }
}
