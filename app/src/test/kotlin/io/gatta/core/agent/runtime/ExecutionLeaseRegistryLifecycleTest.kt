package io.gatta.core.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionLeaseRegistryLifecycleTest {
    @Test
    fun serviceRecreationDetachesOwnerWithoutCancellingTask() {
        val registry = ExecutionLeaseRegistry()
        var stopped = 0
        assertTrue(registry.acquire("run:1") { stopped++ })
        registry.attachOwner(7L)

        assertTrue(registry.detachOwner(7L))
        assertEquals(1, registry.count())
        assertEquals(0, stopped)

        registry.attachOwner(8L)
        registry.drain().forEach { it() }
        assertEquals(0, registry.count())
        assertEquals(1, stopped)
    }
}