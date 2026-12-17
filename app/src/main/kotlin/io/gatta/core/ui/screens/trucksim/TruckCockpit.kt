package io.gatta.core.ui.screens.trucksim

import io.gatta.core.AppStrings
import io.gatta.core.R
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.trucksim.CoachAlert
import io.gatta.core.trucksim.CoachLevel
import io.gatta.core.trucksim.DriveProfile
import io.gatta.core.trucksim.TruckLinkState
import io.gatta.core.trucksim.TruckSnapshot
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 全屏竖屏座舱。
 *
 * 为什么要另起一屏：原来是 `MiuixScaffoldPage` + LazyColumn，一路往下滚——
 * 车速在最上面、地图在中间、账在最底下，开车时想瞄一眼限速得滑两屏。
 * 参考莲花那类车控 App 的做法：深色铺满、一屏排完、不滚动。
 *
 * 排序照你说的：车况 → 说一句 → 地图 → 账。
 * 连接设置不再占版面，收进右上角那个齿轮里。
 *
 * 状态栏在图里是隐掉的，手势条留着——不然全屏铺满会顶到挖孔屏上。
 */
@Composable
internal fun TruckCockpit(
    snapshot: TruckSnapshot,
    link: TruckLinkState,
    coachAlert: CoachAlert?,
    profile: DriveProfile,
    availableInputs: Set<String>,
    feedback: String,
    onFeedback: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HideStatusBar()

    // 转向灯闪烁相位。真车约 1.5Hz，这里 400ms 一次翻转，接近实感。
    var blinkPhase by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(400)
            blinkPhase = !blinkPhase
        }
    }

    // 货物卡默认收起：开车时最想多留一寸给地图，停车再点开看拉的什么。
    var showCargo by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(DashBgTop, DashBg))),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CockpitTopStrip(
                snapshot = snapshot,
                link = link,
                blinkPhase = blinkPhase,
                onOpenSettings = onOpenSettings,
                onBack = onBack,
            )

            // 教练说的话压在车速上方，不额外占版面。
            if (coachAlert != null) {
                CoachBar(alert = coachAlert, modifier = Modifier.fillMaxWidth())
            }

            SpeedHero(snapshot = snapshot)

            MiniTrio(snapshot = snapshot)

            if (showCargo) {
                CargoCard(snapshot = snapshot)
            }

            TruckCommandBox(
                availableInputs = availableInputs,
                onFeedback = onFeedback,
            )

            if (feedback.isNotEmpty()) {
                BasicText(
                    text = feedback,
                    style = TextStyle(fontSize = 10.sp, color = DashInkDim),
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .dashPanel(16.dp)
                    .padding(6.dp),
            ) {
                TruckMap(snapshot = snapshot)
            }

            LedgerStrip(
                profile = profile,
                snapshot = snapshot,
                cargoExpanded = showCargo,
                onToggleCargo = { showCargo = !showCargo },
            )
        }
    }
}

/** 顶条：返回 · 连接状态 · 齿轮。压到 40dp，不多占一寸。 */
@Composable
private fun CockpitTopStrip(
    snapshot: TruckSnapshot,
    link: TruckLinkState,
    blinkPhase: Boolean,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .statusBarsPadding(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .background(DashPanelHi, RoundedCornerShape(10.dp))
                .clickable { onBack() }
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            BasicText(
                text = "‹",
                style = TextStyle(fontSize = 16.sp, color = DashInk, fontWeight = FontWeight.Medium),
            )
        }

        Spacer(Modifier.width(10.dp))

        val (stateText, stateColor) = when (link) {
            TruckLinkState.LIVE -> AppStrings.get(R.string.tck_000) to DashGreen
            TruckLinkState.CONNECTING -> AppStrings.get(R.string.tck_001) to DashAmber
            TruckLinkState.LOST -> AppStrings.get(R.string.tck_002) to DashRed
            TruckLinkState.IDLE -> AppStrings.get(R.string.tck_003) to DashInkDim
        }

        Box(
            modifier = Modifier
                .width(7.dp)
                .height(7.dp)
                .background(stateColor, RoundedCornerShape(50)),
        )
        Spacer(Modifier.width(6.dp))
        BasicText(
            text = stateText,
            style = TextStyle(fontSize = 11.sp, color = stateColor),
        )

        if (snapshot.paused) {
            Spacer(Modifier.width(8.dp))
            BasicText(
                text = AppStrings.get(R.string.tck_004),
                style = TextStyle(fontSize = 10.sp, color = DashAmber),
            )
        }

        Spacer(Modifier.weight(1f))

        // 转向灯：开了才亮，跟着相位闪。图标比文字省地方，也更像仪表。
        if (snapshot.blinkerLeft || snapshot.blinkerRight) {
            BlinkArrow(left = true, on = snapshot.blinkerLeft, blinkPhase = blinkPhase)
            Spacer(Modifier.width(2.dp))
            BlinkArrow(left = false, on = snapshot.blinkerRight, blinkPhase = blinkPhase)
            Spacer(Modifier.width(10.dp))
        }

        snapshot.gameName?.let {
            BasicText(
                text = it,
                style = TextStyle(fontSize = 9.sp, color = DashInkDim),
                modifier = Modifier.padding(end = 8.dp),
            )
        }

        Box(
            modifier = Modifier
                .background(DashPanelHi, RoundedCornerShape(10.dp))
                .clickable { onOpenSettings() }
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            BasicText(
                text = "⚙",
                style = TextStyle(fontSize = 14.sp, color = DashInk),
            )
        }
    }
}

