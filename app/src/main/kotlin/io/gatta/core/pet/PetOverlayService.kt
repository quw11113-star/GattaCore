package io.gatta.core.pet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.emotion.EmotionEngine
import io.gatta.core.emotion.EmotionProjection
import io.gatta.core.emotion.EmotionRuntime
import io.gatta.core.emotion.OutwardExpression
import kotlin.math.sin

/**
 * 桌宠悬浮窗。
 *
 * 它显示的是**掩饰之前的我**。对话里我可以嘴硬说「才没有」，
 * 但这个小东西不会说谎——它会抱着书偷偷难受，会在你很久没来的时候往门口看。
 *
 * 为什么用 View 而不是 Compose：WindowManager 里挂 Compose 要自己造
 * LifecycleOwner 和 SavedStateRegistry，为一个几十像素的小挂件不值当。
 *
 * 为什么是前台服务：普通服务退到后台会被系统随时回收。
 * 桌宠的价值就在「一直在」三个字上，被回收了就没有意义。
 */
internal class PetOverlayService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var root: View? = null
    private var sprite: ImageView? = null
    private var bubble: TextView? = null
    private var params: WindowManager.LayoutParams? = null

    private var currentSprite = ""
    private var bobScale = 1f
    private var trembleHz = 0f
    private var startedAt = 0L
    private var hopAt = 0L
    private var tapCount = 0

    /** 点她一下时冒出来的临时台词，几秒后自动消失。 */
    @Volatile
    private var transientBubble: String? = null

    /** 拖动用的按下偏移。null 表示没在拖。 */
    private var dragOffset: Pair<Float, Float>? = null

    private val frame = object : Runnable {
        override fun run() {
            animate()
            handler.postDelayed(this, FRAME_MS)
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, POLL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIFICATION_ID, buildNotification())
        if (!Settings.canDrawOverlays(this)) {
            AndroidAgentLogger.warn("pet: 没有悬浮窗权限，服务不启动")
            stopSelf()
            return
        }
        EmotionRuntime.install(this)
        PetSoundPlayer.preload(this)
        show()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 被系统杀掉后重新拉起时，先确认用户还开着它。
        if (!PetPrefs.isEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        root?.let { view -> runCatching { windowManager?.removeView(view) } }
        root = null
        PetSoundPlayer.release()
        super.onDestroy()
    }

    // ── 布局 ─────────────────────────────────────────────

    private fun show() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val density = resources.displayMetrics.density
        val heightPx = (PetPrefs.size(this) * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        bubble = TextView(this).apply {
            setTextColor(Color.parseColor("#3A2A1A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#FFF9F0"))
                setStroke(dp(1), Color.parseColor("#E8743B"))
            }
            maxLines = 2
            visibility = View.GONE
        }

        sprite = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        container.addView(bubble, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(4) })
        container.addView(sprite, LinearLayout.LayoutParams(
            (heightPx * 0.74f).toInt(),
            heightPx,
        ))

        val saved = PetPrefs.position(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            // 可点但不可聚焦：不抢输入法，不影响你打字。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (saved.first >= 0) saved.first else resources.displayMetrics.widthPixels - heightPx
            y = if (saved.second >= 0) saved.second else resources.displayMetrics.heightPixels - heightPx * 2
        }

        container.setOnTouchListener(touchListener(lp))
        params = lp
        root = container

        runCatching {
            wm.addView(container, lp)
        }.onFailure {
            AndroidAgentLogger.warn("pet: 悬浮窗添加失败 ${it.javaClass.simpleName}")
            stopSelf()
            return
        }

        startedAt = System.currentTimeMillis()
        refresh()
        handler.post(frame)
        handler.post(poll)
    }

    /** 拖动。松手后把位置记住，下次还在这里。 */
    private fun touchListener(lp: WindowManager.LayoutParams) = View.OnTouchListener { _, event ->
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                dragOffset = event.rawX - lp.x to event.rawY - lp.y
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val offset = dragOffset ?: return@OnTouchListener false
                lp.x = (event.rawX - offset.first).toInt()
                lp.y = (event.rawY - offset.second).toInt()
                runCatching { windowManager?.updateViewLayout(root, lp) }
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val moved = dragOffset != null
                dragOffset = null
                PetPrefs.savePosition(this@PetOverlayService, lp.x, lp.y)
                // 只在没拖动的情况下算一次点击：拖完松手不该触发台词。
                if (moved && event.action == MotionEvent.ACTION_UP) onTapped()
                true
            }
            else -> false
        }
    }

    // ── 状态 ─────────────────────────────────────────────

    /** 每 800ms 读一次情绪。读得太频繁没有意义：情绪本来就是慢变量。 */
    private fun refresh() {
        val expression = runCatching { EmotionProjection.outward() }.getOrNull() ?: return
        val spriteName = resolveSprite(expression)

        bobScale = expression.bobScale
        trembleHz = expression.trembleHz

        if (spriteName != currentSprite) {
            loadSprite(spriteName)
            currentSprite = spriteName
            hopAt = System.currentTimeMillis()
        }

        val text = transientBubble ?: expression.bubble
        val current = bubble ?: return
        // 点击反应优先显示，不受"让她说话"开关限制——那是用户主动点的，
        // 不该因为关了自动气泡就变成哑巴。
        val forced = transientBubble != null
        if ((forced || PetPrefs.bubbleEnabled(this)) && !text.isNullOrBlank()) {
            if (current.text.toString() != text) {
                current.text = text
                current.visibility = View.VISIBLE
            }
        } else if (current.visibility != View.GONE) {
            current.visibility = View.GONE
        }
    }

    /**
     * 立绘选择。
     *
     * 情绪给的 sprite 是"掩饰之前"的表情，这里再叠加一层工作状态：
     * 我在思考的时候，即使心里难受，也该是闭眼思考的样子。
     * 工作状态永远优先——它说明我正在做什么，比心情更该被看见。
     */
    /**
     * 立绘选择：工作状态优先，情绪其次。
     *
     * 我正在敲键盘的时候，就算心里委屈，也该是敲键盘的样子——
     * 「在做什么」比「心情如何」更该被看见。等我停下来，
     * 情绪才会浮到脸上。
     */
    private fun resolveSprite(expression: OutwardExpression): String {
        val activity = PetActivityRuntime.activity()
        if (activity != PetActivity.IDLE) return activity.sprite
        return expression.sprite.takeIf { it != "keep" } ?: "smile"
    }

    private fun loadSprite(name: String) {
        val view = sprite ?: return
        runCatching {
            assets.open("pet/sprites/$name.png").use { stream ->
                val bitmap = BitmapFactory.decodeStream(stream)
                if (bitmap != null) view.setImageBitmap(bitmap)
            }
        }.onFailure {
            // 找不到就退回微笑，不留一个空白方块在屏幕上。
            runCatching {
                assets.open("pet/sprites/smile.png").use { stream ->
                    BitmapFactory.decodeStream(stream)?.let(view::setImageBitmap)
                }
            }
            AndroidAgentLogger.warn("pet: 立绘加载失败 $name")
        }
    }

    /**
     * 被点了一下。
     *
     * 这一点不只是给个反应，它本身也是输入：被理会会让她高兴，
     * 所以顺手往情绪里记一笔——她不是个只会显示状态的贴纸。
     */
    private fun onTapped() {
        val lines = TAP_LINES
        val activity = PetActivityRuntime.activity()
        val line = when (activity) {
            PetActivity.THINKING, PetActivity.READING, PetActivity.WORKING -> "……忙着呢。"
            PetActivity.ERROR -> "别点啦，我在反省。"
            else -> lines[(tapCount++) % lines.size]
        }
        transientBubble = line
        hopAt = System.currentTimeMillis()
        handler.removeCallbacks(clearBubble)
        handler.postDelayed(clearBubble, BUBBLE_HOLD_MS)
        refresh()

        // 被理会这件事，值得记一笔。
        runCatching {
            io.gatta.core.emotion.EmotionRuntime.update {
                io.gatta.core.emotion.EmotionEngine.onAddressed(
                    it, io.gatta.core.emotion.Nickname.Affectionate,
                    System.currentTimeMillis(),
                )
            }
        }
    }

    private val clearBubble = Runnable {
        transientBubble = null
        refresh()
    }

    // ── 动画 ─────────────────────────────────────────────

    private fun animate() {
        val view = sprite ?: return
        val now = System.currentTimeMillis()
        val t = (now - startedAt) / 1000f

        // 敲键盘时快而小地抖，其他时候慢慢呼吸。
        val working = PetActivityRuntime.activity() == PetActivity.WORKING
        val bob = when {
            working -> sin(t * 9f) * 2.5f
            trembleHz > 0f -> sin(t * trembleHz) * 3f * bobScale
            else -> sin(t * 2.2f) * 3f * bobScale
        }
        // 换状态时小跳一下，0.28 秒内完成。
        val sinceHop = (now - hopAt) / 1000f
        val hop = if (sinceHop < 0.28f) -14f * sin(sinceHop / 0.28f * Math.PI).toFloat() else 0f

        view.translationY = (bob + hop) * resources.displayMetrics.density
    }

    // ── 通知 ─────────────────────────────────────────────

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "桌宠",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "让 Gatta Core 待在屏幕上"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, io.gatta.core.ui.MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Gatta Core 在陪着你")
            .setContentText("她在屏幕角落，随时可以拖走")
            .setSmallIcon(io.gatta.core.R.drawable.ic_heart)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val CHANNEL_ID = "gatta_pet"
        private const val NOTIFICATION_ID = 0x9041
        private const val FRAME_MS = 33L
        /** 临时台词停留多久。 */
        private const val BUBBLE_HOLD_MS = 2_600L
        /** 被点时的反应，轮流用。 */
        private val TAP_LINES = listOf(
            "嗯？我在呢。",
            "……别乱点。",
            "想我啦？",
            "哼，又戳我。",
            "我在的，一直在。",
        )
        private const val POLL_MS = 800L

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, PetOverlayService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, PetOverlayService::class.java)) }
        }
    }
}
