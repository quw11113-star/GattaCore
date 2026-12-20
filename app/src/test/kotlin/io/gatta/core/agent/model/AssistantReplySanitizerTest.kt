package io.gatta.core.agent.model

import io.gatta.core.agent.subagent.AgentRoomSpeakerCodec
import io.gatta.core.ui.app.ConversationMarkdownExporter
import io.gatta.core.ui.model.AgentMessageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantReplySanitizerTest {
    @Test
    fun stripsGoalDoneMarkerWithOptionalBackticksAndWhitespace() {
        assertTrue(AssistantReplySanitizer.containsGoalDone("完成。\n<!--GOAL_DONE-->"))
        assertTrue(AssistantReplySanitizer.containsGoalDone("完成。\n`<!-- GOAL_DONE -->`"))
        assertFalse(AssistantReplySanitizer.containsGoalDone("完成。\n普通文本"))

        assertEquals("全部完成。", AssistantReplySanitizer.stripControlMarkers("全部完成。\n\n<!--GOAL_DONE-->"))
        assertEquals("全部完成。", AssistantReplySanitizer.stripControlMarkers("全部完成。\n`<!--GOAL_DONE-->`\n"))
        assertEquals("正文保留", AssistantReplySanitizer.stripControlMarkers("<now_plot>\n正文保留\n</now_plot>"))
    }

    @Test
    fun hidesIncompleteTrailingGoalDonePrefixWhileStreamingOnly() {
        assertEquals("处理完了。", AssistantReplySanitizer.stripControlMarkers("处理完了。\n<!--GOAL_", isStreaming = true))
        assertEquals("处理完了。", AssistantReplySanitizer.stripControlMarkers("处理完了。\n`<!--GO", isStreaming = true))
        assertEquals("保留结尾空格 ", AssistantReplySanitizer.stripControlMarkers("保留结尾空格 ", isStreaming = true))
    }

    @Test
    fun stripsRoomSpeakerHeaderWhenPresent() {
        val raw = "【实例 2 · 执行 → @实例 1】\n已完成修改。"
        val parsed = AgentRoomSpeakerCodec.parseHeader(raw)
        assertEquals(2, parsed?.slotIndex)
        assertEquals("已完成修改。", AgentRoomSpeakerCodec.stripHeader(raw))
        assertEquals("普通消息", AgentRoomSpeakerCodec.stripHeader("普通消息"))
    }

    @Test
    fun parsesSceneTimeFoldsAndActionOptionsWithoutTouchingDetailsSummary() {
        val raw = """
            <scene_time>2026-12-20 16:30|星期日|暮|晴</scene_time>
            <draft>先检查动机再写对白。</draft>
            <dice_calculation>d100=42 成功</dice_calculation>
            这里是正文。

            <details>
            <summary>原生折叠标题</summary>
            原生内容
            </details>

            <summary>本轮客观纪要内容</summary>
            <action>
            [Opt1:😇] 把名单交给他换地图
            [Opt2:😏] 先报假名字试探虚实
            [Opt3] 直接转身离开
            </action>
            <!--GOAL_DONE-->
        """.trimIndent()

        val result = AssistantReplySanitizer.parseStructuredDisplay(raw)
        assertEquals("2026-12-20 16:30|星期日|暮|晴", result.sceneTime)
        assertEquals(2, result.preFolds.size)
        assertEquals(AssistantReplySanitizer.FoldKind.DRAFT, result.preFolds[0].kind)
        assertEquals(AssistantReplySanitizer.FoldKind.DICE, result.preFolds[1].kind)
        assertEquals(1, result.postFolds.size)
        assertEquals("本轮客观纪要内容", result.postFolds[0].content)
        assertTrue(result.bodyMarkdown.contains("<details>"))
        assertTrue(result.bodyMarkdown.contains("<summary>原生折叠标题</summary>"))
        assertFalse(result.bodyMarkdown.contains("GOAL_DONE"))
        assertFalse(result.bodyMarkdown.contains("<action>"))
        assertFalse(result.bodyMarkdown.contains("<draft>"))
        assertEquals(3, result.actions.size)
        assertEquals("😇", result.actions[0].badge)
        assertEquals("把名单交给他换地图", result.actions[0].label)
        assertEquals("3", result.actions[2].badge)
        assertEquals("直接转身离开", result.actions[2].prompt)
    }

    @Test
    fun hidesUnclosedStructuredBlocksDuringStreaming() {
        val raw = "正文开头\n<action>\n[Opt1:😇] 正在生成"
        val result = AssistantReplySanitizer.parseStructuredDisplay(raw, isStreaming = true)
        assertEquals("正文开头", result.bodyMarkdown)
        assertTrue(result.actions.isEmpty())
        assertNull(result.sceneTime)
    }

    @Test
    fun markdownExportStripsGoalDoneMarker() {
        val labels = ConversationMarkdownExporter.Labels(
            user = "User",
            assistant = "Assistant",
            thinking = "Thinking",
            toolLineFormat = "%s (%s)",
            toolsLineFormat = "Tools: %s",
            argumentsFormat = "Args: %s",
            resultFormat = "Result: %s",
            imagesFormat = "Images: %d",
            toolStatusRunning = "running",
            toolStatusSuccess = "ok",
            toolStatusFailed = "failed",
            toolStatusUnknown = "unknown",
            noticeStopped = "stopped",
            noticeEmptyResult = "empty",
            noticeModelRetry = "retry",
            noticeRuntimeFailed = "failed",
            noticeInterrupted = "interrupted",
            noticeContextCompaction = "compaction",
        )
        val exported = ConversationMarkdownExporter.export(
            title = "Demo",
            messages = listOf(AgentMessageUi("a1", "已全部完成。\n\n<!--GOAL_DONE-->")),
            labels = labels,
        )
        assertTrue(exported.contains("已全部完成。"))
        assertFalse(exported.contains("GOAL_DONE"))
    }
}
