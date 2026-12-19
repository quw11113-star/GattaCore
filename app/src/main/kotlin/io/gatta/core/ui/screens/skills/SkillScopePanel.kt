package io.gatta.core.ui.screens.skills

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.agent.skill.SkillIndexEntry
import io.gatta.core.agent.skill.SkillRuntime
import io.gatta.core.agent.skill.SkillScopeStore
import io.gatta.core.data.db.GattaDatabase
import io.gatta.core.ui.components.LocalInstrumentPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon

/**
 * 「按会话开关 Skills」。
 *
 * 左边选一个对话，右边勾它要用哪些技能。
 *
 * 只显示全局已启用的技能——全局关掉的在这里连出现都不该出现，
 * 不然用户会以为「在这里打开就能用」，那是骗人。
 *
 * 没勾的只是**本会话**不生效，全局设置一个字都不动。
 */
@Composable
internal fun SkillScopePanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current

    var conversations by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var skills by remember { mutableStateOf<List<SkillIndexEntry>>(emptyList()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        val list = withContext(Dispatchers.IO) {
            val convs = runCatching {
                GattaDatabase.get(context).conversationDao().conversations()
                    .sortedByDescending { it.updatedAt }
                    .take(20)
                    .map { it.id to it.title }
            }.getOrDefault(emptyList())

            val entries = runCatching {
                SkillRuntime.createIndexService(context).listInstalledSkills()
                    .filter { it.installed && it.enabled }
            }.getOrDefault(emptyList())

            convs to entries
        }
        conversations = list.first
        skills = list.second
        if (selectedId == null) selectedId = list.first.firstOrNull()?.first
    }

    Column(modifier = modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
        BasicText(
            text = AppStrings.get(R.string.ssp_000),
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
        )
        Spacer(Modifier.height(6.dp))

        if (conversations.isEmpty()) {
            BasicText(
                text = AppStrings.get(R.string.ssp_001),
                style = TextStyle(fontSize = 12.sp),
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }

        conversations.forEach { (id, title) ->
            val active = id == selectedId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { selectedId = id }
                    .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val palette = LocalInstrumentPalette.current
                Icon(
                    imageVector = if (active) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = if (active) palette.accent else palette.textMuted,
                )
                Spacer(Modifier.width(8.dp))
                BasicText(
                    text = title.ifBlank { AppStrings.get(R.string.ssp_002) },
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    ),
                )
            }
        }

        if (selectedId == null) return@Column

        Spacer(Modifier.height(6.dp))
        BasicText(
            text = AppStrings.get(R.string.ssp_003),
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
            modifier = Modifier.padding(top = 12.dp),
        )

        if (skills.isEmpty()) {
            BasicText(
                text = AppStrings.get(R.string.ssp_004),
                style = TextStyle(fontSize = 12.sp),
                modifier = Modifier.padding(vertical = 8.dp),
            )
            return@Column
        }

        skills.forEach { entry ->
            val enabled = remember(selectedId, entry.id, tick) {
                SkillScopeStore.isEnabled(context, selectedId, entry.id)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        SkillScopeStore.setEnabled(context, selectedId, entry.id, !enabled)
                        tick++
                    }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val palette = LocalInstrumentPalette.current
                Icon(
                    imageVector = if (enabled) Icons.Rounded.Check else Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = if (enabled) palette.ok else palette.textMuted,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.fillMaxWidth()) {
                    BasicText(
                        text = entry.name.ifBlank { entry.id },
                        style = TextStyle(fontSize = 13.sp),
                    )
                    if (entry.description.isNotBlank()) {
                        BasicText(
                            text = entry.description,
                            style = TextStyle(fontSize = 11.sp),
                        )
                    }
                }
            }
        }

        BasicText(
            text = AppStrings.get(R.string.ssp_005),
            style = TextStyle(fontSize = 11.sp),
            modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
        )
    }
}
