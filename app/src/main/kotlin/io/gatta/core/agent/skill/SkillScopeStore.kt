package io.gatta.core.agent.skill

import android.content.Context

/**
 * 会话级的 Skills 开关。
 *
 * 全局开关在 `skill_registry` 表里（由 AgentSkillsStore 管）。这里只管
 * 「某个会话额外关掉了哪些」——用 SharedPreferences，不动数据库。
 * 为一个开关去改 Room 表结构和迁移，代价和风险都不成比例。
 *
 * 语义是「减」不是「覆盖」：
 * - 全局关掉的技能，这个会话一定也不生效
 * - 全局开着、但本会话划掉的，本会话不生效
 * - 新装的技能默认继承全局，用户不用回来重新勾一遍
 *
 * conversationId 为空（还没进会话）时一律返回空集合，等于「全部继承全局」。
 */
object SkillScopeStore {

    private const val FILE = "skill_scope"
    private const val SEP = ","

    fun disabledFor(context: Context, conversationId: String?): Set<String> {
        if (conversationId.isNullOrBlank()) return emptySet()
        val raw = prefs(context).getString(conversationId, null) ?: return emptySet()
        return raw.split(SEP).filter { it.isNotBlank() }.toSet()
    }

    fun isEnabled(context: Context, conversationId: String?, skillId: String): Boolean =
        skillId !in disabledFor(context, conversationId)

    fun setEnabled(context: Context, conversationId: String?, skillId: String, enabled: Boolean) {
        if (conversationId.isNullOrBlank()) return
        val current = disabledFor(context, conversationId).toMutableSet()
        if (enabled) current.remove(skillId) else current.add(skillId)
        prefs(context).edit().putString(conversationId, current.joinToString(SEP)).apply()
    }

    /** 会话被删掉时把它的设置一起丢掉，别在盘上留一堆孤儿键。 */
    fun clear(context: Context, conversationId: String) {
        if (conversationId.isBlank()) return
        prefs(context).edit().remove(conversationId).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
