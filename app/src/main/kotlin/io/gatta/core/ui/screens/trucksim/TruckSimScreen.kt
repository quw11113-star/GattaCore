package io.gatta.core.ui.screens.trucksim

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.gatta.core.trucksim.TruckCoach
import io.gatta.core.trucksim.TruckLinkState
import io.gatta.core.trucksim.TruckSimDiscovery
import io.gatta.core.trucksim.TruckSimEndpoint
import io.gatta.core.trucksim.TruckSimInput
import io.gatta.core.trucksim.TruckSimInputProbe
import io.gatta.core.trucksim.TruckSimPrefs
import io.gatta.core.trucksim.TruckSimRuntime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 手机版车控 —— 欧卡 2 中控台。
 *
 * 这一层只管状态：连哪台机器、能发哪些键、教练说了什么。
 * 画面上全交给 [TruckCockpit]（全屏竖屏座舱），设置收在齿轮那层
 * [CockpitSettingsSheet]。原来是 LazyColumn 一路往下滚，开车时想瞄一眼
 * 限速得滑两屏，才改成现在这样。
 *
 * 数据来自 PC 上跑着的 ETS2 + TruckTel 插件，连 8080 的 WebSocket delta
 * 通道；按键走输入 API，游戏在后台也收得到。
 */
@Composable
internal fun TruckSimScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val snapshot by TruckSimRuntime.state.collectAsState()
    val link by TruckSimRuntime.link.collectAsState()
    val target by TruckSimRuntime.target.collectAsState()

    // 教练说的话，和这一趟的账。
    val coachAlert by TruckCoach.alert.collectAsState()
    val driveProfile by TruckCoach.profile.collectAsState()

    // 提示放完就自己走，别在仪表上面挂成一块永久的告示牌。
    LaunchedEffect(coachAlert?.at) {
        val a = coachAlert ?: return@LaunchedEffect
        delay(8000)
        TruckCoach.dismiss(a.id, a.at)
    }

    val initialEndpoint = remember { TruckSimPrefs.read(context) }
    var hostDraft by remember { mutableStateOf(initialEndpoint.host) }
    var portDraft by remember { mutableStateOf(initialEndpoint.port.toString()) }

    val scope = rememberCoroutineScope()

    // 实际注册过的输入通道。没探测到之前一律按AppStrings.get(R.string.tsim_000)处理，
    // 免得界面上摆一排按不动的假按钮。
    var availableInputs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var probeMsg by remember { mutableStateOf("") }

    var scanning by remember { mutableStateOf(false) }
    var scanMsg by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }

    fun refreshInputs() {
        scope.launch {
            val r = TruckSimInputProbe.list()
            if (r.ok) {
                availableInputs = r.channels.keys
                // 探测完顺手清一次场。上一次退出时若有通道没松开，
                // 游戏会认为它一直按着，电脑端键盘就会「关不掉也打不开」。
                val relaxed = TruckSimInput.releaseAll(r.channels.keys)
                probeMsg = AppStrings.get(R.string.tsim_001, r.channels.size, relaxed)
            } else {
                availableInputs = emptySet()
                probeMsg = AppStrings.get(R.string.tsim_002, r.error ?: "")
            }
        }
    }

    fun applyEndpoint(ep: TruckSimEndpoint) {
        hostDraft = ep.host
        portDraft = ep.port.toString()
        TruckSimPrefs.save(context, ep)
        TruckSimRuntime.reconnectTo(ep.host, ep.port)
    }

    fun triggerScan(auto: Boolean = false) {
        if (scanning) return
        scanning = true
        scanMsg = if (auto) AppStrings.get(R.string.tsim_003) else AppStrings.get(R.string.tsim_004)
        val preferred = portDraft.toIntOrNull() ?: TruckSimPrefs.DEFAULT_PORT
        scope.launch {
            val found = TruckSimDiscovery.scan(preferred)
            if (found != null) {
                applyEndpoint(found.endpoint)
                scanMsg = AppStrings.get(R.string.tsim_005)
            } else {
                scanMsg = AppStrings.get(R.string.tsim_006)
            }
            scanning = false
        }
    }

    LaunchedEffect(Unit) {
        TruckSimRuntime.attach(context)
        if (!TruckSimPrefs.hasSaved(context)) {
            triggerScan(auto = true)
            return@LaunchedEffect
        }
        delay(4000)
        if (TruckSimRuntime.link.value != TruckLinkState.LIVE) {
            triggerScan(auto = true)
        }
    }

    // 连上之后探测一次可用通道。
    LaunchedEffect(link) {
        if (link == TruckLinkState.LIVE) {
            delay(600)
            refreshInputs()
        }
    }

    // 定时清场：每 3 秒把转向灯的四个通道松一遍。
    //
    // 这是防御式写法，理由很实在：`release` 只要丢过一次，这个通道就会一直
    // 处于「按住」状态——游戏里灯关不掉，电脑端键盘也跟着失灵，只能手动点
    // 「松开全部」。与其等你发现卡住了再救，不如一直扫着。
    //
    // 只碰转向灯，不碰车窗，所以不会打断正在动的那一格。
    LaunchedEffect(link) {
        if (link != TruckLinkState.LIVE) return@LaunchedEffect
        while (true) {
            delay(3000)
            runCatching { TruckSimInput.releaseBlinkers() }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(DashBg)) {
        TruckCockpit(
            snapshot = snapshot,
            link = link,
            coachAlert = coachAlert,
            profile = driveProfile,
            availableInputs = availableInputs,
            feedback = feedback,
            onFeedback = { feedback = it },
            onOpenSettings = { showSettings = true },
            onBack = onBack,
        )

        if (showSettings) {
            CockpitSettingsSheet(
                link = link,
                target = target,
                gameName = snapshot.gameName,
                hostDraft = hostDraft,
                portDraft = portDraft,
                onHostChange = { hostDraft = it },
                onPortChange = { v -> portDraft = v.filter { c -> c.isDigit() }.take(5) },
                onApply = {
                    applyEndpoint(
                        TruckSimEndpoint(
                            host = hostDraft.trim().ifBlank { TruckSimPrefs.DEFAULT_HOST },
                            port = portDraft.toIntOrNull() ?: TruckSimPrefs.DEFAULT_PORT,
                        )
                    )
                },
                onScan = { triggerScan() },
                scanning = scanning,
                scanMsg = scanMsg,
                onProbe = { refreshInputs() },
                probeMsg = probeMsg,
                onReleaseAll = {
                    scope.launch {
                        val ids = availableInputs.ifEmpty { TruckSimInput.registeredChannels.keys }
                        val n = TruckSimInput.releaseAll(ids)
                        feedback = AppStrings.get(R.string.tsim_007, n)
                    }
                },
                onClearTrail = {
                    TruckSimRuntime.clearTrail()
                    feedback = AppStrings.get(R.string.tsim_008)
                },
                onClose = { showSettings = false },
            )
        }
    }
}
