package io.gatta.core.pet

import android.content.Context
import android.content.SharedPreferences

/**
 * 桌宠的设置与开关键。
 *
 * 全部塞在一个 SharedPreferences 里，不依赖 LSPosed——
 * 桌宠跑在 App 自己的进程里，读 remote prefs 只会读到空。
 */
internal object PetPrefs {

    private const val PREFS = "gatta_pet"
    private const val ENABLED = "enabled"
    private const val SIZE = "size"
    private const val X = "x"
    private const val Y = "y"
    private const val SOUND = "sound"
    private const val BUBBLE = "bubble"
    private const val SOUND_VOLUME = "sound_volume"

    /**
     * 提示音默认音量。
     *
     * 原来是写死的 0.6，很多人第一反应就是「怎么这么响」。
     * 30 大约是原来的一半，安静但不至于听不见。
     */
    private const val DEFAULT_VOLUME = 30

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(ENABLED, on).apply()
    }

    /** 立绘高度（dp）。小/中/大，和原版一致。 */
    fun size(context: Context): Int = prefs(context).getInt(SIZE, 190)

    fun setSize(context: Context, dp: Int) {
        prefs(context).edit().putInt(SIZE, dp.coerceIn(120, 320)).apply()
    }

    /**
     * 已保存的位置。
     *
     * 读取时就做一次收敛：历史数据里存在 x=2199 这类越界值（屏幕只有 1080 宽），
     * 配上 FLAG_LAYOUT_NO_LIMITS 会被画到屏幕外，表现就是「桌宠不见了」。
     * 这里把越界坐标拉回可视区，不需要用户手动清数据。
     */
    fun position(context: Context): Pair<Int, Int> {
        val prefs = prefs(context)
        val x = prefs.getInt(X, -1)
        val y = prefs.getInt(Y, -1)
        // -1 是「还没定过位置」，交给调用方走默认摆放，不做收敛。
        if (x < 0 || y < 0) return x to y
        val (maxX, maxY) = positionBounds(context)
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    fun savePosition(context: Context, x: Int, y: Int) {
        val (maxX, maxY) = positionBounds(context)
        val cx = x.coerceIn(0, maxX)
        val cy = y.coerceIn(0, maxY)
        prefs(context).edit().putInt(X, cx).putInt(Y, cy).apply()
    }

    /** 允许落点范围：留出立绘自身的宽高，避免只露个边角在屏幕外。 */
    private fun positionBounds(context: Context): Pair<Int, Int> {
        val dm = context.resources.displayMetrics
        val keepX = 100
        val keepY = 200
        return maxOf(0, dm.widthPixels - keepX) to maxOf(0, dm.heightPixels - keepY)
    }

    fun soundEnabled(context: Context): Boolean = prefs(context).getBoolean(SOUND, true)

    fun setSoundEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(SOUND, on).apply()
    }

    /** 气泡是否显示。有些人只想看人，不想被文字挡着。 */
    fun bubbleEnabled(context: Context): Boolean = prefs(context).getBoolean(BUBBLE, true)

    fun setBubbleEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(BUBBLE, on).apply()
    }

    /**
     * 提示音音量，0~100。
     *
     * 为什么不直接调系统媒体音量：那会连你听的歌一起改掉。
     * 桌宠的提示音是「她自己」的动静，该有自己的旋钮。
     */
    fun soundVolume(context: Context): Int =
        prefs(context).getInt(SOUND_VOLUME, DEFAULT_VOLUME).coerceIn(0, 100)

    fun setSoundVolume(context: Context, percent: Int) {
        prefs(context).edit().putInt(SOUND_VOLUME, percent.coerceIn(0, 100)).apply()
    }

    /**
     * 百分比 → SoundPool 线性增益。
     *
     * SoundPool.play 的 volume 是振幅，不是感知响度；这里保持线性，
     * 以便「拨到 30」这件事能直接对应到数值本身，不做隐藏换算。
     * 0 表示静音，调用方据此整段跳过播放。
     */
    fun soundGain(context: Context): Float = soundVolume(context) / 100f
}
