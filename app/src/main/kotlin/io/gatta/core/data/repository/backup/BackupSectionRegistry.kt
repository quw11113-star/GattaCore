package io.gatta.core.data.repository.backup

import java.util.concurrent.ConcurrentHashMap

internal class BackupSectionRegistry {
    private val providers = ConcurrentHashMap<String, BackupSectionProvider>()

    fun register(provider: BackupSectionProvider): Boolean {
        require(ID_PATTERN.matches(provider.id)) { "Invalid backup section id" }
        require(provider.schemaVersion > 0) { "Invalid backup section schema" }
        require(provider.dependencies.none { it == provider.id }) { "Backup section depends on itself" }
        return providers.putIfAbsent(provider.id, provider) == null
    }

    fun unregister(id: String): BackupSectionProvider? = providers.remove(id)
    fun get(id: String): BackupSectionProvider? = providers[id]

    fun ordered(selected: Set<String>? = null): List<BackupSectionProvider> {
        val snapshot = providers.toSortedMap().filterKeys { selected == null || it in selected }
        val result = mutableListOf<BackupSectionProvider>()
        val permanent = mutableSetOf<String>()
        val temporary = mutableSetOf<String>()
        fun visit(id: String) {
            if (id in permanent) return
            require(temporary.add(id)) { "Backup section dependency cycle at $id" }
            val provider = snapshot[id] ?: error("Missing backup section dependency: $id")
            provider.dependencies.sorted().forEach { dependency ->
                require(dependency in snapshot) { "Missing backup section dependency: $dependency" }
                visit(dependency)
            }
            temporary.remove(id)
            permanent += id
            result += provider
        }
        snapshot.keys.forEach(::visit)
        return result
    }

    private companion object { val ID_PATTERN = Regex("[a-z][a-z0-9_.-]{0,127}") }
}

/** Untrusted extensions may propose metadata/data, but cannot install import executors. */
internal data class BackupSectionProposal(
    val extensionId: String,
    val sectionId: String,
    val schemaVersion: Int,
    val metadataOnly: Boolean = true,
)

internal class ControlledBackupSectionRegistration(private val registry: BackupSectionRegistry) {
    fun registerTrusted(provider: BackupSectionProvider): Boolean = registry.register(provider)
    fun proposeUntrusted(proposal: BackupSectionProposal): Boolean =
        proposal.metadataOnly && proposal.extensionId.isNotBlank() && proposal.sectionId.isNotBlank()
}
