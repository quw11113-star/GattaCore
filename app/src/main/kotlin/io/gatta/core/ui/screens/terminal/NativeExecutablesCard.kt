package io.gatta.core.ui.screens.terminal

import io.gatta.core.AppStrings
import android.content.Context
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.agent.terminal.TerminalRuntime
import io.gatta.core.ui.components.GattaCard
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDefaults
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.concurrent.TimeUnit

private data class NativeExecutableItem(val name: String, val size: Long, val format: String, val executable: Boolean)

/** 原生模式下列出应用私有 files/bin 里的可执行文件；格式判定复用 exec 工具同一套探测。 */
@Composable
internal fun NativeExecutablesCard(context: Context) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var items by remember { mutableStateOf<List<NativeExecutableItem>>(emptyList()) }
    var running by remember { mutableStateOf<String?>(null) }
    var output by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        loading = true
        items = withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "bin")
            if (!dir.isDirectory) {
                emptyList()
            } else {
                dir.listFiles()
                    ?.filter { it.isFile }
                    ?.sortedBy { it.name }
                    ?.map { file ->
                        NativeExecutableItem(
                            name = file.name,
                            size = file.length(),
                            format = TerminalRuntime.executableFormat(file).name.lowercase(),
                            executable = file.canExecute(),
                        )
                    }.orEmpty()
            }
        }
        loading = false
    }

    GattaCard(
        modifier = Modifier
            .padding(horizontal = GattaPreferenceDefaults.SidePadding)
            .padding(top = 8.dp, bottom = GattaPreferenceDefaults.GroupSpacing),
        insideMargin = PaddingValues(16.dp),
    ) {
        Text(
            text = stringResource(R.string.capability_linux_native_summary),
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
    GattaPreferenceGroup {
        if (loading) {
            GattaPreference(title = stringResource(R.string.linux_installing), summary = "")
        } else if (items.isEmpty()) {
            GattaPreference(title = stringResource(R.string.capability_linux_native_requirements), summary = "")
        } else {
            items.forEachIndexed { index, item ->
                if (index > 0) GattaPreferenceDivider(hasLeading = false)
                GattaPreference(
                    title = item.name,
                    summary = "${item.format} · ${item.size} B" + if (item.executable) "" else AppStrings.get(R.string.nec_000),
                    enabled = item.executable && running == null,
                    onClick = {
                        if (running != null || !item.executable) return@GattaPreference
                        running = item.name
                        output = null
                        scope.launch {
                            val text = withContext(Dispatchers.IO) {
                                runNative(File(context.filesDir, "bin"), item.name)
                            }
                            output = text
                            running = null
                        }
                    },
                )
            }
        }
    }
    running?.let { name ->
        GattaCard(
            modifier = Modifier
                .padding(horizontal = GattaPreferenceDefaults.SidePadding)
                .padding(bottom = GattaPreferenceDefaults.GroupSpacing),
            insideMargin = PaddingValues(16.dp),
        ) {
            Text(
                text = AppStrings.get(R.string.nec_001, name),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
    output?.let { text ->
        GattaCard(
            modifier = Modifier
                .padding(horizontal = GattaPreferenceDefaults.SidePadding)
                .padding(bottom = GattaPreferenceDefaults.GroupSpacing),
            insideMargin = PaddingValues(16.dp),
        ) {
            Text(
                text = text,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

/** 走 root 通道执行：应用自身域受 SELinux neverallow 限制，不能直接 exec 私有目录里的二进制。 */
private fun runNative(dir: File, name: String): String {
    val file = File(dir, name)
    val quoted = "'" + file.absolutePath.replace("'", "'\\''") + "'"
    return runCatching {
        val process = try {
            ProcessBuilder("su", "-c", quoted)
                .directory(dir)
                .redirectErrorStream(true)
                .start()
        } catch (failure: Throwable) {
            return AppStrings.get(R.string.nec_002)
        }
        val text = process.inputStream.bufferedReader().use { it.readText() }
        val finished = process.waitFor(20, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            AppStrings.get(R.string.nec_003)
        } else {
            val trimmed = text.trim()
            "exit=${process.exitValue()}  " + trimmed.take(1500) + if (trimmed.length > 1500) " …" else ""
        }
    }.getOrElse { AppStrings.get(R.string.nec_004, it.javaClass.simpleName, it.message.orEmpty()) }
}
