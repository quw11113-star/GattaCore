package io.gatta.core.data.repository

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.model.AsrProvider
import io.gatta.core.data.model.SpeechCredentials
import io.gatta.core.data.model.SpeechSettings
import io.gatta.core.data.model.TtsProvider
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal object SpeechSettingsRepository {
    private const val PREFS_NAME = "gatta_speech_secrets"
    private const val PREF_CREDENTIALS = "credentials"
    private const val KEYSTORE_ALIAS = "gatta_speech_credentials_v1"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun settingsFlow(): Flow<SpeechSettings> = SettingsDataStore.speechSettingsFlow()
    suspend fun settings(): SpeechSettings = SettingsDataStore.speechSettings()
    suspend fun save(settings: SpeechSettings) = SettingsDataStore.setSpeechSettings(settings)

    suspend fun credentials(context: Context): SpeechCredentials = withContext(Dispatchers.IO) {
        val encoded = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PREF_CREDENTIALS, null) ?: return@withContext SpeechCredentials()
        try {
            val bytes = Base64.getDecoder().decode(encoded)
            require(bytes.size > GCM_IV_BYTES)
            // Do not generate a new Keystore key while reading old ciphertext. A replacement
            // key can never decrypt it and would hide the actual lost/invalidated-key state.
            val key = secretKey(createIfMissing = false) ?: throw SpeechCredentialsUnavailable()
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, bytes, 0, GCM_IV_BYTES))
            json.decodeFromString<SpeechCredentials>(
                cipher.doFinal(bytes, GCM_IV_BYTES, bytes.size - GCM_IV_BYTES).toString(Charsets.UTF_8),
            )
        } catch (error: SpeechCredentialsUnavailable) {
            throw error
        } catch (error: Exception) {
            // Keep a cause for internal diagnostics, but never include ciphertext or credential text.
            throw SpeechCredentialsUnavailable(error)
        }
    }

    /** User-initiated save is the recovery boundary for an invalidated Android Keystore key.
     * The old ciphertext remains untouched until replacement encryption and prefs commit succeed. */
    suspend fun saveCredentials(context: Context, credentials: SpeechCredentials) = withContext(Dispatchers.IO) {
        val plain = json.encodeToString(credentials).toByteArray(Charsets.UTF_8)
        val encrypted = try {
            encryptWithCurrentKey(plain)
        } catch (error: GeneralSecurityException) {
            if (!isKeystoreKeyFailure(error)) throw error
            encryptWithCurrentKey(plain, forceNewKey = true)
        }
        check(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(PREF_CREDENTIALS, Base64.getEncoder().encodeToString(encrypted)).commit()) {
            "语音凭据保存失败"
        }
    }

    private fun encryptWithCurrentKey(plain: ByteArray, forceNewKey: Boolean = false): ByteArray {
        val key = if (forceNewKey) replaceSecretKey() else secretKey(createIfMissing = true)!!
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.iv + cipher.doFinal(plain)
    }

    @Synchronized
    private fun secretKey(createIfMissing: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        if (!createIfMissing) return null
        return generateSecretKey()
    }

    @Synchronized
    private fun replaceSecretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(KEYSTORE_ALIAS)) store.deleteEntry(KEYSTORE_ALIAS)
        return generateSecretKey()
    }

    private fun generateSecretKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }

    private fun isKeystoreKeyFailure(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any {
            it is InvalidKeyException || it is UnrecoverableKeyException
        }

    internal fun asrRequiresCredentials(provider: AsrProvider): Boolean = when (provider) {
        AsrProvider.SYSTEM, AsrProvider.SYSTEM_ON_DEVICE, AsrProvider.LOCAL_SENSEVOICE -> false
        else -> true
    }

    internal fun ttsRequiresCredentials(provider: TtsProvider): Boolean = when (provider) {
        TtsProvider.NONE, TtsProvider.SYSTEM, TtsProvider.SOVITS -> false
        else -> true
    }

}

internal class SpeechCredentialsUnavailable(cause: Throwable? = null) :
    Exception("语音凭据无法解密，请重新填写并保存", cause)
