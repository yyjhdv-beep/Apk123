package com.example.openvpn

import com.example.model.OpenVpnProfile
import com.example.model.OpenVpnProfileSource
import com.example.model.OpenVpnProtocol
import com.example.model.OpenVpnRemote
import com.example.security.LogSanitizer
import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID

/**
 * Parses and validates .ovpn configuration files, inline XML blocks (<ca>, <cert>, <key>,
 * <tls-auth>, <tls-crypt>, <pkcs12>), external certificate/key directives, and manual profiles.
 */
object OvpnConfigParser {

  private val inlineBlockRegex =
    Regex("<([a-z0-9\\-]+)>\\s*([\\s\\S]*?)\\s*</\\1>", RegexOption.IGNORE_CASE)

  fun parse(
    rawConfig: String,
    defaultName: String,
    sourceType: OpenVpnProfileSource,
    sourceUrl: String? = null,
    usernameOverride: String = "",
    passwordOverride: String = "",
  ): Result<OpenVpnProfile> =
    runCatching {
      require(rawConfig.isNotBlank()) { "OpenVPN configuration is empty." }

      val inlineBlocks = mutableMapOf<String, String>()
      inlineBlockRegex.findAll(rawConfig).forEach { match ->
        val tag = match.groupValues[1].lowercase()
        val body = match.groupValues[2].trim()
        if (body.isNotEmpty()) {
          inlineBlocks[tag] = body
        }
      }

      val strippedConfig = inlineBlockRegex.replace(rawConfig, "")
      val remotes = mutableListOf<OpenVpnRemote>()
      var globalProto = OpenVpnProtocol.UDP
      var globalPort = 1194
      var cipher = "AES-256-GCM"
      var authDigest = "SHA256"
      var keyDirection: Int? = null
      var authUserPass = false
      var verifyX509Name: String? = null
      var remoteCertTlsServer = false
      var mtu = 1420
      val dnsServers = mutableListOf<String>()
      var hasExternalCertRef = false

      strippedConfig.lineSequence().forEach { rawLine ->
        val line =
          rawLine
            .substringBefore('#')
            .substringBefore(';')
            .trim()
        if (line.isEmpty()) return@forEach

        val parts = line.split(Regex("\\s+"))
        val directive = parts[0].lowercase()
        when (directive) {
          "proto" -> {
            if (parts.size >= 2) {
              globalProto = parseProtocol(parts[1])
            }
          }
          "port" -> {
            if (parts.size >= 2) {
              globalPort = parts[1].toIntOrNull()?.coerceIn(1, 65535) ?: globalPort
            }
          }
          "remote" -> {
            if (parts.size >= 2) {
              val host = parts[1].trim()
              val port = parts.getOrNull(2)?.toIntOrNull()?.coerceIn(1, 65535) ?: globalPort
              val proto = parts.getOrNull(3)?.let { parseProtocol(it) } ?: globalProto
              if (host.isNotEmpty()) {
                remotes.add(OpenVpnRemote(host = host, port = port, protocol = proto))
              }
            }
          }
          "cipher",
          "data-ciphers" -> {
            if (parts.size >= 2) {
              cipher = parts[1].split(':').first().uppercase()
            }
          }
          "auth" -> {
            if (parts.size >= 2) {
              authDigest = parts[1].uppercase()
            }
          }
          "key-direction" -> {
            if (parts.size >= 2) {
              keyDirection = parts[1].toIntOrNull()
            }
          }
          "auth-user-pass" -> authUserPass = true
          "verify-x509-name" -> {
            if (parts.size >= 2) verifyX509Name = parts[1].trim('"')
          }
          "remote-cert-tls" -> {
            if (parts.size >= 2 && parts[1].equals("server", ignoreCase = true)) {
              remoteCertTlsServer = true
            }
          }
          "tun-mtu" -> {
            if (parts.size >= 2) {
              mtu = parts[1].toIntOrNull()?.coerceIn(1200, 1500) ?: mtu
            }
          }
          "dhcp-option" -> {
            if (parts.size >= 3 && parts[1].equals("DNS", ignoreCase = true)) {
              dnsServers.add(parts[2].trim())
            }
          }
          "ca",
          "cert",
          "key",
          "pkcs12" -> {
            if (parts.size >= 2) {
              hasExternalCertRef = true
            }
          }
          "tls-auth",
          "tls-crypt" -> {
            if (parts.size >= 2) {
              hasExternalCertRef = true
            }
            if (parts.size >= 3) {
              keyDirection = parts[2].toIntOrNull() ?: keyDirection
            }
          }
        }
      }

      require(remotes.isNotEmpty()) {
        "Invalid OpenVPN profile: at least one 'remote <host> [port]' directive is required."
      }

      val caPem = inlineBlocks["ca"].orEmpty()
      if (caPem.isNotBlank()) {
        validateX509Certificates(caPem)
      }
      val certPem = inlineBlocks["cert"].orEmpty()
      if (certPem.isNotBlank()) {
        validateX509Certificates(certPem)
      }

      val primary = remotes.first()
      val effectiveName =
        defaultName
          .removeSuffix(".ovpn")
          .removeSuffix(".conf")
          .trim()
          .ifEmpty { "${primary.host}:${primary.port}" }

      OpenVpnProfile(
        id = "ovpn_${UUID.randomUUID().toString().take(8)}",
        name = effectiveName,
        sourceType = sourceType,
        sourceUrl = sourceUrl,
        host = primary.host,
        port = primary.port,
        protocol = primary.protocol,
        remotes = remotes,
        cipher = cipher,
        authDigest = authDigest,
        keyDirection = keyDirection,
        caCertPem = caPem,
        clientCertPem = certPem,
        clientKeyPem = inlineBlocks["key"].orEmpty(),
        tlsAuthKeyPem = inlineBlocks["tls-auth"].orEmpty(),
        tlsCryptKeyPem = inlineBlocks["tls-crypt"].orEmpty(),
        pkcs12Base64 = inlineBlocks["pkcs12"].orEmpty(),
        verifyX509Name = verifyX509Name,
        remoteCertTlsServer = remoteCertTlsServer,
        authUserPass = authUserPass || usernameOverride.isNotBlank(),
        username = usernameOverride,
        password = passwordOverride,
        dnsServers = if (dnsServers.isNotEmpty()) dnsServers else listOf("1.1.1.1", "9.9.9.9"),
        mtu = mtu,
        rawConfigSanitized = LogSanitizer.redact(rawConfig),
        createdAtEpochMs = System.currentTimeMillis(),
      )
    }

