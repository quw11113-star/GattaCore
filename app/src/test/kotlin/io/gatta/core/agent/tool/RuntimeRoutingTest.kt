package io.gatta.core.agent.tool

import io.gatta.core.agent.privilege.PrivilegeTier
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeRoutingTest {
    @Test fun falseStandardResultDoesNotInvokeShell() {
        assertEquals(false, readWithCapabilityFallback({ false }, { error("unexpected Shell call") }))
    }

    @Test fun missingStandardResultUsesShellOnce() {
        var calls = 0
        assertEquals(true, readWithCapabilityFallback({ null }, { calls++; true }))
        assertEquals(1, calls)
    }

    @Test fun shellOnlyAndRootOnlyTargetsKeepTheirMinimumTiers() {
        fun tier(target: String) = AgentToolRequirements.effectiveRequiredTier(
            "get_device_state", JSONObject().put("target", target),
        )
        assertEquals(PrivilegeTier.NONE, tier("auto_rotate"))
        assertEquals(PrivilegeTier.SHELL, tier("dark_mode"))
        assertEquals(PrivilegeTier.ROOT_TEMP, tier("mobile_data"))
        assertEquals(PrivilegeTier.ROOT_TEMP, tier("night_light"))
    }

    @Test fun rootlessSchemaDoesNotOfferPrivilegedTargets() {
        val declared = JSONArray().apply { AgentPhoneToolCatalog.appendTo(this, true, true, true) }
        val projected = AgentToolRequirements.project(declared, rootAvailable = false, shellAvailable = false)
        val fn = (0 until projected.length()).map { projected.getJSONObject(it).getJSONObject("function") }
            .single { it.getString("name") == "get_device_state" }
        val values = fn.getJSONObject("parameters").getJSONObject("properties").getJSONObject("target").getJSONArray("enum")
        val targets = (0 until values.length()).map(values::getString).toSet()
        assertTrue("auto_rotate" in targets)
        assertFalse(targets.any { it in setOf("dark_mode", "mobile_data", "night_light") })
    }

    @Test fun browserAdvertisesCombinedNavigationAndRead() {
        val tools = JSONArray().also(AgentBrowserToolCatalog::appendTo)
        val actions = tools.getJSONObject(0).getJSONObject("function").getJSONObject("parameters")
            .getJSONObject("properties").getJSONObject("action").getJSONArray("enum")
        assertTrue((0 until actions.length()).any { actions.getString(it) == "navigate_read" })
    }
}
