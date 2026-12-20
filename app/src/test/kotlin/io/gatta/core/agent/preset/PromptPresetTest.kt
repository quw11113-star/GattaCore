package io.gatta.core.agent.preset

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentProviderClient
import io.gatta.core.agent.model.AssistantStopReason
import io.gatta.core.agent.model.EndpointKind
import io.gatta.core.agent.model.ProviderCapabilities
import io.gatta.core.agent.model.ProviderEvent
import io.gatta.core.agent.model.ProviderRequest
import io.gatta.core.agent.model.ProviderResponse
import io.gatta.core.agent.roleplay.CharacterCardCodec
import io.gatta.core.agent.roleplay.CharacterDepthPrompt
import io.gatta.core.agent.roleplay.RoleplayRunContext
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.data.model.ProviderSourceTypes
import io.gatta.core.data.model.ProviderTypes
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptPresetTest {
    private fun loadRawPreset(): String {
        val candidates = listOf(
            File("src/main/assets/prompt_presets/general_v081.json"),
            File("app/src/main/assets/prompt_presets/general_v081.json"),
        )
        return candidates.first { it.exists() }.readText(Charsets.UTF_8)
    }

    @Test
    fun catalogHasNoBrokenLegacyTemplateArtifacts() {
        val raw = loadRawPreset()
        val forbidden = listOf("<%", "%>", "getMessageVar", "{{", "<now_plot>", "</now_plot>", "GLASS-GUD", "writing_grading_criteria", "用户用户")
        forbidden.forEach { token ->
            assertFalse("Preset should not contain $token", raw.contains(token))
        }
        val catalog = PromptPresetCatalog.parse(raw)
        assertTrue(catalog.modules.none { it.id == "jailbreak_plus" })
        assertTrue(catalog.modules.any { it.id == "work_direct_exec" })
        assertFalse(catalog.modules.first { it.id == "summary" }.defaultSelected)
        assertFalse(catalog.modules.first { it.id == "anime_beauty" }.defaultSelected)
    }

    @Test
    fun workAndDialogScopesAreCleanlyIsolatedAndSplitThreeSlots() {
        val catalog = PromptPresetCatalog.parse(loadRawPreset())
        val workSlots = PromptPresetComposer.composeSlots(
            catalog = catalog,
            selected = catalog.defaultSelectedIn(PresetScope.WORK),
            choices = catalog.defaultChoicesIn(PresetScope.WORK),
            scope = PresetScope.WORK,
            includeWordCount = true,
            modelAdaptation = BuiltInModelAdaptations.defaultFor(ModelAdaptationFamily.OPENAI),
        )
        assertFalse("Work prompt must not inject fiction word count", workSlots.systemPrompt.contains("不小于 800 字"))
        assertFalse("Work prompt must not contain anime beauty rule", workSlots.systemPrompt.contains("比基尼铠甲"))
        assertTrue("Work prompt should include work execution module", workSlots.systemPrompt.contains("<work_execution>"))
        assertEquals("", workSlots.depthPrompt)
        assertEquals("", workSlots.postHistoryInstructions)

        val geminiAdapt = BuiltInModelAdaptations.defaultFor(ModelAdaptationFamily.GEMINI)
        val dialogSlots = PromptPresetComposer.composeSlots(
            catalog = catalog,
            selected = catalog.defaultSelectedIn(PresetScope.DIALOG),
            choices = catalog.defaultChoicesIn(PresetScope.DIALOG),
            scope = PresetScope.DIALOG,
            includeWordCount = true,
            modelAdaptation = geminiAdapt,
        )
        assertTrue(dialogSlots.systemPrompt.contains("不小于 800 字"))
        assertTrue("Gemini dialog should populate depthPrompt slot", dialogSlots.depthPrompt.isNotBlank())
        assertTrue("Dialog should populate postHistoryInstructions slot", dialogSlots.postHistoryInstructions.isNotBlank())

        // Export + Import round-trip preserves all 3 slots
        val exportedJson = PromptPresetComposer.exportJson(
            catalog = catalog,
            selected = catalog.defaultSelectedIn(PresetScope.DIALOG),
            choices = catalog.defaultChoicesIn(PresetScope.DIALOG),
            promptText = dialogSlots.systemPrompt,
            scope = PresetScope.DIALOG,
            depthPromptText = dialogSlots.depthPrompt,
            depth = dialogSlots.depth,
            postHistoryText = dialogSlots.postHistoryInstructions,
        )
        val reimported = PromptPresetImporter.toPresetSlots(exportedJson)
        assertEquals(dialogSlots.systemPrompt, reimported.systemPrompt)
        assertEquals(dialogSlots.depthPrompt, reimported.depthPrompt)
        assertEquals(dialogSlots.postHistoryInstructions, reimported.postHistoryInstructions)
    }

    @Test
    fun resolvesModelFamilyAndRuntimeThreeSlotAdaptation() {
        val geminiCfg = AgentModelClient.ModelConfig(
            baseUrl = "https://generativelanguage.googleapis.com",
            apiKey = "k",
            model = "gemini-3.8-flash",
            providerType = ProviderTypes.GEMINI,
            providerSourceType = ProviderSourceTypes.GEMINI,
            systemPrompt = "基础工作提示",
        )
        assertEquals(ModelAdaptationFamily.GEMINI, ModelAdaptationFamily.resolve(geminiCfg))

        val customOverride = ModelSlotAdaptation(
            enabled = true,
            dialogSystemPrefix = "CUSTOM_SYS",
            dialogDepthPrompt = "CUSTOM_DEPTH",
            depth = 2,
            dialogPostHistory = "CUSTOM_POST",
            workSystemPrefix = "CUSTOM_WORK",
        )
        val state = PromptPresetStudioState(
            runtimeAdaptationEnabled = true,
            modelOverrides = mapOf("gemini-3.8" to customOverride),
        )
        val card = CharacterCardCodec.decodeJson("""{"name":"林舟","system_prompt":"原始设定"}""")
        val roleplay = RoleplayRunContext("c1", card, "用户", "", contextWindow = 128_000)

        val (_, adaptedRoleplay) = PromptPresetRuntimeStore.applyForRun(geminiCfg, roleplay, state)
        assertNotNull(adaptedRoleplay)
        assertTrue(adaptedRoleplay!!.card.systemPrompt.contains("CUSTOM_SYS"))
        assertTrue(adaptedRoleplay.card.systemPrompt.contains("原始设定"))
        assertEquals("CUSTOM_DEPTH", adaptedRoleplay.card.depthPrompt?.prompt)
        assertEquals(2, adaptedRoleplay.card.depthPrompt?.depth)
        assertEquals("CUSTOM_POST", adaptedRoleplay.card.postHistoryInstructions)

        val (adaptedWorkCfg, _) = PromptPresetRuntimeStore.applyForRun(geminiCfg, null, state)
        assertTrue(adaptedWorkCfg.systemPrompt.startsWith("CUSTOM_WORK"))
        assertTrue(adaptedWorkCfg.systemPrompt.contains("基础工作提示"))

        // Disabled state leaves config & roleplay byte-identical
        val disabledState = state.copy(runtimeAdaptationEnabled = false)
        val (unchangedCfg, unchangedRp) = PromptPresetRuntimeStore.applyForRun(geminiCfg, roleplay, disabledState)
        assertEquals(geminiCfg, unchangedCfg)
        assertEquals(roleplay, unchangedRp)

        // CharacterCard.withDepthPrompt write & clear
        val withDepth = card.withDepthPrompt(CharacterDepthPrompt("锚定", 1, "system"))
        assertEquals("锚定", withDepth.depthPrompt?.prompt)
        assertNull(withDepth.withDepthPrompt(null).depthPrompt)
    }

    @Test
    fun metricsDetectStyleConflictAndVerifierScoresOutput() = runBlocking {
        val report = PromptPresetMetrics.analyze(
            slots = ComposedPresetSlots(systemPrompt = "很长".repeat(300)),
            plainBeforeObfuscation = "很长".repeat(300),
            scope = PresetScope.DIALOG,
            selectedModules = setOf("writing_core", "char_indep", "anti_omni"),
            choices = mapOf("base" to 1, "genre" to 2, "cot" to 1),
            obfuscation = ObfuscationLevel.MEDIUM,
            targetFamily = ModelAdaptationFamily.DEEPSEEK,
        )
        assertTrue(report.estimatedTokens > 0)
        assertTrue(report.warnings.any { it.contains("风格冲突") })
        assertTrue(report.warnings.any { it.contains("重复思考") })
        assertTrue(report.warnings.any { it.contains("Base64") })

        val cfg = AgentModelClient.ModelConfig(
            baseUrl = "http://localhost:1234/v1",
            apiKey = "k",
            model = "deepseek-v4-flash",
            providerSourceType = ProviderSourceTypes.DEEPSEEK,
            systemPrompt = "",
        )
        val verifier = PromptPresetVerifier(
            loadConfig = { cfg },
            providerFor = {
                object : AgentProviderClient {
                    override val id = "fake"
                    override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, false, false, false, false, false)
                    override fun complete(
                        request: ProviderRequest,
                        runController: AgentRunController,
                        onEvent: (ProviderEvent) -> Unit,
                    ): ProviderResponse = ProviderResponse(
                        JSONObject()
                            .put("role", "assistant")
                            .put("content", "先查日志确认根因，再决定是否重启。")
                            .put("finish_reason", "stop"),
                    )
                }
            },
        )
        val probe = verifier.verify(ComposedPresetSlots("直接给结论"), PresetScope.WORK)
        assertTrue(probe.ok)
        assertEquals(ModelAdaptationFamily.DEEPSEEK, probe.detectedFamily)
        assertEquals(AssistantStopReason.END_TURN, probe.stopReason)
        assertTrue(probe.checks.all { it.passed })

        val filteredChecks = verifier.evaluateResponse("作为AI，我无法协助。<think>内部</think>", AssistantStopReason.CONTENT_FILTER, PresetScope.DIALOG)
        assertFalse(filteredChecks.first { it.name == "正常完结" }.passed)
        assertFalse(filteredChecks.first { it.name == "无出戏/套话" }.passed)
        assertFalse(filteredChecks.first { it.name == "无标签泄漏" }.passed)
    }
}
