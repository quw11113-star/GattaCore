package io.gatta.core.agent.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.provider.Settings
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

internal object SystemSpeechRecognizer {
    internal data class Source(val component: ComponentName?, val onDevice: Boolean = component == null) {
        val label: String get() = if (onDevice) "android_on_device" else component?.flattenToShortString().orEmpty()
    }

    internal data class Selection(val recognizer: SpeechRecognizer, val source: Source)

    fun create(context: Context): SpeechRecognizer? = select(context)?.recognizer

    fun select(context: Context, onDeviceOnly: Boolean = false): Selection? {
        val appContext = context.applicationContext
        if (onDeviceOnly) {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
                !SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
            ) return null
            return Selection(SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext), Source(null, onDevice = true))
        }
        resolveExternalService(appContext)?.let { component ->
            return Selection(SpeechRecognizer.createSpeechRecognizer(appContext, component), Source(component, onDevice = false))
        }
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        ) {
            Selection(SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext), Source(null, onDevice = true))
        } else null
    }

    fun create(context: Context, source: Source): SpeechRecognizer =
        if (source.onDevice) {
            check(android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context.applicationContext)) {
                "On-device speech recognition is unavailable"
            }
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context.applicationContext)
        } else {
            val component = requireNotNull(source.component)
            SpeechRecognizer.createSpeechRecognizer(context.applicationContext, component)
        }

    internal fun resolveExternalService(context: Context): ComponentName? {
        val configured = Settings.Secure.getString(
            context.contentResolver,
            VOICE_RECOGNITION_SERVICE,
        )?.let(ComponentName::unflattenFromString)
        val services = context.packageManager.queryIntentServices(
            Intent(RecognitionService.SERVICE_INTERFACE),
            PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
        )
        return selectExternalService(services, context.packageName, configured)
    }

    internal fun selectExternalService(
        services: List<ResolveInfo>,
        ownPackage: String,
        configured: ComponentName?,
    ): ComponentName? = services
            .asSequence()
            .mapNotNull { it.serviceInfo }
            .filter {
                it.packageName != ownPackage && it.exported && it.enabled &&
                    it.applicationInfo?.enabled != false
            }
            .filter {
                val component = ComponentName(it.packageName, it.name)
                component == configured ||
                    it.permission == "android.permission.BIND_SPEECH_RECOGNITION_SERVICE"
            }
            .sortedWith(
                compareByDescending<android.content.pm.ServiceInfo> {
                    ComponentName(it.packageName, it.name) == configured
                }.thenByDescending {
                    (it.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0
                },
            )
            .map { ComponentName(it.packageName, it.name) }
            .firstOrNull()

    private const val VOICE_RECOGNITION_SERVICE = "voice_recognition_service"
}
