package io.gatta.core.trucksim

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 向游戏发虚拟输入。
 *
 * 走的是 TruckTel 的 `/api/rest/input/...`，游戏把我们当成一个手柄，
 * 所以窗口有没有焦点都不影响。命令是「语义」的：说 `lblinker` 就是转向灯，
 * 不用管你键盘上绑的是 L 还是别的。
 *
 * ── 这一版修的是「转向灯卡死」 ─────────────────────
 *
 * 旧版所有开关都走 hold → delay → release。问题出在两处：
 *
 * 1. release 没兜底。只要那一次 HTTP 超时或者协程被取消，
 *    这个通道就永远停在「按住」状态。SCS 的语义输入会让所有来源混合，
 *    只要有一个源一直按着，玩家键盘按同一个 mix 就再也发不出边沿——
 *    表现就是**转向灯关不掉也打不开**，连电脑端都被拖住。
 *
 * 2. 校验失败会补发一次。而快照是 10Hz 节流出来的，本来就有延迟，
 *    于是「其实已经翻过去了」被误判成没翻，补发一次又翻回来。
 *
 * 现在的规矩：
 * - 切换类开关一律用 [press]（单帧，TruckTel 自己释放，绝不会残留）
 * - [pulse] 只给必须按住的通道，且用 try/finally 保证「松手」一定发出去
 * - [toggleWithVerify] 先清场再按，只补发一次，补发前也先清场
 * - [releaseAll] 连上之后清一次场，把上次留下的残局收拾掉
 *
 * 注意返回值的含义：`true` 只代表**命令成功入队**，不代表车已经执行了。
 * 输入通道必须在 PC 的 `config.yaml` 的 `inputs` 里注册过才能用，
 * 没注册的话这里会一直返回 false。
 */
object TruckSimInput {

