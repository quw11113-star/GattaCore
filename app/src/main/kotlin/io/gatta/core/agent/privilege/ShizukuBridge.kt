package io.gatta.core.agent.privilege

import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * Shizuku 通道：借 uid 2000 的 shell 身份执行命令，不需要 root。
 *
 * 为什么必须有它：Android 里 uid 2000 只存在于 adb 派生进程和 Shizuku 派生进程。
 * App 自己跑 `sh -c id -u` 永远返回自己的 uid（实测 10362），
 * 所以只要没接 Shizuku，[PrivilegeTier.SHELL] 就是死代码，
 * shell 与 none 两档的可见工具目录必然完全一样。
 *
 * 边界：
 * - 只负责「查状态」「请求授权」「跑命令」三件事，不做缓存、不改系统状态；
 * - 授权弹窗由用户点，代码不轮询、不重试、不引导；
 * - binder 断开、未授权、进程没降到 shell，一律返回失败而不是抛异常。
 */
internal object ShizukuBridge {

    /** Shizuku 的授权请求码，与 Manifest 里 provider 无关，仅用于回调配对。 */
    const val REQUEST_CODE = 4213

    /** shell 身份的固定 uid。 */
    const val SHELL_UID = 2000

    data class Status(
        val binderAlive: Boolean = false,
        val permissionGranted: Boolean = false,
        val version: Int = 0,
        val uid: Int = -1,
    ) {
        /**
         * 四个条件同时成立才算真的能用。
         *
         * 只看 pingBinder 会误判：binder 活着、没授权、或者授权了但进程没降身份，
         * 这三种情况下真正执行命令都会失败。
         *
         * **uid 两种都算**：Shizuku 有 ADB 模式（uid 2000）和 root 模式（uid 0）。
         * [实测 2026-11-20] 本机 shizuku_server 是 root 进程，只认 2000 会把可用的
         * root 模式判成不可用，白扔掉一整条通道。
         */
        val usable: Boolean
            get() = binderAlive && permissionGranted && (uid == 0 || uid == SHELL_UID)

        /** 借到的实际身份，用于报告与日志。 */
        val mode: String
            get() = when {
                !binderAlive -> "none"
                !permissionGranted -> "locked"
                uid == 0 -> "root"
                uid == SHELL_UID -> "shell"
                else -> "uid_$uid"
            }
    }

    /** 读一次状态。每次调用都会真跑 `id -u` 验证身份，不缓存。 */
    fun status(): Status = runCatching {
        if (!Shizuku.pingBinder()) return@runCatching Status()
        val granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        val version = Shizuku.getVersion()
        val uid = if (granted) {
            execRaw(arrayOf("id", "-u")).getOrNull()?.trim()?.toIntOrNull() ?: -1
        } else {
            -1
        }
        Status(binderAlive = true, permissionGranted = granted, version = version, uid = uid)
    }.getOrElse { Status() }

