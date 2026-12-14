package com.novo.drive.core.files

enum class ShareLinkExpiry(val apiValue: String, val label: String) {
    ONE_HOUR("1h", "1 hour"),
    TWELVE_HOURS("12h", "12 hours"),
    ONE_DAY("24h", "24 hours"),
    THREE_DAYS("72h", "3 days")
}

data class ShareLinkPayload(
    val directUrl: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val expiryLabel: String? = null
)

object ShareLinkCodec {
    const val SHARE_BASE_URL = "https://iplus009.github.io/KunjoDrive/share.html"
    const val DEEP_LINK_PREFIX = "kunjodrive://share"

    private const val WEB_SCHEME_HOST = "https://iplus009.github.io"
    private const val WEB_PATH = "/KunjoDrive/share.html"
    private const val DEFAULT_FILE_NAME = "shared_file"
    private const val DEFAULT_MIME_TYPE = "application/octet-stream"
    private const val MAX_FILE_NAME_LENGTH = 255
    private const val BASE64_URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val BASE64_URL_DECODE = IntArray(128) { -1 }.apply {
        for (i in BASE64_URL_ALPHABET.indices) {
            this[BASE64_URL_ALPHABET[i].code] = i
        }
    }

    private const val HEX_CHARS = "0123456789ABCDEF"

    fun isAllowedDirectUrl(url: String): Boolean {
        if (url.isEmpty()) return false
        for (ch in url) {
            if (ch.code <= 0x20 || ch.code == 0x7F || ch.isWhitespace() || ch.isISOControl()) {
                return false
            }
            if (ch == '\\') return false
        }
        if (!url.startsWith("https://")) return false

        val afterScheme = url.removePrefix("https://")
        if (afterScheme.isEmpty()) return false

        val slashIdx = afterScheme.indexOf('/')
        val queryIdx = afterScheme.indexOf('?')
        val fragIdx = afterScheme.indexOf('#')

        // Must have a path starting with '/' before any query or fragment.
        if (slashIdx <= 0) return false
        if (queryIdx in 0 until slashIdx) return false
        if (fragIdx in 0 until slashIdx) return false

        val authority = afterScheme.substring(0, slashIdx)
        // Reject credentials ('@') and custom ports (':').
        if (authority.contains('@') || authority.contains(':')) return false

        val pathOnly = afterScheme.substring(slashIdx)
            .substringBefore('?')
            .substringBefore('#')

        if (!isSafePath(pathOnly)) return false

        return when (authority.lowercase()) {
            "files.catbox.moe", "litter.catbox.moe" -> pathOnly.startsWith("/") && pathOnly.length > 1
            else -> false
        }
    }

    fun buildWebLink(payload: ShareLinkPayload): String =
        "$SHARE_BASE_URL?${buildQueryString(payload)}"

    fun buildAppLink(payload: ShareLinkPayload): String =
        "$DEEP_LINK_PREFIX?${buildQueryString(payload)}"

    fun parseLink(rawUrl: String): ShareLinkPayload? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null

        val queryString = extractQueryString(trimmed) ?: return null
        if (queryString.isEmpty()) return null

        val params = parseQueryParams(queryString)
        val encodedUrl = params["u"]?.takeIf { it.isNotEmpty() } ?: return null
        val directUrl = decodeBase64UrlToUtf8(encodedUrl) ?: return null
        if (!isAllowedDirectUrl(directUrl)) return null

        val fileName = sanitizeFileName(params["n"])
        val mimeType = sanitizeHeaderLikeValue(params["m"]) ?: DEFAULT_MIME_TYPE
        val sizeBytes = params["s"]?.toLongOrNull()?.takeIf { it >= 0L } ?: 0L
        val expiryLabel = sanitizeHeaderLikeValue(params["e"])

