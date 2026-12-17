package io.gatta.core.ui.preview

import io.gatta.core.AppStrings
import io.gatta.core.R
import io.gatta.core.ui.model.AgentChatHomeUiState
import io.gatta.core.ui.model.AgentChatMessageUi
import io.gatta.core.ui.model.AgentChatUiState
import io.gatta.core.ui.model.AgentToolsUiState
import io.gatta.core.ui.model.ConversationModeUi
import io.gatta.core.ui.model.ConversationPaneUiState
import io.gatta.core.ui.model.ConversationSummaryUi
import io.gatta.core.ui.model.PermissionHealthItemUi
import io.gatta.core.ui.model.PermissionHealthUiState
import io.gatta.core.ui.model.PermissionStatusUi
import io.gatta.core.ui.model.ThinkingMessageUi
import io.gatta.core.ui.model.TokenUsageUi
import io.gatta.core.ui.model.ToolActivityMessageUi
import io.gatta.core.ui.model.ToolActivityStatusUi
import io.gatta.core.ui.model.ToolGroupUi
import io.gatta.core.ui.model.ToolItemUi
import io.gatta.core.ui.model.UserMessageUi
import io.gatta.core.ui.model.AgentMessageUi

internal object FakeAgentUiStates {

    val conversations = ConversationPaneUiState(
        selectedConversationId = "c-001",
        searchQuery = "",
        conversations = listOf(
            ConversationSummaryUi(
                id = "c-001",
                title = AppStrings.get(R.string.fau_000),
                preview = AppStrings.get(R.string.fau_001),
                timeLabel = AppStrings.get(R.string.fau_002),
                mode = ConversationModeUi.PhoneAgent,
                isPinned = true,
                isActiveRun = true,
            ),
            ConversationSummaryUi(
                id = "c-002",
                title = AppStrings.get(R.string.fau_003),
                preview = AppStrings.get(R.string.fau_004),
                timeLabel = "10:41",
                mode = ConversationModeUi.Chat,
                isPinned = true,
            ),
            ConversationSummaryUi(
                id = "c-003",
                title = AppStrings.get(R.string.fau_005),
                preview = AppStrings.get(R.string.fau_006),
                timeLabel = "10:23",
                mode = ConversationModeUi.PhoneAgent,
            ),
            ConversationSummaryUi(
                id = "c-004",
                title = AppStrings.get(R.string.fau_007),
                preview = AppStrings.get(R.string.fau_008),
                timeLabel = AppStrings.get(R.string.fau_009),
                mode = ConversationModeUi.Chat,
            ),
            ConversationSummaryUi(
                id = "c-005",
                title = AppStrings.get(R.string.fau_010),
                preview = AppStrings.get(R.string.fau_011),
                timeLabel = AppStrings.get(R.string.fau_012),
                mode = ConversationModeUi.Terminal,
            ),
            ConversationSummaryUi(
                id = "c-006",
                title = AppStrings.get(R.string.fau_013),
                preview = AppStrings.get(R.string.fau_014),
                timeLabel = "5-18",
                mode = ConversationModeUi.Automation,
            ),
        ),
    )

    val chatHome: AgentChatHomeUiState = AgentChatHomeUiState(
        messages = emptyList(),
        input = "",
        isStreaming = false,
        thinkingEnabled = false,
    )

    val chat = AgentChatUiState(
        messages = listOf(
            UserMessageUi(
                id = "m-01",
                content = AppStrings.get(R.string.fau_015),
            ),
            AgentMessageUi(
                id = "m-02",
                content = AppStrings.get(R.string.fau_016),
                usage = TokenUsageUi(
                    contextTokens = 17100,
                    inputTokens = 9000,
                    outputTokens = 111,
                    reasoningTokens = 8200,
                ),
            ),
            ThinkingMessageUi(
                id = "thinking-01",
                content = AppStrings.get(R.string.fau_017),
                isStreaming = false,
                elapsedSeconds = 24,
                collapsed = true,
            ),
            ToolActivityMessageUi(
                id = "tools-01",
                toolName = "observe_screen",
                status = ToolActivityStatusUi.Success,
                argumentsSummary = "{\"include_screenshot\":true}",
                resultSummary = "ok=true, chars=1820, images=1",
                imageCount = 1,
            ),
        ),
        input = "",
        isStreaming = false,
        thinkingEnabled = true,
    )

