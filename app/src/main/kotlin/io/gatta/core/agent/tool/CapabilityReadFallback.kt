package io.gatta.core.agent.tool

/** Only for reads that already have an authorized, built-in Shell equivalent. */
internal inline fun <T : Any> readWithCapabilityFallback(
    standard: () -> T?,
    shell: () -> T?,
): T? {
    val value = try {
        standard()
    } catch (_: SecurityException) {
        // The caller supplies an independently authorized Android Shell reader, if any.
        null
    }
    return value ?: shell()
}