        return ShareLinkPayload(
            directUrl = directUrl,
            fileName = fileName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            expiryLabel = expiryLabel
        )
    }

    internal fun sanitizeFileName(raw: String?): String {
        if (raw.isNullOrBlank()) return DEFAULT_FILE_NAME
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch == '/' || ch == '\\' || ch.code < 0x20 || ch.code == 0x7F || ch.isISOControl()) {
                continue
            }
            sb.append(ch)
        }
        val cleaned = sb.toString().trim().take(MAX_FILE_NAME_LENGTH)
        if (cleaned.isEmpty() || cleaned.all { it == '.' }) {
            return DEFAULT_FILE_NAME
        }
        return cleaned
    }

    private fun sanitizeHeaderLikeValue(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch.code < 0x20 || ch.code == 0x7F || ch.isISOControl()) continue
            sb.append(ch)
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun buildQueryString(payload: ShareLinkPayload): String {
        val encodedUrl = encodeBase64Url(payload.directUrl.encodeToByteArray())
        val sb = StringBuilder()
        sb.append("u=").append(encodedUrl)
        sb.append("&n=").append(encodeQueryComponent(payload.fileName))
        sb.append("&m=").append(encodeQueryComponent(payload.mimeType))
        sb.append("&s=").append(payload.sizeBytes.coerceAtLeast(0L))
        val expiry = payload.expiryLabel?.trim()
        if (!expiry.isNullOrEmpty()) {
            sb.append("&e=").append(encodeQueryComponent(expiry))
        }
        return sb.toString()
    }

    private fun extractQueryString(url: String): String? {
        val withoutFragment = url.substringBefore('#')
        val qIdx = withoutFragment.indexOf('?')
        if (qIdx < 0) return null

        val prefix = withoutFragment.substring(0, qIdx)
        val query = withoutFragment.substring(qIdx + 1)

        if (isMatchingWebPrefix(prefix) || isMatchingDeepLinkPrefix(prefix)) {
            return query
        }
        return null
    }

    private fun isMatchingWebPrefix(prefix: String): Boolean {
        if (prefix.length != WEB_SCHEME_HOST.length + WEB_PATH.length) return false
        val hostPart = prefix.substring(0, WEB_SCHEME_HOST.length)
        val pathPart = prefix.substring(WEB_SCHEME_HOST.length)
        return hostPart.equals(WEB_SCHEME_HOST, ignoreCase = true) && pathPart == WEB_PATH
    }

    private fun isMatchingDeepLinkPrefix(prefix: String): Boolean {
        if (prefix.equals(DEEP_LINK_PREFIX, ignoreCase = true)) return true
        if (prefix.equals("$DEEP_LINK_PREFIX/", ignoreCase = true)) return true
        return false
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val rawVal = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val key = decodeQueryComponent(rawKey) ?: continue
            val value = decodeQueryComponent(rawVal) ?: continue
            if (key.isNotEmpty() && !result.containsKey(key)) {
                result[key] = value
            }
        }
        return result
    }

    private fun isSafePath(path: String): Boolean {
        val segments = path.split('/')
        for (segment in segments) {
            if (segment == "." || segment == "..") return false
            val decoded = decodePercentStrict(segment) ?: return false
            if (decoded == "." || decoded == "..") return false
            for (ch in decoded) {
                if (ch == '/' || ch == '\\' || ch.code < 0x20 || ch.code == 0x7F || ch.isISOControl()) {
                    return false
                }
            }
        }
        return true
    }

    internal fun encodeBase64Url(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i + 3 <= bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = bytes[i + 1].toInt() and 0xFF
            val b2 = bytes[i + 2].toInt() and 0xFF
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(BASE64_URL_ALPHABET[(triple ushr 18) and 0x3F])
            sb.append(BASE64_URL_ALPHABET[(triple ushr 12) and 0x3F])
            sb.append(BASE64_URL_ALPHABET[(triple ushr 6) and 0x3F])
            sb.append(BASE64_URL_ALPHABET[triple and 0x3F])
            i += 3
        }
        when (bytes.size - i) {
            1 -> {
                val b0 = bytes[i].toInt() and 0xFF
                sb.append(BASE64_URL_ALPHABET[b0 ushr 2])
                sb.append(BASE64_URL_ALPHABET[(b0 and 0x03) shl 4])
            }
            2 -> {
                val b0 = bytes[i].toInt() and 0xFF
                val b1 = bytes[i + 1].toInt() and 0xFF
                sb.append(BASE64_URL_ALPHABET[b0 ushr 2])
                sb.append(BASE64_URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                sb.append(BASE64_URL_ALPHABET[(b1 and 0x0F) shl 2])
            }
        }
        return sb.toString()
    }

    internal fun decodeBase64UrlToUtf8(encoded: String): String? {
        val bytes = decodeBase64Url(encoded) ?: return null
        return try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }
    }

    internal fun decodeBase64Url(encoded: String): ByteArray? {
        if (encoded.isEmpty()) return null
        val unpadded = encoded.trimEnd('=')
        val paddingCount = encoded.length - unpadded.length
        if (paddingCount > 2) return null
        if (paddingCount > 0 && (encoded.length % 4) != 0) return null
        val rem = unpadded.length % 4
        if (rem == 1) return null

        val outLen = (unpadded.length / 4) * 3 + when (rem) {
            2 -> 1
            3 -> 2
            else -> 0
        }
        val out = ByteArray(outLen)
        var outPos = 0
        var i = 0

        fun decodeChar(ch: Char): Int {
            val code = ch.code
            if (code >= 128) return -1
            return BASE64_URL_DECODE[code]
        }

        while (i + 4 <= unpadded.length) {
            val c0 = decodeChar(unpadded[i])
            val c1 = decodeChar(unpadded[i + 1])
            val c2 = decodeChar(unpadded[i + 2])
            val c3 = decodeChar(unpadded[i + 3])
            if ((c0 or c1 or c2 or c3) < 0) return null
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out[outPos++] = ((triple ushr 16) and 0xFF).toByte()
            out[outPos++] = ((triple ushr 8) and 0xFF).toByte()
            out[outPos++] = (triple and 0xFF).toByte()
            i += 4
        }

        if (rem == 2) {
            val c0 = decodeChar(unpadded[i])
            val c1 = decodeChar(unpadded[i + 1])
            if ((c0 or c1) < 0) return null
            out[outPos] = ((c0 shl 2) or (c1 ushr 4)).toByte()
        } else if (rem == 3) {
            val c0 = decodeChar(unpadded[i])
            val c1 = decodeChar(unpadded[i + 1])
            val c2 = decodeChar(unpadded[i + 2])
            if ((c0 or c1 or c2) < 0) return null
            out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            out[outPos] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
        }
        return out
    }

    private fun encodeQueryComponent(value: String): String {
        val bytes = value.encodeToByteArray()
        val sb = StringBuilder(bytes.size)
        for (byte in bytes) {
            val b = byte.toInt() and 0xFF
            if (isUnreservedByte(b)) {
                sb.append(b.toChar())
            } else {
                sb.append('%')
                sb.append(HEX_CHARS[b ushr 4])
                sb.append(HEX_CHARS[b and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun decodeQueryComponent(value: String): String? =
        decodePercentInternal(value, plusAsSpace = true)

    private fun decodePercentStrict(value: String): String? =
        decodePercentInternal(value, plusAsSpace = false)

    private fun decodePercentInternal(value: String, plusAsSpace: Boolean): String? {
        val out = ByteArray(value.length * 3)
        var outPos = 0
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            when {
                ch == '%' -> {
                    if (i + 2 >= value.length) return null
                    val hi = hexValue(value[i + 1])
                    val lo = hexValue(value[i + 2])
                    if (hi < 0 || lo < 0) return null
                    out[outPos++] = ((hi shl 4) or lo).toByte()
                    i += 3
                }
                plusAsSpace && ch == '+' -> {
                    out[outPos++] = ' '.code.toByte()
                    i++
                }
                else -> {
                    val start = i
                    while (i < value.length && value[i] != '%' && !(plusAsSpace && value[i] == '+')) {
                        i++
                    }
                    val encoded = value.substring(start, i).encodeToByteArray()
                    for (b in encoded) {
                        out[outPos++] = b
                    }
                }
            }
        }
        return try {
            out.copyOf(outPos).decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun isUnreservedByte(b: Int): Boolean =
        (b in 'A'.code..'Z'.code) ||
            (b in 'a'.code..'z'.code) ||
            (b in '0'.code..'9'.code) ||
            b == '-'.code ||
            b == '_'.code ||
            b == '.'.code ||
            b == '~'.code

    private fun hexValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'A'..'F' -> ch - 'A' + 10
        in 'a'..'f' -> ch - 'a' + 10
        else -> -1
    }
}
