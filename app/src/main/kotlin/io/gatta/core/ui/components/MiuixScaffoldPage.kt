package io.gatta.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.gatta.core.ui.layout.WidePageContent
import io.gatta.core.ui.layout.horizontalCutoutPadding
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 全应用二级列表页统一极简仪器骨架：
 * - 顶栏统一为 InstrumentSubpageTopBar（内置 statusBarsPadding 防重叠）；
 * - 画布跟随 LocalInstrumentPalette.current.canvas（INK / PAPER 纯色，VEIL 透明透出轻纱壁纸）；
 * - 保留 WidePageContent、横屏安全区、越界回弹与 overlay 插槽。
 */
@Composable
fun MiuixScaffoldPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    overlay: @Composable () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    compactTitle: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    GattaPreferenceTheme {
        val palette = LocalInstrumentPalette.current

        Scaffold(
            modifier = modifier
                .fillMaxSize()
                .background(palette.canvas),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
            topBar = {
                InstrumentSubpageTopBar(
                    title = title,
                    onBack = onBack,
                    rightAction = actions,
                )
            },
        ) { innerPadding ->
            WidePageContent { sidePadding ->
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalCutoutPadding()
                        .scrollEndHaptic()
                        .overScrollVertical(),
                    contentPadding = PaddingValues(
                        start = sidePadding,
                        top = innerPadding.calculateTopPadding() + 8.dp,
                        end = sidePadding,
                    ),
                ) {
                    content()
                    item(key = "bottom_spacer") {
                        MiuixPageBottomSpacer()
                    }
                }
            }
            overlay()
        }
    }
}

/**
 * 自定义内容二级页的低层极简仪器骨架（供 ModelProviderDetailScreen / AgentMemoryScreen 等调用）。
 */
@Composable
fun MiuixScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (
        paddingValues: PaddingValues,
        scrollBehavior: ScrollBehavior,
        sidePadding: Dp,
    ) -> Unit,
) {
    GattaPreferenceTheme {
        val palette = LocalInstrumentPalette.current
        val scrollBehavior = MiuixScrollBehavior()

        Scaffold(
            modifier = modifier
                .fillMaxSize()
                .background(palette.canvas),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
            topBar = {
                InstrumentSubpageTopBar(
                    title = title,
                    onBack = onBack,
                    rightAction = actions,
                )
            },
        ) { paddingValues ->
            Box(modifier = Modifier.fillMaxSize()) {
                WidePageContent { sidePadding ->
                    content(paddingValues, scrollBehavior, sidePadding)
                }
            }
        }
    }
}

@Composable
fun MiuixPageBottomSpacer(modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier
            .height(24.dp)
            .navigationBarsPadding(),
    )
}
