package io.gatta.core.ui.screens.backup

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.safeLogType
import io.gatta.core.core.safeStackTrace
import io.gatta.core.data.repository.GattaBackupSummary
import io.gatta.core.data.repository.backup.ImportDisposition
import io.gatta.core.data.repository.backup.ImportPlan
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDefaults
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaWindowDialog
import io.gatta.core.ui.components.MiuixDialogActions
import io.gatta.core.ui.components.MiuixScaffoldPage
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun DataBackupScreen(
    context: Context,
    onBack: () -> Unit,
    onExport: suspend (OutputStream, Boolean) -> GattaBackupSummary,
    onInspect: suspend (InputStream) -> ImportPlan,
    onImport: suspend (InputStream) -> GattaBackupSummary,
) {
    var busy by remember { mutableStateOf(false) }
    // 默认不导出密钥；勾选后明文写入 ZIP。
    var includeSecrets by remember { mutableStateOf(false) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var pendingPlan by remember { mutableStateOf<ImportPlan?>(null) }

    fun showFailure(throwable: Throwable) {
        if (throwable is CancellationException) throw throwable
        AndroidAgentLogger.error("Agent backup UI failed: type=${throwable.safeLogType()}\n${throwable.safeStackTrace()}")
        Toast.makeText(
            context,
            throwable.message ?: context.getString(R.string.data_backup_failed),
            Toast.LENGTH_LONG,
        ).show()
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        BackupDocumentIo.scope.launch {
            var completed = false
            try {
                val resolver = context.applicationContext.contentResolver
                val output = resolver.openOutputStream(uri, "wt")
                    ?: error(context.getString(R.string.data_backup_file_open_failed))
                output.use { onExport(it, includeSecrets) }
                // 不再对刚写入的 SAF URI 立即回读：export() 已在写盘前完成本地 verify-zip，
                // 部分 ROM / 云盘 DocumentsProvider 对新建 URI 立刻 openInputStream 会失败，
                // 那会把一份正常备份当失败删掉。
                completed = true
                withContext(Dispatchers.Main) {
                    Toast.makeText(context.applicationContext, R.string.data_backup_exported, Toast.LENGTH_SHORT).show()
                }
            } catch (throwable: Throwable) {
                runCatching { context.applicationContext.contentResolver.delete(uri, null, null) }
                withContext(Dispatchers.Main) { showFailure(throwable) }
            } finally {
                if (!completed) AndroidAgentLogger.warn("Incomplete backup document removed")
                withContext(Dispatchers.Main) { busy = false }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            busy = true
            BackupDocumentIo.scope.launch {
                try {
                    val input = context.applicationContext.contentResolver.openInputStream(uri)
                        ?: error(context.getString(R.string.data_backup_file_open_failed))
                    val plan = input.use { onInspect(it) }
                    withContext(Dispatchers.Main) {
                        pendingImportUri = uri
                        pendingPlan = plan
                        showImportDialog = true
                    }
                } catch (throwable: Throwable) {
                    withContext(Dispatchers.Main) { showFailure(throwable) }
                } finally {
                    withContext(Dispatchers.Main) { busy = false }
                }
            }
        }
    }

    MiuixScaffoldPage(
        title = stringResource(R.string.data_backup_title),
        onBack = onBack,
    ) {
        item(key = "warning") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                GattaPreference(
                    title = stringResource(R.string.data_backup_warning_title),
                    summary = stringResource(R.string.data_backup_warning_summary),
                )
            }
        }
        item(key = "scope-title") {
            GattaPreferenceGroupTitle(stringResource(R.string.data_backup_scope_title))
        }
        item(key = "scope-card") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                GattaPreference(
                    title = stringResource(R.string.data_backup_scope_included_title),
                    summary = stringResource(R.string.data_backup_scope_included_summary),
                )
                GattaPreferenceDivider()
                GattaPreference(
                    title = stringResource(R.string.data_backup_scope_excluded_title),
                    summary = stringResource(R.string.data_backup_scope_excluded_summary),
                )
            }
        }
        item(key = "actions-title") {
            GattaPreferenceGroupTitle(stringResource(R.string.data_backup_actions))
        }
        item(key = "actions-card") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                GattaSwitchPreference(
                    title = stringResource(R.string.data_backup_include_secrets_title),
                    summary = stringResource(R.string.data_backup_include_secrets_summary),
                    checked = includeSecrets,
                    onCheckedChange = { includeSecrets = it },
                    enabled = !busy,
                )
                GattaPreferenceDivider(hasLeading = true)
                GattaArrowPreference(
                    title = stringResource(R.string.data_backup_export),
                    summary = if (busy) {
                        stringResource(R.string.data_backup_working)
                    } else {
                        stringResource(R.string.data_backup_export_summary)
                    },
                    enabled = !busy,
                    startAction = {
                        BackupIcon(
                            icon = Icons.Rounded.Download,
                            loading = busy,
                        )
                    },
                    onClick = {
                        exportLauncher.launch(defaultBackupFileName())
                    },
                )
                GattaPreferenceDivider(hasLeading = true)
                GattaArrowPreference(
                    title = stringResource(R.string.data_backup_import),
                    summary = stringResource(R.string.data_backup_import_summary),
                    enabled = !busy,
                    startAction = {
                        BackupIcon(
                            icon = Icons.Rounded.Description,
                            loading = false,
                        )
                    },
                    onClick = {
                        importLauncher.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/octet-stream",
                                "application/json",
                                "text/plain",
                            ),
                        )
                    },
                )
            }
        }
    }

    if (showImportDialog) {
        GattaWindowDialog(
            show = true,
            title = stringResource(R.string.data_backup_import_confirm_title),
            summary = pendingPlan?.let { plan ->
                val counts = plan.items.groupingBy { it.disposition }.eachCount()
                stringResource(
                    R.string.data_backup_plan_summary,
                    if (plan.legacy) stringResource(R.string.data_backup_format_legacy) else stringResource(R.string.data_backup_format_v2),
                    counts[ImportDisposition.RESTORE] ?: 0,
                    counts[ImportDisposition.SKIP] ?: 0,
                    counts[ImportDisposition.RELOGIN_REQUIRED] ?: 0,
                    counts[ImportDisposition.CONFLICT] ?: 0,
                    counts[ImportDisposition.INCOMPATIBLE] ?: 0,
                )
            } ?: stringResource(R.string.data_backup_import_confirm_summary),
            onDismissRequest = {
                if (!busy) {
                    showImportDialog = false
                    pendingImportUri = null
                    pendingPlan = null
                }
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                pendingPlan?.items?.forEach { item ->
                    val section = when (item.sectionId) {
                        "gatta.legacy-data" -> stringResource(R.string.data_backup_section_legacy)
                        "gatta-core.extensions" -> stringResource(R.string.data_backup_section_extensions)
                        "gatta-core.user-model" -> stringResource(R.string.data_backup_section_user_model)
                        "gatta-core.permissions" -> stringResource(R.string.data_backup_section_permissions)
                        "skills.user" -> stringResource(R.string.data_backup_section_skills)
                        "gatta.gifts" -> stringResource(R.string.data_backup_section_gifts)
                        "appearance.background" -> stringResource(R.string.data_backup_section_background)
                        "gatta-core.mcp" -> stringResource(R.string.data_backup_section_mcp)
                        "gatta-core.provider-config" -> stringResource(R.string.data_backup_section_providers)
                        else -> item.sectionId
                    }
                    val disposition = when (item.disposition) {
                        ImportDisposition.RESTORE -> stringResource(R.string.data_backup_status_restore)
                        ImportDisposition.SKIP -> stringResource(R.string.data_backup_status_skip)
                        ImportDisposition.RELOGIN_REQUIRED -> stringResource(R.string.data_backup_status_relogin)
                        ImportDisposition.CONFLICT -> stringResource(R.string.data_backup_status_conflict)
                        ImportDisposition.INCOMPATIBLE -> stringResource(R.string.data_backup_status_incompatible)
                    }
                    Text(
                        text = stringResource(R.string.data_backup_plan_item, section, disposition),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(vertical = 3.dp),
                    )
                }
                if (pendingPlan?.canCommit == false) {
                    Text(
                        text = stringResource(R.string.data_backup_plan_blocked),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                MiuixDialogActions(
                    confirmText = if (busy) {
                        stringResource(R.string.data_backup_working)
                    } else {
                        stringResource(R.string.action_import)
                    },
                    destructive = true,
                    cancelEnabled = !busy,
                    confirmEnabled = !busy && (pendingPlan?.canCommit == true),
                    onCancel = {
                        showImportDialog = false
                        pendingImportUri = null
                        pendingPlan = null
                    },
                    onConfirm = {
                    val uri = pendingImportUri ?: return@MiuixDialogActions
                    showImportDialog = false
                    busy = true
                    BackupDocumentIo.scope.launch {
                        try {
                            val input = context.applicationContext.contentResolver.openInputStream(uri)
                                ?: error(context.getString(R.string.data_backup_file_open_failed))
                            input.use { onImport(it) }
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context.applicationContext, R.string.data_backup_imported, Toast.LENGTH_SHORT).show()
                            }
                        } catch (throwable: Throwable) {
                            withContext(Dispatchers.Main) { showFailure(throwable) }
                        } finally {
                            withContext(Dispatchers.Main) {
                                pendingImportUri = null
                                pendingPlan = null
                                busy = false
                            }
                        }
                    }
                    },
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun BackupIcon(icon: ImageVector, loading: Boolean) {
    Box(
        // 与 GattaPreferenceIcon 同宽，正文和分割线起点保持对齐。
        modifier = Modifier.size(GattaPreferenceDefaults.IconSize),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            InfiniteProgressIndicator(size = 20.dp)
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MiuixTheme.colorScheme.onBackground,
            )
        }
    }
}

private object BackupDocumentIo {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

private fun defaultBackupFileName(): String =
    "Gatta-Core-backup-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.json"
