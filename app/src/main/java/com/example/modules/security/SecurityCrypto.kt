package com.example.modules.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class KeystoreCryptoManager {
    private val keyAlias = "devos_master_aes_key_v1"
    private val androidKeyStore = "AndroidKeyStore"
    private val transformation = "AES/GCM/NoPadding"

    private val fallbackKey: SecretKey by lazy {
        // Used only if AndroidKeyStore is absent (e.g., plain JVM unit test environment)
        val seed = ByteArray(32).apply { SecureRandom().nextBytes(this) }
        SecretKeySpec(seed, "AES")
    }

    private fun getOrCreateSecretKey(): Pair<SecretKey, Boolean> {
        return try {
            val ks = KeyStore.getInstance(androidKeyStore)
            ks.load(null)
            val existing = ks.getKey(keyAlias, null) as? SecretKey
            if (existing != null) {
                existing to true
            } else {
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, androidKeyStore)
                val spec = KeyGenParameterSpec.Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                generator.init(spec)
                generator.generateKey() to true
            }
        } catch (_: Throwable) {
            fallbackKey to false
        }
    }

    fun encrypt(plaintext: String): String {
        if (plaintext.isBlank()) return ""
        val (key, isHardwareBacked) = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val dataB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        val prefix = if (isHardwareBacked) "ks1" else "mem1"
        return "$prefix:$ivB64:$dataB64"
    }

    fun decrypt(ciphertext: String): String {
        if (ciphertext.isBlank()) return ""
        val parts = ciphertext.split(":")
        if (parts.size != 3) return ""
        val (prefix, ivB64, dataB64) = parts
        val (key, isHardwareBacked) = getOrCreateSecretKey()
        if (prefix == "ks1" && !isHardwareBacked) return ""
        return try {
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val data = Base64.decode(dataB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            ""
        }
    }

    fun maskKey(rawKey: String): String {
        if (rawKey.length <= 8) return "••••••••"
        return "${rawKey.take(4)}••••${rawKey.takeLast(4)}"
    }
}

object PinLockManager {
    private const val ITERATIONS = 12_000
    private const val KEY_LENGTH_BITS = 256

    fun hashPin(pin: String): String {
        val salt = ByteArray(16).apply { SecureRandom().nextBytes(this) }
        val derived = pbkdf2(pin.toCharArray(), salt)
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hashB64 = Base64.encodeToString(derived, Base64.NO_WRAP)
        return "$saltB64:$hashB64"
    }

    fun verifyPin(pin: String, storedHash: String): Boolean {
        val parts = storedHash.split(":")
        if (parts.size != 2) return false
        return try {
            val salt = Base64.decode(parts[0], Base64.NO_WRAP)
            val expected = Base64.decode(parts[1], Base64.NO_WRAP)
            val actual = pbkdf2(pin.toCharArray(), salt)
            constantTimeEquals(expected, actual)
        } catch (_: Throwable) {
            false
        }
    }

    private fun pbkdf2(chars: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(chars, salt, ITERATIONS, KEY_LENGTH_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}
