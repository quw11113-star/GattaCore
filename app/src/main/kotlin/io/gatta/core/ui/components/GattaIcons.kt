package io.gatta.core.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 全应用统一的图标出口。
 *
 * 图形全部来自 **Tabler Icons**（https://tabler.io/icons，MIT 许可），
 * 只做了 SVG → Android VectorDrawable 的机械转换：
 * `<path d="...">` 原样放进 `android:pathData`，描边参数原样映射。
 * 没有一个像素是我自己画的——画的都在这套库的作者名下。
 *
 * 为什么集中成一个 object：
 * 以后想换一套图标，或者某个图标看着不顺眼，只改这里一行，
 * 不用去几十个页面里翻 `Icons.Rounded.xxx`。
 *
 * 用法：`GattaIcon(GattaIcons.home, contentDescription = null)`
 */
internal object GattaIcons {

    // ── 主导航 ────────────────────────────────────────────
    val home = R.drawable.ic_home
    val chat = R.drawable.ic_chat
    val tools = R.drawable.ic_tools
    val terminal = R.drawable.ic_terminal
    val settings = R.drawable.ic_settings

    // ── 功能入口 ──────────────────────────────────────────
    val memory = R.drawable.ic_memory
    val characters = R.drawable.ic_characters
    val skills = R.drawable.ic_skills
    val subagents = R.drawable.ic_subagents
    val palette = R.drawable.ic_palette
    val photo = R.drawable.ic_photo
    val gift = R.drawable.ic_gift
    val war = R.drawable.ic_war
    val mic = R.drawable.ic_mic
    val backup = R.drawable.ic_backup
    val server = R.drawable.ic_server
    val mcp = R.drawable.ic_mcp
    val layers = R.drawable.ic_layers
    val probe = R.drawable.ic_probe

    // ── 状态与安全 ────────────────────────────────────────
    val shield = R.drawable.ic_shield
    val key = R.drawable.ic_key
    val lock = R.drawable.ic_lock
    val alert = R.drawable.ic_alert
    val info = R.drawable.ic_info
    val check = R.drawable.ic_check
    val close = R.drawable.ic_close

    // ── 操作 ──────────────────────────────────────────────
    val plus = R.drawable.ic_plus
    val search = R.drawable.ic_search
    val refresh = R.drawable.ic_refresh
    val copy = R.drawable.ic_copy
    val edit = R.drawable.ic_edit
    val trash = R.drawable.ic_trash
    val download = R.drawable.ic_download
    val upload = R.drawable.ic_upload
    val send = R.drawable.ic_send
    val play = R.drawable.ic_play
    val stop = R.drawable.ic_stop
    val eye = R.drawable.ic_eye
    val eyeOff = R.drawable.ic_eye_off
    val filter = R.drawable.ic_filter
    val sliders = R.drawable.ic_sliders
    val grid = R.drawable.ic_grid
    val list = R.drawable.ic_list
    val more = R.drawable.ic_more
    val external = R.drawable.ic_external
    val power = R.drawable.ic_power

    // ── 导航箭头 ──────────────────────────────────────────
    val arrowLeft = R.drawable.ic_arrow_left
    val chevronRight = R.drawable.ic_chevron_right
    val chevronDown = R.drawable.ic_chevron_down

    // ── 内容 ──────────────────────────────────────────────
    val folder = R.drawable.ic_folder
    val file = R.drawable.ic_file
    val link = R.drawable.ic_link
    val globe = R.drawable.ic_globe
    val bell = R.drawable.ic_bell
    val star = R.drawable.ic_star
    val heart = R.drawable.ic_heart
    val candle = R.drawable.ic_candle
    val cross = R.drawable.ic_cross
    val flame = R.drawable.ic_flame
    val bookOpen = R.drawable.ic_book_open
    val scroll = R.drawable.ic_scroll
    val music = R.drawable.ic_music
    val video = R.drawable.ic_video
    val language = R.drawable.ic_language
    val cpu = R.drawable.ic_cpu
    val route = R.drawable.ic_route

    // ── 时间 ──────────────────────────────────────────────
    val clock = R.drawable.ic_clock
    val calendar = R.drawable.ic_calendar
    val moon = R.drawable.ic_moon
    val sun = R.drawable.ic_sun
    val sunrise = R.drawable.ic_sunrise

    // ── 思考与灵感 ────────────────────────────────────────
    val brain = R.drawable.ic_brain
    val bulb = R.drawable.ic_bulb
    val wand = R.drawable.ic_wand
    val bolt = R.drawable.ic_bolt
}

/**
 * 画一个统一尺寸、统一着色的图标。
 *
 * 默认取主题的次级前景色——比正文淡一档，放在列表行首不会抢字。
 * 想更醒目就显式传 [tint]。
 */
@Composable
internal fun GattaIcon(
    icon: Int,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    tint: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    size: Dp = 22.dp,
) {
    Icon(
        painter = painterResource(icon),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        tint = tint,
    )
}
