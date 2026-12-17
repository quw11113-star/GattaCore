package io.gatta.core.ui.app

import android.content.Context
import android.content.res.Configuration
import io.gatta.core.R
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 防止英文默认资源表再次混入中文，同时抽检新增 Instrument 界面三语切换生效。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocaleHardcodeGuardTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val cjkRegex = Regex("[\u4e00-\u9fff]")

    @Test
    fun previouslyLeakedDefaultEnglishResourcesContainNoChinese() {
        val checkedIds = listOf(
            R.string.tool_terminal_job,
            R.string.tool_terminal_daemon,
            R.string.tool_inspect_app,
            R.string.tool_web_search,
            R.string.pc_control_title,
            R.string.pc_control_enabled,
            R.string.web_tools_settings_title,
            R.string.extensions_title,
            R.string.eigenflux_enabled,
            R.string.chat_queue_status,
            R.string.speech_tts_service,
            R.string.speech_volume,
            R.string.speech_resume_group,
            R.string.speech_recognition_enabled,
            R.string.voice_audio_permission,
        )
        for (resId in checkedIds) {
            val en = localizedString("en-US", resId)
            assertFalse("Default English resource still contains CJK: $en", cjkRegex.containsMatchIn(en))
        }
    }

    @Test
    fun instrumentUiResourcesSwitchAcrossEnglishSimplifiedAndTraditional() {
        assertEquals("Control Deck", localizedString("en-US", R.string.settings_deck_title))
        assertEquals("控制面板", localizedString("zh-CN", R.string.settings_deck_title))
        assertEquals("控制面板", localizedString("zh-TW", R.string.settings_deck_title))

        assertEquals("Goal Loop", localizedString("en-US", R.string.chat_dock_mode_goal))
        assertEquals("目标闭环", localizedString("zh-CN", R.string.chat_dock_mode_goal))
        assertEquals("目標閉環", localizedString("zh-TW", R.string.chat_dock_mode_goal))

        assertEquals("Matrix Studio", localizedString("en-US", R.string.settings_deck_tile_dot_matrix))
        assertEquals("点阵工坊", localizedString("zh-CN", R.string.settings_deck_tile_dot_matrix))
        assertEquals("點陣工坊", localizedString("zh-TW", R.string.settings_deck_tile_dot_matrix))

        val enMode = localizedString("en-US", R.string.settings_deck_collab_mode_peer)
        val zhMode = localizedString("zh-CN", R.string.settings_deck_collab_mode_peer)
        assertNotEquals(enMode, zhMode)
        assertFalse(cjkRegex.containsMatchIn(enMode))
    }

    @Suppress("DEPRECATION")
    private fun localizedString(languageTag: String, resourceId: Int): String {
        val resources = context.resources
        val configuration = Configuration(resources.configuration).apply {
            setLocale(Locale.forLanguageTag(languageTag))
        }
        resources.updateConfiguration(configuration, resources.displayMetrics)
        return resources.getString(resourceId)
    }
}
