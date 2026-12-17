package io.gatta.core.agent.terminal

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal enum class PackageProfileInstallStage {
    CHECKING,
    DOWNLOADING,
    INSTALLING,
    COMPLETE,
}

internal data class PackageProfileInstallProgress(
    val stage: PackageProfileInstallStage,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
)

internal sealed interface PackageProfileInstallResult {
    data object AlreadyReady : PackageProfileInstallResult
    data object EnvironmentNotReady : PackageProfileInstallResult

    /** 依赖的 profile 尚未安装，按依赖链先装它。 */
    data class DependencyMissing(val profileId: String) : PackageProfileInstallResult
    data object Installed : PackageProfileInstallResult
    data class Failed(val stage: PackageProfileInstallStage) : PackageProfileInstallResult
}

internal data class LinuxPackageSpec(
    val packages: List<String> = emptyList(),
    val managedTool: ManagedLinuxTool? = null,
    val setupScript: String? = null,
)

internal data class LinuxPackageProfile(
    val id: String,
    val markerName: String,
    val revision: Int,
    val specs: Map<LinuxDistribution, LinuxPackageSpec>,
    /** 安装前必须就绪的前置 profile。 */
    val dependsOn: LinuxPackageProfile? = null,
) {
    fun spec(distribution: LinuxDistribution): LinuxPackageSpec = requireNotNull(specs[distribution])
}

internal object LinuxPackageProfiles {
    val PYTHON = LinuxPackageProfile(
        id = "python",
        markerName = AlpineEnvironmentPaths.PYTHON_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.PYTHON_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                managedTool = ManagedLinuxTool.UV,
                setupScript = """
                    UV_PYTHON_INSTALL_DIR=/opt/gatta/python UV_PYTHON_BIN_DIR=/usr/local/bin UV_PYTHON_INSTALL_BIN=1 uv python install --default --force
                """.trimIndent(),
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                managedTool = ManagedLinuxTool.UV,
                setupScript = """
                    UV_PYTHON_INSTALL_DIR=/opt/gatta/python UV_PYTHON_BIN_DIR=/usr/local/bin UV_PYTHON_INSTALL_BIN=1 uv python install --default --force
                """.trimIndent(),
            ),
        ),
    )
    val NODE = LinuxPackageProfile(
        id = "node",
        markerName = AlpineEnvironmentPaths.NODE_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.NODE_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                packages = listOf("nodejs-current", "npm"),
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                // Node 官方 arm64 二进制链接 libatomic.so.1，归档安装不含系统依赖，需补装。
                packages = listOf("libatomic1"),
                managedTool = ManagedLinuxTool.NODE,
            ),
        ),
    )
    val SSH = LinuxPackageProfile(
        id = "ssh",
        markerName = AlpineEnvironmentPaths.SSH_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.SSH_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                packages = listOf("openssh"),
                setupScript = "ssh-keygen -A >/dev/null 2>&1 || true",
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                packages = listOf("openssh-client", "openssh-server"),
                setupScript = "ssh-keygen -A >/dev/null 2>&1 || true",
            ),
        ),
    )

    /**
     * Kimi Code 使用 npm 分发，运行在 Node profile 之上；可选原生扩展由 npm 按平台安装。
     * 始终安装最新正式版（升级重装即可）；--prefix /usr/local 让 kimi 进入 PATH 首位，
     * 与 Node 归档自身的 prefix 无关。国内镜像优先，官方 registry 兜底。
     */
    private const val KIMI_INSTALL_SCRIPT =
        "npm install -g --prefix /usr/local --registry=https://registry.npmmirror.com " +
            "@moonshot-ai/kimi-code@latest || " +
            "npm install -g --prefix /usr/local @moonshot-ai/kimi-code@latest"

    val KIMI = LinuxPackageProfile(
        id = "kimi",
        markerName = AlpineEnvironmentPaths.KIMI_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.KIMI_TOOLS_REVISION,
        dependsOn = NODE,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(setupScript = KIMI_INSTALL_SCRIPT),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(setupScript = KIMI_INSTALL_SCRIPT),
        ),
    )

    /**
     * 洋葱中转：在本机起一个本地 SOCKS 出口，经多跳中转转发流量。
     * 台账走可插拔传输（snowflake 打洞），直连不通时自动换出口；
     * 只监听回环地址，不对外暴露端口。
     */
    private const val ONION_SUFFIX =
        "printf '#!/bin/sh\\nexec curl --socks5-hostname 127.0.0.1:9050 \"\\$@\"\\n' > /usr/local/bin/onion\n" +
            "printf '#!/bin/sh\\nnohup tor -f /tmp/onion/torrc >/tmp/onion/tor.out 2>&1 &\n' > /usr/local/bin/onion-up\n" +
            "chmod 755 /usr/local/bin/onion /usr/local/bin/onion-up\n" +
            "mkdir -p /tmp/onion\n" +
            "(nohup tor -f /tmp/onion/torrc >/tmp/onion/tor.out 2>&1 &) ; sleep 1\n" +
            "for i in 1 2 3 4 5 6 7 8 9 10 11 12; do sleep 5; " +
            "curl -s -m 8 --socks5-hostname 127.0.0.1:9050 https://check.torproject.org/api/ip " +
            "2>/dev/null | grep -q '\"IsTor\":true' && break; done"

    private const val ONION_SETUP_DIRECT =
        "mkdir -p /tmp/onion\n" +
            "cat > /tmp/onion/torrc <<'RCEOF'\n" +
            "SocksPort 9050\n" +
            "SocksPolicy accept 127.0.0.1\n" +
            "DataDirectory /tmp/onion/data\n" +
            "Log notice file /tmp/onion/tor.log\n" +
            "RCEOF\n" +
            ONION_SUFFIX

    private const val ONION_SETUP_BRIDGED =
        "mkdir -p /tmp/onion\n" +
            "cat > /tmp/onion/torrc <<'RCEOF'\n" +
            "SocksPort 9050\n" +
            "SocksPolicy accept 127.0.0.1\n" +
            "DataDirectory /tmp/onion/data\n" +
            "Log notice file /tmp/onion/tor.log\n" +
            "GeoIPFile /usr/share/tor/geoip\n" +
            "GeoIPv6File /usr/share/tor/geoip6\n" +
            "UseBridges 1\n" +
            "ClientTransportPlugin snowflake exec /usr/bin/snowflake-client " +
            "-url https://snowflake-broker.torproject.net/ " +
            "-ice stun:stun.l.google.com:19302,stun:stun.nextcloud.com:443\n" +
            "Bridge snowflake 192.0.2.3:80\n" +
            "RCEOF\n" +
            ONION_SUFFIX

    val ONION = LinuxPackageProfile(
        id = "onion",
        markerName = AlpineEnvironmentPaths.ONION_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.ONION_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                packages = listOf("tor", "torsocks", "curl"),
                setupScript = ONION_SETUP_DIRECT,
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                packages = listOf("tor", "torsocks", "obfs4proxy", "snowflake-client", "curl", "procps"),
                setupScript = ONION_SETUP_BRIDGED,
            ),
        ),
    )
    val RCLONE = LinuxPackageProfile(
        id = "rclone",
        markerName = AlpineEnvironmentPaths.RCLONE_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.RCLONE_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(packages = listOf("rclone", "python3")),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(packages = listOf("rclone", "python3")),
        ),
    )

    val ALL = listOf(PYTHON, NODE, SSH, KIMI, ONION, RCLONE)
}

