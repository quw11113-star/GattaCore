package io.gatta.core.core

import java.util.concurrent.ConcurrentHashMap

data class CapabilityDescriptor(
    val id: String,
    val version: String,
    val source: String,
    val permissions: Set<CorePermission> = emptySet(),
    val inputJsonSchema: String = "{}",
)

class CapabilityRegistry {
    private val values = ConcurrentHashMap<String, CapabilityDescriptor>()

    /** Duplicate IDs are rejected; an extension cannot replace an existing provider. */
    fun register(capability: CapabilityDescriptor): Boolean {
        require(ID_PATTERN.matches(capability.id)) { "Invalid capability id" }
        require(capability.version.length in 1..64) { "Invalid capability version" }
        require(capability.source.length in 1..128) { "Invalid capability source" }
        require(capability.inputJsonSchema.length <= MAX_SCHEMA_CHARS) { "JSON schema too large" }
        return values.putIfAbsent(capability.id, capability) == null
    }

    fun unregister(id: String): CapabilityDescriptor? = values.remove(id)
    fun get(id: String): CapabilityDescriptor? = values[id]
    fun all(): List<CapabilityDescriptor> = values.values.sortedBy { it.id }
    fun clear() = values.clear()

    private companion object {
        val ID_PATTERN = Regex("[a-z][a-z0-9_.-]{0,127}")
        const val MAX_SCHEMA_CHARS = 64 * 1024
    }
}
