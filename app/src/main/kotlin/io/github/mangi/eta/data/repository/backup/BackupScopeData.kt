package io.github.mangi.eta.data.repository.backup

import android.content.Context
import android.content.SharedPreferences
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.mcp.BuiltinReaMcp
import io.github.mangi.eta.agent.mcp.server.McpExposureTier
import io.github.mangi.eta.agent.mcp.server.McpServerHostSettings
import io.github.mangi.eta.agent.mcp.server.McpServerHostSettingsRepository
import io.github.mangi.eta.agent.overlay.OverlaySettingsStore
import io.github.mangi.eta.agent.skill.SkillMutationLock
import io.github.mangi.eta.agent.skill.SkillRuntime
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.toDomain
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpTransport
import io.github.mangi.eta.data.repository.LanguageSettingsRepository
import io.github.mangi.eta.ui.theme.BubbleStyleStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * 备份范围。导出与恢复都可按范围选；恢复只动「备份里有且用户选了」的范围，
 * 未选范围保持本机现状，不清空。
 */
internal enum class EtaBackupScope(val wireName: String) {
    CONVERSATIONS("conversations"),
    PROVIDERS("providers"),
    MEMORY("memory"),
    ROLEPLAY("roleplay"),
    SETTINGS("settings"),
    MCP("mcp"),
    SKILLS("skills"),
    ;

    companion object {
        val ALL: Set<EtaBackupScope> = entries.toSet()
        /** 旧备份（schemaVersion ≤ 4）没有 scopes 字段，固定包含这四类。 */
        val LEGACY: Set<EtaBackupScope> = setOf(CONVERSATIONS, PROVIDERS, MEMORY, ROLEPLAY)
        fun fromWireName(name: String): EtaBackupScope? = entries.firstOrNull { it.wireName == name }
    }
}

/** 恢复前预览：计数与名称来自备份文件本身，[secretsExcluded] 为不随备份恢复的凭据代码。 */
internal data class EtaBackupPreview(
    val summary: EtaBackupSummary,
    val exportedAt: Long,
    val schemaVersion: Int,
    val scopesPresent: Set<EtaBackupScope>,
    val mcpServerNames: List<String> = emptyList(),
    val skillIds: List<String> = emptyList(),
    val mcpHostInBackup: Boolean = false,
    val secretsExcluded: List<String> = emptyList(),
)

@Serializable
internal data class BackupPreferenceEntry(
    val key: String,
    val type: String,
    val stringValue: String? = null,
    val booleanValue: Boolean? = null,
    val intValue: Int? = null,
    val longValue: Long? = null,
    val floatValue: Float? = null,
    val doubleValue: Double? = null,
    val stringSetValue: List<String>? = null,
) {
    fun toValue(): Any = when (type) {
        TYPE_STRING -> stringValue ?: invalid()
        TYPE_BOOLEAN -> booleanValue ?: invalid()
        TYPE_INT -> intValue ?: invalid()
        TYPE_LONG -> longValue ?: invalid()
        TYPE_FLOAT -> floatValue ?: invalid()
        TYPE_DOUBLE -> doubleValue ?: invalid()
        TYPE_STRING_SET -> stringSetValue?.toSet() ?: invalid()
        else -> invalid()
    }

    private fun invalid(): Nothing =
        throw EtaBackupException(AppStrings.get(R.string.backup_err_invalid_settings, "备份中的设置数据无效"))

    companion object {
        const val TYPE_STRING = "s"
        const val TYPE_BOOLEAN = "b"
        const val TYPE_INT = "i"
        const val TYPE_LONG = "l"
        const val TYPE_FLOAT = "f"
        const val TYPE_DOUBLE = "d"
        const val TYPE_STRING_SET = "ss"

        fun of(key: String, value: Any): BackupPreferenceEntry? = when (value) {
            is String -> BackupPreferenceEntry(key, TYPE_STRING, stringValue = value)
            is Boolean -> BackupPreferenceEntry(key, TYPE_BOOLEAN, booleanValue = value)
            is Int -> BackupPreferenceEntry(key, TYPE_INT, intValue = value)
            is Long -> BackupPreferenceEntry(key, TYPE_LONG, longValue = value)
            is Float -> BackupPreferenceEntry(key, TYPE_FLOAT, floatValue = value)
            is Double -> BackupPreferenceEntry(key, TYPE_DOUBLE, doubleValue = value)
            is Set<*> -> BackupPreferenceEntry(
                key, TYPE_STRING_SET,
                stringSetValue = value.filterIsInstance<String>().sorted(),
            )
            else -> null
        }
    }
}

