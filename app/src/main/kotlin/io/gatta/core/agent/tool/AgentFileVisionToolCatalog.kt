package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONArray

/** 文件路径到模型视觉输入的通用能力，不依赖任何个人数据 Provider。 */
internal object AgentFileVisionToolCatalog {
    val names = setOf("read_image")

    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.tool(
                name = "read_image",
                description = "读取用户指定路径或系统相册 URI 中的一张图片，并作为视觉输入提供给模型。同一轮最多调用一次；需要查看多张图片时，等待当前图片返回并观察后，再在下一轮读取下一张。",
                properties = AgentToolSchema.props(
                    "path" to AgentToolSchema.str("任意绝对图片路径、file URI 或系统相册 content URI；本机路径由 Root 读取", maxLength = 1_024),
                ),
                "path",
            ),
        )
    }
}