/**
 * 教练提示条。
 *
 * 一条细横带，左侧一道竖色条表严重程度。刻意不做成浮窗——
 * 开车时最怕有东西突然盖住路面和限速信息，压在页面上方最安全。
 *
 * 之所以在这里重新实现：它原来住在 `DrivePanel.kt` 里，
 * 3.9.7 清死代码时被连带删掉了。删之前我只确认了「DriveProfileCard 没人调用」，
 * 没逐条核对同文件里的其他顶层函数 —— 这就是教训。
 */
@Composable
private fun CoachBar(alert: CoachAlert, modifier: Modifier = Modifier) {
    val accent = when (alert.level) {
        CoachLevel.INFO -> DashBlue
        CoachLevel.WARN -> DashAmber
        CoachLevel.SEVERE -> DashRed
    }

    Row(
        modifier = modifier
            .background(accent.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
            .border(1.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(13.dp)
                .background(accent, RoundedCornerShape(2.dp)),
        )
        Spacer(Modifier.width(8.dp))
        BasicText(
            text = alert.text,
            style = TextStyle(fontSize = 11.sp, color = accent),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 车况主视觉：车速大字 + 限速牌 + 速度条 + 档位。 */
@Composable
private fun SpeedHero(snapshot: TruckSnapshot) {
    val kmh = snapshot.speedKmh
    val limit = snapshot.navSpeedLimitKmh?.takeIf { it > 1.0 }
    // 单独取一个非空值：无主语 when 的分支之间不做智能转换，
    // 直接写 `over > 20.0` 会报 Double? 不能比较。
    val overRaw = if (kmh != null && limit != null) kmh - limit else null
    val over = overRaw ?: 0.0

    val speedColor = when {
        snapshot.paused -> DashInkDim
        overRaw == null -> DashInk
        over > 20.0 -> DashRed
        over > 5.0 -> DashAmber
        else -> DashInk
    }

    // 速度条上限取「限速 1.4 倍」，这样超速时条子会顶出格子，一眼看出来。
    val span = limit?.let { it * 1.4 } ?: 140.0
    val ratio = ((kmh ?: 0.0) / span).coerceIn(0.0, 1.0).toFloat()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .dashPanel(18.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    BasicText(
                        text = kmh?.roundToInt()?.toString() ?: "--",
                        style = TextStyle(
                            fontSize = 64.sp,
                            fontWeight = FontWeight.Light,
                            color = speedColor,
                        ),
                    )
                    Spacer(Modifier.width(6.dp))
                    BasicText(
                        text = "km/h",
                        style = TextStyle(fontSize = 11.sp, color = DashInkDim),
                        modifier = Modifier.padding(bottom = 14.dp),
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    val g = snapshot.displayedGear ?: snapshot.gear
                    val gearText = when {
                        g == null -> "--"
                        g == 0 -> "N"
                        g < 0 -> "R${-g}"
                        else -> "$g"
                    }
                    Box(
                        modifier = Modifier
                            .background(DashAmber.copy(alpha = 0.12f), RoundedCornerShape(7.dp))
                            .border(1.dp, DashAmber.copy(alpha = 0.35f), RoundedCornerShape(7.dp))
                            .padding(horizontal = 11.dp, vertical = 3.dp),
                    ) {
                        BasicText(
                            text = gearText,
                            style = TextStyle(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = DashAmber,
                            ),
                        )
                    }

                    snapshot.cruiseControlKmh?.let { cc ->
                        if (cc > 1.0) {
                            Spacer(Modifier.width(8.dp))
                            BasicText(
                                text = AppStrings.get(R.string.tck_005, cc.roundToInt()),
                                style = TextStyle(fontSize = 10.sp, color = DashGreen),
                            )
                        }
                    }
                }
            }

            // 限速牌
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .width(58.dp)
                        .height(58.dp)
                        // 欧洲限速牌：白底、红圈、黑字。暗色界面里它是唯一的亮块，一眼就能找到。
                        .background(
                            if (limit == null) Color.Transparent else Color(0xFFF5F5F2),
                            RoundedCornerShape(50),
                        )
                        .border(if (limit == null) 3.dp else 5.dp, if (limit == null) DashTrack else Color(0xFFE53935), RoundedCornerShape(50)),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = limit?.roundToInt()?.toString() ?: "--",
                        style = TextStyle(
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (limit == null) DashInkDim else Color(0xFF15181C),
                            textAlign = TextAlign.Center,
                        ),
                    )
                }
                Spacer(Modifier.height(4.dp))
                BasicText(
                    text = when {
                        overRaw == null -> AppStrings.get(R.string.tck_006)
                        over > 0.5 -> AppStrings.get(R.string.tck_007, over.roundToInt())
                        else -> AppStrings.get(R.string.tck_008, abs(over).roundToInt())
                    },
                    style = TextStyle(
                        fontSize = 10.sp,
                        color = when {
                            overRaw == null -> DashInkDim
                            over > 20.0 -> DashRed
                            over > 5.0 -> DashAmber
                            else -> DashGreen
                        },
                    ),
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // 速度条：底槽按限速 1.4 倍铺，超速那截自然顶出去。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .background(DashTrack, RoundedCornerShape(3.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(ratio)
                    .fillMaxHeight()
                    .background(
                        // 速度条从暗到亮，像指针扫过去留下的光尾。
                        Brush.horizontalGradient(
                            if (overRaw != null && over > 5.0) {
                                listOf(DashRed.copy(alpha = 0.55f), DashRed)
                            } else {
                                listOf(DashAmber.copy(alpha = 0.45f), DashAmber)
                            },
                        ),
                        RoundedCornerShape(3.dp),
                    ),
            )
        }

        // 转速：一条细线就够了，真车看的是指针位置，不是数字。
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                text = snapshot.rpm?.let { r -> String.format(Locale.US, "%.1fk", r / 1000.0) } ?: "--",
                style = TextStyle(fontSize = 9.sp, color = DashInkDim),
                modifier = Modifier.width(28.dp),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .background(DashTrack, RoundedCornerShape(2.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((snapshot.rpmRatio ?: 0.0).coerceIn(0.0, 1.0).toFloat())
                        .fillMaxHeight()
                        .background(DashBlue, RoundedCornerShape(2.dp)),
                )
            }
            Spacer(Modifier.width(8.dp))
            BasicText(
                text = AppStrings.get(R.string.tck_009),
                style = TextStyle(
                    fontSize = 9.sp,
                    color = if (snapshot.waterTemperatureWarning) DashRed else DashInkDim,
                ),
            )
        }
    }
}