/**
 * 设置备份：eta_settings DataStore 全量键值 + 白名单 SharedPreferences + 应用语言。
 * 凭据不在这些存储里（语音/网页工具/生图凭据走 Keystore 加密存储），不随备份走；
 * armor 键与派生的 runtime config 明确排除，恢复时保留本机现值、不被备份覆盖。
 */
@Serializable
internal data class SettingsBackupData(
    val dataStore: List<BackupPreferenceEntry> = emptyList(),
    val sharedPreferences: Map<String, List<BackupPreferenceEntry>> = emptyMap(),
    val languageTag: String? = null,
) {
    val entryCount: Int get() = dataStore.size + sharedPreferences.values.sumOf { it.size }
}

@Serializable
internal data class McpHostBackupData(
    val enabled: Boolean = false,
    val lanEnabled: Boolean = false,
    val port: Int = McpServerHostSettings.DEFAULT_PORT,
    val tiers: List<String> = emptyList(),
    val allowRoot: Boolean = false,
    val confirmSensitive: Boolean = true,
)

/**
 * MCP 备份：服务器配置（含工具目录与启用状态）+ MCP 服务端配置。
 * Bearer/OAuth 凭据、stdio 环境变量值、服务端令牌都不进备份（与供应商 OAuth 同口径）；
 * stdio env 只保留键名（值为空）提示用户回填。内置 REA 的工具目录不备份，恢复后从随包目录刷新。
 */
@Serializable
internal data class McpBackupData(
    val servers: List<McpServerSetting> = emptyList(),
    val hostSettings: McpHostBackupData? = null,
    val builtinReaSeeded: Boolean = false,
)

@Serializable
internal data class SkillRegistryBackupEntry(
    val skillId: String,
    val enabled: Boolean = true,
    val source: String = "user",
    val installState: String = "installed",
)

@Serializable
internal data class SkillBackupFile(
    val path: String,
    val contentBase64: String,
)

/**
 * 技能备份：注册表（启用/来源/安装状态）+ 用户技能文件树。
 * 内置技能文件不备份（恢复后由随包 assets 重新播种）；超限文件跳过并计数，不静默丢。
 */
@Serializable
internal data class SkillsBackupData(
    val registry: List<SkillRegistryBackupEntry> = emptyList(),
    val files: List<SkillBackupFile> = emptyList(),
    val skippedFileCount: Int = 0,
)

internal object BackupScopeTransfer {
    private const val MAX_SETTINGS_ENTRIES = 1024
    private const val MAX_SETTINGS_STRING_BYTES = 1024 * 1024
    private const val MAX_MCP_SERVERS = 256
    private const val MAX_MCP_TOOLS_PER_SERVER = 1024
    private const val MAX_SKILL_FILES = 2000
    private const val MAX_SKILL_FILE_BYTES = 16 * 1024 * 1024
    private const val MAX_SKILL_TOTAL_BYTES = 64 * 1024 * 1024

    /** 设置备份允许的 SharedPreferences 白名单；名单外一律拒绝，防止备份写任意偏好文件。 */
    private val SHARED_PREF_STORES = listOf(
        "eta_agent_preferences",
        "next_overlay_settings",
        "next_bubble_style",
        "eta_external_link_prefs",
    )

    private val SECRET_KEY_PATTERN =
        Regex("(?i)(api[_-]?key|secret|password|credential|access[_-]?token|auth[_-]?token)")

