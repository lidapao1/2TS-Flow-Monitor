package com.iosflow.monitor.network

import android.annotation.SuppressLint
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Shared cryptographic primitives across China Mobile, China Unicom, and China Telecom protocols.
 * Centralizes MD5, AES-CBC, AES-ECB, 3DES-CBC, RSA-PKCS1, and CSPRNG helpers to eliminate duplication.
 */
internal object CarrierCrypto {

    private val secureRandom = SecureRandom()

    fun md5Hex(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun aesCbcEncryptB64(plainText: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "AES"),
            IvParameterSpec(iv.toByteArray(StandardCharsets.UTF_8))
        )
        return Base64.getEncoder().encodeToString(cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8)))
    }

    fun aesCbcDecryptB64(cipherB64: String, key: String, iv: String): String? {
        return runCatching {
            val cleaned = cipherB64.replace(Regex("[^A-Za-z0-9+/=]"), "")
            if (cleaned.isEmpty()) return null
            val bytes = Base64.getMimeDecoder().decode(cleaned)
            aesCbcDecryptBytes(bytes, key.toByteArray(StandardCharsets.UTF_8), iv.toByteArray(StandardCharsets.UTF_8))
        }.getOrNull()
    }

    fun aesCbcDecryptBytes(cipherBytes: ByteArray, keyBytes: ByteArray, ivBytes: ByteArray): String? {
        return runCatching {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                IvParameterSpec(ivBytes)
            )
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    /**
     * Required verbatim by China Telecom's official e.dlife.cn / App authentication protocol.
     */
    @SuppressLint("GetInstance")
    fun aesEcbEncryptB64(plainText: String, keyBytes: ByteArray): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"))
        return Base64.getEncoder().encodeToString(cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8)))
    }

    fun desedeCbcEncryptB64(plainBytes: ByteArray, keyBytes: ByteArray, ivBytes: ByteArray): String {
        val cipher = Cipher.getInstance("DESede/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(keyBytes, "DESede"),
            IvParameterSpec(ivBytes)
        )
        return Base64.getEncoder().encodeToString(cipher.doFinal(plainBytes))
    }

    fun rsaEncryptX509B64(plainText: String, publicKeyBase64: String): String {
        val keyBytes = Base64.getDecoder().decode(publicKeyBase64)
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        return Base64.getEncoder().encodeToString(cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8)))
    }

    fun rsaEncryptModulusB64(plainBytes: ByteArray, modulusDecimal: String, exponent: Long): String {
        val pubSpec = RSAPublicKeySpec(BigInteger(modulusDecimal), BigInteger.valueOf(exponent))
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(pubSpec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        return Base64.getEncoder().encodeToString(cipher.doFinal(plainBytes))
    }

    fun randomDigits(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(('0'.code + secureRandom.nextInt(10)).toChar())
        }
        return sb.toString()
    }
}
