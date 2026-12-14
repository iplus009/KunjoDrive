package com.novo.drive.desktop.crypto

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.crypto.CredentialCipher
import com.novo.drive.core.files.AppStoragePaths
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The master key sits beside the data, so this protects against leaking single files, not a copy of
 * the whole directory.
 */
class LocalKeyCredentialCipher(
    private val storagePaths: AppStoragePaths
) : CredentialCipher {

    private val random = SecureRandom()

    @Volatile
    private var cachedMasterKey: ByteArray? = null

    @Synchronized
    fun clearCache() {
        cachedMasterKey = null
    }

    @Synchronized
    private fun loadOrCreateMasterKey(): ByteArray {
        val dir = File(storagePaths.filesDir, "keys")
        val file = File(dir, "master.key")
        val cached = cachedMasterKey
        if (cached != null && file.exists()) {
            return cached
        }
        cachedMasterKey = null
        if (file.exists()) {
            applyDirPermissions(dir)
            applyPosixPermissions(file)
            val existing = file.readBytes()
            if (existing.size == KEY_SIZE) {
                cachedMasterKey = existing
                return existing
            }
            SafeLog.w(TAG, "Invalid master key size (${existing.size}); regenerating")
            runCatching { file.delete() }
        }
        val fresh = ByteArray(KEY_SIZE).also(random::nextBytes)
        writeMasterKeyAtomically(dir, file, fresh)
        cachedMasterKey = fresh
        return fresh
    }

    private fun writeMasterKeyAtomically(dir: File, file: File, keyBytes: ByteArray) {
        if (!dir.exists()) {
            dir.mkdirs()
        }
        applyDirPermissions(dir)
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        if (isWindows) {
            file.writeBytes(keyBytes)
            return
        }
        val perms = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        val path = file.toPath()
        runCatching {
            Files.newByteChannel(
                path,
                setOf(
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING
                ),
                perms
            ).use { channel ->
                val buf = ByteBuffer.wrap(keyBytes)
                while (buf.hasRemaining()) {
                    channel.write(buf)
                }
            }
        }.onFailure {
            file.writeBytes(keyBytes)
        }
        applyPosixPermissions(file)
    }

    private fun applyDirPermissions(dir: File) {
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        if (isWindows) return
        runCatching {
            Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
        }
    }

    private fun applyPosixPermissions(file: File) {
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        if (isWindows) return
        runCatching {
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
        }
    }

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_SIZE).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(loadOrCreateMasterKey(), ALGORITHM),
            GCMParameterSpec(TAG_BITS, nonce)
        )
        val sealed = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(nonce.size + sealed.size).put(nonce).put(sealed).array()
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size > NONCE_SIZE) { "Ciphertext too short" }
        val nonce = ciphertext.copyOfRange(0, NONCE_SIZE)
        val sealed = ciphertext.copyOfRange(NONCE_SIZE, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(loadOrCreateMasterKey(), ALGORITHM),
            GCMParameterSpec(TAG_BITS, nonce)
        )
        return cipher.doFinal(sealed)
    }

    private companion object {
        const val TAG = "LocalKeyCredentialCipher"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ALGORITHM = "AES"
        const val KEY_SIZE = 32
        const val NONCE_SIZE = 12
        const val TAG_BITS = 128
    }
}
