package io.gatta.core.ui.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.libxposed.service.XposedService
import io.gatta.core.GattaApp
import io.gatta.core.R
import io.gatta.core.agent.device.RootAccess
import io.gatta.core.agent.device.RootAccessState
import io.gatta.core.agent.device.RootAccessStatus
import io.gatta.core.agent.tool.AgentToolCapabilities

internal data class DeviceCapabilitiesUi(
    val root: RootAccessState,
    // 服务回调只反映 Binder 连接，不能用于判断管理器中的模块开关或 Hook 生效状态。
    val xposedConnected: Boolean,
    val tools: AgentToolCapabilities,
) {
    val accessibilityAvailable: Boolean get() = tools.accessibilityAvailable
}


@Composable
internal fun rememberDeviceCapabilities(): DeviceCapabilitiesUi {
    val context = LocalContext.current.applicationContext
    val root by RootAccess.state.collectAsState()
    var xposedConnected by remember { mutableStateOf(GattaApp.serviceInstance != null) }
    var tools by remember { mutableStateOf(AgentToolCapabilities.capture(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val listener = object : GattaApp.ServiceStateListener {
            override fun onServiceStateChanged(service: XposedService?) {
                xposedConnected = service != null
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                RootAccess.refresh(context)
                tools = AgentToolCapabilities.capture(context)
            }
        }
        GattaApp.addServiceStateListener(listener, notifyImmediately = true)
        owner.lifecycle.addObserver(observer)
        onDispose {
            GattaApp.removeServiceStateListener(listener)
            owner.lifecycle.removeObserver(observer)
        }
    }
    // 用 withRootState 而不是 copy：copy 不会重算 tier，会造出
    // 「rootAvailable=true 但 tier=NONE」的矛盾对象，卡片就会误报「需要 Root」。
    return DeviceCapabilitiesUi(root, xposedConnected, tools.withRootState(root.isGranted))
}

internal fun RootAccessState.description(context: Context): String = context.getString(
    when {
        isChecking -> R.string.capability_root_checking
        status == RootAccessStatus.GRANTED -> R.string.capability_root_granted
        status == RootAccessStatus.UNAVAILABLE -> R.string.capability_root_unavailable
        status == RootAccessStatus.TIMED_OUT -> R.string.capability_root_timeout
        else -> R.string.capability_root_not_granted
    },
)
