package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema
import io.gatta.core.agent.model.AgentToolSchema.enumStr
import io.gatta.core.agent.model.AgentToolSchema.int
import io.gatta.core.agent.model.AgentToolSchema.props
import io.gatta.core.agent.model.AgentToolSchema.str
import io.gatta.core.agent.model.AgentToolSchema.tool
import org.json.JSONArray

/** 屏幕手势与节点交互工具 schema。 */
internal object AgentGestureToolCatalog {
    private const val OBS_ID_DESC = "与 index 来自同一次最近 observe_screen 的 observation_id。"
    private const val AMOUNT_DESC = "page 约翻一屏（默认），small 只露出少量新内容，用于把目标项微调进视野。"

    fun appendTo(tools: JSONArray) {
        tools
            .put(
                tool(
                    "tap",
                    "点击坐标。能用节点时优先 tap_element；看截图定位时用 coordinate_space=normalized（0–999），坐标来自 ui_nodes 时用 screen。",
                    props("x" to int(), "y" to int(), "coordinate_space" to AgentToolSchema.coordinateSpace()),
                    "x", "y", "coordinate_space",
                ),
            )
            .put(
                tool(
                    "tap_area",
                    "点击矩形区域中心。大按钮、大列表项和可见文字区域优先用这个工具；坐标系同 tap，必须显式填写 coordinate_space。",
                    props(
                        "x1" to int(), "y1" to int(), "x2" to int(), "y2" to int(),
                        "coordinate_space" to AgentToolSchema.coordinateSpace(),
                    ),
                    "x1", "y1", "x2", "y2", "coordinate_space",
                ),
            )
            .put(
                tool(
                    "tap_element",
                    "点击指定观察快照中的 UI 节点。index 与 observation_id 必须来自同一次最近的 observe_screen；若观察已过期，先重新观察。Runtime 会在执行前确认 Gatta Core 无障碍服务已经连接。",
                    props(
                        "index" to int("同一次 observe_screen 返回的 UI 节点 index。"),
                        "observation_id" to str(OBS_ID_DESC),
                    ),
                    "index", "observation_id",
                ),
            )
            .put(
                tool(
                    "long_press",
                    "长按坐标。能用节点时优先 long_press_element；坐标系同 tap，必须显式填写 coordinate_space。",
                    props(
                        "x" to int(), "y" to int(),
                        "duration_ms" to int("长按时长，300 到 3000，默认 800"),
                        "coordinate_space" to AgentToolSchema.coordinateSpace(),
                    ),
                    "x", "y", "coordinate_space",
                ),
            )
            .put(
                tool(
                    "long_press_element",
                    "长按指定观察快照中的 UI 节点。index 与 observation_id 必须来自同一次最近的 observe_screen；若观察已过期，先重新观察。Runtime 会在执行前确认 Gatta Core 无障碍服务已经连接。",
                    props(
                        "index" to int("同一次 observe_screen 返回的 UI 节点 index。"),
                        "observation_id" to str(OBS_ID_DESC),
                        "duration_ms" to int("长按时长，300 到 3000，默认 800"),
                    ),
                    "index", "observation_id",
                ),
            )
            .put(
                tool(
                    "swipe",
                    "从一个坐标拖到另一个坐标（手指方向），用于拖动滑块、轮播、地图等精确手势。浏览列表请用 scroll。坐标系同 tap，必须显式填写 coordinate_space。",
                    props(
                        "x1" to int(), "y1" to int(), "x2" to int(), "y2" to int(),
                        "duration_ms" to int("滑动时长，100 到 2000，默认 500"),
                        "coordinate_space" to AgentToolSchema.coordinateSpace(),
                    ),
                    "x1", "y1", "x2", "y2", "coordinate_space",
                ),
            )
            .put(
                tool(
                    "scroll",
                    "按内容浏览方向滚动当前屏幕的主列表：down 显示下方内容，up 显示上方内容，left/right 同理。结果里 moved=false 且 at_boundary=true 表示已到底，换方向或结束；页面有多个列表时用 scroll_element 指定目标。",
                    props(
                        "direction" to enumStr(null, "up", "down", "left", "right"),
                        "amount" to enumStr(AMOUNT_DESC, "page", "small"),
                    ),
                    "direction",
                ),
            )
            .put(
                tool(
                    "scroll_element",
                    "按内容浏览方向滚动指定观察快照中的可滚动 UI 节点：down 显示下方内容，up 显示上方内容，left 显示左侧内容，right 显示右侧内容。index 与 observation_id 必须来自同一次最近的 observe_screen；若观察已过期，先重新观察。Runtime 会在执行前确认 Gatta Core 无障碍服务已经连接。",
                    props(
                        "index" to int("同一次 observe_screen 返回的可滚动 UI 节点 index。"),
                        "observation_id" to str(OBS_ID_DESC),
                        "direction" to enumStr("内容浏览方向；down 显示下方内容，up 显示上方内容。", "up", "down", "left", "right"),
                        "amount" to enumStr(AMOUNT_DESC, "page", "small"),
                    ),
                    "index", "observation_id", "direction",
                ),
            )
    }
}
