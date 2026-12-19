package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema.bool
import io.gatta.core.agent.model.AgentToolSchema.enumStr
import io.gatta.core.agent.model.AgentToolSchema.int
import io.gatta.core.agent.model.AgentToolSchema.props
import io.gatta.core.agent.model.AgentToolSchema.str
import io.gatta.core.agent.model.AgentToolSchema.tool
import org.json.JSONArray

/** 文本输入、等待与系统操作工具 schema。 */
internal object AgentTextSystemToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools
            .put(
                tool(
                    "type_text",
                    "向输入框写入文本，结果会读回校验。默认 mode=replace 把整个输入框替换为 text，text 为空即清空；" +
                        "mode=append 在当前光标处插入。指定 index 时写入该 editable 节点，不必先点击；不指定时写入当前输入焦点。" +
                        "submit=true 写入后按输入法回车，用于搜索、发送；结果 submitted=false 时说明文本已写入但未提交，改为点击发送按钮，不要重复输入。" +
                        "中文、emoji、长文本都直接传入，无需借助剪贴板。",
                    props(
                        "text" to str(maxLength = 4_000),
                        "mode" to enumStr("replace 整体替换（默认），append 在光标处插入。", "replace", "append"),
                        "index" to int("可选，editable 节点 index；仅 replace 可用，必须同时传入同一次观察的 observation_id。"),
                        "observation_id" to str("指定 index 时必传，与 index 来自同一次最近的观察。"),
                        "submit" to bool("写入后按输入法回车提交，默认 false。"),
                    ),
                    "text",
                ),
            )
            .put(
                tool(
                    "set_clipboard",
                    "把文本写入系统剪贴板。适合准备粘贴长文本、中文、emoji 或特殊字符。",
                    props("text" to str(maxLength = 20_000)),
                    "text",
                ),
            )
            .put(tool("get_clipboard", "读取系统剪贴板文本。Android 版本或后台限制可能导致读取失败。"))
            .put(
                tool(
                    "press_key",
                    "按系统按键或全局动作。BACK/HOME/RECENTS/NOTIFICATIONS/QUICK_SETTINGS 优先走无障碍全局动作；ENTER 优先走输入法回车。",
                    props("button" to enumStr(null, "BACK", "HOME", "ENTER", "RECENTS", "PASTE", "NOTIFICATIONS", "QUICK_SETTINGS")),
                    "button",
                ),
            )
            .put(
                tool(
                    "wait",
                    "等待一段时间，让动画、网络加载或页面跳转完成。不要用它代替 wait_for_text/wait_for_package 的可验证等待。",
                    props("duration_ms" to int("等待时长，100 到 30000，默认 1000。")),
                ),
            )
            .put(
                tool(
                    "wait_for_text",
                    "等待当前屏幕出现指定文本或描述，适合点击后确认页面已到达、列表加载完成、弹窗出现。",
                    props(
                        "text" to str(),
                        "timeout_ms" to int("最长等待时间，500 到 60000，默认 10000。"),
                        "include_desc" to bool("是否匹配 content-desc，默认 true。"),
                        "match" to enumStr("匹配方式，默认 contains。", "contains", "exact", "prefix", "regex"),
                    ),
                    "text",
                ),
            )
            .put(
                tool(
                    "wait_for_package",
                    "等待指定 Android package 到前台，适合 launch_app/open_uri 后确认目标应用已打开。",
                    props(
                        "package_name" to str(),
                        "timeout_ms" to int("最长等待时间，500 到 60000，默认 10000。"),
                    ),
                    "package_name",
                ),
            )
            .put(
                tool(
                    "open_system_panel",
                    "打开通知栏或快捷设置面板。",
                    props("panel" to enumStr(null, "notifications", "quick_settings")),
                    "panel",
                ),
            )
    }
}
