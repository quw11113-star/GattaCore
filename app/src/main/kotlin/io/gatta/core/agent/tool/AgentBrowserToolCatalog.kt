package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema.bool
import io.gatta.core.agent.model.AgentToolSchema.enumStr
import io.gatta.core.agent.model.AgentToolSchema.int
import io.gatta.core.agent.model.AgentToolSchema.props
import io.gatta.core.agent.model.AgentToolSchema.str
import io.gatta.core.agent.model.AgentToolSchema.tool
import org.json.JSONArray

internal object AgentBrowserToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools.put(
            tool(
                "browser_use",
                "操作 Gatta Core 共享的离屏 Agent 浏览器，不会切换到外部浏览器。动态网页只读时用 navigate_read 一次打开并读取；继续读当前页用 get_readable；交互用 observe 获取编号，再用 ref + observation_id 点选或输入。需要把 URI 显式交给外部应用时使用 open_uri。",
                props(
                    "action" to enumStr(
                        "本次唯一执行的浏览器动作。",
                        "navigate", "navigate_read", "get_readable", "get_text",
                        "find_elements", "observe", "click", "type", "scroll",
                        "screenshot", "get_page_info", "go_back", "go_forward",
                        "reload", "wait_for_selector",
                    ),
                    "url" to str("navigate 或 navigate_read 要访问的 URL。"),
                    "selector" to str("click、type、get_text、find_elements 或 wait_for_selector 使用的 CSS selector。"),
                    "ref" to int("click/type 的元素编号，配合 observation_id；不混用 CSS 或坐标。"),
                    "observation_id" to str("ref 所属的最新观察 ID（来自 observe 或 after）。"),
                    "observe_after" to bool("navigate/click/type/scroll 后附整套元素表；默认 false，动作后只回 page_state，编号在同一次浏览内继续可用。"),
                    "text" to str("type 要输入的文本。只会发送给工具，不会显示在运行摘要中。"),
                    "submit" to bool("type 输入后是否提交所在表单，默认 false。"),
                    "coordinate_x" to int("click 或 type 的视口 X 坐标，和 coordinate_y 一起使用。"),
                    "coordinate_y" to int("click 或 type 的视口 Y 坐标，和 coordinate_x 一起使用。"),
                    "amount" to int("scroll 的滚动像素量。"),
                    "direction" to enumStr("scroll 的滚动方向。", "up", "down"),
                    "offset" to int("navigate_read、get_readable 或 get_text 的文本起始偏移，默认 0。"),
                    "max_chars" to int("navigate_read、get_readable 或 get_text 最多返回的文本字符数。"),
                    "read_image" to bool("screenshot 时是否把截图附给模型直接查看，默认 true。"),
                    "timeout_ms" to int("navigate、navigate_read 或 wait_for_selector 的超时毫秒数。"),
                ),
                "action",
            ),
        )
    }
}
