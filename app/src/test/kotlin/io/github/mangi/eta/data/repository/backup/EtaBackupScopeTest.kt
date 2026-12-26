package io.github.mangi.eta.data.repository.backup

import android.content.Context
import io.github.mangi.eta.agent.mcp.server.McpServerHostSettings
import io.github.mangi.eta.agent.mcp.server.McpServerHostSettingsRepository
import io.github.mangi.eta.agent.overlay.OverlaySettingsStore
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.SkillRegistryEntity
import io.github.mangi.eta.data.db.toDomain
import io.github.mangi.eta.data.db.toEntity
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpStdioConfig
import io.github.mangi.eta.data.model.McpTransport
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.ProviderRepository
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EtaBackupScopeTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
        SettingsDataStore.init(context)
        ProviderRepository.init(context)
        AgentMemoryRepository.init(context)
        listOf(
            "eta_agent_preferences", "next_overlay_settings", "next_bubble_style",
            "eta_external_link_prefs", "next_mcp_server", "next_builtin_mcp",
        ).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        File(context.filesDir, "skills").deleteRecursively()
        File(context.filesDir, ".backup-skills-staging").deleteRecursively()
        McpServerHostSettingsRepository.init(context)
        McpServerHostSettingsRepository.update(context) { McpServerHostSettings() }
        OverlaySettingsStore.reload(context)
        runBlocking {
            SettingsDataStore.setSelection(null, null)
            SettingsDataStore.setMemoryEnabled(true)
            AgentMemoryRepository.replaceAll("")
        }
    }

    @After
    fun tearDown() {
        // 释放沙盒磁盘，避免同 JVM 后续大备份流式测试因 tmpfs 满失败。
        File(context.filesDir, "skills").deleteRecursively()
        File(context.filesDir, ".backup-skills-staging").deleteRecursively()
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
    }

    @Test
    fun exportAndImportRestoresSettingsMcpAndSkillsWithoutSecrets() = runBlocking {
        SettingsDataStore.setMemoryEnabled(false)
        context.getSharedPreferences("next_overlay_settings", Context.MODE_PRIVATE)
            .edit().putFloat("idle_opacity", 0.5f).commit()
        OverlaySettingsStore.reload(context)
        context.getSharedPreferences("eta_agent_preferences", Context.MODE_PRIVATE).edit()
            .putBoolean("agent_thinking_enabled", false)
            .putBoolean("agent_armor_sticky_on", true)
            .putString("agent_runtime_config_json", """{"apiKey":"fixture-runtime-secret"}""")
            .commit()
        val database = EtaDatabase.get(context)
        database.mcpServerDao().insert(
            McpServerSetting(
                id = "mcp-http", name = "远程工具", url = "https://example.com/mcp",
                authorizationType = McpAuthorizationType.BEARER,
                enabledToolNames = setOf("search"),
            ).toEntity(),
        )
        database.mcpServerDao().insert(
            McpServerSetting(
                id = "mcp-stdio", name = "本地工具", url = "",
                transport = McpTransport.STDIO,
                stdio = McpStdioConfig(
                    command = "node", args = listOf("server.js"),
                    env = mapOf("API_KEY" to "fixture-env-secret"),
                ),
            ).toEntity(),
        )
        McpServerHostSettingsRepository.update(context) {
            it.copy(enabled = true, lanEnabled = true, port = 9999)
        }
        val skillDir = File(context.filesDir, "skills/my-skill").apply { mkdirs() }
        File(skillDir, "SKILL.md").writeText("---\nname: my-skill\n---\n正文")
        File(skillDir, "scripts").mkdirs()
        File(skillDir, "scripts/run.sh").writeText("echo hi")
        database.skillDao().replaceRegistry(
            listOf(
                SkillRegistryEntity("my-skill", enabled = false, source = "user", installState = "installed"),
                SkillRegistryEntity("skill-creator", enabled = false, source = "builtin", installState = "removed_builtin"),
            ),
        )

        val output = ByteArrayOutputStream()
        val exported = EtaBackupRepository.export(context, output)
        val raw = output.toString(Charsets.UTF_8.name())
        assertFalse(raw.contains("fixture-runtime-secret"))
        assertFalse(raw.contains("fixture-env-secret"))
        assertFalse(raw.contains("agent_armor_sticky_on"))
        assertTrue(raw.contains("API_KEY"))
        assertTrue(raw.contains("idle_opacity"))
        assertEquals(2, exported.mcpServerCount)
        assertEquals(2, exported.skillCount)
        assertTrue(exported.settingsCount > 0)
        assertTrue(EtaBackupScope.SETTINGS in exported.scopesPresent)

        val preview = EtaBackupRepository.inspectPreview(
            context, ByteArrayInputStream(output.toByteArray()),
        )
        assertEquals(listOf("远程工具", "本地工具"), preview.mcpServerNames)
        assertTrue("my-skill" in preview.skillIds)
        assertTrue(preview.mcpHostInBackup)
        assertTrue("mcp_credentials" in preview.secretsExcluded)
        assertTrue("settings_credentials" in preview.secretsExcluded)

        // 模拟清数据后恢复：改掉本机状态，armor 现值应保留不被备份覆盖。
        SettingsDataStore.setMemoryEnabled(true)
        context.getSharedPreferences("next_overlay_settings", Context.MODE_PRIVATE)
            .edit().putFloat("idle_opacity", 0.9f).commit()
        OverlaySettingsStore.reload(context)
        context.getSharedPreferences("eta_agent_preferences", Context.MODE_PRIVATE).edit()
            .putBoolean("agent_thinking_enabled", true)
            .putBoolean("agent_armor_sticky_on", false)
            .commit()
        database.mcpServerDao().servers().forEach { database.mcpServerDao().deleteWithChunks(it.id) }
        McpServerHostSettingsRepository.update(context) {
            McpServerHostSettings(port = 1111)
        }
        File(context.filesDir, "skills").deleteRecursively()
        database.skillDao().replaceRegistry(emptyList())

        EtaBackupRepository.import(context, ByteArrayInputStream(output.toByteArray()))

        assertFalse(SettingsDataStore.settings().memoryEnabled)
        assertEquals(
            0.5f,
            context.getSharedPreferences("next_overlay_settings", Context.MODE_PRIVATE)
                .getFloat("idle_opacity", -1f),
            0.001f,
        )
        assertEquals(0.5f, OverlaySettingsStore.current(context).idleOpacity, 0.001f)
        val agentPrefs = context.getSharedPreferences("eta_agent_preferences", Context.MODE_PRIVATE)
        assertFalse(agentPrefs.getBoolean("agent_thinking_enabled", true))
        assertFalse(agentPrefs.getBoolean("agent_armor_sticky_on", true))
        val servers = database.mcpServerDao().servers().map { it.toDomain() }
        assertEquals(listOf("mcp-http", "mcp-stdio"), servers.map { it.id })
        assertEquals(setOf("search"), servers.first().enabledToolNames)
        assertEquals(mapOf("API_KEY" to ""), servers.last().stdio?.env)
        val host = McpServerHostSettingsRepository.settings.value
        assertEquals(9999, host.port)
        assertTrue(host.lanEnabled)
        assertFalse(host.enabled)
        assertEquals(
            "---\nname: my-skill\n---\n正文",
            File(context.filesDir, "skills/my-skill/SKILL.md").readText(),
        )
        assertEquals("echo hi", File(context.filesDir, "skills/my-skill/scripts/run.sh").readText())
        val registry = database.skillDao().registryEntries().associateBy { it.skillId }
        assertEquals(false, registry["my-skill"]?.enabled)
        assertEquals("removed_builtin", registry["skill-creator"]?.installState)
        assertFalse(File(context.filesDir, "skills/skill-creator").exists())
    }

    @Test
    fun scopedExportAndImportOnlyTouchSelectedScopes() = runBlocking {
        val database = EtaDatabase.get(context)
        database.conversationDao().insertConversations(
            listOf(
                ConversationEntity(
                    id = "keep-me", title = "保留", thinkingEnabled = true,
                    createdAt = 1L, updatedAt = 2L,
                ),
            ),
        )
        AgentMemoryRepository.replaceAll("keep-memory")
        SettingsDataStore.setMemoryEnabled(false)

        val output = ByteArrayOutputStream()
        val exported = EtaBackupRepository.export(
            context, output, scopes = setOf(EtaBackupScope.SETTINGS),
        )
        assertEquals(setOf(EtaBackupScope.SETTINGS), exported.scopesPresent)
        assertEquals(0, exported.conversationCount)

        SettingsDataStore.setMemoryEnabled(true)
        AgentMemoryRepository.replaceAll("changed-memory")
        EtaBackupRepository.import(context, ByteArrayInputStream(output.toByteArray()))
        assertFalse(SettingsDataStore.settings().memoryEnabled)
        assertEquals("changed-memory", AgentMemoryRepository.snapshot().content)
        assertEquals(
            listOf("keep-me"),
            database.conversationDao().conversationEntityRowsPage(10, 0).map { it.id },
        )

        // 恢复时只选记忆：设置保持本机现状。
        val full = ByteArrayOutputStream()
        EtaBackupRepository.export(context, full)
        SettingsDataStore.setMemoryEnabled(true)
        AgentMemoryRepository.replaceAll("changed-again")
        EtaBackupRepository.import(
            context, ByteArrayInputStream(full.toByteArray()),
            scopes = setOf(EtaBackupScope.MEMORY),
        )
        assertTrue(SettingsDataStore.settings().memoryEnabled)
        assertEquals("changed-memory", AgentMemoryRepository.snapshot().content)
    }

    @Test
    fun legacyScopedExportKeepsSchemaVersionFour() = runBlocking {
        val output = ByteArrayOutputStream()
        EtaBackupRepository.export(
            context, output,
            scopes = setOf(EtaBackupScope.CONVERSATIONS, EtaBackupScope.MEMORY),
        )
        val document = Json { ignoreUnknownKeys = true }
            .decodeFromString<EtaBackupDocument>(output.toString(Charsets.UTF_8.name()))
        assertEquals(4, document.schemaVersion)
        assertEquals(listOf("conversations", "memory"), document.scopes)
    }

    @Test
    fun previewRejectsSecretsAndUnsafeSkillPaths() = runBlocking {
        fun document(block: EtaBackupDocument.() -> EtaBackupDocument): ByteArray =
            Json.encodeToString(EtaBackupDocument(exportedAt = 0).block()).toByteArray()

        val cases = listOf(
            document {
                copy(
                    scopes = listOf("mcp"),
                    mcp = McpBackupData(
                        servers = listOf(
                            McpServerSetting(
                                id = "x", name = "x", url = "",
                                transport = McpTransport.STDIO,
                                stdio = McpStdioConfig("node", env = mapOf("K" to "secret")),
                            ),
                        ),
                    ),
                )
            },
            document {
                copy(
                    scopes = listOf("settings"),
                    settings = SettingsBackupData(
                        sharedPreferences = mapOf(
                            "eta_agent_preferences" to listOf(
                                BackupPreferenceEntry.of("agent_armor_sticky_on", true)!!,
                            ),
                        ),
                    ),
                )
            },
            document {
                copy(
                    scopes = listOf("settings"),
                    settings = SettingsBackupData(
                        sharedPreferences = mapOf(
                            "eta_speech_secrets" to listOf(
                                BackupPreferenceEntry.of("credentials", "x")!!,
                            ),
                        ),
                    ),
                )
            },
            document {
                copy(
                    scopes = listOf("skills"),
                    skills = SkillsBackupData(
                        files = listOf(SkillBackupFile("../evil/SKILL.md", "eA==")),
                    ),
                )
            },
            document { copy(scopes = listOf("unknown-scope")) },
            document {
                copy(
                    scopes = listOf("memory"),
                    settings = SettingsBackupData(),
                )
            },
        )
        cases.forEach { bytes ->
            try {
                EtaBackupRepository.inspectPreview(context, ByteArrayInputStream(bytes))
                fail("expected EtaBackupException")
            } catch (_: EtaBackupException) {
                // expected
            }
        }
    }

    @Test
    fun legacyBackupPreviewInfersLegacyScopes() = runBlocking {
        val bytes = Json.encodeToString(
            EtaBackupDocument(exportedAt = 0, schemaVersion = 4),
        ).toByteArray()
        val preview = EtaBackupRepository.inspectPreview(context, ByteArrayInputStream(bytes))
        assertEquals(EtaBackupScope.LEGACY, preview.scopesPresent)
        assertTrue("provider_oauth_credentials" in preview.secretsExcluded)
    }
}