    /** 不进备份、恢复时保留本机现值的键：armor、派生 runtime config（含 Key）、临时 snooze。 */
    private fun isExcludedKey(store: String?, key: String): Boolean =
        key.startsWith("agent_armor_") ||
            key == "agent_runtime_config_json" ||
            (store == "eta_external_link_prefs" && key == "snooze_until_ms") ||
            SECRET_KEY_PATTERN.containsMatchIn(key)

    // ------------------------------------------------------------------ 设置

    suspend fun snapshotSettings(context: Context): SettingsBackupData =
        snapshotSettings(context, forBackup = true)

    private suspend fun snapshotSettings(context: Context, forBackup: Boolean): SettingsBackupData {
        val appContext = context.applicationContext
        val dataStore = SettingsDataStore.backupPreferences()
            .filterKeys { !forBackup || !isExcludedKey(null, it) }
            .mapNotNull { (key, value) -> BackupPreferenceEntry.of(key, value) }
            .sortedBy { it.key }
        val shared = SHARED_PREF_STORES.associateWith { store ->
            appContext.getSharedPreferences(store, Context.MODE_PRIVATE).all
                .filterKeys { !forBackup || !isExcludedKey(store, it) }
                .mapNotNull { (key, value) -> value?.let { BackupPreferenceEntry.of(key, it) } }
                .sortedBy { it.key }
        }
        val languageTag = runCatching {
            LanguageSettingsRepository(appContext).selectedLocale()?.toLanguageTag()
        }.getOrNull()
        return SettingsBackupData(dataStore, shared, languageTag)
    }

    /** 应用设置备份并返回恢复前快照（供失败回滚）；备份未包含的排除键保留本机现值。 */
    suspend fun applySettings(context: Context, data: SettingsBackupData): SettingsBackupData {
        val previous = snapshotSettings(context, forBackup = false)
        try {
            writeSettings(context, data, preserveExcluded = true)
        } catch (failure: Throwable) {
            try {
                writeSettings(context, previous, preserveExcluded = false)
            } catch (rollbackFailure: Throwable) {
                failure.addSuppressed(rollbackFailure)
            }
            throw failure
        }
        return previous
    }

    suspend fun rollbackSettings(context: Context, previous: SettingsBackupData) {
        writeSettings(context, previous, preserveExcluded = false)
    }

    private suspend fun writeSettings(
        context: Context,
        data: SettingsBackupData,
        preserveExcluded: Boolean,
    ) {
        val appContext = context.applicationContext
        val currentDataStore = if (preserveExcluded) SettingsDataStore.backupPreferences() else emptyMap()
        val mergedDataStore = data.dataStore.associate { it.key to it.toValue() } +
            currentDataStore.filterKeys { isExcludedKey(null, it) }
        SettingsDataStore.restoreBackupPreferences(mergedDataStore)
        SHARED_PREF_STORES.forEach { store ->
            val prefs = appContext.getSharedPreferences(store, Context.MODE_PRIVATE)
            val preserved = if (preserveExcluded) {
                prefs.all.filterKeys { isExcludedKey(store, it) }
            } else {
                emptyMap()
            }
            val editor = prefs.edit().clear()
            data.sharedPreferences[store].orEmpty().forEach { entry ->
                putValue(editor, entry.key, entry.toValue())
            }
            preserved.forEach { (key, value) -> value?.let { putValue(editor, key, it) } }
            check(editor.commit()) { "Unable to restore backup preferences: $store" }
        }
        // 语言是系统级设置，恢复失败不拖垮整份备份；不支持的语言直接跳过。
        runCatching {
            val repository = LanguageSettingsRepository(appContext)
            val locale = data.languageTag?.takeIf { it.isNotBlank() }
                ?.let { Locale.forLanguageTag(it) }
            if (locale == null || locale in repository.supportedLocales) {
                repository.selectLocale(locale)
            }
        }.onFailure { AndroidAgentLogger.warn("Agent backup language restore skipped") }
        OverlaySettingsStore.reload(appContext)
        BubbleStyleStore.reload(appContext)
    }

