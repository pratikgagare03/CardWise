package `in`.pratik.smartexpenses.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

data class EmailSyncSession(val endpoint: String, val token: String)

@Singleton
class EmailSyncSessionStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun read(): EmailSyncSession? {
        val endpoint = preferences.getString(KEY_ENDPOINT, null)
        val encoded = preferences.getString(KEY_TOKEN, null)
        if (endpoint == null && encoded == null) return null
        if (endpoint.isNullOrBlank() || encoded.isNullOrBlank()) {
            clear()
            return null
        }
        return try {
            val packed = Base64.decode(encoded, Base64.NO_WRAP)
            require(packed.size > IV_BYTES + TAG_BYTES) { "Saved Gmail authorization is invalid." }
            val iv = packed.copyOfRange(0, IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
            val token = String(cipher.doFinal(packed.copyOfRange(IV_BYTES, packed.size)), Charsets.UTF_8)
            require(token.isNotBlank()) { "Saved Gmail authorization is empty." }
            EmailSyncSession(endpoint, token)
        } catch (error: Exception) {
            clear()
            throw IllegalStateException("Saved Gmail authorization is unavailable. Sign in again.", error)
        }
    }

    fun save(endpoint: String, token: String) {
        require(endpoint.isNotBlank() && token.isNotBlank())
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val packed = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val stored = Base64.encodeToString(packed, Base64.NO_WRAP)
        check(preferences.edit()
            .putString(KEY_ENDPOINT, endpoint)
            .putString(KEY_TOKEN, stored)
            .commit()
        ) { "Could not save Gmail authorization on this device." }
    }

    fun clear() {
        check(preferences.edit().remove(KEY_ENDPOINT).remove(KEY_TOKEN).commit()) {
            "Could not clear Gmail authorization from this device."
        }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val PREFERENCES = "gmail_sync_session"
        const val KEY_ENDPOINT = "endpoint"
        const val KEY_TOKEN = "encrypted_session"
        const val KEY_ALIAS = "gmail_sync_session_key"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        const val TAG_BITS = 128
    }
}
