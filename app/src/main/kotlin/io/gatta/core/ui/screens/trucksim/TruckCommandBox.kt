package io.gatta.core.ui.screens.trucksim

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.trucksim.TruckSimInput
import kotlinx.coroutines.launch

/**
 * 一句话指挥车。
 *
 * 为什么把按钮撤了换成这个：
 *
 * 手机直发虚拟输入的两个坑都踩过了——`hold`/`release` 会因并发乱序卡住通道，
 * `press` 又经常在 60fps 下漏帧。按钮还要求用户在开车时分神去看、
 * 去瞄、去点。文本框反而简单：**一句话就是一条完整指令，前后顺序天然串行**。
 *
 * 支持的词写在下面的 [resolveCommand] 里，没听懂的会直接说不懂，不猜。
 */
@Composable
internal fun TruckCommandBox(
    availableInputs: Set<String>,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun submit() {
        val raw = text.trim()
        if (raw.isEmpty()) return
        text = ""

        val cmd = resolveCommand(raw)
        if (cmd == null) {
            onFeedback(AppStrings.get(R.string.truck_not_understood, raw))
            return
        }

        if (cmd.id !in availableInputs) {
            onFeedback(AppStrings.get(R.string.truck_channel_missing, AppStrings.get(cmd.labelRes)))
            return
        }

        scope.launch {
            // 整串动作走串行锁：hold 与 release 是两次独立请求，到达顺序不保证，
            // 一旦 release 先到、hold 后到，这条通道就永久按住，电脑端键盘也会一起哑掉。
            val ok = TruckSimInput.exclusive {
                TruckSimInput.pulse(cmd.id, holdMs = cmd.holdMs).also {
                    // 每次指令之后，把**全部**通道再松一遍。
                    //
                    // 这不是多余的仪式：只要有哪怕一条 hold 残留在通道上，
                    // 电脑端键盘按同一个键就再也发不出边沿——灯关不掉，窗子停不住。
                    // 「松开全部」那个按钮能救回来，说明这条动作是有效的，
                    // 那就把它做成自动的，不指望用户记得去点。
                    runCatching { TruckSimInput.releaseAll(availableInputs) }
                }
            }

            onFeedback(
                if (ok) {
                    AppStrings.get(R.string.truck_sent, AppStrings.get(cmd.labelRes))
                } else {
                    AppStrings.get(R.string.truck_send_failed, AppStrings.get(cmd.labelRes))
                }
            )
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .dashPanel(12.dp)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .background(DashPanelHi, RoundedCornerShape(9.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = TextStyle(fontSize = 13.sp, color = DashInk),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                decorationBox = { inner ->
                    if (text.isEmpty()) {
                        BasicText(
                            text = AppStrings.get(R.string.truck_placeholder),
                            style = TextStyle(fontSize = 12.sp, color = DashInkDim),
                        )
                    }
                    inner()
                },
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .background(DashAmber, RoundedCornerShape(9.dp))
                .clickable { submit() }
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            BasicText(
                text = AppStrings.get(R.string.truck_send),
                style = TextStyle(
                    fontSize = 12.sp,
                    color = Color(0xFF14181F),
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }
}

private data class TruckCommand(val id: String, @androidx.annotation.StringRes val labelRes: Int, val holdMs: Long)

/**
 * 把一句话翻成一条通道。只认明确的词，认不出就返回 null。
 *
 * 刻意不做模糊猜测：猜错了车会动，比"没听懂"危险得多。
 */
private fun resolveCommand(raw: String): TruckCommand? {
    val s = raw.lowercase()
    fun has(vararg keys: String) = keys.any { s.contains(it) }

    return when {
        has("左转", "左转向", "打左") -> TruckCommand("lblinker", R.string.truck_cmd_lblinker, 150)
        has("右转", "右转向", "打右") -> TruckCommand("rblinker", R.string.truck_cmd_rblinker, 150)
        has("双闪", "危险") -> TruckCommand("flasher4way", R.string.truck_cmd_flasher, 150)
        has("远光") -> TruckCommand("hblight", R.string.truck_cmd_hblight, 150)
        has("近光", "大灯", "灯光") -> TruckCommand("light", R.string.truck_cmd_light, 150)
        has("雨刷") -> TruckCommand("wipers", R.string.truck_cmd_wipers, 150)
        has("手刹", "驻车") -> TruckCommand("parkingbrake", R.string.truck_cmd_parking, 150)
        has("定速") -> TruckCommand("cruiectrl", R.string.truck_cmd_cruise, 150)
        has("喇叭") -> TruckCommand("horn", R.string.truck_cmd_horn, 400)

        has("左窗") -> if (has("降", "下", "开")) {
            TruckCommand("lwinopen", R.string.truck_cmd_lwinopen, 600)
        } else {
            TruckCommand("lwinclose", R.string.truck_cmd_lwinclose, 600)
        }

        has("右窗") -> if (has("降", "下", "开")) {
            TruckCommand("rwinopen", R.string.truck_cmd_rwinopen, 600)
        } else {
            TruckCommand("rwinclose", R.string.truck_cmd_rwinclose, 600)
        }

        else -> null
    }
}
