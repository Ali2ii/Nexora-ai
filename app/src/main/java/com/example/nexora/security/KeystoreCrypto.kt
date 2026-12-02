package com.example.nexora.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.nexora.data.db.ApiKeyEntity
import com.example.nexora.data.repo.NexoraRepository
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object KeystoreCrypto {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "nexora_local_api_master_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    @Volatile
    private var jvmFallbackKey: SecretKey? = null

    private fun getOrCreateKey(): SecretKey {
        val androidKey = runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return@runCatching existing

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        }.getOrNull()

        if (androidKey != null) return androidKey

        // Fallback strictly for headless JVM/Robolectric unit tests where AndroidKeyStore is absent
        return jvmFallbackKey ?: synchronized(this) {
            jvmFallbackKey ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
                jvmFallbackKey = it
            }
        }
    }

    fun encryptToBase64(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun decryptFromBase64(encoded: String): String? = runCatching {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        if (combined.size < 14) return null
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }.getOrNull()

    fun sha256Hex(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}

data class CreatedApiKey(
    val entity: ApiKeyEntity,
    val plaintextKey: String
)

class ApiKeyManager(private val repository: NexoraRepository) {
    private val secureRandom = SecureRandom()

    suspend fun createApiKey(label: String): CreatedApiKey {
        val randomBytes = ByteArray(24)
        secureRandom.nextBytes(randomBytes)
        val tokenBody = randomBytes.joinToString("") { "%02x".format(it) }
        val plaintext = "nxr_$tokenBody"
        val prefix = "${plaintext.take(10)}...${plaintext.takeLast(4)}"
        val hash = KeystoreCrypto.sha256Hex(plaintext)
        val encrypted = KeystoreCrypto.encryptToBase64(plaintext)

        val entity = ApiKeyEntity(
            id = UUID.randomUUID().toString(),
            label = label.trim().ifBlank { "Linux Workstation" },
            keyPrefix = prefix,
            keyHashSha256 = hash,
            encryptedSecretB64 = encrypted,
            isActive = true
        )
        repository.insertApiKey(entity)
        repository.log("INFO", "SERVER", "Created API key '${entity.label}' (${entity.keyPrefix})")
        return CreatedApiKey(entity = entity, plaintextKey = plaintext)
    }

    suspend fun verifyBearerToken(rawToken: String?): ApiKeyEntity? {
        if (rawToken.isNullOrBlank()) return null
        val candidateHash = KeystoreCrypto.sha256Hex(rawToken.trim())
        val activeKeys = repository.getActiveApiKeys()
        val matched = activeKeys.firstOrNull { KeystoreCrypto.constantTimeEquals(it.keyHashSha256, candidateHash) }
        if (matched != null) {
            repository.markApiKeyUsed(matched.id)
        }
        return matched
    }

    fun revealKeySecret(entity: ApiKeyEntity): String? =
        KeystoreCrypto.decryptFromBase64(entity.encryptedSecretB64)
}
