package io.gatta.core.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import io.gatta.core.core.AndroidAgentLogger

class GattaCoreRuntime(private val context: android.content.Context) {
    val capabilities = CapabilityRegistry()
    val events = EventBus()
    val permissions = PermissionBroker(context)
    val random: RandomProvider = GattaCoreServices.random
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val json = Json { ignoreUnknownKeys = false; explicitNulls = false }
    private val privateRoot get() = File(context.filesDir, "gatta-core")
    private val sharedRoot = File("/storage/emulated/0/GattaCore/extensions")

    /**
     * 已加载扩展的快照。
     *
     * **为什么要存**：原来 `loadExtensions` 里的 `ExtensionDescriptor` 是局部变量，
     * 组装完只用来注册能力，方法返回就丢了 —— 结果没有任何数据源能展示"装了哪些扩展"，
     * 也没法把被拒的原因告诉用户。这里改成落进内存列表 + 一个被拒清单。
     */
    private val loadedExtensions = java.util.concurrent.CopyOnWriteArrayList<ExtensionDescriptor>()
    private val rejectedExtensions = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** 供界面读取：已加载的扩展（只读快照）。 */
    fun loadedExtensions(): List<ExtensionDescriptor> = loadedExtensions.toList()

    /** 供界面读取：被拒的扩展及原因，格式 `目录名: 原因`。 */
    fun rejectedExtensions(): List<String> = rejectedExtensions.toList()

    /**
     * 共享目录整体读不到时的提示（例如缺存储权限）。
     *
     * 与单个扩展被拒不同——这是"一个都没读到"的情况，需要告诉用户缺什么，
     * 而不是让用户以为是扩展写错了。
     */
    @Volatile
    var sharedRejectedReason: String? = null
        private set

    fun start() {
        if (stopped.get() || !started.compareAndSet(false, true)) return
        capabilities.register(
            CapabilityDescriptor(
                id = "core.events",
                version = "1",
                source = "gatta-core",
                inputJsonSchema = "{\"type\":\"object\"}",
            ),
        )
        scope.launch {
            ensureExtensionDirectories()
            loadExtensions(File(privateRoot, "extensions"), trusted = true)
            loadExtensions(sharedRoot, trusted = false)
        }
        events.publish("core.started", "gatta-core")
    }

    /**
     * 建好扩展目录。
     *
     * **为什么需要**：`loadExtensions` 开头是 `if (!root.isDirectory) return`
     * —— 目录不存在就静默跳过，不报错也不打日志。用户把 manifest 放进去却发现没生效，
     * 完全不知道问题在哪（2026-11-11 审计发现）。
     *
     * 私有目录一次建好；共享目录在 Android 11+ 可能需要 MANAGE_EXTERNAL_STORAGE，
     * 建失败只记日志，不影响私有目录。
     */
    private fun ensureExtensionDirectories() {
        val privateDir = File(privateRoot, "extensions")
        if (!privateDir.exists()) {
            val ok = privateDir.mkdirs()
            AndroidAgentLogger.info(
                "Gatta Core extensions dir ${if (ok) "created" else "create-failed"}: ${privateDir.absolutePath}",
            )
        }
        if (!sharedRoot.exists()) {
            val ok = sharedRoot.mkdirs()
            AndroidAgentLogger.info(
                "Gatta Core shared extensions dir ${if (ok) "created" else "create-failed"}: ${sharedRoot.absolutePath}",
            )
        }
    }

    fun publish(name: String, source: String, payload: String = "{}"): Boolean =
        !stopped.get() && events.publish(name, source, payload)

    /** Runtime lifecycle is intentionally one-shot; a stopped instance cannot be restarted. */
    fun stop() {
        if (!started.compareAndSet(true, false) || !stopped.compareAndSet(false, true)) return
        events.publish("core.stopped", "gatta-core")
        events.close()
        scope.cancel()
    }