    /**
     * 轻量判断：只看 binder 与授权，不跑命令。
     *
     * 执行器在每条命令前都要判一次，跑 `id -u` 会把每条命令翻倍，
     * 所以这里只做廉价检查；真正的身份验证留给 [exec] 里的 [status]。
     */
    fun ready(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** 已授权时什么都不做；未授权时弹一次系统授权窗。 */
    fun requestPermission(requestCode: Int = REQUEST_CODE): Boolean = runCatching {
        if (!Shizuku.pingBinder()) return@runCatching false
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return@runCatching true
        Shizuku.requestPermission(requestCode)
        true
    }.getOrElse { false }

    /**
     * 拉起授权并在结果回来后回调一次。
     *
     * 以前只有 requestPermission()：Shizuku 的回调没人接，用户在权限页点完授权，
     * 卡片不会变，只能手动再点一次「重新探测」。
     */
    fun requestPermissionAndThen(onResult: (Boolean) -> Unit) {
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                removePermissionListener(this)
                runCatching { onResult(grantResult == PackageManager.PERMISSION_GRANTED) }
            }
        }
        addPermissionListener(listener)
        if (!requestPermission()) removePermissionListener(listener)
    }
    fun addPermissionListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.addRequestPermissionResultListener(listener) }
    }

    fun removePermissionListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
    }

    /**
     * 用 shell 身份跑一条命令，返回 stdout 与 stderr 合并后的文本。
     *
     * 不给 [Status] 缓存：授权可能在这条命令之前刚被撤销，
     * 每次现查一次 `id -u` 才能保证「说能用就真的能用」。
     */
    fun exec(
        command: Array<String>,
        timeoutMillis: Long = 15_000L,
    ): Result<String> = runCatching {
        val status = status()
        if (!status.usable) error("SHIZUKU_UNAVAILABLE uid=${status.uid} granted=${status.permissionGranted}")
        execRaw(command, timeoutMillis).getOrThrow()
    }

    /**
     * 借 Shizuku 服务起一个进程。
     *
     * 不能用 `Shizuku.newProcess`：13.1.5 的 api 包里根本没有这个方法
     * （[实测 2026-11-20] javap 全量导出确认，编译报 it is private），
     * 只有 AIDL 的 `IShizukuService.newProcess` 能用，
     * 返回的 `IRemoteProcess` 还得自己包成 `Process`。
     */
    fun newProcess(command: Array<String>): Process {
        val binder = Shizuku.getBinder() ?: error("SHIZUKU_BINDER_NULL")
        val remote = IShizukuService.Stub.asInterface(binder).newProcess(command, null, null)
            ?: error("SHIZUKU_NEW_PROCESS_NULL")
        return RemoteProcess(remote)
    }

    /** `IRemoteProcess` 的 `Process` 适配层。 */
    private class RemoteProcess(private val remote: IRemoteProcess) : Process() {
        override fun getOutputStream(): OutputStream =
            FileOutputStream(remote.outputStream.fileDescriptor)

        override fun getInputStream(): InputStream =
            ParcelFileDescriptor.AutoCloseInputStream(remote.inputStream)

        override fun getErrorStream(): InputStream =
            ParcelFileDescriptor.AutoCloseInputStream(remote.errorStream)

        override fun waitFor(): Int = remote.waitFor()

        override fun exitValue(): Int = remote.exitValue()

        override fun destroy() {
            runCatching { remote.destroy() }
        }

        /** 服务端自带超时等待，比自己轮询 exitValue 可靠。 */
        override fun waitFor(timeoutMillis: Long, unit: TimeUnit): Boolean =
            runCatching { remote.waitForTimeout(timeoutMillis, unit.name) }.getOrDefault(false)
    }

    /** 不校验身份，直接借 binder 起进程。只有 [status] 与 [exec] 该用它。 */
    private fun execRaw(
        command: Array<String>,
        timeoutMillis: Long = 15_000L,
    ): Result<String> = runCatching {
        if (!Shizuku.pingBinder()) error("SHIZUKU_BINDER_DEAD")
        val process = newProcess(command)
        val out = StringBuilder()
        val err = StringBuilder()
        val outReader = Thread {
            runCatching { process.inputStream.bufferedReader().use { out.append(it.readText()) } }
        }.apply { isDaemon = true }
        val errReader = Thread {
            runCatching { process.errorStream.bufferedReader().use { err.append(it.readText()) } }
        }.apply { isDaemon = true }
        outReader.start()
        errReader.start()
        val finished = runCatching { process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroy() }
            error("SHIZUKU_TIMEOUT after ${timeoutMillis}ms")
        }
        outReader.join(2_000L)
        errReader.join(2_000L)
        val text = buildString {
            append(out)
            if (err.isNotEmpty()) {
                if (isNotEmpty() && !endsWith("\n")) append('\n')
                append(err)
            }
        }
        val code = runCatching { process.exitValue() }.getOrDefault(-1)
        if (code != 0) {
            error("EXIT_$code${if (text.isBlank()) "" else ": " + text.trim().take(400)}")
        }
        text
    }
}
