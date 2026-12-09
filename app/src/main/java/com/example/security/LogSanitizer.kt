package com.example.security

/**
 * Ensures passwords, private keys, TLS-auth/crypt keys, PKCS#12 blobs, and auth tokens
 * are never written to application logs or diagnostic previews.
 */
object LogSanitizer {
  private val privateKeyBlockRegex =
    Regex(
      "-----BEGIN ([A-Z0-9 ]*PRIVATE KEY|OpenVPN Static key V1)-----[\\s\\S]*?-----END ([A-Z0-9 ]*PRIVATE KEY|OpenVPN Static key V1)-----",
      RegexOption.MULTILINE,
    )
  private val xmlSecretBlockRegex =
    Regex(
      "<(key|tls-auth|tls-crypt|tls-crypt-v2|pkcs12|secret)>[\\s\\S]*?</\\1>",
      RegexOption.IGNORE_CASE,
    )
  private val inlineSecretRegex =
    Regex(
      "(?i)(password|passwd|passphrase|token|secret|auth-token|private_key)\\s*[:=]\\s*\\S+",
    )

  fun redact(input: String): String {
    if (input.isBlank()) return input
    return input
      .replace(privateKeyBlockRegex, "[REDACTED_KEY_MATERIAL]")
      .replace(xmlSecretBlockRegex) { match ->
        val tag = match.groupValues[1]
        "<$tag>\n[REDACTED_SECRET_BLOCK]\n</$tag>"
      }
      .replace(inlineSecretRegex) { match ->
        val key = match.groupValues[1]
        "$key=[REDACTED]"
      }
  }
}
