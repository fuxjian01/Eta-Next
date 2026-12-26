package io.github.mangi.eta.data.repository.backup

import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.ConversationContextCheckpointEntity
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.ConversationMessageEntity
import io.github.mangi.eta.data.db.ConversationStateEntity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ProjectEntity
import io.github.mangi.eta.data.db.ProviderEntity
import io.github.mangi.eta.data.db.ProviderModelEntity
import io.github.mangi.eta.data.db.ProviderWithModelsSeed
import io.github.mangi.eta.data.db.SkillRegistryEntity
import io.github.mangi.eta.data.db.toEntity
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.lore.ContextExtensionsData
import io.github.mangi.eta.data.lore.ContextExtensionsRepository
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.mcp.BuiltinReaMcp
import io.github.mangi.eta.agent.mcp.server.McpServerHostSettings
import io.github.mangi.eta.agent.skill.SkillRuntime
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.core.safeStackTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import java.io.InputStream
import java.io.OutputStream
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.CharacterMemoryRepository
import io.github.mangi.eta.data.repository.CharacterRepository
import io.github.mangi.eta.data.repository.McpSecretStore
import io.github.mangi.eta.data.repository.McpServerRepository
import io.github.mangi.eta.data.repository.ProviderCredentialRepository
import io.github.mangi.eta.data.repository.ProviderRepository

/** Eta 用户数据备份；旧备份没有角色字段时保留设备上的角色库。 */
@Serializable
internal data class EtaBackupDocument(
    val format: String = FORMAT,
    val schemaVersion: Int = SCHEMA_VERSION,
    val exportedAt: Long,
    /** 本备份包含的范围（EtaBackupScope.wireName）；旧备份为空，按旧固定范围推断。 */
    val scopes: List<String> = emptyList(),
    val providers: List<EtaBackupProvider> = emptyList(),
    val catalogRevision: Int = 0,
    val selectedProviderId: String? = null,
    val selectedModelId: String? = null,
    val conversations: List<ConversationEntity> = emptyList(),
    val messages: List<ConversationMessageEntity> = emptyList(),
    val contextCheckpoints: List<ConversationContextCheckpointEntity> = emptyList(),
    val conversationState: ConversationStateEntity? = null,
    val memoryMd: String = "",
    val roleplay: CharacterBackupData? = null,
    /** 世界书、正则规则与快捷消息；旧备份没有此字段，恢复时保留本机现有内容。 */
    val contextExtensions: ContextExtensionsData? = null,
    val projects: List<ProjectEntity> = emptyList(),
    /** 设置（不含凭据与 armor）；null 表示备份未包含设置范围。 */
    val settings: SettingsBackupData? = null,
    /** MCP 配置（不含凭据与 stdio env 值）；null 表示未包含 MCP 范围。 */
    val mcp: McpBackupData? = null,
    /** 技能注册表与用户技能文件；null 表示未包含技能范围。 */
    val skills: SkillsBackupData? = null,
) {
    companion object {
        const val FORMAT = "eta-backup"
        // 旧版会把未知原生 Provider 当作 OpenAI-compatible，必须通过备份版本阻止错误恢复。
        // v5 新增设置/MCP/技能范围；不含新范围的导出仍写 v4，旧版本可正常恢复。
        const val SCHEMA_VERSION = 5
        const val LEGACY_SCHEMA_VERSION = 4
    }
}

/** 备份实际包含的范围；scopes 为空（旧备份/手工构造）时按字段推断。 */
internal fun EtaBackupDocument.presentScopes(): Set<EtaBackupScope> =
    if (scopes.isEmpty()) {
        EtaBackupScope.LEGACY + listOfNotNull(
            settings?.let { EtaBackupScope.SETTINGS },
            mcp?.let { EtaBackupScope.MCP },
            skills?.let { EtaBackupScope.SKILLS },
        )
    } else {
        scopes.mapNotNullTo(linkedSetOf()) { EtaBackupScope.fromWireName(it) }
    }