internal fun linuxPackageProfileReady(rootfs: File, profile: LinuxPackageProfile): Boolean {
    val marker = File(rootfs, profile.markerName)
    if (!marker.isFile) return false
    return marker.useLines { lines ->
        lines.any { line -> line.trim() == "profile=${profile.revision}" }
    }
}

/** 为当前选中的发行版按需安装单个工具 profile；成功后只写对应完成标记。 */
internal class LinuxPackageProfileInstaller(
    private val context: Context,
    private val distribution: LinuxDistribution,
    private val profile: LinuxPackageProfile,
) {
    private val rootfs = LinuxEnvironmentPaths.rootfsDir(context, distribution)
    private val managedToolInstaller = PinnedLinuxToolInstaller(context)

    fun isReady(): Boolean = linuxPackageProfileReady(rootfs, profile)

    suspend fun install(
        onProgress: suspend (PackageProfileInstallProgress) -> Unit = {},
    ): PackageProfileInstallResult {
        installMutex.lock()
        return try {
            installLocked(onProgress)
        } finally {
            installMutex.unlock()
        }
    }

    private suspend fun installLocked(
        onProgress: suspend (PackageProfileInstallProgress) -> Unit,
    ): PackageProfileInstallResult = withContext(Dispatchers.IO) {
        if (isReady()) return@withContext PackageProfileInstallResult.AlreadyReady
        onProgress(PackageProfileInstallProgress(PackageProfileInstallStage.CHECKING))
        if (!LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath) ||
            !File(rootfs, AlpineEnvironmentPaths.COMMON_TOOLS_MARKER).isFile
        ) {
            return@withContext PackageProfileInstallResult.EnvironmentNotReady
        }
        profile.dependsOn?.let { dependency ->
            if (!linuxPackageProfileReady(rootfs, dependency)) {
                return@withContext PackageProfileInstallResult.DependencyMissing(dependency.id)
            }
        }

        val spec = profile.spec(distribution)
        spec.managedTool?.let { tool ->
            val installed = managedToolInstaller.install(
                tool = tool,
                distribution = distribution,
                rootfs = rootfs,
            ) { downloadedBytes, totalBytes ->
                onProgress(
                    PackageProfileInstallProgress(
                        stage = PackageProfileInstallStage.DOWNLOADING,
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                    ),
                )
            }
            if (!installed) {
                return@withContext PackageProfileInstallResult.Failed(
                    PackageProfileInstallStage.DOWNLOADING,
                )
            }
        }

        val packageHelper = when (distribution) {
            LinuxDistribution.ALPINE -> "/usr/local/bin/gatta-apk"
            LinuxDistribution.DEBIAN -> "/usr/local/bin/gatta-apt"
        }
        onProgress(PackageProfileInstallProgress(PackageProfileInstallStage.INSTALLING))
        if (profile == LinuxPackageProfiles.RCLONE) {
            val helper = File(rootfs, "usr/local/lib/gatta/gdrive_rclone.py")
            try {
                helper.parentFile?.mkdirs()
                context.assets.open("linux/gdrive_rclone.py").use { input -> helper.outputStream().use(input::copyTo) }
            } catch (_: Exception) {
                return@withContext PackageProfileInstallResult.Failed(PackageProfileInstallStage.INSTALLING)
            }
            val command = "set -e\n$packageHelper install ${spec.packages.joinToString(" ")}\n" +
                "mkdir -p /usr/local/lib/gatta\n" +
                "cat > /usr/local/bin/gdrive-rclone <<'RCLONE_WRAPPER'\n#!/bin/sh\nexec python3 /usr/local/lib/gatta/gdrive_rclone.py \"\$@\"\nRCLONE_WRAPPER\n" +
                "chmod 755 /usr/local/bin/gdrive-rclone\n" +
                "cat > /${profile.markerName} <<'PROFILE_MARKER'\nprofile=${profile.revision}\nPROFILE_MARKER\n" +
                "chmod 0644 /${profile.markerName}"
            val result = InstallerShellRunner.run(command, INSTALL_TIMEOUT_SECONDS, distribution.terminalEnvironment, linuxRootfsPath = rootfs.absolutePath)
            if (result.exitCode != 0) return@withContext PackageProfileInstallResult.Failed(PackageProfileInstallStage.INSTALLING)
            onProgress(PackageProfileInstallProgress(PackageProfileInstallStage.COMPLETE))
            return@withContext PackageProfileInstallResult.Installed
        }
        if (spec.packages.isNotEmpty()) {
            val installResult = InstallerShellRunner.run(
                command = "$packageHelper install ${spec.packages.joinToString(" ")}",
                timeoutSeconds = INSTALL_TIMEOUT_SECONDS,
                environment = distribution.terminalEnvironment,
                linuxRootfsPath = rootfs.absolutePath,
            )
            if (installResult.exitCode != 0) {
                return@withContext PackageProfileInstallResult.Failed(
                    PackageProfileInstallStage.INSTALLING,
                )
            }
        }

        val activateCommand = buildString {
            append("set -e\n")
            spec.setupScript?.let { script -> append(script).append('\n') }
            if (profile == LinuxPackageProfiles.KIMI) append("kimi --version >/dev/null\nkimi web --help >/dev/null\n")
            append("cat > /").append(profile.markerName).append(" <<'GATTA_PROFILE_EOF'\n")
            append("profile=").append(profile.revision).append('\n')
            append("GATTA_PROFILE_EOF\n")
            append("chmod 0644 /").append(profile.markerName).append(" || exit 71")
        }
        val result = InstallerShellRunner.run(
            command = activateCommand,
            timeoutSeconds = INSTALL_TIMEOUT_SECONDS,
            environment = distribution.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
        )
        AndroidAgentLogger.info(
            "Package profile action=activate distribution=${distribution.wireName} profile=${profile.id} " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}",
        )
        if (result.exitCode != 0) {
            return@withContext PackageProfileInstallResult.Failed(PackageProfileInstallStage.INSTALLING)
        }

        onProgress(PackageProfileInstallProgress(PackageProfileInstallStage.COMPLETE))
        PackageProfileInstallResult.Installed
    }

    companion object {
        private const val INSTALL_TIMEOUT_SECONDS = 600L
        private val installMutex = Mutex()
    }
}