/** 油 / 尿素 / 气压：三块并排，只给百分比和关键数字。 */
@Composable
private fun MiniTrio(snapshot: TruckSnapshot) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MiniCard(
            label = AppStrings.get(R.string.tck_010),
            value = snapshot.fuel?.let { "${it.roundToInt()}" } ?: "--",
            unit = "L",
            bar = snapshot.fuelPercent?.let { (it / 100.0).coerceIn(0.0, 1.0) },
            warn = snapshot.fuelWarning || (snapshot.fuelPercent ?: 100.0) < 15.0,
            modifier = Modifier.weight(1f),
        )
        MiniCard(
            label = AppStrings.get(R.string.tck_011),
            value = snapshot.adBlue?.let { "${it.roundToInt()}" } ?: "--",
            unit = "L",
            bar = snapshot.adBluePercent?.let { (it / 100.0).coerceIn(0.0, 1.0) },
            warn = snapshot.adBlueWarning,
            modifier = Modifier.weight(1f),
        )
        MiniCard(
            label = AppStrings.get(R.string.tck_012),
            value = snapshot.brakeAirPressure?.let { "${it.roundToInt()}" } ?: "--",
            unit = "psi",
            bar = snapshot.airPressureRatio?.let { it.coerceIn(0.0, 1.0) },
            warn = snapshot.brakeAirPressureWarning,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 货物卡：拉的是什么、多重、从哪儿到哪儿、值多少钱。
 *
 * 没有活儿的时候整张卡直接不出现——留一张全是「--」的空壳比不显示更碍眼。
 */
@Composable
private fun CargoCard(snapshot: TruckSnapshot) {
    val cargo = snapshot.cargo
    val src = snapshot.srcCity
    val dst = snapshot.dstCity
    if (cargo == null && src == null && dst == null) return

    val massText = snapshot.cargoMassKg?.let {
        String.format(Locale.US, "%.1f t", it / 1000.0)
    }
    val route = "${src ?: "?"} → ${dst ?: "?"}"
    val detail = buildList {
        snapshot.income?.let { add(String.format(Locale.US, "€%,d", it)) }
        snapshot.plannedKm?.let { add("${it.roundToInt()} km") }
    }.joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .dashPanel(14.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = cargo ?: AppStrings.get(R.string.tck_013),
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = DashInk,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            BasicText(
                text = massText ?: "--",
                style = TextStyle(fontSize = 10.sp, color = DashAmber),
            )
        }

        Spacer(Modifier.width(10.dp))

        Column(horizontalAlignment = Alignment.End) {
            BasicText(
                text = route,
                style = TextStyle(fontSize = 12.sp, color = DashInk),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                BasicText(
                    text = detail,
                    style = TextStyle(fontSize = 10.sp, color = DashInkDim),
                )
            }
        }
    }
}

