package com.example.security

import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Securely fetches remote .ovpn configuration profiles over verified HTTPS only,
 * enforcing strict TLS validation, SSRF IP filtering, and bounded payload size.
 */
class SecureUrlDownloader(
  private val okHttpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .followRedirects(false)
      .build(),
) {
  companion object {
    private const val MAX_OVPN_BYTES = 512 * 1024L
  }

  suspend fun downloadOvpnConfig(rawUrl: String): Result<String> =
    withContext(Dispatchers.IO) {
      runCatching {
        val trimmed = rawUrl.trim()
        val uri = URI(trimmed)
        require(uri.scheme.equals("https", ignoreCase = true)) {
          "Only verified HTTPS URLs are permitted for importing OpenVPN configs."
        }
        val host = uri.host?.trim()?.lowercase()
          ?: throw IllegalArgumentException("Invalid configuration URL host.")
        require(host != "localhost" && !host.endsWith(".local")) {
          "Loopback and local hostnames are blocked."
        }

        // Resolve and block private / loopback / link-local addresses to prevent SSRF
        val resolved = InetAddress.getAllByName(host)
        for (addr in resolved) {
          require(
            !addr.isLoopbackAddress &&
              !addr.isSiteLocalAddress &&
              !addr.isLinkLocalAddress &&
              !addr.isAnyLocalAddress &&
              !addr.isMulticastAddress,
          ) {
            "Blocked private or non-routable configuration endpoint."
          }
        }

        val request =
          Request.Builder()
            .url(trimmed)
            .header("Accept", "application/x-openvpn-profile, text/plain, */*")
            .get()
            .build()

        okHttpClient.newCall(request).execute().use { response ->
          require(response.isSuccessful) {
            "Server returned HTTP ${response.code} while downloading .ovpn profile."
          }
          val body = response.body ?: throw IllegalStateException("Empty response body.")
          val contentLength = body.contentLength()
          require(contentLength <= MAX_OVPN_BYTES) {
            "Configuration file exceeds 512 KB limit."
          }
          val bytes = body.byteStream().use { stream ->
            val buffer = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0L
            while (true) {
              val read = stream.read(buffer)
              if (read == -1) break
              total += read
              require(total <= MAX_OVPN_BYTES) {
                "Configuration stream exceeds 512 KB limit."
              }
              out.write(buffer, 0, read)
            }
            out.toByteArray()
          }
          val text = String(bytes, Charsets.UTF_8)
          require(text.contains("remote ", ignoreCase = true) || text.contains("client", ignoreCase = true)) {
            "Downloaded file does not appear to be a valid OpenVPN profile."
          }
          text
        }
      }
    }
}
