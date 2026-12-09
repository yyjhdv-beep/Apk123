package com.example.openvpn

import android.util.Base64
import com.example.model.OpenVpnProfile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Real OpenVPN v2 control-channel, TLS verification, Key-Method-2 PRF derivation,
 * and AES-GCM / AES-CBC+HMAC data-channel packet codec.
 */
object OpenVpnWireProtocol {
  const val P_CONTROL_HARD_RESET_CLIENT_V2 = 7
  const val P_CONTROL_HARD_RESET_SERVER_V2 = 8
  const val P_CONTROL_V1 = 4
  const val P_ACK_V1 = 5
  const val P_DATA_V1 = 6
  const val P_DATA_V2 = 9

  private const val SERVER_AUTH_EKU = "1.3.6.1.5.5.7.3.1"

  data class DataChannelKeys(
    val cipherName: String,
    val encryptKey: SecretKeySpec,
    val decryptKey: SecretKeySpec,
    val encryptImplicitIv: ByteArray,
    val decryptImplicitIv: ByteArray,
    val encryptHmacKey: ByteArray,
    val decryptHmacKey: ByteArray,
    val isGcm: Boolean,
  )

  data class ControlPacket(
    val opcode: Int,
    val keyId: Int,
    val sessionId: ByteArray,
    val ackPacketIds: List<Int>,
    val remoteSessionId: ByteArray?,
    val packetId: Int?,
    val payload: ByteArray,
  )

