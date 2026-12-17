package io.gatta.core.pet

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool

/**
 * 提示音。
 *
 * 为什么是 SoundPool 而不是 MediaPlayer：它要放的是几百毫秒的音效，
 * 可能连着响好几次。MediaPlayer 每次都要走一遍 prepare，慢一步，还会叠着播。
 *
 * 加载是异步的：load() 只是排队，真正能播要等 onLoadComplete。
 * 所以这里分两张表——"已提交加载"和"已真正可用"，
 * 否则第一次调用会因为没加载好而白白丢掉，错过后面的重试机会。
 *
 * 音量走 [PetPrefs.soundVolume]，不复用系统媒体音量：
 * 那是你听歌的音量，不该被一只小桌宠绑在一起。
 * 每次播放都现读偏好，所以设置页拨完立刻生效，不用重启服务。
 */
internal object PetSoundPlayer {

    private var pool: SoundPool? = null
    /** SoundPool 内部 id → 资源 id，用于回调时对应回来。 */
    private val poolIds = mutableMapOf<Int, Int>()
    /** 已经真正加载完、可以播的资源 id。 */
    private val ready = mutableSetOf<Int>()
    private val lastPlayAt = mutableMapOf<Int, Long>()

    /** 两次同名音之间至少隔这么久，防止事件风暴把耳朵吵炸。 */
    private const val MIN_GAP_MS = 900L

    /** 试听时连点也不该变成一串爆音。 */
    private const val PREVIEW_GAP_MS = 220L

    /**
     * 加载还没完成时就点过试听的资源。
     *
     * 没有这层的话，用户第一次拨音量再点试听会什么都没听到，
     * 然后怀疑是滑块坏了——实际只是 30 毫秒后才加载完。
     */
    @Volatile
    private var pendingPreview: Int? = null

    /** 正常播报：受 [MIN_GAP_MS] 节流，音量取用户设置。 */
    fun play(context: Context, resId: Int) {
        val soundPool = ensurePool(context) ?: return
        val gain = PetPrefs.soundGain(context)
        if (gain <= 0f) return

        val now = System.currentTimeMillis()
        val last = lastPlayAt[resId] ?: 0L
        if (now - last < MIN_GAP_MS) return
        lastPlayAt[resId] = now

        playInternal(context, soundPool, resId, gain)
    }

    /**
     * 试听。
     *
     * 和 [play] 的区别只有两处：节流更短、未加载完就等加载完再响。
     * 用户在音量页拨一下就点一次，任何「点了没反应」都会让人以为坏掉了。
     */
    fun preview(context: Context, resId: Int) {
        val soundPool = ensurePool(context) ?: return
        val gain = PetPrefs.soundGain(context)

        val now = System.currentTimeMillis()
        val last = lastPlayAt[resId] ?: 0L
        if (now - last < PREVIEW_GAP_MS) return
        lastPlayAt[resId] = now

        // 静音时不响，但也不该让用户以为按钮死了——界面那边会照常给出提示。
        if (gain <= 0f) return
        pendingPreview = resId
        playInternal(context, soundPool, resId, gain)
    }

    /**
     * 真正下手的那个。
     *
     * 资源不在池里就提交加载并记下「想让它响」，等 onLoadComplete 补上。
     */
    private fun playInternal(context: Context, soundPool: SoundPool, resId: Int, gain: Float) {
        val id = poolIds.entries.firstOrNull { it.value == resId }?.key
        if (id == null) {
            submitLoad(context, soundPool, resId)
            return
        }
        if (resId !in ready) return
        pendingPreview = null
        runCatching { soundPool.play(id, gain, gain, 1, 0, 1f) }
    }

    private fun submitLoad(context: Context, soundPool: SoundPool, resId: Int) {
        if (resId in poolIds.values) return
        val id = runCatching { soundPool.load(context, resId, 1) }.getOrDefault(0)
        if (id != 0) poolIds[id] = resId
    }

    /** 启动时把两个音效都预加载好，省得第一次该响的时候是哑的。 */
    fun preload(context: Context) {
        val soundPool = ensurePool(context) ?: return
        listOf(io.gatta.core.R.raw.pet_done, io.gatta.core.R.raw.pet_error).forEach { resId ->
            submitLoad(context, soundPool, resId)
        }
    }

    private fun ensurePool(context: Context): SoundPool? {
        pool?.let { return it }
        return runCatching {
            SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
                .also { created ->
                    created.setOnLoadCompleteListener { sp, sampleId, status ->
                        val resId = poolIds[sampleId]
                        if (status == 0) {
                            if (resId != null) {
                                ready += resId
                                // 加载期间点过试听的话，这里补上这一次。
                                if (pendingPreview == resId) {
                                    pendingPreview = null
                                    val gain = PetPrefs.soundGain(context)
                                    if (gain > 0f) {
                                        runCatching { sp.play(sampleId, gain, gain, 1, 0, 1f) }
                                    }
                                }
                            }
                        } else {
                            poolIds.remove(sampleId)
                        }
                    }
                    pool = created
                }
        }.getOrNull()
    }

    /** 关掉桌宠时释放，别在后台占着音频通道。 */
    fun release() {
        runCatching { pool?.release() }
        pool = null
        poolIds.clear()
        ready.clear()
        lastPlayAt.clear()
        pendingPreview = null
    }
}
