package com.opendroidcam.app.util

import java.security.MessageDigest
import java.security.SecureRandom

object AuthUtils {
    private val secureRandom = SecureRandom()
    private const val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun generatePin(): String {
        val code = secureRandom.nextInt(1_000_000)
        return code.toString().padStart(6, '0')
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        val bytesA = a.toByteArray(Charsets.UTF_8)
        val bytesB = b.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(bytesA, bytesB)
    }

    fun isAuthorized(
        expectedToken: String,
        authHeader: String?,
        tokenHeader: String?,
        queryToken: String?
    ): Boolean {
        if (expectedToken.isEmpty()) return true

        if (!tokenHeader.isNullOrEmpty() && constantTimeEquals(expectedToken, tokenHeader.trim())) {
            return true
        }
        if (!queryToken.isNullOrEmpty() && constantTimeEquals(expectedToken, queryToken.trim())) {
            return true
        }
        if (!authHeader.isNullOrBlank()) {
            val trimmed = authHeader.trim()
            if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
                val bearer = trimmed.substring(7).trim()
                if (constantTimeEquals(expectedToken, bearer)) return true
            }
            if (trimmed.startsWith("Basic ", ignoreCase = true)) {
                val encoded = trimmed.substring(6).trim()
                val decoded = decodeBase64(encoded)?.toString(Charsets.UTF_8)
                if (decoded != null) {
                    val colon = decoded.indexOf(':')
                    if (colon >= 0) {
                        val user = decoded.substring(0, colon)
                        val pass = decoded.substring(colon + 1)
                        if (constantTimeEquals(expectedToken, pass) ||
                            constantTimeEquals(expectedToken, user)
                        ) {
                            return true
                        }
                    } else if (constantTimeEquals(expectedToken, decoded)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    internal fun decodeBase64(input: String): ByteArray? {
        val clean = input.trim().filter { !it.isWhitespace() }
        if (clean.isEmpty() || clean.length % 4 != 0) return null
        val out = ArrayList<Byte>((clean.length * 3) / 4)
        var i = 0
        while (i < clean.length) {
            val c0 = base64Index(clean[i]) ?: return null
            val c1 = base64Index(clean[i + 1]) ?: return null
            val ch2 = clean[i + 2]
            val ch3 = clean[i + 3]

            out.add(((c0 shl 2) or (c1 shr 4)).toByte())
            if (ch2 != '=') {
                val c2 = base64Index(ch2) ?: return null
                out.add((((c1 and 0x0F) shl 4) or (c2 shr 2)).toByte())
                if (ch3 != '=') {
                    val c3 = base64Index(ch3) ?: return null
                    out.add((((c2 and 0x03) shl 6) or c3).toByte())
                }
            } else if (ch3 != '=') {
                return null
            }
            i += 4
        }
        return out.toByteArray()
    }

    private fun base64Index(c: Char): Int? {
        val idx = BASE64_ALPHABET.indexOf(c)
        return if (idx >= 0) idx else null
    }
}
