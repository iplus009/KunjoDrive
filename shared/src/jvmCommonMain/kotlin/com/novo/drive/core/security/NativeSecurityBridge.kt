package com.novo.drive.core.security

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

interface NativeSecurityDelegate {
    /**
     * True when backed by a platform native library with hardware/APK-signature enforcement
     * (e.g. `libnovo_core.so` on Android); false for the pure-JVM desktop/test fallback.
     */
    val isNativeEnforced: Boolean
        get() = false

    fun maxFamilyMembers(): Int
    fun maxFamilyFileBytes(): Long
    fun signFamilyGrant(canonicalPayload: String): String
    fun verifyFamilyGrant(canonicalPayload: String, signatureHex: String): Boolean
    fun deriveFamilySubKey(ownerSeed: String, slotIndex: Int, channelChatId: Long): ByteArray
    fun isRuntimeIntegrityValid(): Boolean
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean
    fun wipeByteArray(target: ByteArray)
}

/**
 * Bridges native C++ security enforcement (`libnovo_core.so` on Android) with a byte-identical
 * JVM HMAC-SHA256 fallback for Desktop and JVM unit tests.
 *
 * Security note: On Android, `AndroidNativeCoreJni` pins the release APK signing certificate and
 * enforces signing/derivation inside `libnovo_core.so`. On Desktop/JVM, no APK certificate exists
 * and client-side HMAC provides cross-platform grant interoperability and tamper-detection only—it
 * is not a substitute for server-side authorization. Callers can inspect [isNativeEnforced] to
 * distinguish native-backed verification from the JVM fallback.
 */
object NativeSecurityBridge {

    const val V6_GRANT_PREFIX = "v6:"

    @Volatile
    private var delegate: NativeSecurityDelegate = JvmFallbackSecurityDelegate

    @Volatile
    internal var allowLegacyV5Grace: Boolean = true

    private val ownerKeyLock = Any()
    private val secureRandom = SecureRandom()
    private var ownerPrivateSeed: ByteArray? = null
    private var ownerPublicKey: ByteArray? = null

    val defaultFallback: NativeSecurityDelegate
        get() = JvmFallbackSecurityDelegate

    fun installDelegate(customDelegate: NativeSecurityDelegate) {
        delegate = customDelegate
    }

    fun isV6GrantSignature(signature: String): Boolean = signature.startsWith(V6_GRANT_PREFIX)

    fun ownerEd25519PublicKeyBase64(): String {
        val (_, pub) = ensureOwnerKeyPair()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(pub)
    }

    internal fun configureOwnerEd25519Seed(seed: ByteArray) {
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        val copy = seed.copyOf()
        val pub = Ed25519.publicKeyFromSeed(copy)
        synchronized(ownerKeyLock) {
            ownerPrivateSeed?.fill(0)
            ownerPrivateSeed = copy
            ownerPublicKey = pub
        }
    }

    internal fun resetOwnerEd25519KeyPairForTest() {
        synchronized(ownerKeyLock) {
            ownerPrivateSeed?.fill(0)
            ownerPrivateSeed = null
            ownerPublicKey = null
        }
    }

    internal fun signFamilyGrantV6WithSeed(canonicalPayload: String, seed: ByteArray): String {
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        val pub = Ed25519.publicKeyFromSeed(seed)
        val sig = Ed25519.sign(seed, pub, canonicalPayload.encodeToByteArray())
        val enc = Base64.getUrlEncoder().withoutPadding()
        return "$V6_GRANT_PREFIX${enc.encodeToString(pub)}:${enc.encodeToString(sig)}"
    }

    internal fun signV6WithCurrentOwner(canonicalPayload: String): String {
        val (seed, pub) = ensureOwnerKeyPair()
        return try {
            val sig = Ed25519.sign(seed, pub, canonicalPayload.encodeToByteArray())
            val enc = Base64.getUrlEncoder().withoutPadding()
            "$V6_GRANT_PREFIX${enc.encodeToString(pub)}:${enc.encodeToString(sig)}"
        } finally {
            seed.fill(0)
        }
    }

    internal fun verifyV6Grant(canonicalPayload: String, signature: String): Boolean {
        if (!signature.startsWith(V6_GRANT_PREFIX)) return false
        val parts = signature.removePrefix(V6_GRANT_PREFIX).split(':')
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return false
        val dec = Base64.getUrlDecoder()
        val pub = runCatching { dec.decode(parts[0]) }.getOrNull() ?: return false
        val sig = runCatching { dec.decode(parts[1]) }.getOrNull() ?: return false
        if (pub.size != 32 || sig.size != 64) return false
        return runCatching { Ed25519.verify(pub, canonicalPayload.encodeToByteArray(), sig) }
            .getOrDefault(false)
    }