@Serializable
internal data class EtaBackupProvider(
    val provider: ProviderEntity,
    val models: List<ProviderModelEntity> = emptyList(),
)

internal data class EtaBackupSummary(
    val providerCount: Int,
    val modelCount: Int,
    val conversationCount: Int,
    val messageCount: Int,
    val memoryBytes: Int,
    val characterCount: Int = 0,
    val projectCount: Int = 0,
    val settingsCount: Int = 0,
    val mcpServerCount: Int = 0,
    val skillCount: Int = 0,
    val skippedSkillFileCount: Int = 0,
    val scopesPresent: Set<EtaBackupScope> = emptySet(),
    val exportedAt: Long = 0,
)

internal class EtaBackupException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

internal object EtaBackupRepository {
    private const val EXPORT_PAGE_SIZE = 64
    private val NEW_SCOPES = setOf(EtaBackupScope.SETTINGS, EtaBackupScope.MCP, EtaBackupScope.SKILLS)

    /**
     * 按范围导出到调用方给的输出流。调用方用 SAF CreateDocument 让用户选共享存储位置，
     * 归档不随卸载删除（现有备份机制，见 DataBackupScreen）。
     */
    suspend fun export(
        context: Context,
        output: OutputStream,
        scopes: Set<EtaBackupScope> = EtaBackupScope.ALL,
    ): EtaBackupSummary = withContext(Dispatchers.IO) {
        var phase = "prepare_export"
        try {
            require(scopes.isNotEmpty()) { "Backup scopes must not be empty" }
            val appContext = context.applicationContext
            val database = EtaDatabase.get(appContext)
            val settings = SettingsDataStore.settings()
            val catalogRevision = SettingsDataStore.officialModelCatalogRevision()
            val exportedAt = System.currentTimeMillis()
            phase = "export_settings"
            val settingsData = if (EtaBackupScope.SETTINGS in scopes) {
                BackupScopeTransfer.snapshotSettings(appContext)
            } else null
            phase = "export_mcp"
            val mcpData = if (EtaBackupScope.MCP in scopes) {
                BackupScopeTransfer.snapshotMcp(appContext)
            } else null
            phase = "export_skills"
            val skillsData = if (EtaBackupScope.SKILLS in scopes) {
                BackupScopeTransfer.snapshotSkills(appContext)
            } else null
            val schemaVersion = if (scopes.any { it in NEW_SCOPES }) {
                EtaBackupDocument.SCHEMA_VERSION
            } else {
                EtaBackupDocument.LEGACY_SCHEMA_VERSION
            }
            EtaBackupJsonStreams.export(appContext, output, onPhase = { phase = it }) { writer ->
                database.withTransaction {
                    val dao = database.conversationDao()
                    val providers = if (EtaBackupScope.PROVIDERS in scopes) {
                        database.providerDao().providers().map {
                            EtaBackupProvider(it.provider.withoutOAuthSecrets(), it.models)
                        }
                    } else emptyList()
                    val memory = if (EtaBackupScope.MEMORY in scopes) {
                        AgentMemoryRepository.snapshot().content
                    } else ""
                    val projects = if (EtaBackupScope.CONVERSATIONS in scopes) {
                        database.projectDao().projects()
                    } else emptyList()
                    writer.value("format", String.serializer(), EtaBackupDocument.FORMAT)
                    writer.value("schemaVersion", Int.serializer(), schemaVersion)
                    writer.value("exportedAt", Long.serializer(), exportedAt)
                    writer.value(
                        "scopes", ListSerializer(String.serializer()),
                        EtaBackupScope.entries.filter { it in scopes }.map { it.wireName },
                    )
                    writer.value("providers", ListSerializer(EtaBackupProvider.serializer()), providers)
                    writer.value(
                        "catalogRevision", Int.serializer(),
                        if (EtaBackupScope.PROVIDERS in scopes) catalogRevision else 0,
                    )
                    writer.value(
                        "selectedProviderId", String.serializer().nullable,
                        settings.selectedProviderId.takeIf { EtaBackupScope.PROVIDERS in scopes },
                    )
                    writer.value(
                        "selectedModelId", String.serializer().nullable,
                        settings.selectedModelId.takeIf { EtaBackupScope.PROVIDERS in scopes },
                    )
                    writer.value(
                        "conversationState", ConversationStateEntity.serializer().nullable,
                        if (EtaBackupScope.CONVERSATIONS in scopes) dao.state() else null,
                    )
                    writer.value("memoryMd", String.serializer(), memory)
                    writer.value("projects", ListSerializer(ProjectEntity.serializer()), projects)
                    val boundAvatars = linkedMapOf<String, String?>()
                    var conversationCount = 0
                    var messageCount = 0
                    phase = "export_conversations"
                    writer.beginArray(EtaBackupJsonStreams.CONVERSATIONS)
                    if (EtaBackupScope.CONVERSATIONS in scopes) {
                        exportRows({ dao.conversationEntityRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                            val row = dao.restoreConversation(raw)
                            writer.record(ConversationEntity.serializer(), row)
                            if (EtaBackupScope.ROLEPLAY in scopes) {
                                CharacterBackupTransfer.avatarReference(row)?.let { (id, avatar) ->
                                    if (id !in boundAvatars) boundAvatars[id] = avatar
                                }
                            }
                            conversationCount++
                        }
                    }
                    writer.endArray()
                    phase = "export_messages"
                    writer.beginArray(EtaBackupJsonStreams.MESSAGES)
                    if (EtaBackupScope.CONVERSATIONS in scopes) {
                        exportRows({ dao.allMessageRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                            writer.record(ConversationMessageEntity.serializer(), dao.restoreMessage(raw))
                            messageCount++
                        }
                    }
                    writer.endArray()
                    phase = "export_checkpoints"
                    writer.beginArray(EtaBackupJsonStreams.CHECKPOINTS)
                    if (EtaBackupScope.CONVERSATIONS in scopes) {
                        exportRows({ dao.contextCheckpointRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                            writer.record(ConversationContextCheckpointEntity.serializer(), dao.restoreCheckpoint(raw))
                        }
                    }
                    writer.endArray()
                    phase = "export_roleplay"
                    val roleplay = if (EtaBackupScope.ROLEPLAY in scopes) {
                        CharacterRepository.initialize(appContext)
                        CharacterBackupTransfer.snapshot(appContext, boundAvatars)
                    } else null
                    writer.value("roleplay", CharacterBackupData.serializer().nullable, roleplay)
                    phase = "export_context_extensions"
                    writer.value(
                        "contextExtensions",
                        ContextExtensionsData.serializer().nullable,
                        if (EtaBackupScope.ROLEPLAY in scopes) {
                            ContextExtensionsRepository.snapshotBlocking(appContext)
                        } else null,
                    )
                    writer.value("settings", SettingsBackupData.serializer().nullable, settingsData)
                    writer.value("mcp", McpBackupData.serializer().nullable, mcpData)
                    writer.value("skills", SkillsBackupData.serializer().nullable, skillsData)
                    EtaBackupSummary(
                        providerCount = providers.size,
                        modelCount = providers.sumOf { it.models.size },
                        conversationCount = conversationCount,
                        messageCount = messageCount,
                        memoryBytes = memory.toByteArray(Charsets.UTF_8).size,
                        characterCount = roleplay?.characters?.size ?: 0,
                        projectCount = projects.size,
                        settingsCount = settingsData?.entryCount ?: 0,
                        mcpServerCount = mcpData?.servers?.size ?: 0,
                        skillCount = skillsData?.registry?.size ?: 0,
                        skippedSkillFileCount = skillsData?.skippedFileCount ?: 0,
                        scopesPresent = scopes,
                        exportedAt = exportedAt,
                    )
                }
            }
        } catch (failure: Throwable) {
            logFailure("export", phase, failure)
            throw failure
        }
    }

    /**
     * 按范围恢复：只恢复「备份包含且 [scopes] 选中」的范围，未选范围保持本机现状。
     * 设置/MCP/技能凭据不随备份恢复（见 BackupScopeData 说明），恢复后需重新填写/授权。
     */
    suspend fun import(
        context: Context,
        input: InputStream,
        scopes: Set<EtaBackupScope> = EtaBackupScope.ALL,
        onCommitted: () -> Unit = {},
        forgetCredentials: (String) -> Unit = ProviderCredentialRepository::forget,
    ): EtaBackupSummary = withContext(Dispatchers.IO) {
        var phase = "stage_import"
        try {
            val appContext = context.applicationContext
            EtaBackupJsonStreams.stage(appContext, input) { phase = it }.use { staged ->
                phase = "validate_import"
                val summary = EtaBackupValidation.validate(staged)
                val document = staged.header
                val effective = document.presentScopes() intersect scopes
                val database = EtaDatabase.get(appContext)
                val restoreMemory = EtaBackupScope.MEMORY in effective
                val restoreRoleplay = EtaBackupScope.ROLEPLAY in effective && document.roleplay != null
                val previousMemory = if (restoreMemory) AgentMemoryRepository.snapshot().content else ""
                val previousExtensions = if (EtaBackupScope.ROLEPLAY in effective) {
                    document.contextExtensions?.let {
                        ContextExtensionsRepository.snapshotBlocking(appContext)
                    }
                } else null
                val previousRoleMemories = if (restoreRoleplay) {
                    document.roleplay!!.assets.associate {
                        it.characterId to CharacterMemoryRepository.snapshot(appContext, it.characterId).content
                    }
                } else emptyMap()
                val cancellation = currentCoroutineContext()
                val oauthProviders = if (EtaBackupScope.PROVIDERS in effective) {
                    document.providers.map { it.provider }
                        .filter { ProviderAuthModes.isOAuth(it.authMode) }
                } else emptyList()
                val credentialIds = if (EtaBackupScope.PROVIDERS in effective) {
                    document.providers.mapTo(linkedSetOf()) { it.provider.id }
                } else linkedSetOf()
                val mcpCredentialIds = linkedSetOf<String>()
                // 显式检查原任务取消，使 Room 提交到凭据清理之间不留下被取消打断的空隙。
                withContext(NonCancellable) {
                    var memoryWriteStarted = false
                    var previousSettings: SettingsBackupData? = null
                    var previousMcpHost: McpServerHostSettings? = null
                    var skillsSession: BackupScopeTransfer.SkillsRestoreSession? = null
                    var avatarPaths: Map<String, String> = emptyMap()
                    try {
                        if (EtaBackupScope.SETTINGS in effective) {
                            phase = "restore_settings_data"
                            previousSettings = BackupScopeTransfer.applySettings(
                                appContext, document.settings!!,
                            )
                        }
                        if (EtaBackupScope.MCP in effective) {
                            phase = "restore_mcp_host"
                            document.mcp!!.hostSettings?.let { host ->
                                previousMcpHost = BackupScopeTransfer.applyMcpHost(appContext, host)
                            }
                            BackupScopeTransfer.applyBuiltinReaSeeded(
                                appContext, document.mcp!!.builtinReaSeeded,
                            )
                        }
                        if (EtaBackupScope.SKILLS in effective) {
                            phase = "restore_skill_files"
                            skillsSession = BackupScopeTransfer.stageSkillsRestore(
                                appContext, document.skills!!,
                            )
                        }
                        if (restoreRoleplay) {
                            phase = "restore_assets"
                            avatarPaths = CharacterBackupTransfer.restoreAssets(
                                appContext, document.roleplay!!,
                            )
                        }
                        database.withTransaction {
                            cancellation.ensureActive()
                            if (EtaBackupScope.PROVIDERS in effective) {
                                phase = "restore_providers"
                                credentialIds += database.providerDao().providers().map { it.provider.id }
                                database.providerDao().replaceAll(document.providers.map {
                                    ProviderWithModelsSeed(it.provider.awaitingCredentialCleanup(), it.models)
                                })
                            }
                            if (EtaBackupScope.CONVERSATIONS in effective) {
                                val dao = database.conversationDao()
                                val projectDao = database.projectDao()
                                phase = "clear_conversations"
                                dao.deleteMessages()
                                dao.deleteContextCheckpoints()
                                dao.deleteConversations()
                                dao.deleteState()
                                projectDao.deleteAll()
                                if (document.projects.isNotEmpty()) {
                                    phase = "restore_projects"
                                    projectDao.insertAll(document.projects)
                                }
                                val validProjectIds = document.projects.mapTo(mutableSetOf()) { it.id }
                                phase = "restore_conversations"
                                staged.conversations { row ->
                                    cancellation.ensureActive()
                                    val normalized = if (row.projectId != null && row.projectId !in validProjectIds) {
                                        row.copy(projectId = null)
                                    } else {
                                        row
                                    }
                                    dao.insertConversations(listOf(CharacterBackupTransfer.remapConversation(normalized, avatarPaths)))
                                }
                                phase = "restore_messages"
                                staged.messages {
                                    cancellation.ensureActive()
                                    dao.insertMessages(listOf(it))
                                }
                                phase = "restore_checkpoints"
                                staged.checkpoints {
                                    cancellation.ensureActive()
                                    dao.insertContextCheckpoints(listOf(it))
                                }
                                document.conversationState?.let { dao.insertState(it) }
                            }
                            if (restoreRoleplay) {
                                phase = "restore_roleplay"
                                val roleplay = document.roleplay!!
                                database.characterDao().replaceAll(
                                    roleplay.characters.map { it.copy(avatarPath = avatarPaths[it.id]) },
                                    roleplay.persona,
                                )
                            }
                            if (EtaBackupScope.MCP in effective) {
                                phase = "restore_mcp_servers"
                                val mcpDao = database.mcpServerDao()
                                val previousServers = mcpDao.servers()
                                mcpCredentialIds += previousServers.map { it.id }
                                mcpCredentialIds += document.mcp!!.servers.map { it.id }
                                previousServers.forEach { mcpDao.deleteWithChunks(it.id) }
                                document.mcp!!.servers.forEach { server ->
                                    // env 只剩键名（值已校验为空），保留在行内提示用户回填；
                                    // 首次读取时 McpStdioEnvSecrets 会转入密文存储。
                                    mcpDao.insert(server.toEntity())
                                }
                            }
                            if (EtaBackupScope.SKILLS in effective) {
                                phase = "restore_skill_registry"
                                database.skillDao().replaceRegistry(
                                    document.skills!!.registry.map { entry ->
                                        SkillRegistryEntity(
                                            entry.skillId, entry.enabled,
                                            entry.source, entry.installState,
                                        )
                                    },
                                )
                            }
                            if (restoreMemory || restoreRoleplay ||
                                (EtaBackupScope.ROLEPLAY in effective && document.contextExtensions != null)
                            ) {
                                phase = "restore_memory"
                                cancellation.ensureActive()
                                memoryWriteStarted = true
                                if (restoreMemory) {
                                    AgentMemoryRepository.replaceAll(document.memoryMd)
                                }
                                if (restoreRoleplay) {
                                    CharacterBackupTransfer.restoreMemories(appContext, document.roleplay!!)
                                }
                                phase = "restore_context_extensions"
                                if (EtaBackupScope.ROLEPLAY in effective) {
                                    document.contextExtensions?.let {
                                        ContextExtensionsRepository.replaceAll(it).getOrThrow()
                                    }
                                }
                                cancellation.ensureActive()
                            }
                        }
                    } catch (failure: Throwable) {
                        if (memoryWriteStarted) {
                            if (restoreMemory) {
                                try { AgentMemoryRepository.replaceAll(previousMemory) } catch (restoreFailure: Throwable) {
                                    failure.addSuppressed(restoreFailure)
                                }
                            }
                            previousExtensions?.let { previous ->
                                ContextExtensionsRepository.replaceAll(previous).exceptionOrNull()?.let(failure::addSuppressed)
                            }
                            previousRoleMemories.forEach { (id, content) ->
                                try { CharacterMemoryRepository.replaceAll(appContext, id, content) } catch (restoreFailure: Throwable) {
                                    failure.addSuppressed(restoreFailure)
                                }
                            }
                        }
                        skillsSession?.let { session ->
                            runCatching { session.rollback() }
                                .exceptionOrNull()?.let(failure::addSuppressed)
                        }
                        previousMcpHost?.let { previous ->
                            runCatching { BackupScopeTransfer.rollbackMcpHost(appContext, previous) }
                                .exceptionOrNull()?.let(failure::addSuppressed)
                        }
                        previousSettings?.let { previous ->
                            try {
                                BackupScopeTransfer.rollbackSettings(appContext, previous)
                            } catch (rollbackFailure: Throwable) {
                                failure.addSuppressed(rollbackFailure)
                            }
                        }
                        CharacterBackupTransfer.discardAssets(avatarPaths, failure)
                        throw failure
                    }
                    skillsSession?.commit()
                    onCommitted()
                    try {
                        if (EtaBackupScope.PROVIDERS in effective) {
                            phase = "clear_provider_credentials"
                            credentialIds.forEach(forgetCredentials)
                            phase = "activate_provider_connections"
                            database.withTransaction {
                                oauthProviders.forEach { provider ->
                                    check(database.providerDao().activateRestoredOAuthProvider(
                                        provider.id, provider.authMode, provider.isEnabled,
                                    ) == 1)
                                }
                            }
                        }
                    } catch (failure: Exception) {
                        throw IllegalStateException(
                            AppStrings.get(
                                R.string.backup_err_import_oauth_cleanup_incomplete,
                                "数据已导入，但订阅登录清理未完成。订阅连接保持停用，请重新选择登录方式并登录。",
                            ),
                            failure,
                        )
                    }
                    if (EtaBackupScope.MCP in effective) {
                        try {
                            // 备份不带 MCP 凭据：清掉本机同 ID 旧凭据，防止旧令牌被带到备份里的新地址。
                            phase = "clear_mcp_credentials"
                            val secretStore = McpSecretStore(appContext)
                            mcpCredentialIds.forEach { id ->
                                secretStore.clear(id)
                                secretStore.clearStdioEnv(id)
                            }
                            phase = "refresh_builtin_rea"
                            if (document.mcp!!.servers.any { it.id == BuiltinReaMcp.SERVER_ID }) {
                                runCatching {
                                    McpServerRepository.init(appContext)
                                    McpServerRepository.refreshBuiltinCatalog()
                                }.onFailure {
                                    AndroidAgentLogger.warn("Agent backup REA catalog refresh skipped")
                                }
                            }
                        } catch (failure: Exception) {
                            throw IllegalStateException(
                                AppStrings.get(
                                    R.string.backup_err_import_mcp_cleanup_incomplete,
                                    "数据已导入，但 MCP 凭据清理未完成，请重新填写 MCP 凭据后再使用。",
                                ),
                                failure,
                            )
                        }
                    }
                    if (EtaBackupScope.SKILLS in effective) {
                        phase = "refresh_skill_index"
                        runCatching {
                            SkillRuntime.createIndexService(appContext)
                                .listSkillsForManagement(forceRefresh = true)
                        }.onFailure {
                            AndroidAgentLogger.warn("Agent backup skill index refresh skipped")
                        }
                    }
                    try {
                        phase = "restore_settings"
                        if (EtaBackupScope.PROVIDERS in effective &&
                            EtaBackupScope.SETTINGS !in effective
                        ) {
                            SettingsDataStore.setSelection(
                                document.selectedProviderId, document.selectedModelId,
                            )
                            SettingsDataStore.setOfficialModelCatalogRevision(document.catalogRevision)
                        }
                        if (EtaBackupScope.PROVIDERS in effective) {
                            ProviderRepository.ensureBuiltInsMerged()
                        }
                        if (EtaBackupScope.PROVIDERS in effective ||
                            EtaBackupScope.SETTINGS in effective
                        ) {
                            ProviderRepository.repairSelection()
                        }
                    } catch (failure: Exception) {
                        throw IllegalStateException(
                            AppStrings.get(
                                R.string.backup_err_import_default_model_incomplete,
                                "数据已导入，但默认模型设置未完全恢复，请重新选择服务商和模型。",
                            ),
                            failure,
                        )
                    }
                }
                summary
            }
        } catch (failure: Throwable) {
            logFailure("import", phase, failure)
            throw failure
        }
    }

    suspend fun inspect(context: Context, input: InputStream): EtaBackupSummary =
        inspectPreview(context, input).summary

    /** 恢复前预览：只读校验并汇总，不改本机任何数据。 */
    suspend fun inspectPreview(context: Context, input: InputStream): EtaBackupPreview =
        withContext(Dispatchers.IO) {
            EtaBackupJsonStreams.stage(context.applicationContext, input).use { staged ->
                val summary = EtaBackupValidation.validate(staged)
                val document = staged.header
                val present = document.presentScopes()
                EtaBackupPreview(
                    summary = summary,
                    exportedAt = document.exportedAt,
                    schemaVersion = document.schemaVersion,
                    scopesPresent = present,
                    mcpServerNames = document.mcp?.servers?.map { it.name }.orEmpty(),
                    skillIds = document.skills?.registry?.map { it.skillId }.orEmpty(),
                    mcpHostInBackup = document.mcp?.hostSettings != null,
                    secretsExcluded = buildList {
                        if (EtaBackupScope.PROVIDERS in present) add("provider_oauth_credentials")
                        if (EtaBackupScope.SETTINGS in present) add("settings_credentials")
                        if (EtaBackupScope.MCP in present) {
                            add("mcp_credentials")
                            add("mcp_stdio_env_values")
                            add("mcp_host_token")
                        }
                    },
                )
            }
        }

    private suspend fun <T> exportRows(load: suspend (Int) -> List<T>, write: suspend (T) -> Unit) {
        var offset = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = load(offset)
            for (row in page) {
                currentCoroutineContext().ensureActive()
                write(row)
            }
            if (page.size < EXPORT_PAGE_SIZE) return
            offset += page.size
        }
    }

    private fun ProviderEntity.withoutOAuthSecrets(): ProviderEntity =
        if (authMode == ProviderAuthModes.API_KEY) this else copy(apiKey = "")

    private fun ProviderEntity.awaitingCredentialCleanup(): ProviderEntity =
        if (ProviderAuthModes.isOAuth(authMode)) {
            // 即使提交后进程中断，导入的相同 ID 也不能接上设备中尚未清除的旧授权。
            copy(authMode = ProviderAuthModes.API_KEY, apiKey = "", isEnabled = false)
        } else withoutOAuthSecrets()

    private fun logFailure(operation: String, phase: String, failure: Throwable) {
        if (failure is CancellationException) return
        AndroidAgentLogger.error("Agent backup failed: operation=$operation phase=$phase " +
            "type=${failure.safeLogType()}\n${failure.safeStackTrace()}")
    }
}
