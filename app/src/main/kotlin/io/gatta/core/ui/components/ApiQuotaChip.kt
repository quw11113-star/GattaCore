package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.data.model.ProviderSetting
import io.gatta.core.data.repository.ApiQuotaMode
import io.gatta.core.data.repository.ApiQuotaRepository
import io.gatta.core.data.repository.ProviderRepository
import io.gatta.core.data.repository.formatMoney
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowListPopup

/**
 * 对话页顶栏的额度入口，与右侧 `···` 圆按钮同高，中间留出间距，不连成一条。
 *
 * [compact] 由顶栏按屏宽判断后传入：窄屏收窄内边距与字号，避免压到左侧标题。
 * 查到数显示余额，查不到显示「额度」；点开是明细，含失败原因与手动刷新。
 * 厂商没有余额接口时照常显示入口，明细里直接说明去哪儿看，不假装能查。
 */
@Composable
internal fun ApiQuotaChip(modifier: Modifier = Modifier, compact: Boolean = false) {
    val settings by remember { ProviderRepository.settingsFlow() }.collectAsState(initial = null)
    val providerId = settings?.selectedProviderId
    val provider by produceState<ProviderSetting?>(initialValue = null, providerId) {
        value = if (providerId == null) null else ProviderRepository.providerById(providerId)
    }
    val mode = ApiQuotaRepository.quotaMode(provider)
    val snapshot by ApiQuotaRepository.state.collectAsState()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var showDetail by remember { mutableStateOf(false) }

    LaunchedEffect(providerId, provider?.apiKey, provider?.baseUrl, mode) {
        if (mode == ApiQuotaMode.NONE) return@LaunchedEffect
        ApiQuotaRepository.refresh(provider)
        if (mode != ApiQuotaMode.SUPPORTED) return@LaunchedEffect
        while (isActive) {
            delay(ApiQuotaRepository.AUTO_REFRESH_MS)
            ApiQuotaRepository.refresh(provider)
        }
    }
    if (mode == ApiQuotaMode.NONE) return

    val current = snapshot?.takeIf { it.providerId == provider?.id }
    val account = current?.takeIf { it.hasAccount }
    val keyValue = current?.takeIf { it.hasKey }
    val label = when {
        refreshing -> "…"
        account != null -> formatMoney(account.accountRemaining!!, account.currency)
        keyValue != null -> formatMoney(keyValue.keyRemaining!!, keyValue.currency)
        else -> AppStrings.get(R.string.aqc_000)
    }
    val canQuery = mode == ApiQuotaMode.SUPPORTED

    Box(modifier = modifier) {
        val palette = LocalInstrumentPalette.current
        Box(
            modifier = Modifier
                .heightIn(min = 34.dp)
                .widthIn(min = 42.dp, max = if (compact) 72.dp else 92.dp)
                .clip(RoundedCornerShape(17.dp))
                .background(palette.surface)
                .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(17.dp))
                .clickable {
                    showDetail = true
                    if (canQuery && current == null && !refreshing) {
                        scope.launch {
                            refreshing = true
                            ApiQuotaRepository.refresh(provider, force = true)
                            refreshing = false
                        }
                    }
                }
                .padding(horizontal = if (compact) 8.dp else 11.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = MiuixTheme.colorScheme.onSurface,
                fontSize = if (compact) 11.sp else 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        WindowListPopup(
            show = showDetail,
            alignment = PopupPositionProvider.Align.End,
            onDismissRequest = { showDetail = false },
        ) {
            ListPopupColumn {
                Column(
                    modifier = Modifier
                        .widthIn(min = 250.dp, max = 300.dp)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = current?.providerName ?: provider?.name ?: AppStrings.get(R.string.aqc_001),
                        color = MiuixTheme.colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (current == null) {
                        DetailLine(AppStrings.get(R.string.aqc_002), if (refreshing) AppStrings.get(R.string.aqc_003) else AppStrings.get(R.string.aqc_004))
                    } else {
                        val unit = current.currency
                        DetailLine(AppStrings.get(R.string.aqc_005), current.accountRemaining?.let { formatMoney(it, unit) } ?: "—")
                        DetailLine(AppStrings.get(R.string.aqc_006), current.accountUsed?.let { formatMoney(it, unit) } ?: "—")
                        DetailLine(AppStrings.get(R.string.aqc_007), current.accountLimit?.let { formatMoney(it, unit) } ?: "—")
                        if (current.keyUnlimited) {
                            DetailLine(AppStrings.get(R.string.aqc_008), AppStrings.get(R.string.aqc_009))
                        } else {
                            DetailLine(AppStrings.get(R.string.aqc_010), current.keyRemaining?.let { formatMoney(it, unit) } ?: "—")
                        }
                        current.keyName?.let { DetailLine(AppStrings.get(R.string.aqc_011), it) }
                        current.note?.let { DetailLine(AppStrings.get(R.string.aqc_012), it) }
                        DetailLine(AppStrings.get(R.string.aqc_013), time(current.fetchedAt))
                        current.error?.let { NoteLine(it) }
                    }
                    if (canQuery) {
                        Text(
                            text = if (refreshing) AppStrings.get(R.string.aqc_014) else AppStrings.get(R.string.aqc_015),
                            modifier = Modifier
                                .padding(top = 9.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.075f))
                                .clickable(enabled = !refreshing) {
                                    scope.launch {
                                        refreshing = true
                                        ApiQuotaRepository.refresh(provider, force = true)
                                        refreshing = false
                                    }
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            color = MiuixTheme.colorScheme.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            fontSize = 12.sp,
            maxLines = 1,
        )
        Text(
            text = value,
            modifier = Modifier.padding(start = 16.dp),
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = 12.sp,
            maxLines = 2,
        )
    }
}

/** 失败原因单独成段折行显示，不挤在右栏一行里被截断。 */
@Composable
private fun NoteLine(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        fontSize = 11.sp,
        maxLines = 6,
    )
}

private fun time(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
