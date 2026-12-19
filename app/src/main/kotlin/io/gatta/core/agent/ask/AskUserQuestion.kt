package io.gatta.core.agent.ask

import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine

/** 一次追问里的单个选项。 */
internal data class AskOption(
    /** 序号展示用，1 起。 */
    val index: Int,
    val label: String,
)

/** 一次追问里的单个问题。 */
internal data class AskQuestion(
    val title: String,
    val hint: String = "",
    /** 单选项；为空表示这题只接受补充输入。 */
    val options: List<AskOption> = emptyList(),
    /** 是否允许在同一题里多选。 */
    val multiSelect: Boolean = false,
)

/** 提交回来的答案。selected 是选项序号（1 起），note 是补充输入。 */
internal data class AskAnswer(
    val questionIndex: Int,
    val title: String,
    val selected: List<Int> = emptyList(),
    val selectedLabels: List<String> = emptyList(),
    val note: String = "",
) {
    fun hasContent(): Boolean = selected.isNotEmpty() || note.isNotBlank()

    /** 拼成给模型看的一行答案。 */
    fun render(): String = buildString {
        append(title.trim())
        append("：")
        when {
            selectedLabels.isNotEmpty() && note.isNotBlank() ->
                append(selectedLabels.joinToString("、") + "；补充：" + note.trim())
            selectedLabels.isNotEmpty() -> append(selectedLabels.joinToString("、"))
            note.isNotBlank() -> append(note.trim())
            else -> append("（跳过）")
        }
    }
}

/** 正在等待回答的一整组追问。 */
internal data class PendingAsk(
    val requestId: String,
    val questions: List<AskQuestion>,
    val createdAt: Long,
) {
    val questionCount: Int get() = questions.size
}

/** 追问卡片的完整交互状态；pending 为 null 表示当前没有待答卡片。 */
internal data class AskCardState(
    val pending: PendingAsk? = null,
    val currentIndex: Int = 0,
    /** 题号 -> 已选选项序号。 */
    val selections: Map<Int, Set<Int>> = emptyMap(),
    /** 题号 -> 补充输入。 */
    val notes: Map<Int, String> = emptyMap(),
    /** 已提交的最近一组答案，用于在对话里回显。 */
    val submitted: List<AskAnswer> = emptyList(),
) {
    val question: AskQuestion? get() = pending?.questions?.getOrNull(currentIndex)
    val total: Int get() = pending?.questions?.size ?: 0
    val isFirst: Boolean get() = currentIndex <= 0
    val isLast: Boolean get() = currentIndex >= total - 1

    fun selectionOf(index: Int): Set<Int> = selections[index].orEmpty()
    fun noteOf(index: Int): String = notes[index].orEmpty()

    /** 当前题是否有内容可提交。 */
    fun currentHasContent(): Boolean =
        selectionOf(currentIndex).isNotEmpty() || noteOf(currentIndex).isNotBlank()

    /** 把已填内容做成提交列表，空题自动丢弃。 */
    fun toAnswers(): List<AskAnswer> {
        val pendingNow = pending ?: return emptyList()
        return pendingNow.questions.mapIndexed { index, question ->
            val picked = selections[index].orEmpty().sorted()
            AskAnswer(
                questionIndex = index,
                title = question.title,
                selected = picked,
                selectedLabels = picked.mapNotNull { one ->
                    question.options.firstOrNull { it.index == one }?.label
                },
                note = notes[index].orEmpty().trim(),
            )
        }.filter { it.hasContent() }
    }
}

/**
 * 追问的进程内信箱。
 *
 * 工具线程调用 [openAndAwait] 挂起等待，界面线程调用 [submit] 或 [skipAll] 唤醒。
 * 多并发会话下若新追问覆盖旧追问，会先安全唤醒旧协程（返回空答案），杜绝协程永久悬挂。
 */
internal object AskUserQuestionHub {
    private val lock = Any()
    private val mutableState = MutableStateFlow(AskCardState())
    private var state: AskCardState = AskCardState()
    private var waiter: CancellableContinuation<List<AskAnswer>>? = null
    private var counter = 0

    val flow: StateFlow<AskCardState> get() = mutableState

    fun current(): AskCardState = synchronized(lock) { state }

    /** 挂起等待用户回答；调用方所在线程不占用界面。 */
    suspend fun openAndAwait(requestId: String, questions: List<AskQuestion>): List<AskAnswer> =
        suspendCancellableCoroutine { continuation ->
            val superseded: CancellableContinuation<List<AskAnswer>>?
            synchronized(lock) {
                superseded = waiter
                state = AskCardState(
                    pending = PendingAsk(
                        requestId = requestId,
                        questions = questions,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
                waiter = continuation
                mutableState.value = state
            }
            if (superseded != null && superseded.isActive) {
                superseded.resume(emptyList())
            }
            continuation.invokeOnCancellation {
                synchronized(lock) {
                    if (waiter === continuation) {
                        waiter = null
                        state = AskCardState()
                        mutableState.value = state
                    }
                }
            }
        }

    fun updateCard(transform: (AskCardState) -> AskCardState) {
        synchronized(lock) {
            state = transform(state)
            mutableState.value = state
        }
    }

    /** 用户提交：唤醒等待方把答案送回模型，卡片收起。 */
    fun submit(answers: List<AskAnswer>) {
        val target: CancellableContinuation<List<AskAnswer>>?
        val result: List<AskAnswer>
        synchronized(lock) {
            if (state.pending == null) return
            result = answers.ifEmpty { state.toAnswers() }
            target = waiter
            waiter = null
            state = AskCardState(submitted = result)
            mutableState.value = state
        }
        if (target != null && target.isActive) {
            target.resume(result)
        }
    }

    /** 用户点「跳过所有」：回一组空答案。 */
    fun skipAll() {
        submit(emptyList())
    }

    /** 仅当当前卡片就是指定 requestId 时才关闭并唤醒等待方，避免误取消后续新卡片。 */
    fun cancel(requestId: String) {
        val target: CancellableContinuation<List<AskAnswer>>?
        synchronized(lock) {
            if (state.pending?.requestId != requestId) return
            target = waiter
            waiter = null
            state = AskCardState()
            mutableState.value = state
        }
        if (target != null && target.isActive) {
            target.resume(emptyList())
        }
    }

    fun clear() {
        val pendingWaiter: CancellableContinuation<List<AskAnswer>>?
        synchronized(lock) {
            pendingWaiter = waiter
            waiter = null
            state = AskCardState()
            mutableState.value = state
        }
        if (pendingWaiter != null && pendingWaiter.isActive) {
            pendingWaiter.resume(emptyList())
        }
    }

    fun nextRequestId(): String {
        synchronized(lock) {
            counter++
            return "ask_$counter"
        }
    }
}
