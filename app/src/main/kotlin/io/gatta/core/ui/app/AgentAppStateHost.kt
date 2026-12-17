package io.gatta.core.ui.app

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * App 级状态宿主。
 *
 * **只做一件事：把 [AgentAppViewModel] 取到 UI 树里能拿到的地方，不在里面放任何逻辑。**
 *
 * 为什么不直接把 `viewModel<AgentAppViewModel>()` 写进 [AgentAppRoot]：
 * 因为 [AgentAppRoot] 是旧导航的宿主，state 和 backStack 长在同一个 composable 里。
 * 新骨架要复用同一份 state，就必须把它从旧导航里提出来——
 * 提出来的位置放在这里，旧骨架和新骨架各自取用，谁都不拥有谁。
 *
 * 读法：
 * ```
 * val host = rememberAgentAppStateHost()
 * host.viewModel   // 全套 store、terminal、kimiWeb 等
 * host.state       // 对话 / 任务 / 会话面板的单一状态源
 * ```
 *
 * 注意：这里返回的对象与 `viewModel()` 同源（同一个 ViewModelStoreOwner），
 * 所以旧骨架内部再调一次 `viewModel<AgentAppViewModel>()` 拿到的仍是同一实例，
 * 配置变更不会产生两份状态。
 */
internal class AgentAppStateHost(
    val viewModel: AgentAppViewModel,
) {
    val state: AgentAppState get() = viewModel.state
}

/**
 * 取当前 Activity 作用域的 [AgentAppStateHost]。
 *
 * 这一步不引入新的生命周期、不新建 ViewModel、不注册任何副作用；
 * 它等价于把原来写在 [AgentAppRoot] 第 166 行的 `viewModel<AgentAppViewModel>()`
 * 搬到可以被外部调用的地方。
 */
@Composable
internal fun rememberAgentAppStateHost(): AgentAppStateHost {
    val appViewModel = viewModel<AgentAppViewModel>()
    return AgentAppStateHost(appViewModel)
}
