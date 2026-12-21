plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val releaseStoreFile = System.getenv("GATTA_RELEASE_STORE_FILE")
val releaseStorePassword = System.getenv("GATTA_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = System.getenv("GATTA_RELEASE_KEY_ALIAS")
val releaseKeyPassword = System.getenv("GATTA_RELEASE_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
).all { !it.isNullOrBlank() }

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// CI 对非发版构建传入提交号，按 SemVer 构建元数据追加为 +<sha>，不影响版本先后；本地与发版构建不传
val buildMetadata = providers.gradleProperty("gatta.buildMetadata").orNull?.takeIf { it.isNotBlank() }
require(buildMetadata == null || buildMetadata.matches(Regex("[0-9A-Za-z.-]+"))) {
    "gatta.buildMetadata 只能包含字母、数字、点和连字符"
}
val buildMetadataSuffix = buildMetadata?.let { "+$it" }.orEmpty()

android {
    namespace = "io.gatta.core"
    compileSdk = 37
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "io.gatta.core"
        minSdk = 33
        targetSdk = 37
        // versionCode 规则：yyyyMMdd + 两位当日序号（01 起），发版时随 versionName 一起手动递增。
        // 2026110101：战棋模块首发（框架 15 文件 + 界面 3 文件）+ 阅读设置
        // 2026110301：上下文预算与窗口学习 + hook 脚本（声明式，含 JS 求值预留位）
        // 2026110302：情绪系统（底色/当下/心事）+ 桌宠悬浮窗
        // 2026110303：战棋关闭思考防超时 + 桌宠工作态联动与点击反馈
        // 2026110304：双骨架通道 + 新导航骨架空壳（五分区，可一键切回）
        // 2026110704：欧卡中控台（车机仪表盘 + 虚拟车窗旋钮 + 输入通道探测 + 转向灯读回校验）
        // 2026110705：地图原点按 Parma 实测校准 + 瓦片跟随平移加载 + 跟随/自由切换；
        //             驾驶教练（超速/急刹/超转/低油告警）+ 驾驶风格档与行程历史
        // 2026110706：修转向灯卡死——切换类改 press（不留按住状态）、pulse 用 try/finally
        //             保证松手、校验只补发一次、连上后清场、设置里加「松开全部按键」
        // 2026110707：Skills 支持按对话单独开关（会话级禁用存 SharedPreferences，
        //             运行前按 conversationId 过滤，不动数据库表结构）
        // 2026110708：转向灯改为单发 press——读回校验撞上「灯本来就在闪」，
        //             误判成失败就补发，结果点了没反应或者闪两下
        // 2026110709：press 在 60fps 下经常漏帧（按钮亮着点了没反应），
        //             改回 hold 70ms + try/finally 保证松开，仍然不读回不补发
        // 2026110710：转向灯按住前后各清场、释放发两遍、界面每 3 秒兜底清一次；
        //             车窗旋钮从「无极跟手」改成「定格」——每格一个完整脉冲，
        //             并且所有输入命令走同一把锁串行，杜绝 hold/release 乱序
        // 2026110711：撤掉手机端的开关按钮与车窗旋钮，改成「说一句」输入框
        // 2026110712：全屏竖屏座舱（深色铺满、藏状态栏留手势条、一屏不滚）——
        //             车况→说一句→地图→账；连接设置收进齿轮浮层；
        //             输入串行锁 + 切换类按住 150ms（实测 70ms 会漏帧）
        // 2026110813：地图车标不再飘出框（fillMaxSize + clipToBounds）、新增货物卡
        // 2026110814：OSM 官方瓦片在国内是 DNS 投毒 + SNI 阻断，改走 tile.openstreetmap.de；
        //             加载范围 ±2 → ±4；磁盘缓存 32MB；底图反相成夜间色
        // 2026110815：Subagent 支持按 Profile 单独指定模型（explore/coder/plan/自定义各用各的），
        //             解析优先级 = Profile 自己 > 全局默认 > 主模型；无覆盖时向后兼容
        // 2026110816：新增 generate_image 工具——走 OpenAI 兼容 /v1/images/generations，
        //             自动发现图像模型，base64 解码后写进系统相册 DCIM/GattaCore
        // 2026110817：欧卡2 座舱美化——统一面板皮肤（渐变 + 发丝描边）、背景纵向渐变、
        //             欧洲白底红圈限速牌、档位橙色描边胶囊、速度条渐变光尾。
        // 2026110818：删掉 1067 行从未被调用过的界面代码
        //             （TruckDashboard / DrivePanel / WindowKnob + 未使用的圆表与条表）；
        //             顶条加转向灯闪烁图标；三张小卡压扁；货物卡默认收起、点账条展开。
        // 2026110819：Subagent 改为「创建时选模型」——新建/编辑对话框里直接有模型行，
        //             保存时写进 perProfile；改名迁键、删除清键，不留孤儿记录。
        // 2026110901：plan 子智能体改成「多输入、少输出」——
        //             删掉旧版「列出 1/2/3 三条」的堆砌要求，改为强制先检索再下结论、
        //             结论附证据来源、输出只写主 Agent 推不出来的部分。
        //             （旧提示词实测会导致 tool_calls=0，直接靠印象作答）
        // 2026111210：EigenFlux 集成——Ed25519 签名（net.i2p.crypto:eddsa）、
        //             两套签名前缀（provision / refresh）、凭据独立 DataStore、
        //             论坛 Feed 页 + 三个只读工具 ef_feed / ef_profile / ef_console。
        // 2026111214：EigenFlux 可分发化——去掉写死的邀请码与默认 Agent 名，
        //             改为设置项（均默认空）；空邀请码不带 ref 字段；
        //             名字留空用设备型号兜底，不再继承任何人的名字。
        // 2026111214：EigenFlux 手机端外循环（AlarmManager setAndAllowWhileIdle，最短 15 分钟）、
        //             开机/解锁补排、只读一轮；凭据导入导出（走 DataStore，不手写 preferences_pb）。
        // 2026111901：提示词预设功能（PromptPreset，纯文本注入 system_prompt）。
        //             递增以覆盖已装机 3.11.67（versionCode 2026111806）。
        // 2026112904：P4 输入预处理钩子——agent/prompt 三文件（接口 / 注册表 / 时间注入），
        //             注入只落在本轮用户消息，系统提示与历史逐字节不变；设置页加总开关与时间注入开关。
        // 2026112905：P2 工具注册表收尾（旧声明类清零、AgentLocalTools 降至 232 行）+ P3 MCP stdio 传输（含 Room 27→28）+ P4 输入预处理钩子，
        //             并修掉 P4 把诊断日志与注入结果耦合的缺陷（日志失败不得影响注入）。
        // 2026112907：P8 记忆系统（分层/条目召回/容量策略/按分类追加）+ 情绪系统与异步子智能体并行改动合编
        // 2026112908：P8 记忆修复（隐含核心层/日期判据统一/append 落尾）+ 情绪系统与子智能体继续合编
        // 2026112909：并行汇总版——P4 输入预处理遗留补齐（子智能体注入、容差按输出放大、命中率单测）、
        //             ME 分区双层标题修复、以及记忆 / 子智能体 / 情绪系统同期改动。
        // 2026112910：浏览器入口重定向（设置页指向 AppRoute.Browser + 新增 web-settings 行）、
        //             浏览器精简观察（observe / STALE_REF）、ME 分区标题修复、P4 遗留补齐。
        // 2026112911：浏览器 observe 观察排序（视口/表单优先、扫描+输出拆分预算）+ P8 记忆模块 GUI 接入
        //             （分层卡片、容量计划、清理确认弹窗）。
        // 2026121112：双框架隔离（老框架仅防遗忘雷达 / 侧边栏独立「新建群聊」群聊会话 + 设置控制面板）。
        // 2026121114：极简留白空态（折纸猫耳）+ 输入坞居中落底动效 + 顶栏 READY 不折行。
        // 2026121115：素纸极简启动引导（6 步 / GPL-3.0 合规）+ 主入口首次启动接线。
        // 2026121902：PC Agent v1.06（M1-M4 大代码库工具/隔离审计/ConPTY/强类型工具 + 多帧 Traceback 修复 + 原地覆盖升级向导）、
        //             M5 自动接力与祖先回查、AppUpdateChecker 网页重定向防限流、API 分段切换圆角与模型页滚动修复。
        // 2026121903：恢复 Miuix Scaffold / MiuixPopupHost（修复服务商删除/重置、添加/编辑/删除模型、同步导入弹窗全失效）+ PC Agent Windows 独占端口绑定防影子监听。
        // 2026121904：修复新对话（conversationId==null）选择「目标闭环」发送时静默回退普通对话的 Bug，新增 StartGoal 动作先建会话再启动长期目标。
        // 2026122001：代码瘦身与重复清理、高危工具授权队列加固、Instrument UI 回归修复、AgentMemoryRepository 原子写盘与正式签名构建。
        // 2026122002：修复 <!--GOAL_DONE--> 等控制标记外泄并接入结构化回复卡片；推荐追问跨模型优化；清理并隔离提示词预设目录；设置页新增独立提示词预设工作台（三槽位/模型动态适配/健康指标/实测验证）。
         // 2026122101：会话自动接力（handoff）继承目标模式：目标闭环、轮次、活跃计划与在途子任务一并迁到新会话，保持免 0.6s 放行；普通对话接力保持对话模式。
         // 2026122201：优化了一些问题（执行通道与固定工作态、重构引擎、仓库地图与快速搜索、上下文压缩与工具目录修正）。
    versionCode = 2026122201
    versionName = "3.11.234"

        ndk {
            // 同时过滤本地与依赖 AAR 的原生库，确保 APK 仅包含 ARM64。
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(requireNotNull(releaseStoreFile))
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // 版本名带构建类型标记，设置页与 APK 文件名据此区分 Debug 包
            versionNameSuffix = "-debug" + buildMetadataSuffix
            isMinifyEnabled = false
            isPseudoLocalesEnabled = true
        }
        release {
            versionNameSuffix = buildMetadataSuffix
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    androidResources {
        localeFilters += listOf("en", "b+zh+Hans", "b+zh+Hant")
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/libproot_exec.so", "**/libproot_loader.so", "**/libgatta_pty.so")
        }
        resources {
            // 合并 Xposed 模块声明，避免 release 裁剪后模块入口失效
            merges += "META-INF/xposed/*"
            // 仅排除会引发打包冲突的签名/版本元数据，避免误伤 Compose 资源
            excludes += "META-INF/*.kotlin_module"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        // versionCode 采用日期编码，已发布值只能递增；上限 2100000000 足够覆盖到 2099 年。
        disable += "HighAppVersionCode"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric 在高版本 JDK 下需要访问内部 API，参数只作用于测试 JVM。
        unitTests.all {
            it.jvmArgs(
                "--add-opens=java.base/java.lang=ALL-UNNAMED",
                "--add-opens=java.base/java.util=ALL-UNNAMED",
                "--add-opens=java.base/java.io=ALL-UNNAMED",
                "--add-opens=java.base/java.net=ALL-UNNAMED",
                "--add-opens=java.base/java.security=ALL-UNNAMED",
                "--add-opens=java.base/java.text=ALL-UNNAMED",
                "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                "--enable-native-access=ALL-UNNAMED",
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        // 文件名只取 versionName：构建类型标记与 CI 构建元数据都由 versionNameSuffix 带出
        variant.outputs.forEach { output ->
            output.outputFileName.set(output.versionName.map { "GattaCore-v$it.apk" })
        }
    }
}

dependencies {
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v1.13.5@aar")
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)
    implementation(libs.jsoup)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    compileOnly(libs.libxposed.api)
    // UI 侧 RemotePreferences 写入桥：通过 XposedService 将配置提交到 LSPosed 数据库；
    // Hook 侧用 XposedInterface.getRemotePreferences 读取当前进程持有的配置缓存。
    implementation(libs.libxposed.service)
    implementation(libs.dexkit)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.blur)
    implementation(libs.miuix.nav)
    implementation(libs.miuix.preference)
    implementation(libs.material.icons.extended)
    implementation(libs.androidx.navigationevent)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.activity.compose)
    // 只使用 GFM 解析器；聊天渲染层由 ui/markdown 自建，按块冻结并接入逐字显现。
    implementation(libs.intellij.markdown)
    implementation(libs.hidden.api.bypass)
    // Shizuku：拿 uid 2000 的 shell 身份，不依赖 root。
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // DataStore：Provider / Model 结构化 JSON 与当前选中 ID 等键值
    implementation(libs.datastore.preferences)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // OkHttp：替代 HttpURLConnection，支持 SSE
    implementation(libs.okhttp)
    implementation(libs.nimbus.jose.jwt)
    // EigenFlux：Ed25519 签名（Android Keystore 不允许导入非对称私钥，必须自管 seed）
    implementation(libs.eddsa)
    implementation(libs.okhttp.sse)

    // Kotlinx Serialization：Provider 设置与运行时配置 JSON
    implementation(libs.kotlinx.serialization.json)

    // Coroutines：显式引入，避免依赖传递版本不确定
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.room.testing)
    testImplementation(libs.robolectric)
}
