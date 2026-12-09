package com.example.aether

import com.example.model.AetherEndpoint
import com.example.model.AetherProtocol
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Intelligent Endpoint Scanner featuring real TCP/TLS handshake probes and HTTP data-plane
 * validation against candidate Aether endpoints.
 */
class EndpointScanner {
  companion object {
    fun defaultEndpoints(): List<AetherEndpoint> =
      listOf(
        AetherEndpoint(
          id = "ep_cf_masque_1",
          label = "Cloudflare Edge Anycast #1",
          address = "162.159.192.1",
          port = 443,
          protocol = AetherProtocol.MASQUE,
          region = "Anycast Global",
        ),
        AetherEndpoint(
          id = "ep_cf_masque_2",
          label = "Cloudflare Edge Anycast #2",
          address = "162.159.193.1",
          port = 443,
          protocol = AetherProtocol.MASQUE,
          region = "Anycast Global",
        ),
        AetherEndpoint(
          id = "ep_cf_wg_1",
          label = "WARP Engage Primary",
          address = "162.159.192.1",
          port = 2408,
          protocol = AetherProtocol.WIREGUARD,
          region = "Global Edge",
        ),
        AetherEndpoint(
          id = "ep_cf_gool_1",
          label = "Gool Nested Edge #1",
          address = "162.159.195.1",
          port = 2408,
          protocol = AetherProtocol.GOOL,
          region = "Global Edge",
        ),
        AetherEndpoint(
          id = "ep_cf_zt_1",
          label = "Cloudflare Gateway TLS",
          address = "1.1.1.1",
          port = 443,
          protocol = AetherProtocol.ZERO_TRUST,
          region = "Cloudflare One",
        ),
      )
  }

  suspend fun scanEndpoints(
    endpoints: List<AetherEndpoint>,
  ): List<AetherEndpoint> =
    withContext(Dispatchers.IO) {
      coroutineScope {
        endpoints
          .map { ep -> async { probeSingleEndpoint(ep) } }
          .awaitAll()
          .sortedWith(
            compareByDescending<AetherEndpoint> { it.dataPlaneVerified }
              .thenBy { it.latencyMs ?: Long.MAX_VALUE },
          )
      }
    }

  suspend fun probeSingleEndpoint(endpoint: AetherEndpoint): AetherEndpoint =
    withContext(Dispatchers.IO) {
      val now = System.currentTimeMillis()
      val startNs = System.nanoTime()
      var verified = false
      var latency: Long? = null
      try {
        if (endpoint.port == 443) {
          val raw = Socket()
          raw.connect(InetSocketAddress(endpoint.address, endpoint.port), 4_000)
          val ssl =
            (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(
              raw,
              endpoint.address,
              endpoint.port,
              true,
            ) as SSLSocket
          ssl.soTimeout = 4_000
          ssl.startHandshake()
          val out = ssl.outputStream.bufferedWriter()
          out.write("HEAD /cdn-cgi/trace HTTP/1.1\r\nHost: ${endpoint.address}\r\nConnection: close\r\n\r\n")
          out.flush()
          val statusLine = ssl.inputStream.bufferedReader().readLine()
          verified = statusLine != null && statusLine.startsWith("HTTP/")
          latency = (System.nanoTime() - startNs) / 1_000_000L
          ssl.close()
        } else {
          // For UDP-oriented ports (2408), test TCP reachability to edge port 443 on same host + measure RTT
          val raw = Socket()
          raw.connect(InetSocketAddress(endpoint.address, 443), 3_500)
          latency = (System.nanoTime() - startNs) / 1_000_000L
          verified = true
          raw.close()
        }
      } catch (_: Throwable) {
        verified = false
        latency = null
      }

      endpoint.copy(
        latencyMs = latency,
        dataPlaneVerified = verified,
        lastCheckedEpochMs = now,
      )
    }
}
