package io.gatta.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppProcessPolicyTest {
    @Test
    fun `仅主进程初始化完整 Runtime 依赖`() {
        assertTrue(AppProcessPolicy.shouldInitializeFullRuntime("io.gatta.core", "io.gatta.core"))
        assertFalse(AppProcessPolicy.shouldInitializeFullRuntime("io.gatta.core:voice", "io.gatta.core"))
        assertFalse(AppProcessPolicy.shouldInitializeFullRuntime("io.gatta.core:voice_session", "io.gatta.core"))
    }
}