    internal fun signLegacyV5ForTest(canonicalPayload: String): String =
        JvmFallbackSecurityDelegate.signLegacyV5Hmac(canonicalPayload)

    private fun ensureOwnerKeyPair(): Pair<ByteArray, ByteArray> = synchronized(ownerKeyLock) {
        val existingSeed = ownerPrivateSeed
        val existingPub = ownerPublicKey
        if (existingSeed != null && existingPub != null) {
            return@synchronized existingSeed.copyOf() to existingPub.copyOf()
        }
        val freshSeed = ByteArray(32).also(secureRandom::nextBytes)
        val freshPub = Ed25519.publicKeyFromSeed(freshSeed)
        ownerPrivateSeed = freshSeed
        ownerPublicKey = freshPub
        freshSeed.copyOf() to freshPub.copyOf()
    }

    fun isNativeEnforced(): Boolean = delegate.isNativeEnforced

    fun maxFamilyMembers(): Int = delegate.maxFamilyMembers()

    fun maxFamilyFileBytes(): Long = delegate.maxFamilyFileBytes()

    fun signFamilyGrant(canonicalPayload: String): String {
        if (!delegate.isRuntimeIntegrityValid()) return ""
        return signV6WithCurrentOwner(canonicalPayload)
    }

    fun verifyFamilyGrant(canonicalPayload: String, signatureHex: String): Boolean {
        if (!delegate.isRuntimeIntegrityValid()) return false
        if (signatureHex.startsWith(V6_GRANT_PREFIX)) {
            return verifyV6Grant(canonicalPayload, signatureHex)
        }
        if (!allowLegacyV5Grace) return false
        return delegate.verifyFamilyGrant(canonicalPayload, signatureHex)
    }

    fun deriveFamilySubKey(ownerSeed: String, slotIndex: Int, channelChatId: Long): ByteArray =
        delegate.deriveFamilySubKey(ownerSeed, slotIndex, channelChatId)

    fun isRuntimeIntegrityValid(): Boolean = delegate.isRuntimeIntegrityValid()

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean =
        delegate.constantTimeEquals(a, b)

    fun wipeByteArray(target: ByteArray) {
        delegate.wipeByteArray(target)
    }
}

/**
 * Pure-JVM fallback matching `novo_security_core.cpp` byte-for-byte so Family Cloud grants issued
 * on Android can be verified on Desktop and vice versa.
 *
 * Unlike `libnovo_core.so`, this delegate has no APK signature pinning ([isNativeEnforced] is
 * `false`). An optional deployment-specific HMAC secret may be supplied via the
 * `KUNJO_FAMILY_SHIELD_SECRET` environment variable for private/enterprise desktop deployments;
 * otherwise the interop key matching `novo_security_core.cpp` is reconstructed at runtime and wiped
 * immediately after each MAC operation.
 */
internal object JvmFallbackSecurityDelegate : NativeSecurityDelegate {

    override val isNativeEnforced: Boolean = false

    private const val ENV_SHIELD_SECRET = "KUNJO_FAMILY_SHIELD_SECRET"

    // Split halves reconstructed at runtime to match `novo_security_core.cpp` for Android<->Desktop
    // grant interoperability; wiped immediately after every HMAC call.
    private val SHIELD_PART_A = byteArrayOf(
        0xE9.toByte(), 0xC5.toByte(), 0xCB.toByte(), 0xEF.toByte(),
        0xD7.toByte(), 0x94.toByte(), 0x80.toByte(), 0x8A.toByte(),
        0xAA.toByte(), 0xE8.toByte(), 0x1F.toByte(), 0x79.toByte(),
        0x4E.toByte(), 0x6F.toByte(), 0x7F.toByte(), 0x10.toByte()
    )

    private val SHIELD_PART_B = byteArrayOf(
        0x02.toByte(), 0x17.toByte(), 0x1E.toByte(), 0x38.toByte(),
        0xCA.toByte(), 0xD3.toByte(), 0xD5.toByte(), 0xE8.toByte(),
        0xA5.toByte(), 0xD8.toByte(), 0x83.toByte(), 0xCD.toByte(),
        0xE5.toByte(), 0xEE.toByte(), 0x00.toByte(), 0x15.toByte()
    )

    private fun resolveKey(): ByteArray {
        val envSecret = runCatching { System.getenv(ENV_SHIELD_SECRET) }.getOrNull()
        if (!envSecret.isNullOrBlank()) {
            val raw = envSecret.encodeToByteArray()
            return try {
                MessageDigest.getInstance("SHA-256").digest(raw)
            } finally {
                raw.fill(0)
            }
        }
        val total = SHIELD_PART_A.size + SHIELD_PART_B.size
        val out = ByteArray(total)
        for (i in 0 until total) {
            val src = if (i < SHIELD_PART_A.size) {
                SHIELD_PART_A[i]
            } else {
                SHIELD_PART_B[i - SHIELD_PART_A.size]
            }
            val mask = (0xA7 xor ((i * 13) and 0xFF)).toByte()
            out[i] = (src.toInt() xor mask.toInt()).toByte()
        }
        return out
    }