    val permissionHealth = PermissionHealthUiState(
        items = listOf(
            PermissionHealthItemUi(
                id = "accessibility",
                title = AppStrings.get(R.string.fau_018),
                summary = AppStrings.get(R.string.fau_019),
                status = PermissionStatusUi.Available,
                primaryActionLabel = null,
            ),
            PermissionHealthItemUi(
                id = "overlay",
                title = AppStrings.get(R.string.fau_020),
                summary = AppStrings.get(R.string.fau_021),
                status = PermissionStatusUi.Available,
                primaryActionLabel = null,
            ),
            PermissionHealthItemUi(
                id = "notification",
                title = AppStrings.get(R.string.fau_022),
                summary = AppStrings.get(R.string.fau_023),
                status = PermissionStatusUi.Available,
                primaryActionLabel = null,
            ),
            PermissionHealthItemUi(
                id = "location",
                title = AppStrings.get(R.string.fau_024),
                summary = AppStrings.get(R.string.fau_025),
                status = PermissionStatusUi.Available,
                primaryActionLabel = null,
            ),
            PermissionHealthItemUi(
                id = "root",
                title = AppStrings.get(R.string.fau_026),
                summary = AppStrings.get(R.string.fau_027),
                status = PermissionStatusUi.Warning,
                primaryActionLabel = AppStrings.get(R.string.fau_028),
            ),
            PermissionHealthItemUi(
                id = "shizuku",
                title = "Shizuku",
                summary = AppStrings.get(R.string.fau_029),
                status = PermissionStatusUi.Disabled,
                primaryActionLabel = AppStrings.get(R.string.fau_030),
            ),
            PermissionHealthItemUi(
                id = "xposed",
                title = "Hook / Xposed",
                summary = AppStrings.get(R.string.fau_031),
                status = PermissionStatusUi.Missing,
                primaryActionLabel = AppStrings.get(R.string.fau_032),
            ),
            PermissionHealthItemUi(
                id = "background",
                title = AppStrings.get(R.string.fau_033),
                summary = AppStrings.get(R.string.fau_034),
                status = PermissionStatusUi.Warning,
                primaryActionLabel = AppStrings.get(R.string.fau_035),
            ),
        ),
    )

    val tools = AgentToolsUiState(
        groups = listOf(
            ToolGroupUi(
                id = "screen",
                title = AppStrings.get(R.string.fau_036),
                tools = listOf(
                    ToolItemUi("observe_screen", AppStrings.get(R.string.fau_037), AppStrings.get(R.string.fau_038)),
                    ToolItemUi("tap_element", AppStrings.get(R.string.fau_039), AppStrings.get(R.string.fau_040)),
                    ToolItemUi("long_press", AppStrings.get(R.string.fau_041), AppStrings.get(R.string.fau_042)),
                    ToolItemUi("swipe", AppStrings.get(R.string.fau_043), AppStrings.get(R.string.fau_044)),
                ),
            ),
            ToolGroupUi(
                id = "input",
                title = AppStrings.get(R.string.fau_045),
                tools = listOf(
                    ToolItemUi("input_text", AppStrings.get(R.string.fau_046), AppStrings.get(R.string.fau_047)),
                    ToolItemUi("paste_text", AppStrings.get(R.string.fau_048), AppStrings.get(R.string.fau_049)),
                    ToolItemUi("wait_for_text", AppStrings.get(R.string.fau_050), AppStrings.get(R.string.fau_051)),
                ),
            ),
            ToolGroupUi(
                id = "web",
                title = AppStrings.get(R.string.fau_052),
                tools = listOf(
                    ToolItemUi("browser_use", AppStrings.get(R.string.fau_053), AppStrings.get(R.string.fau_054)),
                    ToolItemUi("browser_read", AppStrings.get(R.string.fau_055), AppStrings.get(R.string.fau_056)),
                    ToolItemUi("browser_interact", AppStrings.get(R.string.fau_057), AppStrings.get(R.string.fau_058)),
                    ToolItemUi("browser_screenshot", AppStrings.get(R.string.fau_059), AppStrings.get(R.string.fau_060)),
                ),
            ),
            ToolGroupUi(
                id = "app",
                title = AppStrings.get(R.string.fau_061),
                tools = listOf(
                    ToolItemUi("get_current_context", AppStrings.get(R.string.fau_062), AppStrings.get(R.string.fau_063)),
                    ToolItemUi("launch_app", AppStrings.get(R.string.fau_064), AppStrings.get(R.string.fau_065)),
                    ToolItemUi("open_uri", AppStrings.get(R.string.fau_066), AppStrings.get(R.string.fau_067)),
                ),
            ),
            ToolGroupUi(
                id = "terminal",
                title = AppStrings.get(R.string.fau_068),
                tools = listOf(
                    ToolItemUi("terminal", AppStrings.get(R.string.fau_069), AppStrings.get(R.string.fau_070)),
                ),
            ),
        ),
    )
}
