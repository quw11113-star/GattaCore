package io.gatta.core.data.repository

import android.app.Application
import android.content.Context
import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.model.AsrProvider
import io.gatta.core.data.model.SpeechSettings
import io.gatta.core.data.model.TtsProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpeechSettingsRepositoryTest {
    @Test fun speechSettingsRoundTripWithoutOverwritingModelOrAppearance() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        SettingsDataStore.init(context)
        val before = SettingsDataStore.settings()
        val speech = SpeechSettings(asr = AsrProvider.QWEN_FLASH, tts = TtsProvider.DOUBAO,
            autoSpeak = true, recognitionEnabled = false)
        SpeechSettingsRepository.save(speech)
        assertEquals(speech, SpeechSettingsRepository.settings())
        SettingsDataStore.updateSettings { it.copy(memoryEnabled = !before.memoryEnabled) }
        assertEquals(speech, SpeechSettingsRepository.settings())
        assertEquals(before.appearance, SettingsDataStore.settings().appearance)
        assertEquals(before.selectedProviderId, SettingsDataStore.settings().selectedProviderId)
    }

    @Test fun providersWithoutRemoteSecretsDoNotReadEncryptedCredentialStore() {
        assertFalse(SpeechSettingsRepository.asrRequiresCredentials(AsrProvider.SYSTEM))
        assertFalse(SpeechSettingsRepository.asrRequiresCredentials(AsrProvider.SYSTEM_ON_DEVICE))
        assertFalse(SpeechSettingsRepository.asrRequiresCredentials(AsrProvider.LOCAL_SENSEVOICE))
        assertTrue(SpeechSettingsRepository.asrRequiresCredentials(AsrProvider.QWEN_FLASH))
        assertTrue(SpeechSettingsRepository.asrRequiresCredentials(AsrProvider.DOUBAO))

        assertFalse(SpeechSettingsRepository.ttsRequiresCredentials(TtsProvider.NONE))
        assertFalse(SpeechSettingsRepository.ttsRequiresCredentials(TtsProvider.SYSTEM))
        assertFalse(SpeechSettingsRepository.ttsRequiresCredentials(TtsProvider.SOVITS))
        assertTrue(SpeechSettingsRepository.ttsRequiresCredentials(TtsProvider.QWEN))
        assertTrue(SpeechSettingsRepository.ttsRequiresCredentials(TtsProvider.GEMINI))
    }

    @Test fun unreadableCredentialsRequireReconfiguration() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("gatta_speech_secrets", Context.MODE_PRIVATE)
        prefs.edit().putString("credentials", "invalid ciphertext").commit()
        try {
            SpeechSettingsRepository.credentials(context)
            fail("Invalid ciphertext must not become empty credentials")
        } catch (expected: SpeechCredentialsUnavailable) {
            assertFalse(expected.toString().contains("invalid ciphertext"))
        }
    }
}
