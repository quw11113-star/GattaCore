package io.gatta.core.ui.screens.trucksim

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.trucksim.TruckLinkState

/**
 * 齿轮里那层设置。
 *
 * 占版面的一律搬到这里：主机、端口、自动查找、探测按键、清空轨迹、
 * 「松开全部按键」那道急救。座舱那边只留看得见的东西。
 *
 * 点卡片外面任意处关掉——开车时手指别在横线上找按钮。
 */
@Composable
internal fun CockpitSettingsSheet(
    link: TruckLinkState,
    target: String,
    gameName: String?,
    hostDraft: String,
    portDraft: String,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onApply: () -> Unit,
    onScan: () -> Unit,
    scanning: Boolean,
    scanMsg: String,
    onProbe: () -> Unit,
    probeMsg: String,
    onReleaseAll: () -> Unit,
    onClearTrail: () -> Unit,
    onClose: () -> Unit,
) {
    val scrim = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CockpitSheetScrim)
            .clickable(
                interactionSource = scrim,
                indication = null,
            ) { onClose() },
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(12.dp)
                .dashPanel(18.dp)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    text = AppStrings.get(R.string.css_000),
                    style = TextStyle(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = DashInk,
                    ),
                )
                Spacer(Modifier.weight(1f))
                BasicText(
                    text = when (link) {
                        TruckLinkState.LIVE -> AppStrings.get(R.string.css_001)
                        TruckLinkState.CONNECTING -> AppStrings.get(R.string.css_002)
                        TruckLinkState.LOST -> AppStrings.get(R.string.css_003)
                        TruckLinkState.IDLE -> AppStrings.get(R.string.css_004)
                    },
                    style = TextStyle(
                        fontSize = 11.sp,
                        color = when (link) {
                            TruckLinkState.LIVE -> DashGreen
                            TruckLinkState.CONNECTING -> DashAmber
                            TruckLinkState.LOST -> DashRed
                            TruckLinkState.IDLE -> DashInkDim
                        },
                    ),
                )
            }

            Spacer(Modifier.height(8.dp))
            BasicText(
                text = target.ifBlank { AppStrings.get(R.string.css_005) },
                style = TextStyle(fontSize = 11.sp, color = DashInkDim),
            )
            gameName?.let {
                Spacer(Modifier.height(2.dp))
                BasicText(
                    text = it,
                    style = TextStyle(fontSize = 10.sp, color = DashInkDim),
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                SheetField(
                    value = hostDraft,
                    onValueChange = onHostChange,
                    hint = "192.168.1.10",
                    modifier = Modifier.weight(2f),
                )
                Spacer(Modifier.width(8.dp))
                SheetField(
                    value = portDraft,
                    onValueChange = onPortChange,
                    hint = "8080",
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetAction(text = AppStrings.get(R.string.css_006), modifier = Modifier.weight(1f)) { onApply() }
                SheetAction(
                    text = if (scanning) AppStrings.get(R.string.css_007) else AppStrings.get(R.string.css_008),
                    modifier = Modifier.weight(1f),
                ) { onScan() }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetAction(text = AppStrings.get(R.string.css_009), modifier = Modifier.weight(1f)) { onProbe() }
                SheetAction(text = AppStrings.get(R.string.css_010), modifier = Modifier.weight(1f)) { onClearTrail() }
            }

            Spacer(Modifier.height(8.dp))
            // 急救键。转向灯／车窗卡在「按住」时，按这一下就干净了。
            SheetAction(
                text = AppStrings.get(R.string.css_011),
                modifier = Modifier.fillMaxWidth(),
                danger = true,
            ) { onReleaseAll() }

            if (probeMsg.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                BasicText(
                    text = probeMsg,
                    style = TextStyle(fontSize = 10.sp, color = DashInkDim),
                )
            }
            if (scanMsg.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                BasicText(
                    text = scanMsg,
                    style = TextStyle(fontSize = 10.sp, color = DashInkDim),
                )
            }

            Spacer(Modifier.height(10.dp))
            BasicText(
                text = AppStrings.get(R.string.css_012) +
                    AppStrings.get(R.string.css_013) +
                    AppStrings.get(R.string.css_014),
                style = TextStyle(fontSize = 9.sp, color = DashInkDim),
            )

            Spacer(Modifier.height(10.dp))
            SheetAction(text = AppStrings.get(R.string.css_015), modifier = Modifier.fillMaxWidth()) { onClose() }
        }
    }
}

@Composable
private fun SheetField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(DashPanelHi, RoundedCornerShape(9.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = 13.sp, color = DashInk),
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    BasicText(
                        text = hint,
                        style = TextStyle(fontSize = 13.sp, color = DashInkDim),
                    )
                }
                inner()
            },
        )
    }
}

@Composable
private fun SheetAction(
    text: String,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .background(
                if (danger) DashRed.copy(alpha = 0.16f) else DashPanelHi,
                RoundedCornerShape(9.dp),
            )
            .clickable { onClick() }
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                fontSize = 12.sp,
                color = if (danger) DashRed else DashInk,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}
