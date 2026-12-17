package io.gatta.core.agent.prompt

import io.gatta.core.config.Prefs
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 把设备本地时间注入本轮用户消息。
 *
 * 为什么放在用户消息里而不是系统提示里：系统提示一动，后面全部历史就失去缓存；
 * 用户消息本来就是每轮不同的尾部，加在这里不额外制造未命中。
 *
 * 这条对应 KB `04-history/02-stale-and-todo.md` P2-7 的「提示词里自动注入当前时间」，
 * 起因是模型算错过时间。用户提到「刚才」「昨天」「两小时后」这类相对时间时，
 * 有确定基准就不用为了取时间再多跑一次 `get_current_context`。
 *
 * 角色会话直接让路：剧情时间以人物设定为准，注入现实时间会和设定打架。
 */
internal object CurrentTimePreprocessor : PromptPreprocessor {
    override val id: String = "current-time"

    override val prefsKey: String? = Prefs.Keys.AGENT_PREPROCESS_CURRENT_TIME

    private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    override fun process(input: PromptPreprocessInput): String? {
        if (input.roleplay) return null
        // 同一轮里时区可能被系统改过；按本轮传入的时区算，不缓存结果。
        val local = ZonedDateTime.ofInstant(Instant.ofEpochMilli(input.nowMillis), input.zoneId)
        return buildString {
            append("当前时间：")
            append(local.format(timeFormatter))
            append("（")
            append(weekdayName(local.dayOfWeek))
            append("，")
            append(input.zoneId.id)
            append("，设备本地时间）。")
            append("用户说「刚才」「昨天」「半小时后」时以此为基准回推，不必再单独取一次时间。")
        }
    }

    private fun weekdayName(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "星期一"
        DayOfWeek.TUESDAY -> "星期二"
        DayOfWeek.WEDNESDAY -> "星期三"
        DayOfWeek.THURSDAY -> "星期四"
        DayOfWeek.FRIDAY -> "星期五"
        DayOfWeek.SATURDAY -> "星期六"
        DayOfWeek.SUNDAY -> "星期日"
    }
}
