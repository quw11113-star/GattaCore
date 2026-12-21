package io.gatta.core.agent.refactor

import io.gatta.core.agent.model.PinnedWorkingState
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefactorForgeEngineTest {

    @Test
    fun `blueprint detects cyclic wave dependencies and builds fresh wave prompts`() {
        val cyclic = RefactorBlueprint(
            taskId = "cyc-1",
            title = "Cycle Test",
            goal = "Test cycle detection",
            repoRoot = "/tmp/repo",
            waves = listOf(
                RefactorWave("w1", "Wave 1", "Do 1", listOf("A.kt"), dependsOn = listOf("w2")),
                RefactorWave("w2", "Wave 2", "Do 2", listOf("B.kt"), dependsOn = listOf("w1")),
            ),
        )
        var threw = false
        try {
            cyclic.validateAcyclic()
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected cycle validation to throw", threw)

        val valid = RefactorBlueprint(
            taskId = "ok-1",
            title = "Refactor Core",
            goal = "Migrate client API",
            repoRoot = "/tmp/repo",
            contracts = listOf(ContractChange("Client.send", "fun send()", "suspend fun send()")),
            waves = listOf(
                RefactorWave("w1", "Core Interface", "Update interface", listOf("Client.kt"), status = WaveStatus.COMPLETED, summary = "Updated Client.kt"),
                RefactorWave("w2", "Callers", "Update callers", listOf("Caller.kt"), dependsOn = listOf("w1")),
            ),
        )
        valid.validateAcyclic()
        val next = valid.nextRunnableWave()
        assertEquals("w2", next?.id)

        val pinned = PinnedWorkingState("Migrate client API").apply {
            recordDeadEnd("Do not block main thread")
        }
        val prompt = valid.buildFreshWavePrompt(next!!, pinned, priorDiagnostics = "Caller.kt:12: Unresolved reference")
        assertTrue(prompt.contains("Client.send"))
        assertTrue(prompt.contains("Updated Client.kt"))
        assertTrue(prompt.contains("Do not block main thread"))
        assertTrue(prompt.contains("Caller.kt:12: Unresolved reference"))
    }

    @Test
    fun `verify gate denoises Kotlin, TypeScript, and JUnit failure logs`() {
        val noisyLog = """
            > Task :app:compileDebugKotlin FAILED
            w: Some harmless warning
            e: file:///repo/app/src/Foo.kt:42:13 Unresolved reference: oldMethod
            src/ui/App.tsx(18,5): error TS2345: Argument of type 'number' is not assignable.
            FooTest > testSomething FAILED
                AssertionError: expected:<2> but was:<1>
        """.trimIndent()
        val diags = RefactorVerifyGate.extractDiagnostics(noisyLog)
        assertEquals(4, diags.size)
        assertTrue(diags[0].format().contains("/repo/app/src/Foo.kt:42:13"))
        assertTrue(diags[1].format().contains("src/ui/App.tsx:18:5"))
        assertTrue(diags[2].format().contains("FooTest > testSomething FAILED"))
        assertTrue(diags[3].format().contains("AssertionError"))
    }

    @Test
    fun `review gate fails closed on malformed output or non-empty blocking issues`() {
        val malformed = RefactorReviewGate.parseReviewVerdict("Looks good to me!")
        assertFalse(malformed.approved)
        assertEquals("MISSING_JSON", malformed.parseError)

        val inconsistent = RefactorReviewGate.parseReviewVerdict(
            """{"approved": true, "summary": "Almost ok", "blocking_issues": [{"file": "A.kt", "severity": "critical", "description": "Null crash"}]}""",
        )
        assertFalse(inconsistent.approved)
        assertEquals(1, inconsistent.blockingIssues.size)

        val approved = RefactorReviewGate.parseReviewVerdict(
            """```json
            {"approved": true, "summary": "Clean refactor", "blocking_issues": [], "non_blocking_notes": ["Consider doc"]}
            ```""",
        )
        assertTrue(approved.approved)
        assertEquals(1, approved.nonBlockingNotes.size)
    }

    @Test
    fun `wave runner executes waves, retries on verify failure, runs review fix loop, and persists resume state`() {
        val tempDir = Files.createTempDirectory("gatta-wave-runner-test").toFile()
        try {
            val repoRoot = File(tempDir, "repo").apply { mkdirs() }
            val stateDir = File(tempDir, "state")
            var commitCounter = 0
            val recordedCommands = mutableListOf<List<String>>()
            var wave2Attempts = 0

            val fakeRunner = RefactorCommandRunner { _, argv, _ ->
                recordedCommands += argv
                when {
                    argv.take(3) == listOf("git", "rev-parse", "--verify") -> RefactorCommandResult(0, "base0000\n", "")
                    argv.take(2) == listOf("git", "worktree") -> {
                        File(argv[4]).mkdirs()
                        RefactorCommandResult(0, "", "")
                    }
                    argv.take(2) == listOf("git", "status") -> RefactorCommandResult(0, " M File.kt\n", "")
                    argv.take(2) == listOf("git", "add") -> RefactorCommandResult(0, "", "")
                    argv.take(2) == listOf("git", "commit") -> {
                        commitCounter++
                        RefactorCommandResult(0, "[branch ckpt$commitCounter] ok\n", "")
                    }
                    argv.take(2) == listOf("git", "rev-parse") && argv.last() == "HEAD" ->
                        RefactorCommandResult(0, "ckpt000$commitCounter\n", "")
                    argv.take(2) == listOf("git", "diff") && "--name-only" in argv ->
                        RefactorCommandResult(0, "A.kt\nB.kt\n", "")
                    argv.take(2) == listOf("git", "diff") && "--stat" in argv ->
                        RefactorCommandResult(0, "2 files changed\n", "")
                    argv.take(2) == listOf("git", "diff") ->
                        RefactorCommandResult(0, "+fun newApi()\n", "")
                    argv == listOf("./gradlew", "test-w1") -> RefactorCommandResult(0, "BUILD SUCCESSFUL", "")
                    argv == listOf("./gradlew", "test-w2") -> {
                        wave2Attempts++
                        if (wave2Attempts == 1) {
                            RefactorCommandResult(1, "", "e: file:///repo/B.kt:10:5 Unresolved reference: x")
                        } else {
                            RefactorCommandResult(0, "BUILD SUCCESSFUL", "")
                        }
                    }
                    else -> RefactorCommandResult(0, "", "")
                }
            }

            val runner = RefactorWaveRunner(
                workspaceManager = RefactorWorkspaceManager(fakeRunner),
                verifyGate = RefactorVerifyGate(fakeRunner),
                stateStore = RefactorStateStore(stateDir),
                maxAttemptsPerWave = 3,
                maxReviewCycles = 2,
            )

            val blueprint = RefactorBlueprint(
                taskId = "task-100",
                title = "Big Refactor",
                goal = "Refactor A and B",
                repoRoot = repoRoot.absolutePath,
                waves = listOf(
                    RefactorWave("w1", "Wave 1", "Update A", listOf("A.kt"), verifyCommand = listOf("./gradlew", "test-w1")),
                    RefactorWave("w2", "Wave 2", "Update B", listOf("B.kt"), dependsOn = listOf("w1"), verifyCommand = listOf("./gradlew", "test-w2")),
                ),
            )

            val seenPrompts = mutableListOf<String>()
            var reviewCalls = 0
            val result = runner.runOrResume(
                initialBlueprint = blueprint,
                waveExecutor = { _, wave, prompt ->
                    seenPrompts += prompt
                    RefactorWaveRunner.WaveExecutionResult(
                        summary = "Done ${wave.id}",
                        modifiedFiles = wave.targetFiles,
                    )
                },
                reviewExecutor = {
                    reviewCalls++
                    if (reviewCalls == 1) {
                        """{"approved": false, "summary": "Missing null check", "blocking_issues": [{"file": "B.kt", "severity": "high", "description": "Add null check"}]}"""
                    } else {
                        """{"approved": true, "summary": "All clean", "blocking_issues": []}"""
                    }
                },
            )

            assertTrue(result.succeeded)
            assertEquals(RefactorPhase.COMPLETED, result.blueprint.phase)
            // 波次 2 自身执行 2 次（首轮编译失败后自愈），外加独立审查打回重修后的 1 次复验，共 3 次。
            assertEquals(3, wave2Attempts)
            assertEquals(2, reviewCalls)
            assertTrue(seenPrompts.any { it.contains("Unresolved reference: x") })
            assertNotNull(result.reviewVerdict)
            assertTrue(result.reviewVerdict!!.approved)

            // 验证断点持久化文件已写入且可重新加载
            val persisted = RefactorStateStore(stateDir).load("task-100")
            assertNotNull(persisted)
            assertEquals(RefactorPhase.COMPLETED, persisted!!.blueprint.phase)
            assertTrue(persisted.pinnedState.modifiedFileCount() >= 2)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `wave runner rolls back to last good checkpoint when wave exhausts retries`() {
        val tempDir = Files.createTempDirectory("gatta-wave-rollback-test").toFile()
        try {
            val repoRoot = File(tempDir, "repo").apply { mkdirs() }
            val stateDir = File(tempDir, "state")
            val resetCommands = mutableListOf<List<String>>()

            val fakeRunner = RefactorCommandRunner { _, argv, _ ->
                if (argv.take(2) == listOf("git", "reset")) resetCommands += argv
                when {
                    argv.take(3) == listOf("git", "rev-parse", "--verify") -> RefactorCommandResult(0, "base9999\n", "")
                    argv.take(2) == listOf("git", "worktree") -> {
                        File(argv[4]).mkdirs()
                        RefactorCommandResult(0, "", "")
                    }
                    argv == listOf("./gradlew", "always-fail") ->
                        RefactorCommandResult(1, "", "e: file:///repo/Broken.kt:3:1 Syntax error")
                    else -> RefactorCommandResult(0, "", "")
                }
            }

            val runner = RefactorWaveRunner(
                workspaceManager = RefactorWorkspaceManager(fakeRunner),
                verifyGate = RefactorVerifyGate(fakeRunner),
                stateStore = RefactorStateStore(stateDir),
                maxAttemptsPerWave = 2,
            )

            val blueprint = RefactorBlueprint(
                taskId = "task-fail",
                title = "Failing Refactor",
                goal = "Should rollback",
                repoRoot = repoRoot.absolutePath,
                waves = listOf(
                    RefactorWave("w1", "Broken Wave", "Break stuff", listOf("Broken.kt"), verifyCommand = listOf("./gradlew", "always-fail")),
                ),
            )

            val result = runner.runOrResume(
                initialBlueprint = blueprint,
                waveExecutor = { _, _, _ -> RefactorWaveRunner.WaveExecutionResult("Attempted") },
            )

            assertFalse(result.succeeded)
            assertEquals(RefactorPhase.FAILED, result.blueprint.phase)
            assertEquals(WaveStatus.FAILED, result.blueprint.waves.first().status)
            assertEquals(1, resetCommands.size)
            assertEquals(listOf("git", "reset", "--hard", "base9999"), resetCommands.first())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `refactor_forge tool drives full lifecycle, prompt snapshot, and UI goal bar sync`() {
        val tempDir = Files.createTempDirectory("gatta-forge-tool-test").toFile()
        try {
            val repoRoot = File(tempDir, "repo").apply { mkdirs() }
            val stateDir = File(tempDir, "state")
            val uiStatuses = mutableListOf<String>()
            val fakeRunner = RefactorCommandRunner { _, argv, _ ->
                when {
                    argv.take(3) == listOf("git", "rev-parse", "--verify") -> RefactorCommandResult(0, "abc12345\n", "")
                    argv.take(2) == listOf("git", "worktree") -> {
                        File(argv[4]).mkdirs()
                        RefactorCommandResult(0, "", "")
                    }
                    argv.take(2) == listOf("git", "status") -> RefactorCommandResult(0, " M Core.kt\n", "")
                    argv.take(2) == listOf("git", "add") -> RefactorCommandResult(0, "", "")
                    argv.take(2) == listOf("git", "commit") -> RefactorCommandResult(0, "[branch] ok\n", "")
                    argv.take(2) == listOf("git", "rev-parse") && argv.last() == "HEAD" -> RefactorCommandResult(0, "def67890\n", "")
                    argv.take(2) == listOf("git", "diff") && "--name-only" in argv -> RefactorCommandResult(0, "Core.kt\n", "")
                    argv.take(2) == listOf("git", "diff") && "--stat" in argv -> RefactorCommandResult(0, "1 file changed\n", "")
                    argv.take(2) == listOf("git", "diff") -> RefactorCommandResult(0, "+fun upgraded()\n", "")
                    argv == listOf("./gradlew", "check") -> RefactorCommandResult(0, "BUILD SUCCESSFUL", "")
                    else -> RefactorCommandResult(0, "", "")
                }
            }
            val workspaceManager = RefactorWorkspaceManager(fakeRunner)
            val verifyGate = RefactorVerifyGate(fakeRunner)
            fun invoke(argsJson: String): org.json.JSONObject {
                val res = RefactorForgeTools.execute(
                    stateDir = stateDir,
                    conversationId = "conv-1",
                    call = io.gatta.core.agent.model.AgentModelClient.ToolCall("call-1", RefactorForgeTools.TOOL_NAME, argsJson),
                    workspaceManager = workspaceManager,
                    verifyGate = verifyGate,
                    syncUi = { _, _, _, _, status -> uiStatuses += status },
                )
                return org.json.JSONObject(res.content)
            }

            val created = invoke(
                """{"action":"create_blueprint","task_id":"rf-ui","title":"重构核心层","goal":"升级核心 API","repo_root":"${repoRoot.absolutePath.replace("\\", "\\\\")}","waves":[{"id":"w1","title":"改接口","objective":"修改 Core.kt","target_files":["Core.kt"],"verify_command":["./gradlew","check"]}]}""",
            )
            assertTrue(created.getBoolean("ok"))
            assertEquals("w1", created.getString("next_wave_id"))

            val snapshot = RefactorForgeTools.buildPromptSnapshot(stateDir)
            assertTrue(snapshot.contains("rf-ui"))
            assertTrue(snapshot.contains("下一步可运行波次"))

            val nextWave = invoke("""{"action":"next_wave","task_id":"rf-ui"}""")
            assertTrue(nextWave.getString("fresh_wave_prompt").contains("修改 Core.kt"))

            val verified = invoke("""{"action":"verify_and_checkpoint","task_id":"rf-ui","wave_id":"w1","summary":"接口已升级","modified_files":["Core.kt"]}""")
            assertTrue(verified.getBoolean("passed"))
            assertTrue(verified.getBoolean("all_waves_completed"))

            val prepared = invoke("""{"action":"prepare_review","task_id":"rf-ui"}""")
            assertTrue(prepared.getString("review_prompt").contains("独立对抗式代码审查"))

            val reviewed = invoke("""{"action":"record_review","task_id":"rf-ui","review_output":"{\"approved\":true,\"summary\":\"LGTM\",\"blocking_issues\":[]}"}""")
            assertTrue(reviewed.getBoolean("approved"))
            assertTrue(uiStatuses.any { it.contains("沙盒就绪") })
            assertTrue(uiStatuses.any { it.contains("重构已完成并通过独立审查") })
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
