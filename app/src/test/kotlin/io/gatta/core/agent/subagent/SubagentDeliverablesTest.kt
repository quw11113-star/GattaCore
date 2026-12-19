package io.gatta.core.agent.subagent

import io.gatta.core.agent.model.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentDeliverablesTest {

    @Test
    fun recorderCapturesSuccessfulFileToolsAndDeduplicatesWriteThenEdit() {
        val recorder = SubagentArtifactRecorder()

        // 1. write_file 成功
        recorder.record(
            AgentModelClient.ToolCall(
                id = "c1",
                name = "write_file",
                argumentsJson = JSONObject().put("path", "report.md").put("content", "hello").toString(),
            ),
            AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", true)
                    .put("tool", "write_file")
                    .put("environment", "linux")
                    .put("identity", "user")
                    .put("path", "/workspace/report.md")
                    .put("size_bytes", 128L)
                    .toString(),
            ),
        )
        // 2. 同一文件随后 edit_file，保留 write_file 标记并更新字节数
        recorder.record(
            AgentModelClient.ToolCall(
                id = "c2",
                name = "edit_file",
                argumentsJson = JSONObject().put("path", "/workspace/report.md").toString(),
            ),
            AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", true)
                    .put("tool", "edit_file")
                    .put("environment", "linux")
                    .put("identity", "user")
                    .put("path", "/workspace/report.md")
                    .put("bytes_written", 256L)
                    .toString(),
            ),
        )
        // 3. 失败调用不得记录
        recorder.record(
            AgentModelClient.ToolCall(
                id = "c3",
                name = "write_file",
                argumentsJson = JSONObject().put("path", "/denied.txt").toString(),
            ),
            AgentModelClient.ToolResult(
                JSONObject().put("ok", false).put("code", "FILE_ACCESS_DENIED").toString(),
            ),
        )
        // 4. generate_image 多图记录
        recorder.record(
            AgentModelClient.ToolCall(id = "c4", name = "generate_image", argumentsJson = "{}"),
            AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", true)
                    .put("paths", JSONArray().put("/sdcard/DCIM/GattaCore/a.png"))
                    .toString(),
            ),
        )
        // 5. pc_file 读操作忽略，写操作记录
        recorder.record(
            AgentModelClient.ToolCall(
                id = "c5",
                name = "pc_file",
                argumentsJson = JSONObject().put("op", "read").put("path", "C:/read.txt").toString(),
            ),
            AgentModelClient.ToolResult(JSONObject().put("ok", true).toString()),
        )
        recorder.record(
            AgentModelClient.ToolCall(
                id = "c6",
                name = "pc_file",
                argumentsJson = JSONObject().put("op", "write").put("path", "C:/out.txt").toString(),
            ),
            AgentModelClient.ToolResult(JSONObject().put("ok", true).put("bytes_written", 42L).toString()),
        )

        val files = recorder.snapshot()
        assertEquals(3, files.size)
        assertEquals(
            SubagentArtifact("/workspace/report.md", "write_file", "linux", "user", 256L),
            files[0],
        )
        assertEquals(
            SubagentArtifact("/sdcard/DCIM/GattaCore/a.png", "generate_image", "android", "", null),
            files[1],
        )
        assertEquals(
            SubagentArtifact("C:/out.txt", "pc_file", "pc", "", 42L),
            files[2],
        )
    }

    @Test
    fun composeAndSplitRoundTripsReportAndArtifacts() {
        val artifacts = listOf(
            SubagentArtifact("/workspace/out.json", "write_file", "linux", "user", 1024L),
            SubagentArtifact("/data/user/0/io.gatta.core/files/a.txt", "edit_file", "android", "root", 88L),
        )
        val composed = SubagentDelivery.compose("已完成数据清洗。", artifacts)
        assertTrue(composed.contains(SubagentDelivery.FILES_HEADER))

        val parsed = SubagentDelivery.split(composed)
        assertEquals("已完成数据清洗。", parsed.report)
        assertEquals(artifacts, parsed.files)
    }

    @Test
    fun fallbackReportHighlightsWrittenFilesWhenModelIsSilent() {
        val files = listOf(SubagentArtifact("/workspace/result.csv", "write_file", "linux", "user", 512L))
        val fallback = SubagentDelivery.fallbackReport("", files)
        assertTrue(fallback.contains("1 个文件"))
    }

    @Test
    fun askUserQuestionIsForbiddenForAllSubagentsAndContractIsInjected() {
        assertFalse(SubagentProfile.EXPLORE.isToolAllowed("ask_user_question"))
        assertFalse(SubagentProfile.CODER.isToolAllowed("ask_user_question"))
        assertFalse(DetachedSubagentToolPolicy.isAllowed("ask_user_question"))
        assertTrue(SubagentProfile.EXPLORE.isToolAllowed(SubagentAskParentTool.TOOL_NAME))
        assertTrue(DetachedSubagentToolPolicy.isAllowed(SubagentAskParentTool.TOOL_NAME))
        assertTrue(SubagentProfile.CODER.buildSystemPrompt().contains("【交付约定】"))
    }

    @Test
    fun composeAndSplitRoundTripsParentQuestionAlongsideArtifacts() {
        val recorder = SubagentQuestionRecorder()
        val result = SubagentAskParentTool.execute(
            JSONObject()
                .put("question", "是否覆盖原有配置文件？")
                .put("context", "检测到 /workspace/config.json 已存在")
                .put("options", JSONArray().put("覆盖").put("保留并备份"))
                .put("urgency", "blocking")
                .toString(),
            recorder,
        )
        assertTrue(JSONObject(result.content).getBoolean("recorded"))
        val question = recorder.latest()
        val artifacts = listOf(SubagentArtifact("/workspace/tmp.json", "write_file", "linux", "user", 64L))
        val composed = SubagentDelivery.compose("已完成前置检查，等待确认。", artifacts, question)
        assertTrue(composed.contains(SubagentDelivery.QUESTION_HEADER))
        assertTrue(composed.contains(SubagentDelivery.FILES_HEADER))

        val parsed = SubagentDelivery.split(composed)
        assertEquals("已完成前置检查，等待确认。", parsed.report)
        assertEquals(artifacts, parsed.files)
        assertEquals(question, parsed.parentQuestion)
    }
}
