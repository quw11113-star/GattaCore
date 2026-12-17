package io.gatta.core.agent.tool

import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeTier
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 执行期特权失败的改写护栏。
 *
 * 这里的坑是措辞：前置判据说「需要 X、当前只有 Y」永远是真的，
 * 因为它就是拿 Y 去比 X。执行期不是——判据已经放行，失败在下游，
 * profile 里的 Y 可能是过时结论，甚至可能比 X 还高。
 *
 * [实测 2026-11-22] 降级演练里拼出过「此操作需要应用权限，当前只有永久 Root，
 * 本次未执行」：需要 0 档、手上有 3 档、却说没执行。
 */
class ExecutionDenialNormalizationTest {
    private val rootPersist = PrivilegeProfile(tier = PrivilegeTier.ROOT_PERSIST)
    private val shell = PrivilegeProfile(tier = PrivilegeTier.SHELL)

    @Test
    fun reportedTierBelowRequiredTellsShortfall() {
        val raw = JSONObject()
            .put("ok", false)
            .put("code", "ROOT_REQUIRED")
            .put("message", "此操作需要设备 Root 权限")
            .toString()
        val out = JSONObject(
            AgentToolRequirements.normalizeExecutionDenial(
                name = "top_memory_apps",
                arguments = JSONObject(),
                profile = shell,
                raw = raw,
            )!!
        )
        assertEquals("PRIVILEGE_INSUFFICIENT", out.getString("code"))
        assertEquals("execution", out.getString("phase"))
        assertEquals("ROOT_REQUIRED", out.getString("execution_code"))
        assertTrue(out.getBoolean("tier_shortfall"))
        assertEquals("shell", out.getString("current_tier"))
        assertTrue(out.getString("message").contains("报告的当前档位"))
    }

    /** 报告档位不低于要求：不许编差额，要如实说成两套状态不一致。 */
    @Test
    fun reportedTierAtOrAboveRequiredDoesNotInventShortfall() {
        val raw = JSONObject().put("ok", false).put("code", "ROOT_REQUIRED").toString()
        val out = JSONObject(
            AgentToolRequirements.normalizeExecutionDenial(
                name = "top_memory_apps",
                arguments = JSONObject(),
                profile = rootPersist,
                raw = raw,
            )!!
        )
        assertFalse(out.getBoolean("tier_shortfall"))
        val message = out.getString("message")
        assertFalse("不能再说「当前只有」", message.contains("当前只有"))
        assertFalse("不能再说本次未执行", message.contains("本次未执行"))
        assertTrue(message.contains("报告档位与实际能力不一致"))
        assertEquals("root_persist", out.getString("current_tier"))
    }

    /** 已经成功的回执不许被改写。 */
    @Test
    fun successfulResultIsLeftAlone() {
        val raw = JSONObject().put("ok", true).put("count", 12).toString()
        assertNull(
            AgentToolRequirements.normalizeExecutionDenial(
                "top_memory_apps", JSONObject(), shell, raw,
            )
        )
    }

    /** 部分失败（整体 ok 为真）不许被改写。 */
    @Test
    fun partialFailureWithOkTrueIsLeftAlone() {
        val raw = JSONObject()
            .put("ok", true)
            .put("notice", "原始便签来源暂不可读，返回历史索引")
            .toString()
        assertNull(
            AgentToolRequirements.normalizeExecutionDenial(
                "search_notes", JSONObject(), shell, raw,
            )
        )
    }

    /** 与特权无关的失败码不碰。 */
    @Test
    fun unrelatedErrorCodesPassThrough() {
        val raw = JSONObject()
            .put("ok", false)
            .put("code", "INVALID_ARGUMENT")
            .put("message", "path 不能为空")
            .toString()
        assertNull(
            AgentToolRequirements.normalizeExecutionDenial(
                "read_file", JSONObject(), shell, raw,
            )
        )
    }

    /** 不认识这个工具名就不改写，交给原本的 TOOL_NOT_AVAILABLE 逻辑。 */
    @Test
    fun unknownToolIsNotRewritten() {
        val raw = JSONObject().put("ok", false).put("code", "ROOT_REQUIRED").toString()
        assertNull(
            AgentToolRequirements.normalizeExecutionDenial(
                "no_such_tool_xyz", JSONObject(), shell, raw,
            )
        )
    }

    /** 非 JSON 内容（纯文本回执）不碰。 */
    @Test
    fun nonJsonContentPassesThrough() {
        assertNull(
            AgentToolRequirements.normalizeExecutionDenial(
                "top_memory_apps", JSONObject(), shell, "Error: permission denied",
            )
        )
    }
}
