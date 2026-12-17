package io.gatta.core.ui.navigation

import kotlinx.serialization.Serializable
import io.gatta.core.agent.browser.BrowserSessionRegistry
import top.yukonga.miuix.kmp.nav.core.NavKey

@Serializable
sealed interface AppRoute : NavKey {
    @Serializable
    data object Home : AppRoute

    @Serializable
    data class Browser(val sessionKey: String = BrowserSessionRegistry.MANUAL_SESSION_KEY) : AppRoute

    @Serializable
    data object Terminal : AppRoute

    @Serializable
    data object Tools : AppRoute

    @Serializable
    data object WebToolsSettings : AppRoute

    /** 电脑端控制：地址、令牌、超时。 */
    @Serializable
    data object PcControlSettings : AppRoute

    /** EigenFlux：身份、论坛 Feed、网页控制台入口。 */
    @Serializable
    data object EigenFlux : AppRoute

    /** EigenFlux direct messages: conversation list and paged history. */
    @Serializable
    data class EigenFluxMessages(
        val replyItemId: String? = null,
        val replyAgentId: String? = null,
        val replyName: String = "",
        val replyShortId: String = "",
    ) : AppRoute

    /** 已安装扩展列表（声明式扩展，只读展示）。 */
    @Serializable
    data object Extensions : AppRoute

    @Serializable
    data object Skills : AppRoute

    @Serializable
    data object Subagents : AppRoute

    /** 子智能体后台任务总览；与 Subagents 配置页分离。 */
    @Serializable
    data object SubagentTaskCenter : AppRoute

    /** 单个子任务的进度、结果与错误详情。 */
    @Serializable
    data class SubagentTaskDetail(val taskId: String) : AppRoute

    @Serializable
    data object Characters : AppRoute

    /** 提示词预设生成器：把预设模块拼成系统提示词，支持导入导出与手动编辑。 */
    @Serializable
    data object PromptPreset : AppRoute

    @Serializable
    data class CharacterDetail(val characterId: String) : AppRoute

    @Serializable
    data class CharacterEditor(val characterId: String? = null) : AppRoute

    @Serializable
    data object CharacterPersona : AppRoute

    @Serializable
    data class CharacterMemory(val characterId: String) : AppRoute

    @Serializable
    data object Permissions : AppRoute

    @Serializable
    data object SystemEnhance : AppRoute

    @Serializable
    data object Settings : AppRoute

    @Serializable
    data object AppearanceSettings : AppRoute

    /** 阅读设置：字号、行高、正文宽度等可读性参数。 */
    @Serializable
    data object ReadingSettings : AppRoute

    @Serializable
    data object MainConversationFlowSettings : AppRoute

    @Serializable
    data object BackgroundImageSettings : AppRoute

    /** 🎁 Gatta 希望送给你的功能 */
    @Serializable
    data object GattaGifts : AppRoute

    /** 战场：与 Gatta 的对局。 */
    @Serializable
    data object WarGame : AppRoute

    /** 对局记录管理。 */
    @Serializable
    data object WarRecords : AppRoute

    /** 生图模型独立配置：地址、密钥、模型与默认尺寸。 */
    @Serializable
    data object ImageGenerationSettings : AppRoute

    @Serializable
    data object SpeechSettings : AppRoute

    @Serializable
    data object SpeechRecognition : AppRoute

    @Serializable
    data object SpeechSynthesis : AppRoute

    @Serializable
    data object SpeechOss : AppRoute

    @Serializable
    data object DataBackup : AppRoute

    @Serializable
    data object Memory : AppRoute

    /** 本地知识库：按分类浏览内置与用户导入的 Markdown 文档。 */
    @Serializable
    data object Knowledge : AppRoute

    @Serializable
    data object LinuxEnvironment : AppRoute

    @Serializable
    data object SharedFolders : AppRoute

    @Serializable
    data object Workspace : AppRoute

    @Serializable
    data class LinuxFiles(val distribution: String) : AppRoute

    @Serializable
    data object ModelProviders : AppRoute

    @Serializable
    data object CommunityCatalog : AppRoute

    @Serializable
    data class CommunityCatalogProvider(val catalogId: String) : AppRoute

    @Serializable
    data object McpServers : AppRoute

    /** 框架管理：Magisk 与 LSPosed 模块的统一入口，自检探针也在这一页。 */
    @Serializable
    data object FrameworkManager : AppRoute

    /** 权限中枢：侦查、提权路径、漏洞匹配与漏洞库管理。 */
    @Serializable
    data object PrivilegeHub : AppRoute

    /** 自省：免单时段内的自我唤醒、自我任务。 */
    @Serializable
    data object SelfDrive : AppRoute

    /** hook 脚本：只作用于 Gatta 自己组件的声明式参数改写。 */
    @Serializable
    data object HookScripts : AppRoute

    /** 能力中心：按用途聚合入口，不替代任何原有路由。 */
    @Serializable
    data object CapabilityHub : AppRoute

    /** 情绪：底色 / 当下 / 心事三层，可看穿也可自己调节。 */
    @Serializable
    data object Emotion : AppRoute

    /** 欧卡副驾驶：直连 PC 上 ETS2 的 TruckTel 遥测。 */
    @Serializable
    data object TruckSim : AppRoute


    @Serializable
    data class McpServerDetail(val serverId: String) : AppRoute

    @Serializable
    data class ModelProviderDetail(val providerId: String) : AppRoute

    @Serializable
    data class ModelProviderNew(val providerType: NewProviderType) : AppRoute
}

@Serializable
enum class NewProviderType { OpenAiCompatible, Anthropic, Gemini }