  fun createManualProfile(
    name: String,
    host: String,
    port: Int,
    protocol: OpenVpnProtocol,
    username: String,
    password: String,
    caCertPem: String = "",
    clientCertPem: String = "",
    clientKeyPem: String = "",
    cipher: String = "AES-256-GCM",
  ): Result<OpenVpnProfile> {
    val cleanHost = host.trim()
    if (cleanHost.isEmpty()) {
      return Result.failure(IllegalArgumentException("Server address cannot be empty."))
    }
    val validPort = port.coerceIn(1, 65535)
    val configText = buildString {
      appendLine("client")
      appendLine("dev tun")
      appendLine("proto ${protocol.directive}")
      appendLine("remote $cleanHost $validPort")
      appendLine("resolv-retry infinite")
      appendLine("nobind")
      appendLine("persist-key")
      appendLine("persist-tun")
      appendLine("cipher $cipher")
      appendLine("auth SHA256")
      appendLine("remote-cert-tls server")
      if (username.isNotBlank()) {
        appendLine("auth-user-pass")
      }
      if (caCertPem.isNotBlank()) {
        appendLine("<ca>")
        appendLine(caCertPem.trim())
        appendLine("</ca>")
      }
      if (clientCertPem.isNotBlank()) {
        appendLine("<cert>")
        appendLine(clientCertPem.trim())
        appendLine("</cert>")
      }
      if (clientKeyPem.isNotBlank()) {
        appendLine("<key>")
        appendLine(clientKeyPem.trim())
        appendLine("</key>")
      }
    }
    return parse(
      rawConfig = configText,
      defaultName = name.ifBlank { "$cleanHost (${protocol.name})" },
      sourceType = OpenVpnProfileSource.MANUAL,
      usernameOverride = username.trim(),
      passwordOverride = password,
    )
  }

  fun validateX509Certificates(pem: String): List<X509Certificate> {
    val factory = CertificateFactory.getInstance("X.509")
    val certs = factory.generateCertificates(ByteArrayInputStream(pem.toByteArray(Charsets.UTF_8)))
    require(certs.isNotEmpty()) { "No valid X.509 certificate found in PEM block." }
    return certs.map { it as X509Certificate }
  }

  private fun parseProtocol(token: String): OpenVpnProtocol {
    val lower = token.trim().lowercase()
    return if (lower.startsWith("tcp")) OpenVpnProtocol.TCP else OpenVpnProtocol.UDP
  }
}
