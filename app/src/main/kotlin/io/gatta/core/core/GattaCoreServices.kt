package io.gatta.core.core

/** Process-wide Gatta Core primitives shared by the runtime and first-party features. */
internal object GattaCoreServices {
    val random: RandomProvider by lazy {
        RandomProvider { message -> AndroidAgentLogger.debug { "Gatta Core random: $message" } }
    }
}