package io.gatta.core.core

import kotlinx.serialization.Serializable

@Serializable
data class ExtensionManifest(
    val id: String,
    val version: String,
    val entry: String? = null,
    val runtime: String = "declarative",
    val contributes: List<String> = emptyList(),
    val permissions: Set<CorePermission> = emptySet(),
    val minCoreApi: Int = 1,
)

/** Metadata only; this is never an executable extension instance. */
data class ExtensionDescriptor(
    val manifest: ExtensionManifest,
    val directory: String,
    val hasSkillMarkdown: Boolean,
    val trusted: Boolean,
)