@Composable
private fun MiniCard(
    label: String,
    value: String,
    unit: String,
    bar: Double?,
    warn: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .dashPanel(12.dp)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            BasicText(
                text = value,
                style = TextStyle(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (warn) DashRed else DashInk,
                ),
            )
            Spacer(Modifier.width(2.dp))
            BasicText(
                text = unit,
                style = TextStyle(fontSize = 8.sp, color = DashInkDim),
                modifier = Modifier.padding(bottom = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            BasicText(
                text = label,
                style = TextStyle(fontSize = 9.sp, color = DashInkDim),
            )
        }
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(DashTrack, RoundedCornerShape(2.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth((bar ?: 0.0).toFloat())
                    .fillMaxHeight()
                    .background(if (warn) DashRed else DashGreen, RoundedCornerShape(2.dp)),
            )
        }
    }
}

/** 底部一行账：分数、等级、跑了多少、平均多少。 */
@Composable
private fun LedgerStrip(
    profile: DriveProfile,
    snapshot: TruckSnapshot,
    cargoExpanded: Boolean,
    onToggleCargo: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .dashPanel(12.dp)
            .clickable { onToggleCargo() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = "${profile.score}",
            style = TextStyle(
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                color = when {
                    profile.score >= 92 -> DashGreen
                    profile.score >= 70 -> DashAmber
                    else -> DashRed
                },
            ),
        )
        Spacer(Modifier.width(5.dp))
        BasicText(
            text = profile.level,
            style = TextStyle(fontSize = 10.sp, color = DashInkDim),
        )

        Spacer(Modifier.weight(1f))

        val parts = buildList {
            if (profile.km > 0.05) add("${profile.km.roundToInt()} km")
            if (profile.avgKmh > 0.5) add(AppStrings.get(R.string.tck_014, profile.avgKmh.roundToInt()))
            profile.overspeed.let { if (it > 0) add(AppStrings.get(R.string.tck_015, it)) }
            profile.hardBrake.let { if (it > 0) add(AppStrings.get(R.string.tck_016, it)) }
        }
        BasicText(
            text = parts.joinToString(" · ").ifEmpty { AppStrings.get(R.string.tck_017) },
            style = TextStyle(fontSize = 10.sp, color = DashInkDim),
        )

        snapshot.navDistanceM?.let { d ->
            Spacer(Modifier.width(8.dp))
            BasicText(
                text = AppStrings.get(R.string.tck_018, (d / 1000.0).roundToInt()),
                style = TextStyle(fontSize = 10.sp, color = DashAmber),
            )
        }

        Spacer(Modifier.width(8.dp))
        BasicText(
            text = if (cargoExpanded) "▾" else "▸",
            style = TextStyle(fontSize = 11.sp, color = DashInkDim),
        )
    }
}

/**
 * 藏状态栏，留手势条。
 *
 * minSdk 33，直接用平台 `insetsController`，不引 androidx.core 的兼容层——
 * 少一个依赖就少一处编译不过的可能。离开这一屏时把状态栏还回去。
 */
@Composable
private fun HideStatusBar() {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val controller = view.context.findActivity()?.window?.insetsController
        controller?.hide(WindowInsets.Type.statusBars())
        controller?.systemBarsBehavior =
            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller?.show(WindowInsets.Type.statusBars())
        }
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** 名片底色，给设置浮层复用。 */
internal val CockpitSheetScrim: Color = Color(0xCC000000)