    private fun loadExtensions(root: File, trusted: Boolean) {
        if (!root.isDirectory || !root.canRead()) {
            AndroidAgentLogger.info(
                "Gatta Core extensions skipped (not readable): ${root.absolutePath}",
            )
            return
        }
        // 共享目录在 FUSE 上可能读不到（普通 App 身份 Permission denied），
        // 按 MANAGE_EXTERNAL_STORAGE → Shizuku → Root 逐级降级。
        // 私有目录不走降级，永远能读。
        val reader = if (trusted) null else ExtensionFileReader(context)
        val names: List<String> = if (trusted) {
            root.listFiles()?.filter { it.isDirectory }?.map { it.name } ?: emptyList()
        } else {
            runCatching { reader!!.listDirectories(root) }.getOrDefault(emptyList())
        }
        if (names.isEmpty()) {
            if (!trusted) {
                val report = runCatching { reader!!.probe() }.getOrNull()
                AndroidAgentLogger.info(
                    "Gatta Core shared extensions empty: ${root.absolutePath} access=${report?.access} " +
                        "hint=${report?.hint}",
                )
                report?.hint?.let { sharedRejectedReason = it }
            }
            return
        }
        names.asSequence()
            .take(MAX_EXTENSIONS)
            .forEach { name ->
                    val dir = File(root, name)
                    val manifestFile = File(dir, "manifest.json")
                    val manifestText = if (trusted) {
                        if (!manifestFile.isFile || !manifestFile.canRead() ||
                            manifestFile.length() > MAX_MANIFEST_BYTES
                        ) {
                            recordRejected(name, "manifest.json 缺失、不可读或超过 64KB")
                            return@forEach
                        }
                        runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull()
                    } else {
                        val length = runCatching { reader!!.lengthOf(manifestFile) }.getOrNull()
                        if (length == null) {
                            recordRejected(name, "manifest.json 读不到（可能是存储权限不足）")
                            return@forEach
                        }
                        if (length > MAX_MANIFEST_BYTES) {
                            recordRejected(name, "manifest.json 超过 64KB")
                            return@forEach
                        }
                        // readText 是 suspend，这里在独立线程上同步等待，避免把 loadExtensions 改成 suspend 波及调用链。
                        runCatching {
                            kotlinx.coroutines.runBlocking { reader!!.readText(manifestFile) }
                        }.getOrNull()
                    }
                    if (manifestText == null) {
                        recordRejected(name, "manifest.json 读取失败")
                        return@forEach
                    }
                    val skillExists = if (trusted) {
                        File(dir, "skill.md").isFile
                    } else {
                        (runCatching { reader!!.lengthOf(File(dir, "skill.md")) }.getOrNull() ?: -1L) > 0
                    }
                    processExtension(
                        directory = dir,
                        directoryName = name,
                        manifestText = manifestText,
                        hasSkillMarkdown = skillExists,
                        trusted = trusted,
                    )
                }
    }

    /** 解析单个扩展的 manifest 并注册。抽出来让两种目录共用同一套校验。 */
    private fun processExtension(
        directory: File,
        directoryName: String,
        manifestText: String,
        hasSkillMarkdown: Boolean,
        trusted: Boolean,
    ) {
        runCatching {
            require(jsonDepth(manifestText) <= MAX_JSON_DEPTH) { "manifest JSON too deep" }
            val manifest = json.decodeFromString<ExtensionManifest>(manifestText)
            require(ID_PATTERN.matches(manifest.id)) { "invalid extension id" }
            require(manifest.version.length in 1..64) { "invalid extension version" }
            require(manifest.minCoreApi in 1..CORE_API) { "unsupported core API" }
            require(manifest.runtime == "declarative") { "runtime is not declarative" }
            require(manifest.entry == null) { "executable entry is unsupported" }
            require(manifest.contributes.size <= MAX_CONTRIBUTIONS)
            val descriptor = ExtensionDescriptor(
                manifest = manifest,
                directory = directory.absolutePath,
                hasSkillMarkdown = hasSkillMarkdown,
                trusted = trusted,
            )
            val declaredPermissions: Set<CorePermission> =
                if (descriptor.trusted) manifest.permissions else emptySet()
            descriptor.manifest.contributes.forEach { capabilityId ->
                require(ID_PATTERN.matches(capabilityId))
                require(
                    capabilities.register(
                        CapabilityDescriptor(
                            id = capabilityId,
                            version = manifest.version,
                            source = manifest.id,
                            permissions = declaredPermissions,
                        ),
                    ),
                ) { "duplicate capability id" }
            }
            // 保存下来，供界面展示。原来这里是局部变量，方法返回就丢了。
            loadedExtensions.add(descriptor)
            AndroidAgentLogger.info(
                "Gatta Core extension loaded: ${manifest.id} trusted=$trusted caps=${manifest.contributes.size}",
            )
            events.publish("extension.loaded", manifest.id, "{\"trusted\":$trusted}")
        }.onFailure { error ->
            recordRejected(directoryName, error.message ?: error.javaClass.simpleName)
            events.publish("extension.rejected", "gatta-core", "{\"reason\":\"invalid_manifest\"}")
        }
    }

    /** 记录被拒的扩展与原因，供界面显示。 */
    private fun recordRejected(directoryName: String, reason: String) {
        rejectedExtensions.add("$directoryName: $reason")
        AndroidAgentLogger.warn("Gatta Core extension rejected: $directoryName ($reason)")
    }

    private fun jsonDepth(text: String): Int {
        var depth = 0
        var maximum = 0
        var quoted = false
        var escaped = false
        text.forEach { character ->
            when {
                escaped -> escaped = false
                quoted && character == '\\' -> escaped = true
                character == '"' -> quoted = !quoted
                !quoted && (character == '{' || character == '[') -> {
                    depth++
                    maximum = maxOf(maximum, depth)
                    require(maximum <= MAX_JSON_DEPTH) { "manifest JSON too deep" }
                }
                !quoted && (character == '}' || character == ']') -> {
                    depth--
                    require(depth >= 0) { "invalid JSON nesting" }
                }
            }
        }
        require(!quoted && depth == 0) { "invalid JSON nesting" }
        return maximum
    }

    private companion object {
        const val CORE_API = 1
        const val MAX_EXTENSIONS = 64
        const val MAX_CONTRIBUTIONS = 32
        const val MAX_MANIFEST_BYTES = 64 * 1024L
        const val MAX_JSON_DEPTH = 16
        val ID_PATTERN = Regex("[a-z][a-z0-9_.-]{0,127}")
    }
}