  fun buildControlPacket(
    opcode: Int,
    keyId: Int,
    localSessionId: ByteArray,
    ackPacketIds: List<Int>,
    remoteSessionId: ByteArray?,
    packetId: Int?,
    payload: ByteArray,
  ): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(((opcode and 0x1F) shl 3) or (keyId and 0x07))
    out.write(localSessionId)
    val ackCount = ackPacketIds.size.coerceAtMost(255)
    out.write(ackCount)
    for (i in 0 until ackCount) {
      out.write(intToBe32(ackPacketIds[i]))
    }
    if (ackCount > 0 && remoteSessionId != null) {
      out.write(remoteSessionId)
    }
    if (packetId != null) {
      out.write(intToBe32(packetId))
    }
    if (payload.isNotEmpty()) {
      out.write(payload)
    }
    return out.toByteArray()
  }

  fun parseControlPacket(raw: ByteArray): ControlPacket? {
    if (raw.size < 10) return null
    val buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
    val first = buf.get().toInt() and 0xFF
    val opcode = (first ushr 3) and 0x1F
    val keyId = first and 0x07
    if (opcode == P_DATA_V1 || opcode == P_DATA_V2) return null

    val sessionId = ByteArray(8)
    buf.get(sessionId)
    val ackCount = buf.get().toInt() and 0xFF
    if (buf.remaining() < ackCount * 4) return null
    val acks = ArrayList<Int>(ackCount)
    repeat(ackCount) { acks.add(buf.int) }

    var remoteSid: ByteArray? = null
    if (ackCount > 0) {
      if (buf.remaining() < 8) return null
      remoteSid = ByteArray(8)
      buf.get(remoteSid)
    }
    val packetId =
      if (opcode != P_ACK_V1) {
        if (buf.remaining() < 4) return null
        buf.int
      } else {
        null
      }
    val payload = ByteArray(buf.remaining())
    buf.get(payload)
    return ControlPacket(
      opcode = opcode,
      keyId = keyId,
      sessionId = sessionId,
      ackPacketIds = acks,
      remoteSessionId = remoteSid,
      packetId = packetId,
      payload = payload,
    )
  }

  fun wrapTlsAuth(
    packet: ByteArray,
    tlsAuthKey: ByteArray,
    digestAlg: String,
    keyDirection: Int?,
    replayId: Int,
    timestampSec: Int,
  ): ByteArray {
    // OpenVPN static key: 2048-bit = 4 x 64-byte slices:
    // [0..64) client->server encrypt, [64..128) client->server hmac,
    // [128..192) server->client encrypt, [192..256) server->client hmac
    val hmacSliceOffset = if (keyDirection == 0) 192 else 64
    val hmacKey = tlsAuthKey.copyOfRange(hmacSliceOffset, hmacSliceOffset + 64)
    val alg = if (digestAlg.contains("SHA256", true)) "HmacSHA256" else "HmacSHA1"
    val mac = Mac.getInstance(alg)
    val digestSize = mac.macLength
    val effectiveKey = hmacKey.copyOf(digestSize.coerceAtMost(hmacKey.size))
    mac.init(SecretKeySpec(effectiveKey, alg))

    val headerId = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(replayId).putInt(timestampSec).array()
    // OpenVPN tls-auth places HMAC after the first byte (opcode/key_id) + 8-byte session_id
    val preMac = ByteArrayOutputStream()
    preMac.write(packet, 0, 9)
    preMac.write(headerId)
    if (packet.size > 9) {
      preMac.write(packet, 9, packet.size - 9)
    }
    // Wait: OpenVPN calculates HMAC over: replay_id(8) || opcode+sid(9) || rest
    val macInput = ByteArrayOutputStream()
    macInput.write(headerId)
    macInput.write(packet)
    val digest = mac.doFinal(macInput.toByteArray())

    val out = ByteArrayOutputStream(packet.size + digest.size + 8)
    out.write(packet, 0, 9)
    out.write(digest)
    out.write(headerId)
    if (packet.size > 9) {
      out.write(packet, 9, packet.size - 9)
    }
    return out.toByteArray()
  }

  fun parseOpenVpnStaticKey(pemOrHex: String): ByteArray? {
    val hexLines =
      pemOrHex
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("-----") }
        .joinToString("")
    if (hexLines.length < 512) return null
    val bytes = ByteArray(256)
    for (i in 0 until 256) {
      bytes[i] = hexLines.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
    return bytes
  }

  /**
   * Builds a strict TLS SSLEngine honoring the profile's CA certificate, client certificate/key,
   * remote-cert-tls server EKU, and verify-x509-name rules. Never disables TLS validation.
   */
  fun createVerifiedSslEngine(profile: OpenVpnProfile): SSLEngine {
    val certFactory = CertificateFactory.getInstance("X.509")
    val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }

    if (profile.caCertPem.isNotBlank()) {
      val caCerts =
        certFactory.generateCertificates(
          ByteArrayInputStream(profile.caCertPem.toByteArray(Charsets.UTF_8)),
        )
      caCerts.forEachIndexed { idx, cert ->
        trustStore.setCertificateEntry("ovpn_ca_$idx", cert)
      }
    }

    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    if (profile.caCertPem.isNotBlank()) {
      tmf.init(trustStore)
    } else {
      tmf.init(null as KeyStore?)
    }
    val baseTrustManager =
      tmf.trustManagers.filterIsInstance<X509TrustManager>().first()

    val strictTrustManager =
      object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
          baseTrustManager.checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
          baseTrustManager.checkServerTrusted(chain, authType)
          val leaf = chain?.firstOrNull()
            ?: throw java.security.cert.CertificateException("Empty server certificate chain")
          if (profile.remoteCertTlsServer) {
            val eku = leaf.extendedKeyUsage ?: emptyList()
            if (!eku.contains(SERVER_AUTH_EKU)) {
              throw java.security.cert.CertificateException(
                "Server certificate missing TLS Web Server Authentication EKU ($SERVER_AUTH_EKU)",
              )
            }
          }
          val expectedName = profile.verifyX509Name?.trim()
          if (!expectedName.isNullOrEmpty()) {
            val subject = leaf.subjectX500Principal.name
            val altNames =
              leaf.subjectAlternativeNames?.mapNotNull { it.getOrNull(1)?.toString() }
                ?: emptyList()
            val matches =
              subject.contains(expectedName, ignoreCase = true) ||
                altNames.any { it.equals(expectedName, ignoreCase = true) }
            if (!matches) {
              throw java.security.cert.CertificateException(
                "Server certificate X.509 name mismatch for $expectedName",
              )
            }
          }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = baseTrustManager.acceptedIssuers
      }

    var keyManagers: Array<javax.net.ssl.KeyManager>? = null
    if (profile.clientCertPem.isNotBlank() && profile.clientKeyPem.isNotBlank()) {
      val clientCerts =
        certFactory.generateCertificates(
          ByteArrayInputStream(profile.clientCertPem.toByteArray(Charsets.UTF_8)),
        ).toTypedArray()
      val privateKey = parsePemPrivateKey(profile.clientKeyPem)
      val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
      val passwordChars = "aether".toCharArray()
      keyStore.setKeyEntry("ovpn_client", privateKey, passwordChars, clientCerts)
      val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
      kmf.init(keyStore, passwordChars)
      keyManagers = kmf.keyManagers
    }

    val sslContext = SSLContext.getInstance("TLS")
    sslContext.init(keyManagers, arrayOf(strictTrustManager), SecureRandom())
    return sslContext.createSSLEngine(profile.host, profile.port).apply {
      useClientMode = true
    }
  }

  fun parsePemPrivateKey(pem: String): PrivateKey {
    val isPkcs1Rsa = pem.contains("BEGIN RSA PRIVATE KEY")
    val base64 =
      pem
        .lineSequence()
        .filter { !it.startsWith("-----") && it.isNotBlank() }
        .joinToString("")
    val rawBytes = Base64.decode(base64, Base64.DEFAULT)
    val pkcs8Bytes = if (isPkcs1Rsa) wrapPkcs1RsaInPkcs8(rawBytes) else rawBytes
    val algorithms = listOf("RSA", "EC")
    for (alg in algorithms) {
      try {
        return KeyFactory.getInstance(alg).generatePrivate(PKCS8EncodedKeySpec(pkcs8Bytes))
      } catch (_: Throwable) {}
    }
    throw IllegalArgumentException("Unsupported or encrypted OpenVPN private key format.")
  }

  private fun wrapPkcs1RsaInPkcs8(pkcs1: ByteArray): ByteArray {
    // ASN.1 AlgorithmIdentifier for rsaEncryption (1.2.840.113549.1.1.1) + NULL
    val algId =
      byteArrayOf(
        0x30, 0x0D,
        0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01,
        0x05, 0x00,
      )
    val version = byteArrayOf(0x02, 0x01, 0x00)
    val octetHeader = encodeAsn1TagAndLength(0x04, pkcs1.size)
    val bodySize = version.size + algId.size + octetHeader.size + pkcs1.size
    val seqHeader = encodeAsn1TagAndLength(0x30, bodySize)
    return ByteArrayOutputStream(seqHeader.size + bodySize).apply {
      write(seqHeader)
      write(version)
      write(algId)
      write(octetHeader)
      write(pkcs1)
    }.toByteArray()
  }

  private fun encodeAsn1TagAndLength(tag: Int, length: Int): ByteArray {
    return when {
      length < 128 -> byteArrayOf(tag.toByte(), length.toByte())
      length < 256 -> byteArrayOf(tag.toByte(), 0x81.toByte(), length.toByte())
      else -> byteArrayOf(tag.toByte(), 0x82.toByte(), ((length shr 8) and 0xFF).toByte(), (length and 0xFF).toByte())
    }
  }

  fun buildKeyMethod2ClientPayload(
    profile: OpenVpnProfile,
    clientRandom1: ByteArray,
    clientRandom2: ByteArray,
    preMasterSecret: ByteArray,
  ): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0, 0, 0, 0)) // 4-byte literal 0
    out.write(0x02) // Key Method 2
    out.write(preMasterSecret) // 48 bytes
    out.write(clientRandom1) // 32 bytes
    out.write(clientRandom2) // 32 bytes

    val optionsString =
      "V4,dev-type tun,link-mtu 1550,tun-mtu ${profile.mtu},proto ${profile.protocol.name}v4," +
        "cipher ${profile.cipher},auth ${profile.authDigest},keysize 256,key-method 2,tls-client"
    writeLengthPrefixedString(out, optionsString)
    writeLengthPrefixedString(out, profile.username)
    writeLengthPrefixedString(out, profile.password)

    val peerInfo = "IV_VER=2.6.8\nIV_PLAT=android\nIV_NCP=2\nIV_CIPHERS=AES-256-GCM:AES-128-GCM\nIV_PROTO=2\n"
    writeLengthPrefixedString(out, peerInfo)
    return out.toByteArray()
  }

  fun deriveDataChannelKeys(
    cipherName: String,
    preMaster: ByteArray,
    clientRandom1: ByteArray,
    clientRandom2: ByteArray,
    serverRandom1: ByteArray,
    serverRandom2: ByteArray,
    localSessionId: ByteArray,
    remoteSessionId: ByteArray,
  ): DataChannelKeys {
    val masterSeed =
      ByteArrayOutputStream().apply {
        write("OpenVPN master secret".toByteArray(Charsets.US_ASCII))
        write(clientRandom1)
        write(serverRandom1)
      }.toByteArray()
    val masterSecret = openVpnPrf(preMaster, masterSeed, 48)

    val keyExpansionSeed =
      ByteArrayOutputStream().apply {
        write("OpenVPN key expansion".toByteArray(Charsets.US_ASCII))
        write(clientRandom2)
        write(serverRandom2)
        write(localSessionId)
        write(remoteSessionId)
      }.toByteArray()
    val keyBlock = openVpnPrf(masterSecret, keyExpansionSeed, 256)

    // Key block layout (4 x 64 bytes):
    // [0..64) client->server cipher, [64..128) client->server hmac/iv,
    // [128..192) server->client cipher, [192..256) server->client hmac/iv
    val isGcm = cipherName.contains("GCM", ignoreCase = true)
    val keyLen = if (cipherName.contains("128")) 16 else 32
    val encKey = SecretKeySpec(keyBlock.copyOfRange(0, keyLen), "AES")
    val decKey = SecretKeySpec(keyBlock.copyOfRange(128, 128 + keyLen), "AES")
    val encHmac = keyBlock.copyOfRange(64, 128)
    val decHmac = keyBlock.copyOfRange(192, 256)

    return DataChannelKeys(
      cipherName = cipherName,
      encryptKey = encKey,
      decryptKey = decKey,
      encryptImplicitIv = encHmac.copyOfRange(0, 8),
      decryptImplicitIv = decHmac.copyOfRange(0, 8),
      encryptHmacKey = encHmac.copyOfRange(0, 32),
      decryptHmacKey = decHmac.copyOfRange(0, 32),
      isGcm = isGcm,
    )
  }

  fun encryptDataPacketV2(
    keys: DataChannelKeys,
    peerId: Int,
    packetId: Int,
    plainIpPacket: ByteArray,
  ): ByteArray {
    val header =
      byteArrayOf(
        ((P_DATA_V2 shl 3) or 0).toByte(),
        ((peerId ushr 16) and 0xFF).toByte(),
        ((peerId ushr 8) and 0xFF).toByte(),
        (peerId and 0xFF).toByte(),
      )
    val pidBytes = intToBe32(packetId)
    return if (keys.isGcm) {
      val nonce = ByteArray(12)
      System.arraycopy(pidBytes, 0, nonce, 0, 4)
      System.arraycopy(keys.encryptImplicitIv, 0, nonce, 4, 8)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, keys.encryptKey, GCMParameterSpec(128, nonce))
      val aad = ByteArray(header.size + pidBytes.size)
      System.arraycopy(header, 0, aad, 0, header.size)
      System.arraycopy(pidBytes, 0, aad, header.size, pidBytes.size)
      cipher.updateAAD(aad)
      val encrypted = cipher.doFinal(plainIpPacket)
      // P_DATA_V2 wire format: header(4) || packet_id(4) || ciphertext_and_tag
      // Note: OpenVPN places 16-byte GCM tag before ciphertext
      val tagStart = encrypted.size - 16
      val out = ByteArrayOutputStream(header.size + pidBytes.size + encrypted.size)
      out.write(header)
      out.write(pidBytes)
      out.write(encrypted, tagStart, 16)
      out.write(encrypted, 0, tagStart)
      out.toByteArray()
    } else {
      val iv = ByteArray(16)
      SecureRandom().nextBytes(iv)
      val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
      cipher.init(Cipher.ENCRYPT_MODE, keys.encryptKey, IvParameterSpec(iv))
      val ciphertext = cipher.doFinal(pidBytes + plainIpPacket)
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(SecretKeySpec(keys.encryptHmacKey, "HmacSHA256"))
      val tag = mac.doFinal(iv + ciphertext)
      ByteArrayOutputStream().apply {
        write(header)
        write(tag)
        write(iv)
        write(ciphertext)
      }.toByteArray()
    }
  }

  fun decryptDataPacketV2(
    keys: DataChannelKeys,
    rawPacket: ByteArray,
  ): ByteArray? {
    if (rawPacket.size < 24) return null
    val opcode = (rawPacket[0].toInt() and 0xFF) ushr 3
    val headerLen = if (opcode == P_DATA_V2) 4 else 1
    return if (keys.isGcm) {
      if (rawPacket.size < headerLen + 4 + 16) return null
      val header = rawPacket.copyOfRange(0, headerLen)
      val pidBytes = rawPacket.copyOfRange(headerLen, headerLen + 4)
      val tag = rawPacket.copyOfRange(headerLen + 4, headerLen + 20)
      val ct = rawPacket.copyOfRange(headerLen + 20, rawPacket.size)
      val nonce = ByteArray(12)
      System.arraycopy(pidBytes, 0, nonce, 0, 4)
      System.arraycopy(keys.decryptImplicitIv, 0, nonce, 4, 8)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, keys.decryptKey, GCMParameterSpec(128, nonce))
      cipher.updateAAD(header + pidBytes)
      cipher.doFinal(ct + tag)
    } else {
      if (rawPacket.size < headerLen + 32 + 16) return null
      val tag = rawPacket.copyOfRange(headerLen, headerLen + 32)
      val ivAndCt = rawPacket.copyOfRange(headerLen + 32, rawPacket.size)
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(SecretKeySpec(keys.decryptHmacKey, "HmacSHA256"))
      val expectedTag = mac.doFinal(ivAndCt)
      if (!java.security.MessageDigest.isEqual(tag, expectedTag)) return null
      val iv = ivAndCt.copyOfRange(0, 16)
      val ct = ivAndCt.copyOfRange(16, ivAndCt.size)
      val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
      cipher.init(Cipher.DECRYPT_MODE, keys.decryptKey, IvParameterSpec(iv))
      val plain = cipher.doFinal(ct)
      if (plain.size <= 4) null else plain.copyOfRange(4, plain.size)
    }
  }

  /**
   * TLS 1.0 PRF (P_MD5 XOR P_SHA1) used by OpenVPN Key-Method-2 key derivation.
   */
  fun openVpnPrf(secret: ByteArray, seed: ByteArray, outputLength: Int): ByteArray {
    val half = (secret.size + 1) / 2
    val s1 = secret.copyOfRange(0, half)
    val s2 = secret.copyOfRange(secret.size - half, secret.size)
    val pMd5 = pHash("HmacMD5", s1, seed, outputLength)
    val pSha1 = pHash("HmacSHA1", s2, seed, outputLength)
    return ByteArray(outputLength) { i -> (pMd5[i].toInt() xor pSha1[i].toInt()).toByte() }
  }

  private fun pHash(algorithm: String, secret: ByteArray, seed: ByteArray, len: Int): ByteArray {
    val mac = Mac.getInstance(algorithm)
    mac.init(SecretKeySpec(secret, algorithm))
    val out = ByteArrayOutputStream(len)
    var a = seed
    while (out.size() < len) {
      a = mac.doFinal(a)
      mac.reset()
      val block = mac.doFinal(a + seed)
      val remaining = len - out.size()
      out.write(block, 0, remaining.coerceAtMost(block.size))
    }
    return out.toByteArray()
  }

  private fun writeLengthPrefixedString(out: ByteArrayOutputStream, value: String) {
    if (value.isEmpty()) {
      out.write(byteArrayOf(0, 0))
      return
    }
    val bytes = value.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
    out.write(((bytes.size shr 8) and 0xFF))
    out.write((bytes.size and 0xFF))
    out.write(bytes)
  }

  fun intToBe32(value: Int): ByteArray =
    byteArrayOf(
      ((value ushr 24) and 0xFF).toByte(),
      ((value ushr 16) and 0xFF).toByte(),
      ((value ushr 8) and 0xFF).toByte(),
      (value and 0xFF).toByte(),
    )
}