    /** config.yaml 里可能注册的通道 → 类型。实际有哪些要靠 input/list 探测。 */
    val registeredChannels = linkedMapOf(
        "lblinkerh" to "binary",
        "rblinkerh" to "binary",
        "lblinker" to "binary",
        "rblinker" to "binary",
        "lwinopen" to "binary",
        "lwinclose" to "binary",
        "rwinopen" to "binary",
        "rwinclose" to "binary",
        "engine" to "binary",
        "light" to "binary",
        "lightoff" to "binary",
        "lightpark" to "binary",
        "lighton" to "binary",
        "hblight" to "binary",
        "flasher4way" to "binary",
        "beacon" to "binary",
        "wipers" to "binary",
        "parkingbrake" to "binary",
        "cruiectrl" to "binary",
        "cruiectrlin" to "binary",
        "cruiectrldec" to "binary",
        "horn" to "binary",
        "airhorn" to "binary",
        "lighthorn" to "binary",
        "display" to "binary",
        "retarderup" to "binary",
        "retarderdown" to "binary",
    )

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(2000, TimeUnit.MILLISECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    /**
     * 输入串行锁。
     *
     * 2026-11-07 实测结论：`set` 对 binary 通道无效（HTTP 返回 true，灯纹丝不动），
     * `press` 在 60fps 下大约十次里漏七八次，**只有 hold → 150ms → release 稳**：
     * 左灯切四次、右灯切两次，六次全部正确复现。
     *
     * 但 hold 和 release 是两次独立 HTTP 请求，**到达顺序不保证**。
     * release 先到、hold 后到 = 通道永久按住，电脑端键盘一起哑掉。
     * 所以整串动作必须排队，同一时刻只允许一条在路上。
     */
    private val inputLock = Mutex()

    /** 把一整串输入动作串起来跑，中途不许别的输入插进来。 */
    suspend fun <T> exclusive(block: suspend () -> T): T = inputLock.withLock { block() }

    /**
     * 单帧按下。TruckTel 会在一帧之后自动释放。
     *
     * 切换类的开关（转向灯、双闪、灯光档）都该用它——它没有「残局」，
     * 这是它比 hold+release 更重要的优点，而不只是更省事。
     */
    suspend fun press(inputId: String): Boolean = send("press", inputId, null)

    /**
     * 短脉冲：按住 [holdMs] 再松开。
     *
     * 只给「按住才动」的通道（车窗）用。切换类开关别用。
     *
     * 这里的关键不是那几十毫秒，而是 try/finally：
     * 不管中间抛异常、被取消、还是写到一半断网，**松手一定发出去**。
     * 少了这一层，通道就会卡在按住状态，把电脑端的键盘一起堵死。
     */
    suspend fun pulse(inputId: String, holdMs: Long = 60): Boolean {
        if (!hold(inputId)) return false
        return try {
            delay(holdMs)
            true
        } finally {
            // 失败也要吞掉异常：清场是尽力而为，不该把调用方一起炸掉。
            runCatching { release(inputId) }
        }
    }

    /** 转向灯这一类「按一下翻转」的通道。清场时只管这几个。 */
    val blinkerChannels = listOf("lblinker", "rblinker", "lblinkerh", "rblinkerh")

    /**
     * 切换类开关：按住一小会儿再松开，游戏在按下沿翻转一次。
     *
     * 这里走过三个版本，把话说全，免得下次又绕回去：
     *
     * 1. hold → release，没有兜底。丢一次释放就永久卡住。
     * 2. 只发 press。TruckTel 说"按一帧自动放开"，但 60fps 下经常漏采样，
     *    表现就是「按钮亮着、点了完全没反应」。
     * 3. 读回校验 + 补发。`truck.light.blinker` 本来就在闪，布尔值一直在跳，
     *    必然误判，补发一次又把灯翻回来。
     *
     * 现在：按之前清一次，按住 70ms 跨够帧数，按完再清两次。
     *
     * **为什么释放要发两次**：`release` 是唯一的解药，丢一次这个通道就会
     * 一直处于「按住」状态——游戏里表现为灯关不掉，电脑端键盘也一起失灵，
     * 只能手动点「松开全部」。多发一遍只花几毫秒，值得。
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun toggleWithVerify(
        inputId: String,
        readBack: (TruckSnapshot) -> Boolean,
    ): Boolean {
        release(inputId)
        delay(50)

        val ok = pulse(inputId, holdMs = 150)

        release(inputId)
        release(inputId)
        return ok
    }

    /**
     * 兜底清场：把转向灯的四个通道统统松一遍。
     *
     * 界面每隔几秒调一次。这是防御式写法，理由很实在：
     * 只要有一次 release 没送到，通道就会一直「按着」，
     * 电脑端键盘再也取消不掉。与其等用户发现卡住了手动救，不如一直扫。
     *
     * 只碰转向灯，不碰正在按住的车窗。
     */
    suspend fun releaseBlinkers(): Int = releaseAll(blinkerChannels)

    /** 按住不放：车窗、喇叭这种「按住才动」的通道。 */
    suspend fun hold(inputId: String): Boolean = send("hold", inputId, null)

    /** 松开。 */
    suspend fun release(inputId: String): Boolean = send("release", inputId, null)

    /**
     * 清场：把一批通道统统松开一次。
     *
     * 连上之后跑一遍、以及用户按「松开全部按键」时跑。
     * 游戏里「关不掉也打不开」这种症状，九成是上一次的按住状态没被放开。
     *
     * @return 成功松开的通道数
     */
    suspend fun releaseAll(channels: Collection<String>): Int {
        var ok = 0
        for (id in channels) {
            if (release(id)) ok++
        }
        return ok
    }

    /** 轴类通道赋值，0..1 的 float。 */
    suspend fun set(inputId: String, value: Float): Boolean =
        send("set", inputId, value.toString())

    /** 一键设置灯光三档开关：0 关 / 1 示宽 / 2 近光。 */
    suspend fun setLightMode(mode: Int): Boolean = when (mode) {
        0 -> press("lightoff")
        1 -> press("lightpark")
        else -> press("lighton")
    }

    private suspend fun send(command: String, inputId: String, value: String?): Boolean =
        withContext(Dispatchers.IO) {
            val endpoint = TruckSimRuntime.currentEndpoint()
            if (endpoint.host.isBlank()) return@withContext false

            val suffix = if (value == null) "" else "/$value"
            val url = "http://${endpoint.host}:${endpoint.port}/api/rest/input/$command/$inputId$suffix"

            runCatching {
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use false
                    response.body?.string()?.trim() == "true"
                }
            }.getOrDefault(false)
        }
}
