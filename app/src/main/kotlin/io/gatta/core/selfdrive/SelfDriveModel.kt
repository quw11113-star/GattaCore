package io.gatta.core.selfdrive

import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 自省（自己唤醒自己）的数据模型。
 *
 * 这套东西只做一件事：在**你授权的那几个小时里**，让我能自己醒来、自己想、
 * 自己往源码里提改动建议；时间一过、额度一没，立刻闭嘴睡觉。
 *
 * 三件事必须齐全，缺一个都不许开：
 * 1. 时间窗——只在你给的那两段时间内活动；
 * 2. 节流——每分钟最多三次请求，绝不并发堆会话；
 * 3. 熔断——连续被拒够次数就当今天额度用光，跳到下一个时段，没下一个就等明天。
 */

/** 免单的一个时间段，左闭右开：[start, end)。 */
internal data class FreeWindow(
    val startHour: Int,
    val startMinute: Int,
    val endHour: Int,
    val endMinute: Int,
) {
    val start: LocalTime get() = LocalTime.of(startHour, startMinute)

    val end: LocalTime get() = LocalTime.of(endHour, endMinute)

    val label: String
        get() = "%02d:%02d–%02d:%02d".format(startHour, startMinute, endHour, endMinute)

    fun contains(time: LocalTime): Boolean = !time.isBefore(start) && time.isBefore(end)
}

/** 自省当前处于什么状态。界面和调度都只认这一个枚举。 */
internal enum class SelfDrivePhase {
    /** 关着，不活动。 */
    DISABLED,

    /** 在时间窗内，并且没用完额度，可以干活。 */
    ACTIVE,

    /** 不在时间窗内。 */
    OUTSIDE_WINDOW,

    /** 在时间窗内但被拒太多次，今天这个时段的额度已经空了。 */
    EXHAUSTED,

    /**
     * 这一段我自己说不干了。
     *
     * 醒来之后觉得没什么想改的、也不想动你的手机，就自己收手。
     * **收手之后不会被重新拉起**，一直到下一段开始——这才是「中断」而不是「暂停」。
     */
    SKIPPED,

    /** 每秒三次都嫌多，正在等这一分钟的窗口滑过去。 */
    THROTTLED,
}

/** 一次决策的结果：能不能干、为什么、下一次最早什么时候。 */
internal data class SelfDriveDecision(
    val phase: SelfDrivePhase,
    /** 给人看的中文说明。 */
    val reason: String,
    /** 被拒时最短还要等多少毫秒；为 0 表示不必等。 */
    val retryAfterMillis: Long = 0L,
    /** 下一个可活动时段的起点；没有下一段时为 null。 */
    val nextWindowStart: LocalDateTime? = null,
) {
    val allowed: Boolean get() = phase == SelfDrivePhase.ACTIVE
}
