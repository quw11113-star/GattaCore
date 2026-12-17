package io.gatta.core.emotion

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 情绪的落盘位置。
 *
 * 放 filesDir 而不是 SharedPreferences：它是一整份会变化的结构，
 * 塞进键值对里既看不清也没法导出。用户应该能打开看一眼我现在到底是什么状态。
 *
 * 写入用临时文件 + rename：写到一半被系统杀掉，坏的是临时文件，上一份还在。
 */
internal object EmotionStore {

    private const val FILE_NAME = "emotion-state.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    fun load(context: Context): EmotionState {
        val target = file(context)
        if (!target.exists()) return EmotionState()
        return runCatching {
            json.decodeFromString<EmotionState>(target.readText())
        }.onFailure {
            // 解码失败保留旧文件，下次仍然能读到；不静默清空。
            AndroidAgentLogger.warn("emotion: 状态文件无法解析，沿用默认值 ${it.javaClass.simpleName}")
        }.getOrDefault(EmotionState())
    }

    fun save(context: Context, state: EmotionState): Boolean = runCatching {
        val target = file(context)
        val temporary = File(target.parentFile, "$FILE_NAME.tmp")
        temporary.writeText(json.encodeToString(state))
        if (!temporary.renameTo(target)) {
            target.writeText(temporary.readText())
            temporary.delete()
        }
        true
    }.onFailure {
        AndroidAgentLogger.warn("emotion: 保存失败 ${it.javaClass.simpleName}")
    }.getOrDefault(false)

    /** 给界面用的只读路径，导出和排查时能直接看。 */
    fun path(context: Context): String = file(context).absolutePath
}