    private fun hmacSha256(message: ByteArray): ByteArray {
        val key = resolveKey()
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            mac.doFinal(message)
        } finally {
            key.fill(0)
        }
    }

    override fun maxFamilyMembers(): Int = 3

    override fun maxFamilyFileBytes(): Long = 4000L * 512L * 1024L

    override fun signFamilyGrant(canonicalPayload: String): String =
        NativeSecurityBridge.signV6WithCurrentOwner(canonicalPayload)

    internal fun signLegacyV5Hmac(canonicalPayload: String): String {
        val digest = hmacSha256(canonicalPayload.encodeToByteArray())
        return try {
            digest.joinToString("") { "%02x".format(Locale.US, it) }
        } finally {
            digest.fill(0)
        }
    }

    override fun verifyFamilyGrant(canonicalPayload: String, signatureHex: String): Boolean {
        if (signatureHex.startsWith(NativeSecurityBridge.V6_GRANT_PREFIX)) {
            return NativeSecurityBridge.verifyV6Grant(canonicalPayload, signatureHex)
        }
        if (!NativeSecurityBridge.allowLegacyV5Grace) return false
        if (signatureHex.length != 64) return false
        if (!signatureHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return false
        val expected = signLegacyV5Hmac(canonicalPayload).lowercase(Locale.US).encodeToByteArray()
        val provided = signatureHex.lowercase(Locale.US).encodeToByteArray()
        return try {
            MessageDigest.isEqual(expected, provided)
        } finally {
            expected.fill(0)
            provided.fill(0)
        }
    }

    override fun deriveFamilySubKey(
        ownerSeed: String,
        slotIndex: Int,
        channelChatId: Long
    ): ByteArray {
        if (slotIndex !in 1..3) return ByteArray(0)
        val info = "novo-family-subkey|$ownerSeed|slot=$slotIndex|chat=$channelChatId"
        return hmacSha256(info.encodeToByteArray())
    }

    /**
     * Performs honest JVM-side runtime self-checks (class package identity + JCA HMAC/SHA-256
     * operational self-test). Does NOT claim Android APK signature verification; callers requiring
     * native APK attestation should also check [isNativeEnforced].
     */
    override fun isRuntimeIntegrityValid(): Boolean = runCatching {
        if (NativeSecurityBridge::class.java.name != "com.novo.drive.core.security.NativeSecurityBridge") {
            return@runCatching false
        }
        val probe = hmacSha256("kunjo-runtime-self-check".encodeToByteArray())
        val ok = probe.size == 32 && probe.any { it != 0.toByte() }
        probe.fill(0)
        ok
    }.getOrDefault(false)

    override fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }

    override fun wipeByteArray(target: ByteArray) {
        target.fill(0)
    }
}

/**
 * Pure-Kotlin RFC 8032 Ed25519 signer/verifier supporting Android API 26+ and Desktop/JVM
 * without requiring API 33+ Conscrypt EdDSA providers.
 */
internal object Ed25519 {

    private data class Point(
        val x: BigInteger,
        val y: BigInteger,
        val z: BigInteger,
        val t: BigInteger
    )