    private fun putValue(editor: SharedPreferences.Editor, key: String, value: Any) {
        when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Double -> editor.putFloat(key, value.toFloat())
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            else -> throw EtaBackupException(
                AppStrings.get(R.string.backup_err_invalid_settings, "备份中的设置数据无效"),
            )
        }
    }

    fun validateSettings(data: SettingsBackupData) {
        fun invalid(): Nothing = throw EtaBackupException(
            AppStrings.get(R.string.backup_err_invalid_settings, "备份中的设置数据无效"),
        )
        if (data.entryCount > MAX_SETTINGS_ENTRIES) invalid()
        if (data.sharedPreferences.keys.any { it !in SHARED_PREF_STORES }) invalid()
        fun checkEntries(store: String?, entries: List<BackupPreferenceEntry>) {
            val keys = entries.map { it.key }
            if (keys.size != keys.toSet().size) invalid()
            entries.forEach { entry ->
                if (entry.key.isBlank() || entry.key.length > 256) invalid()
                if (isExcludedKey(store, entry.key)) invalid()
                val value = entry.toValue()
                if (value is String && value.toByteArray(Charsets.UTF_8).size > MAX_SETTINGS_STRING_BYTES) {
                    invalid()
                }
                if (value is Set<*> && value.size > 512) invalid()
            }
        }
        checkEntries(null, data.dataStore)
        data.sharedPreferences.forEach { (store, entries) -> checkEntries(store, entries) }
        if (data.languageTag != null && data.languageTag.length > 64) invalid()
    }

    // ------------------------------------------------------------------ MCP

    suspend fun snapshotMcp(context: Context): McpBackupData {
        val appContext = context.applicationContext
        val servers = EtaDatabase.get(appContext).mcpServerDao().servers()
            .map { it.toDomain() }
            .map { server ->
                var stripped = server
                server.stdio?.let { stdio ->
                    // env 值可能含 Key，只留键名；旧版 Room 明文 env 也在这里被剥掉。
                    stripped = stripped.copy(
                        stdio = stdio.copy(env = stdio.env.keys.associateWith { "" }),
                    )
                }
                if (server.id == BuiltinReaMcp.SERVER_ID) {
                    stripped = stripped.copy(tools = emptyList())
                }
                stripped
            }
        McpServerHostSettingsRepository.init(appContext)
        val host = McpServerHostSettingsRepository.settings.value
        val seeded = appContext.getSharedPreferences("next_builtin_mcp", Context.MODE_PRIVATE)
            .getBoolean("rea_catalog_seeded", false)
        return McpBackupData(
            servers = servers,
            hostSettings = McpHostBackupData(
                enabled = host.enabled,
                lanEnabled = host.lanEnabled,
                port = host.port,
                tiers = host.tiers.map { it.wireValue }.sorted(),
                allowRoot = host.allowRoot,
                confirmSensitive = host.confirmSensitive,
            ),
            builtinReaSeeded = seeded,
        )
    }

    /** 恢复 MCP 服务端配置；恢复后保持关闭，用户确认后再手动开启。返回恢复前配置供回滚。 */
    fun applyMcpHost(context: Context, host: McpHostBackupData): McpServerHostSettings {
        val appContext = context.applicationContext
        McpServerHostSettingsRepository.init(appContext)
        val previous = McpServerHostSettingsRepository.settings.value
        McpServerHostSettingsRepository.update(appContext) {
            McpServerHostSettings(
                enabled = false,
                lanEnabled = host.lanEnabled,
                port = host.port,
                tiers = host.tiers.mapNotNullTo(linkedSetOf()) { McpExposureTier.fromWireValue(it) },
                allowRoot = host.allowRoot,
                confirmSensitive = host.confirmSensitive,
            )
        }
        return previous
    }

    fun rollbackMcpHost(context: Context, previous: McpServerHostSettings) {
        McpServerHostSettingsRepository.update(context.applicationContext) { previous }
    }

    /** 同步内置 REA 播种标记：备份时已播种（含用户已删除）则恢复后不重新播种。 */
    fun applyBuiltinReaSeeded(context: Context, seeded: Boolean) {
        context.applicationContext
            .getSharedPreferences("next_builtin_mcp", Context.MODE_PRIVATE)
            .edit().putBoolean("rea_catalog_seeded", seeded).apply()
    }

    fun validateMcp(data: McpBackupData) {
        fun invalid(): Nothing = throw EtaBackupException(
            AppStrings.get(R.string.backup_err_invalid_mcp, "备份中的 MCP 配置无效"),
        )
        if (data.servers.size > MAX_MCP_SERVERS) invalid()
        val ids = data.servers.map { it.id }
        if (ids.size != ids.toSet().size || ids.any { it.isBlank() || it.length > 256 }) invalid()
        data.servers.forEach { server ->
            if (server.name.isBlank() || server.name.length > 256) invalid()
            if (server.transport !in setOf(McpTransport.HTTP, McpTransport.STDIO)) invalid()
            if (server.authorizationType !in setOf(
                    McpAuthorizationType.NONE, McpAuthorizationType.BEARER, McpAuthorizationType.OAUTH,
                )
            ) invalid()
            if (server.tools.size > MAX_MCP_TOOLS_PER_SERVER) invalid()
            if (server.isStdio) {
                val stdio = server.stdio ?: invalid()
                if (stdio.command.isBlank()) invalid()
                // env 值不进备份，带非空值的备份直接拒绝，防止秘密被塞进备份文件。
                if (stdio.env.values.any { it.isNotEmpty() }) invalid()
            } else if (server.url.isBlank()) {
                invalid()
            }
        }
        data.hostSettings?.let { host ->
            if (host.port !in 1..65535) invalid()
            if (host.tiers.any { McpExposureTier.fromWireValue(it) == null }) invalid()
        }
    }

    // ------------------------------------------------------------------ 技能

    suspend fun snapshotSkills(context: Context): SkillsBackupData {
        val appContext = context.applicationContext
        val registry = EtaDatabase.get(appContext).skillDao().registryEntries()
        val builtinIds = registry.filter { it.source == "builtin" }.mapTo(mutableSetOf()) { it.skillId }
        val root = SkillRuntime.skillsRoot(appContext)
        val files = mutableListOf<SkillBackupFile>()
        var skipped = 0
        var totalBytes = 0L
        if (root.isDirectory) {
            SkillMutationLock.withLock(root) {
                root.walkTopDown()
                    .onEnter { dir ->
                        dir == root ||
                            (dir.name != ".git" && dir.name !in builtinIds &&
                                !Files.isSymbolicLink(dir.toPath()))
                    }
                    .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }
                    .sortedBy { it.relativeTo(root).path }
                    .forEach { file ->
                        val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
                        if ('/' !in relative) {
                            // 技能根目录下的散文件不属于任何技能，不备份。
                            skipped++
                            return@forEach
                        }
                        val size = file.length()
                        if (files.size >= MAX_SKILL_FILES || size > MAX_SKILL_FILE_BYTES ||
                            totalBytes + size > MAX_SKILL_TOTAL_BYTES
                        ) {
                            skipped++
                            return@forEach
                        }
                        totalBytes += size
                        files += SkillBackupFile(
                            relative,
                            Base64.getEncoder().encodeToString(file.readBytes()),
                        )
                    }
            }
        }
        return SkillsBackupData(
            registry = registry.map {
                SkillRegistryBackupEntry(it.skillId, it.enabled, it.source, it.installState)
            },
            files = files,
            skippedFileCount = skipped,
        )
    }

    /**
     * 把备份技能文件写入技能目录：先把将被覆盖/删除的本机目录移到暂存区，
     * 调用方在整体成功后 [SkillsRestoreSession.commit]，失败时 [SkillsRestoreSession.rollback]。
     * 内置技能目录不动（除非备份文件覆盖同名目录，即用户技能遮蔽内置）。
     */
    suspend fun stageSkillsRestore(context: Context, data: SkillsBackupData): SkillsRestoreSession {
        val appContext = context.applicationContext
        val root = SkillRuntime.skillsRoot(appContext)
        val currentRegistry = EtaDatabase.get(appContext).skillDao().registryEntries()
        val builtinIds = currentRegistry.filter { it.source == "builtin" }
            .mapTo(mutableSetOf()) { it.skillId }
        val backupTopDirs = data.files.mapTo(mutableSetOf()) { it.path.substringBefore('/') }
        val staging = File(appContext.filesDir, ".backup-skills-staging/${UUID.randomUUID()}")
        val session = SkillsRestoreSession(root, staging)
        try {
            SkillMutationLock.withLock(root) {
                if (!root.exists() && !root.mkdirs()) throw IOException("Unable to create skills directory")
                root.listFiles().orEmpty()
                    .filter { it.name != ".git" && (it.name !in builtinIds || it.name in backupTopDirs) }
                    .forEach { existing ->
                        val target = File(staging, existing.name)
                        target.parentFile?.mkdirs()
                        if (!existing.renameTo(target)) {
                            existing.copyRecursively(target, overwrite = true)
                            if (!existing.deleteRecursively()) {
                                throw IOException("Unable to stage existing skill: ${existing.name}")
                            }
                        }
                        session.movedNames += existing.name
                    }
                data.files.forEach { file ->
                    val target = File(root, file.path)
                    target.parentFile?.mkdirs()
                    target.writeBytes(Base64.getDecoder().decode(file.contentBase64))
                    session.writtenTopDirs += file.path.substringBefore('/')
                }
            }
        } catch (failure: Throwable) {
            runCatching { session.rollback() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
        return session
    }

    class SkillsRestoreSession internal constructor(
        private val root: File,
        private val staging: File,
    ) {
        internal val movedNames = mutableListOf<String>()
        internal val writtenTopDirs = mutableSetOf<String>()

        fun commit() {
            if (staging.exists() && !staging.deleteRecursively()) {
                AndroidAgentLogger.warn("Agent backup skills staging cleanup failed")
            }
            staging.parentFile?.delete()
        }

        fun rollback() {
            SkillMutationLock.withLock(root) {
                writtenTopDirs.forEach { name -> File(root, name).deleteRecursively() }
                movedNames.forEach { name ->
                    val staged = File(staging, name)
                    val target = File(root, name)
                    if (staged.exists() && !target.exists()) {
                        if (!staged.renameTo(target)) {
                            staged.copyRecursively(target, overwrite = true)
                            staged.deleteRecursively()
                        }
                    }
                }
            }
            commit()
        }
    }

    fun validateSkills(data: SkillsBackupData) {
        fun invalid(): Nothing = throw EtaBackupException(
            AppStrings.get(R.string.backup_err_invalid_skills, "备份中的技能数据无效"),
        )
        val ids = data.registry.map { it.skillId }
        if (ids.size != ids.toSet().size || ids.any { it.isBlank() || it.length > 256 }) invalid()
        data.registry.forEach { entry ->
            if (entry.source !in setOf("builtin", "user")) invalid()
            if (entry.installState !in setOf("installed", "removed_builtin")) invalid()
        }
        if (data.files.size > MAX_SKILL_FILES || data.skippedFileCount < 0) invalid()
        val paths = data.files.map { it.path }
        if (paths.size != paths.toSet().size) invalid()
        var totalBytes = 0L
        data.files.forEach { file ->
            val segments = file.path.split('/')
            if (segments.size < 2 || segments.any { it.isBlank() || it == "." || it == ".." } ||
                file.path.contains('\\') || segments.first() == ".git"
            ) invalid()
            val size = try {
                Base64.getDecoder().decode(file.contentBase64).size
            } catch (_: IllegalArgumentException) {
                invalid()
            }
            if (size > MAX_SKILL_FILE_BYTES) invalid()
            totalBytes += size
            if (totalBytes > MAX_SKILL_TOTAL_BYTES) invalid()
        }
    }
}
