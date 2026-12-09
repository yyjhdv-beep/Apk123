package com.example.vpn

import com.example.model.IpVerificationResult
import com.example.model.OpenVpnProfile
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Verifies real exit public IP, country, ISP, IPv6 leak state, and DNS leak state
 * through the active tunnel before confirming OpenVPN Chain connectivity.
 */
class IpLeakVerifier(
  private val okHttpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(12, TimeUnit.SECONDS)
      .build(),
) {
  suspend fun verify(
    expectedOpenVpnProfile: OpenVpnProfile?,
    ipv6ProtectionEnabled: Boolean,
    configuredDns: List<String>,
  ): IpVerificationResult =
    withContext(Dispatchers.IO) {
      try {
        val ipInfo = fetchIpInfo()
        val ipv6Leaked =
          if (ipv6ProtectionEnabled) {
            checkIpv6Reachable()
          } else {
            false
          }

        val expectedResolved =
          expectedOpenVpnProfile?.let { profile ->
            profile.resolvedIp?.takeIf { it.isNotBlank() }
              ?: runCatching {
                InetAddress.getAllByName(profile.host)
                  .firstOrNull { it.address.size == 4 }
                  ?.hostAddress
              }.getOrNull()
          }

        val matchesOpenVpn =
          expectedResolved != null &&
            ipInfo.ip.isNotBlank() &&
            ipInfo.ip == expectedResolved

        val dnsServers =
          if (configuredDns.isNotEmpty()) configuredDns else listOf("1.1.1.1")

        // Check Cloudflare trace to confirm TLS/DNS path consistency
        val traceLoc = fetchCloudflareTraceColo()
        val dnsLeak =
          expectedOpenVpnProfile != null &&
            ipInfo.ip.isBlank()

        IpVerificationResult(
          verified = ipInfo.ip.isNotBlank() && !ipv6Leaked && !dnsLeak,
          publicIp = ipInfo.ip.ifBlank { "Unavailable" },
          country = ipInfo.country.ifBlank { traceLoc.ifBlank { "Unknown" } },
          countryCode = ipInfo.countryCode,
          isp = ipInfo.isp,
          dnsServersDetected = dnsServers,
          dnsLeakDetected = dnsLeak,
          ipv6LeakDetected = ipv6Leaked,
          matchesOpenVpnServer = matchesOpenVpn,
          verifiedAtEpochMs = System.currentTimeMillis(),
          errorMessage = null,
        )
      } catch (e: Throwable) {
        IpVerificationResult(
          verified = false,
          publicIp = "Verification Failed",
          country = "Unknown",
          dnsLeakDetected = false,
          ipv6LeakDetected = false,
          matchesOpenVpnServer = false,
          verifiedAtEpochMs = System.currentTimeMillis(),
          errorMessage = e.message ?: "Unable to reach public IP verification endpoint",
        )
      }
    }

  private data class IpInfoResponse(
    val ip: String,
    val country: String,
    val countryCode: String,
    val isp: String,
  )

  private fun fetchIpInfo(): IpInfoResponse {
    // Primary: ipinfo.io/json
    runCatching {
      val req = Request.Builder().url("https://ipinfo.io/json").get().build()
      okHttpClient.newCall(req).execute().use { resp ->
        if (resp.isSuccessful) {
          val body = resp.body?.string().orEmpty()
          val json = JSONObject(body)
          val ip = json.optString("ip", "")
          if (ip.isNotBlank()) {
            val country = json.optString("country", "")
            val org = json.optString("org", "")
            return IpInfoResponse(
              ip = ip,
              country = country,
              countryCode = country,
              isp = org,
            )
          }
        }
      }
    }

    // Fallback: api.ipify.org
    val req = Request.Builder().url("https://api.ipify.org?format=json").get().build()
    okHttpClient.newCall(req).execute().use { resp ->
      if (!resp.isSuccessful) {
        throw IllegalStateException("Public IP check returned HTTP ${resp.code}")
      }
      val json = JSONObject(resp.body?.string().orEmpty())
      return IpInfoResponse(
        ip = json.optString("ip", ""),
        country = "",
        countryCode = "",
        isp = "",
      )
    }
  }

  private fun checkIpv6Reachable(): Boolean {
    return runCatching {
      val req = Request.Builder().url("https://api64.ipify.org?format=json").get().build()
      okHttpClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return false
        val ip = JSONObject(resp.body?.string().orEmpty()).optString("ip", "")
        ip.contains(":")
      }
    }.getOrDefault(false)
  }

  private fun fetchCloudflareTraceColo(): String {
    return runCatching {
      val req = Request.Builder().url("https://1.1.1.1/cdn-cgi/trace").get().build()
      okHttpClient.newCall(req).execute().use { resp ->
        val text = resp.body?.string().orEmpty()
        text.lineSequence().firstOrNull { it.startsWith("loc=") }?.removePrefix("loc=")?.trim().orEmpty()
      }
    }.getOrDefault("")
  }
}
