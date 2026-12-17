package io.gatta.core.agent.tool

import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeTier
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `identity` 参数级抬升的护栏。
 *
 * 对应的缺陷：`terminal` / `terminal_job` / `terminal_daemon` 注册在 PARTIAL，
 * 按工具名折成 NONE。但 `identity=root` 是显式的 uid 0 请求——
 * 判据层看不见它，于是放行，执行层真去 `su` 才失败。
 *
 * [实测 2026-11-22] 降级演练第 2 条：`terminal` + `identity=root`
 * 回 `required_tier=none`、`current_tier=root_persist`，措辞再怎么修也还是假话，
 * 因为档位本身就算错了。
 */
class TerminalIdentityEscalationTest {
    private val rootPersist = PrivilegeProfile(tier = PrivilegeTier.ROOT_PERSIST)
    private val none = PrivilegeProfile(tier = PrivilegeTier.NONE)

    /** 显式 root：必须抬到 ROOT_TEMP，没有 root 的设备上就该被拦住。 */
    @Test
    fun explicitRootIdentityRequiresRootTemp() {
        val args = JSONObject().put("identity", "root")
        assertEquals(
            PrivilegeTier.ROOT_TEMP,
            AgentToolRequirements.effectiveRequiredTier("terminal", args),
        )
        // 没有 root：判据必须拦，而不是放行后到执行层才失败。
        assertTrue(AgentToolRequirements.rootDenied("terminal", args, none))
        // 有永久 root：照常放行。
        assertFalse(AgentToolRequirements.rootDenied("terminal", args, rootPersist))
    }

    /** 三个终端工具都要覆盖，别只补了 terminal。 */
    @Test
    fun allTerminalToolsHonourIdentity() {
        val args = JSONObject().put("identity", "root")
        listOf("terminal", "terminal_job", "terminal_daemon").forEach { name ->
            assertEquals(
                name,
                PrivilegeTier.ROOT_TEMP,
                AgentToolRequirements.effectiveRequiredTier(name, args),
            )
        }
    }

    /**
     * 不填 identity：不得抬升。
     *
     * 执行层会按实际可用性挑身份（`identityFor()`：有 root 就 root、没有就 user），
     * 判据层若预先要求 root，会给真有 root 的设备平白加门槛，
     * 更会把「默认能降级」这个设计抹掉。
     */
    @Test
    fun absentIdentityKeepsDefaultRequirement() {
        val args = JSONObject()
        assertEquals(
            PrivilegeTier.NONE,
            AgentToolRequirements.effectiveRequiredTier("terminal", args),
        )
        assertFalse(AgentToolRequirements.rootDenied("terminal", args, none))
    }

    /** 显式 user：同样是降级路径，不得抬升。 */
    @Test
    fun explicitUserIdentityKeepsDefaultRequirement() {
        val args = JSONObject().put("identity", "user")
        assertEquals(
            PrivilegeTier.NONE,
            AgentToolRequirements.effectiveRequiredTier("terminal", args),
        )
    }

    /** 大小写不该影响判定。 */
    @Test
    fun identityComparisonIsCaseInsensitive() {
        val args = JSONObject().put("identity", "ROOT")
        assertEquals(
            PrivilegeTier.ROOT_TEMP,
            AgentToolRequirements.effectiveRequiredTier("terminal", args),
        )
    }

    /** 不认识的工具名不受影响，避免误伤别的工具。 */
    @Test
    fun otherToolsAreUnaffected() {
        val args = JSONObject().put("identity", "root")
        assertEquals(
            PrivilegeTier.NONE,
            AgentToolRequirements.effectiveRequiredTier("read_file", args),
        )
    }

    /**
     * 拒绝回执要如实说清差哪一档。
     * 这是本次修正的主诉：原先回的是「需要应用权限」，模型据此以为自己不用 root。
     */
    @Test
    fun denialNamesTheRealShortfall() {
        val args = JSONObject().put("identity", "root")
        val body = JSONObject(
            AgentToolRequirements.denialJson("terminal", args, none)
        )
        assertEquals("PRIVILEGE_INSUFFICIENT", body.getString("code"))
        assertEquals("root_temp", body.getString("required_tier"))
        assertEquals("none", body.getString("current_tier"))
        val message = body.getString("message")
        // 「当前只有应用权限」这句是对的，说的是现状；要防的是把「应用权限」
        // 当成「需要什么」。所以查句式，不查关键词出现与否。
        assertTrue(message.startsWith("此操作需要临时 Root"))
        assertTrue(message.contains("当前只有应用权限"))
    }
}
