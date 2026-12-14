package com.novo.drive.data.remote.telegram

import kotlin.io.encoding.Base64
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Captions are "td1:" plus JSON, or "tde1:" plus base64 AES-GCM of it, so a leak reveals nothing
 * about encrypted files.
 */
class ManifestCodec(
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository
) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun encode(manifest: RemoteFileManifest, encrypt: Boolean): String {
        val raw = encodeRaw(manifest, encrypt)
        if (raw.length <= MAX_CAPTION_LENGTH) return raw

        var candidate = manifest
        if (candidate.folderPath.isNotEmpty()) {
            candidate = shrinkField(candidate, encrypt, candidate.folderPath.length, minLen = 0) { len ->
                copy(folderPath = folderPath.take(len))
            }
            val encoded = encodeRaw(candidate, encrypt)
            if (encoded.length <= MAX_CAPTION_LENGTH) return encoded
        }

        if (candidate.name.length > MIN_NAME_LENGTH) {
            candidate = shrinkField(candidate, encrypt, candidate.name.length, minLen = MIN_NAME_LENGTH) { len ->
                copy(name = truncateFileName(name, len))
            }
            val encoded = encodeRaw(candidate, encrypt)
            if (encoded.length <= MAX_CAPTION_LENGTH) return encoded
        }

        if (candidate.extra.isNotEmpty()) {
            candidate = candidate.copy(extra = emptyMap())
            val encoded = encodeRaw(candidate, encrypt)
            if (encoded.length <= MAX_CAPTION_LENGTH) return encoded
        }

        if (candidate.mimeType.length > MAX_MIME_FALLBACK_LENGTH) {
            candidate = candidate.copy(mimeType = "application/octet-stream")
        }

        return encodeRaw(candidate, encrypt)
    }

    private fun encodeRaw(manifest: RemoteFileManifest, encrypt: Boolean): String {
        val fields = json.encodeToJsonElement(RemoteFileManifest.serializer(), manifest).jsonObject
        val payload = json.encodeToString(
            JsonObject.serializer(),
            ExtraFields.appendTo(fields, manifest.extra)
        )
        return if (encrypt) {
            val key = wrappedKeyRepository.getOrCreate(CryptoKeys.CONTENT)
            PREFIX_ENCRYPTED + Base64.encode(
                streamCrypto.encryptBytes(key, payload.toByteArray(Charsets.UTF_8))
            )
        } else {
            PREFIX_PLAIN + payload
        }
    }

    private inline fun shrinkField(
        manifest: RemoteFileManifest,
        encrypt: Boolean,
        maxLen: Int,
        minLen: Int,
        crossinline update: RemoteFileManifest.(Int) -> RemoteFileManifest
    ): RemoteFileManifest {
        var lo = minLen
        var hi = maxLen
        var best = manifest.update(minLen)
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val candidate = manifest.update(mid)
            if (encodeRaw(candidate, encrypt).length <= MAX_CAPTION_LENGTH) {
                best = candidate
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best
    }

    private fun truncateFileName(name: String, maxLen: Int): String {
        if (name.length <= maxLen) return name
        val dot = name.lastIndexOf('.')
        if (dot > 0 && name.length - dot in 2..12 && name.length - dot < maxLen) {
            val ext = name.substring(dot)
            return name.take(maxLen - ext.length) + ext
        }
        return name.take(maxLen)
    }

    fun decode(caption: String): RemoteFileManifest? = runCatching {
        when {
            caption.startsWith(PREFIX_PLAIN) -> parse(caption.removePrefix(PREFIX_PLAIN))

            caption.startsWith(PREFIX_ENCRYPTED) -> {
                val key = wrappedKeyRepository.get(CryptoKeys.CONTENT) ?: return null
                val plaintext = streamCrypto.decryptBytes(
                    key,
                    Base64.decode(caption.removePrefix(PREFIX_ENCRYPTED))
                )
                parse(String(plaintext, Charsets.UTF_8))
            }

            else -> null
        }
    }.getOrNull()

    private fun parse(payload: String): RemoteFileManifest {
        val fields = json.parseToJsonElement(payload).jsonObject
        return json.decodeFromJsonElement(RemoteFileManifest.serializer(), fields).copy(
            extra = ExtraFields.unknownIn(fields, RemoteFileManifest.serializer().descriptor)
        )
    }

    fun isEncryptedManifest(caption: String): Boolean = caption.startsWith(PREFIX_ENCRYPTED)

    /** True when the caption is encrypted and the key backup has not been restored yet. */
    fun isLocked(caption: String): Boolean =
        isEncryptedManifest(caption) && !wrappedKeyRepository.exists(CryptoKeys.CONTENT)

    companion object {
        private const val PREFIX_PLAIN = "td1:"
        private const val PREFIX_ENCRYPTED = "tde1:"
        internal const val MAX_CAPTION_LENGTH = 1024
        private const val MIN_NAME_LENGTH = 16
        private const val MAX_MIME_FALLBACK_LENGTH = 64
    }
}