    private val TWO = BigInteger.valueOf(2)
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P))
        .mod(P)
    private val D2: BigInteger = D.shiftLeft(1).mod(P)
    private val I: BigInteger = TWO.modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    private val BASE: Point = run {
        val by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
        var bx = xRecover(by) ?: error("Invalid Ed25519 base point")
        if (bx.testBit(0)) bx = P.subtract(bx)
        Point(bx, by, BigInteger.ONE, bx.multiply(by).mod(P))
    }

    fun publicKeyFromSeed(seed: ByteArray): ByteArray {
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        val (s, prefix) = expandSeed(seed)
        prefix.fill(0)
        return encodePoint(scalarMult(BASE, s))
    }

    fun sign(seed: ByteArray, publicKey: ByteArray, message: ByteArray): ByteArray {
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        require(publicKey.size == 32) { "Ed25519 public key must be 32 bytes" }
        val (s, prefix) = expandSeed(seed)
        return try {
            val r = leBytesToBigInt(sha512(prefix, message)).mod(L)
            val rEncoded = encodePoint(scalarMult(BASE, r))
            val k = leBytesToBigInt(sha512(rEncoded, publicKey, message)).mod(L)
            val sSig = r.add(k.multiply(s)).mod(L)
            val out = ByteArray(64)
            System.arraycopy(rEncoded, 0, out, 0, 32)
            System.arraycopy(bigIntToLe32(sSig), 0, out, 32, 32)
            out
        } finally {
            prefix.fill(0)
        }
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val aPoint = decodePoint(publicKey) ?: return false
        if (pointEquals(scalarMult(aPoint, BigInteger.valueOf(8)), IDENTITY)) return false
        val rBytes = signature.copyOfRange(0, 32)
        val rPoint = decodePoint(rBytes) ?: return false
        val sScalar = leBytesToBigInt(signature.copyOfRange(32, 64))
        if (sScalar < BigInteger.ZERO || sScalar >= L) return false
        val k = leBytesToBigInt(sha512(rBytes, publicKey, message)).mod(L)
        val lhs = scalarMult(BASE, sScalar)
        val rhs = pointAdd(rPoint, scalarMult(aPoint, k))
        return pointEquals(lhs, rhs)
    }

    private fun expandSeed(seed: ByteArray): Pair<BigInteger, ByteArray> {
        val h = sha512(seed)
        return try {
            val clamped = h.copyOfRange(0, 32)
            clamped[0] = (clamped[0].toInt() and 248).toByte()
            clamped[31] = (clamped[31].toInt() and 127).toByte()
            clamped[31] = (clamped[31].toInt() or 64).toByte()
            val s = leBytesToBigInt(clamped)
            clamped.fill(0)
            val prefix = h.copyOfRange(32, 64)
            s to prefix
        } finally {
            h.fill(0)
        }
    }

    private fun sha512(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        for (p in parts) md.update(p)
        return md.digest()
    }

    private fun xRecover(y: BigInteger): BigInteger? {
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val vInv = runCatching { v.modInverse(P) }.getOrNull() ?: return null
        val xx = u.multiply(vInv).mod(P)
        var x = xx.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).subtract(xx).mod(P) != BigInteger.ZERO) {
            x = x.multiply(I).mod(P)
            if (x.multiply(x).subtract(xx).mod(P) != BigInteger.ZERO) return null
        }
        return x
    }

    private fun decodePoint(bytes: ByteArray): Point? {
        if (bytes.size != 32) return null
        val signBit = (bytes[31].toInt() ushr 7) and 1
        val yBytes = bytes.copyOf()
        yBytes[31] = (yBytes[31].toInt() and 0x7F).toByte()
        val y = leBytesToBigInt(yBytes)
        if (y >= P) return null
        var x = xRecover(y) ?: return null
        if (x == BigInteger.ZERO && signBit == 1) return null
        val xParity = if (x.testBit(0)) 1 else 0
        if (xParity != signBit) x = P.subtract(x)
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun encodePoint(point: Point): ByteArray {
        val zInv = point.z.modInverse(P)
        val x = point.x.multiply(zInv).mod(P)
        val y = point.y.multiply(zInv).mod(P)
        val out = bigIntToLe32(y)
        if (x.testBit(0)) {
            out[31] = (out[31].toInt() or 0x80).toByte()
        }
        return out
    }

    private fun pointAdd(p1: Point, p2: Point): Point {
        val a = p1.y.subtract(p1.x).multiply(p2.y.subtract(p2.x)).mod(P)
        val b = p1.y.add(p1.x).multiply(p2.y.add(p2.x)).mod(P)
        val c = p1.t.multiply(D2).mod(P).multiply(p2.t).mod(P)
        val d = p1.z.multiply(TWO).multiply(p2.z).mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        return Point(
            x = e.multiply(f).mod(P),
            y = g.multiply(h).mod(P),
            z = f.multiply(g).mod(P),
            t = e.multiply(h).mod(P)
        )
    }

    private fun scalarMult(point: Point, scalar: BigInteger): Point {
        var result = IDENTITY
        var current = point
        val bits = scalar.bitLength()
        for (i in 0 until bits) {
            if (scalar.testBit(i)) {
                result = pointAdd(result, current)
            }
            current = pointAdd(current, current)
        }
        return result
    }

    private fun pointEquals(p1: Point, p2: Point): Boolean {
        val xEq = p1.x.multiply(p2.z).subtract(p2.x.multiply(p1.z)).mod(P) == BigInteger.ZERO
        val yEq = p1.y.multiply(p2.z).subtract(p2.y.multiply(p1.z)).mod(P) == BigInteger.ZERO
        return xEq && yEq
    }

    private fun leBytesToBigInt(bytes: ByteArray): BigInteger {
        val be = ByteArray(bytes.size) { i -> bytes[bytes.size - 1 - i] }
        return BigInteger(1, be)
    }

    private fun bigIntToLe32(value: BigInteger): ByteArray {
        val be = value.toByteArray()
        val out = ByteArray(32)
        val count = minOf(32, be.size)
        for (i in 0 until count) {
            out[i] = be[be.size - 1 - i]
        }
        return out
    }
}

