package com.xiaofu.daily.sync

import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 局域网配对与传输加密原语（纯 JDK，零第三方依赖）：
 * - 首次配对：ECDH (secp256r1 / P-256) + 6 位 SAS 核对码 + HKDF-SHA256 + HMAC 双向确认
 * - 后续同步：HMAC-SHA256 双向挑战认证 + 会话密钥派生 + AES-256-GCM 帧加密（定向递增 nonce 防重放）
 */
object SyncCrypto {

    private val random = SecureRandom()
    private const val GCM_TAG_BITS = 128
    private const val GCM_NONCE_BYTES = 12
    private const val KEY_BYTES = 32

    fun randomNonce(bytes: Int = 16): ByteArray = ByteArray(bytes).also { random.nextBytes(it) }

    fun toBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun fromBase64(b64: String): ByteArray = Base64.getDecoder().decode(b64)

    fun generateEcKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"), random)
            generateKeyPair()
        }

    fun encodePublicKey(key: PublicKey): String = toBase64(key.encoded)

    fun decodePublicKey(b64: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(fromBase64(b64)))

    fun ecdhSharedSecret(privateKey: PrivateKey, peerPublicKey: PublicKey): ByteArray =
        KeyAgreement.getInstance("ECDH").run {
            init(privateKey)
            doPhase(peerPublicKey, true)
            generateSecret()
        }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** RFC 5869 HKDF-SHA256 */
    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int = KEY_BYTES,
    ): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val okm = ByteArray(length)
        var prev = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
            mac.update(prev)
            mac.update(info)
            mac.update(counter.toByte())
            prev = mac.doFinal()
            val take = minOf(prev.size, length - offset)
            System.arraycopy(prev, 0, okm, offset, take)
            offset += take
            counter++
        }
        return okm
    }

    /** 派生 6 位数字配对核对码（绑定发起方 A / 响应方 B 公钥与随机数） */
    fun deriveSasCode(
        initiatorPub: ByteArray,
        responderPub: ByteArray,
        initiatorNonce: ByteArray,
        responderNonce: ByteArray,
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("XFS1-SAS".toByteArray(Charsets.UTF_8))
        md.update(initiatorPub)
        md.update(responderPub)
        md.update(initiatorNonce)
        md.update(responderNonce)
        val digest = md.digest()
        val num = ByteBuffer.wrap(digest, 0, 4).int.toLong() and 0x7FFF_FFFFL
        return (num % 1_000_000L).toString().padStart(6, '0')
    }

    /** 从 ECDH 共享秘密派生长期配对密钥（持久化在 sync_peers） */
    fun derivePairingKey(
        ecdhSecret: ByteArray,
        initiatorNonce: ByteArray,
        responderNonce: ByteArray,
    ): ByteArray = hkdfSha256(
        ikm = ecdhSecret,
        salt = initiatorNonce + responderNonce,
        info = "XFS1-KEY-v1".toByteArray(Charsets.UTF_8),
        length = KEY_BYTES,
    )

    /** 每次连接由长期密钥 + 双方新随机数派生独立会话密钥 */
    fun deriveSessionKey(
        pairingKey: ByteArray,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
    ): ByteArray = hkdfSha256(
        ikm = pairingKey,
        salt = clientNonce + serverNonce,
        info = "XFS1-SESS-v1".toByteArray(Charsets.UTF_8),
        length = KEY_BYTES,
    )

    fun macProof(key: ByteArray, label: String): String =
        toBase64(hmacSha256(key, label.toByteArray(Charsets.UTF_8)))

    fun verifyMacProof(key: ByteArray, label: String, proofB64: String): Boolean = runCatching {
        val expected = hmacSha256(key, label.toByteArray(Charsets.UTF_8))
        val actual = fromBase64(proofB64)
        constantTimeEquals(expected, actual)
    }.getOrDefault(false)

    /**
     * AES-256-GCM 双向会话帧加密器。
     * 客户端发送方向前缀 0x01，服务端发送方向前缀 0x02；每次加/解密递增 64 位计数，
     * 保证 nonce 永不复用且自动拒绝乱序/重放帧。
     */
    class FrameCipher(sessionKey: ByteArray, isClient: Boolean) {
        private val keySpec = SecretKeySpec(sessionKey, "AES")
        private val txDir: Byte = if (isClient) 0x01 else 0x02
        private val rxDir: Byte = if (isClient) 0x02 else 0x01
        private var txSeq = 0L
        private var rxSeq = 0L

        fun encrypt(plaintext: ByteArray): ByteArray {
            val seq = txSeq++
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce(txDir, seq)))
            return cipher.doFinal(plaintext)
        }

        fun decrypt(ciphertext: ByteArray): ByteArray {
            val seq = rxSeq++
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce(rxDir, seq)))
            return cipher.doFinal(ciphertext)
        }

        private fun nonce(dir: Byte, seq: Long): ByteArray = ByteBuffer.allocate(GCM_NONCE_BYTES).run {
            put(dir)
            put(0)
            put(0)
            put(0)
            putLong(seq)
            array()
        }
    }
}
