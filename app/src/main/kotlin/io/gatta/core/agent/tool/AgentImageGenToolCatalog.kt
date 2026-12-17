package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema

import org.json.JSONArray
import org.json.JSONObject

/**
 * 声明图像生成工具。
 *
 * 参数刻意做小：只需要 prompt，其余都有合理默认。
 * 尺寸和数量可选，避免模型为了填参数去猜。
 *
 * [images] 是图生图的入口：带上参考图就走图像编辑端点，
 * 用来保持角色、服饰、画风或构图一致，而不是每次靠纯文本重画。
 */
internal object AgentImageGenToolCatalog {
    const val TOOL_NAME = "generate_image"

    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = TOOL_NAME,
                description = "Generate an image from a text prompt and save it to the device photo gallery. " +
                    "Use this whenever the user asks you to draw, paint, design, or produce a picture. " +
                    "The provider and model are configured in settings; you do not choose them here. " +
                    "When the user supplies reference pictures and wants the same character, outfit, style or composition kept, " +
                    "pass their pictures in `images` so the tool runs image-to-image instead of pure text-to-image. " +
                    "Generation usually takes 20-60 seconds. Returns the saved album paths and the mode actually used.",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put(
                                "prompt",
                                JSONObject()
                                    .put("type", "string")
                                    .put("maxLength", 4000)
                                    .put(
                                        "description",
                                        "What to draw, and how each reference should be used. " +
                                            "Write it in the language the model handles best, usually English for Western models " +
                                            "and Chinese for domestic ones. Include subject, style, composition, lighting and mood.",
                                    ),
                            )
                            .put(
                                "images",
                                JSONObject()
                                    .put("type", "array")
                                    .put("maxItems", 4)
                                    .put(
                                        "description",
                                        "Reference pictures for image-to-image. Each item may be an album content URI, " +
                                            "an absolute file path, a file URI or a direct image URL. " +
                                            "Use it whenever the user points at specific pictures to keep a character, outfit, " +
                                            "style or scene consistent. Omit for plain text-to-image.",
                                    )
                                    .put(
                                        "items",
                                        JSONObject()
                                            .put("type", "string")
                                            .put("maxLength", 1024),
                                    ),
                            )
                            .put(
                                "count",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("minimum", 1)
                                    .put("maximum", 4)
                                    .put("description", "How many images to generate. Default 1, maximum 4."),
                            )
                            .put(
                                "size",
                                JSONObject()
                                    .put("type", "string")
                                    .put(
                                        "description",
                                        "Output size such as 1024x1024, 1024x1536 or 1536x1024. " +
                                            "Omit to use the size configured in settings.",
                                    ),
                            ),
                    )
                    .put("required", JSONArray().put("prompt")),
            ),
        )
    }
}
