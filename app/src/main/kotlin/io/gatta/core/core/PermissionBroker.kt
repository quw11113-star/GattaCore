package io.gatta.core.core

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable

@Serializable
enum class CorePermission {
    NETWORK,
    FILE_READ,
    FILE_WRITE,
    NOTIFICATIONS,
    ACCESSIBILITY,
    ROOT_HELPER,
    SENSITIVE_ANDROID,
}

data class PermissionRequest(
    val extensionId: String,
    val capabilityId: String,
    val permissions: Set<CorePermission>,
)

class PermissionBroker(context: Context) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )
    private val grants = ConcurrentHashMap<String, Set<CorePermission>>()

    init {
        prefs.all.forEach { (key, value) ->
            if (key.startsWith(GRANT_PREFIX) && value is Set<*>) {
                grants[key.removePrefix(GRANT_PREFIX)] = value.filterIsInstance<String>()
                    .mapNotNull { runCatching { CorePermission.valueOf(it) }.getOrNull() }
                    .toSet()
            }
        }
    }

    /** Records a request only. It never grants Android or Gatta Core permission. */
    @Synchronized
    fun request(request: PermissionRequest): Boolean {
        if (!valid(request)) return false
        audit("request", request, granted = false)
        return true
    }

    /** Control-plane entry point; callers must obtain explicit user approval before invoking it. */
    @Synchronized
    fun grant(request: PermissionRequest): Boolean {
        if (!valid(request)) return false
        val key = key(request.extensionId, request.capabilityId)
        val immutableGrant = request.permissions.toSet()
        if (!prefs.edit().putStringSet(GRANT_PREFIX + key, immutableGrant.map { it.name }.toSet()).commit()) {
            audit("grant_write_failed", request, granted = false)
            return false
        }
        grants[key] = immutableGrant
        audit("grant", request, granted = true)
        return true
    }

    fun check(extensionId: String, capabilityId: String, permission: CorePermission): Boolean =
        grants[key(extensionId, capabilityId)]?.contains(permission) == true

    @Synchronized
    fun revoke(extensionId: String, capabilityId: String): Boolean {
        val key = key(extensionId, capabilityId)
        val old = grants.remove(key).orEmpty()
        val persisted = prefs.edit().remove(GRANT_PREFIX + key).commit()
        audit(
            action = "revoke",
            request = PermissionRequest(extensionId, capabilityId, old),
            granted = false,
        )
        return persisted
    }

    private fun valid(request: PermissionRequest): Boolean =
        ID_PATTERN.matches(request.extensionId) &&
            ID_PATTERN.matches(request.capabilityId) &&
            request.permissions.isNotEmpty() &&
            request.permissions.size <= CorePermission.values().size

    private fun key(extensionId: String, capabilityId: String) = "$extensionId:$capabilityId"

    private fun audit(action: String, request: PermissionRequest, granted: Boolean) {
        prefs.edit()
            .putLong(AUDIT_TIME, System.currentTimeMillis())
            .putString(AUDIT_ACTION, action)
            .putString(AUDIT_EXTENSION, request.extensionId.take(128))
            .putString(AUDIT_CAPABILITY, request.capabilityId.take(128))
            .putString(AUDIT_PERMISSIONS, request.permissions.map { it.name }.sorted().joinToString(","))
            .putBoolean(AUDIT_GRANTED, granted)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "gatta_core_permissions"
        const val GRANT_PREFIX = "grant:"
        const val AUDIT_TIME = "audit:last_time"
        const val AUDIT_ACTION = "audit:last_action"
        const val AUDIT_EXTENSION = "audit:last_extension"
        const val AUDIT_CAPABILITY = "audit:last_capability"
        const val AUDIT_PERMISSIONS = "audit:last_permissions"
        const val AUDIT_GRANTED = "audit:last_granted"
        val ID_PATTERN = Regex("[a-z][a-z0-9_.-]{0,127}")
    }
}
