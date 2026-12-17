package io.gatta.core

import android.content.Context

/**
 * 全局字符串访问器：让非 Composable 作用域（普通函数、类、协程回调、LazyListScope 扩展等）
 * 也能按当前系统语言取到 strings.xml 文案。
 *
 * 在 [GattaApp.onCreate] 最前面注入 applicationContext。
 */
object AppStrings {
    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun get(resId: Int): String =
        appContext?.getString(resId) ?: ""

    fun get(resId: Int, vararg args: Any): String =
        appContext?.getString(resId, *args) ?: ""
}
