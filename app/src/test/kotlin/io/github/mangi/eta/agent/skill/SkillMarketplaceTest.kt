package io.github.mangi.eta.agent.skill

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillMarketplaceTest {

    private val inspection = GitHubSkillInspection(
        repository = "openai/skills",
        ref = "main",
        commitSha = "abc1234def5678",
        prefix = "skills/.curated",
        candidates = listOf(
            GitHubSkillCandidate(name = "pdf-tools", path = "skills/.curated/pdf-tools"),
            GitHubSkillCandidate(name = "web-search", path = "skills/.curated/web-search"),
        ),
    )

    @Test
    fun searchFiltersByQueryAndMarksInstalled() {
        val service = service(
            installed = listOf(installedEntry(id = "pdf-tools")),
        )
        val result = service.search(query = "pdf")
        val entries = (result as SkillMarketSearchResult.Success).entries
        assertEquals(1, entries.size)
        assertEquals("pdf-tools", entries.single().name)
        assertTrue(entries.single().installed)
        assertTrue(entries.single().sourceLabel.contains("openai/skills@main"))
    }

    @Test
    fun offlineSearchFallsBackToCacheWithExplicitMessage() {
        val cacheFile = File(Files.createTempDirectory("skill-market").toFile(), "cache.json")
        val online = service(cacheFile = cacheFile)
        assertTrue(online.search() is SkillMarketSearchResult.Success)

        val offline = service(
            cacheFile = cacheFile,
            inspectCurated = { throw IOException("network down") },
        )
        val result = offline.search()
        val fallback = result as SkillMarketSearchResult.OfflineFallback
        assertEquals(2, fallback.entries.size)
        assertTrue(fallback.message.contains("来源暂时不可达"))
        assertTrue(fallback.message.contains("缓存"))
        assertTrue(fallback.message.contains("已安装技能不受影响"))
    }

    @Test
    fun offlineWithoutCacheSaysSo() {
        val offline = service(inspectCurated = { throw IOException("network down") })
        val fallback = offline.search() as SkillMarketSearchResult.OfflineFallback
        assertTrue(fallback.entries.isEmpty())
        assertTrue(fallback.message.contains("没有可用缓存"))
    }

    @Test
    fun previewScansArchivePermissionsAndInstallPinsCommit() {
        val archive = makeSkillArchive()
        var installedRepository: GitHubSkillRepository? = null
        val service = service(
            downloadArchive = { repository ->
                installedRepository = repository
                PublicGitHubSkillSource.DownloadedGitHubArchive(
                    file = archive,
                    repository = repository.slug,
                    ref = repository.ref.orEmpty(),
                    commitSha = repository.ref.orEmpty(),
                )
            },
            inspectArchive = {
                SkillArchiveInspectionResult.Success(
                    listOf(
                        SkillArchiveCandidate(
                            id = "pdf-tools",
                            name = "pdf-tools",
                            description = "处理 PDF",
                            relativePath = "skills/.curated/pdf-tools",
                        ),
                    ),
                )
            },
            installArchive = { _, paths, replace, _ ->
                assertEquals(listOf("skills/.curated/pdf-tools"), paths)
                assertEquals(false, replace)
                SkillInstallResult.Success(listOf(InstalledSkill("pdf-tools", "pdf-tools", "处理 PDF")))
            },
        )
        val entry = (service.search(query = "pdf") as SkillMarketSearchResult.Success)
            .entries.single()
        val preview = service.preview(entry)
        assertEquals("pdf-tools", preview.skillId)
        assertEquals("处理 PDF", preview.description)
        assertTrue(SkillMarketPermission.SCRIPTS in preview.permissions)
        assertTrue(SkillMarketPermission.REFERENCES in preview.permissions)
        assertTrue(SkillMarketPermission.DECLARED_TOOLS in preview.permissions)
        assertEquals("Bash, Read", preview.declaredTools)
        assertTrue(preview.permissionSummary.contains("可执行脚本"))

        val result = service.install(preview)
        assertTrue(result is SkillInstallResult.Success)
        assertEquals("abc1234def5678", installedRepository?.ref)
    }

    @Test
    fun healthCheckReportsMissingFileDuplicateAndDisabled() {
        val root = Files.createTempDirectory("skill-health").toFile()
        val goodDir = File(root, "good").apply { mkdirs() }
        val goodFile = File(goodDir, "SKILL.md").apply {
            writeText("---\nname: good\ndescription: 好技能\n---\n正文")
        }
        val reports = SkillMarketplaceService.evaluateHealth(
            listOf(
                installedEntry(
                    id = "good", rootPath = goodDir.absolutePath,
                    skillFilePath = goodFile.absolutePath, description = "好技能",
                ),
                installedEntry(
                    id = "broken", rootPath = File(root, "broken").absolutePath,
                    skillFilePath = File(root, "broken/SKILL.md").absolutePath,
                ),
                installedEntry(
                    id = "good", rootPath = goodDir.absolutePath,
                    skillFilePath = goodFile.absolutePath, description = "好技能",
                ),
                installedEntry(
                    id = "off", rootPath = goodDir.absolutePath,
                    skillFilePath = goodFile.absolutePath, description = "好技能",
                    enabled = false,
                ),
            ),
        )
        assertEquals(SkillHealthStatus.ERROR, reports[1].status)
        assertTrue(reports[1].issues.any { it.contains("SKILL.md 不存在") })
        assertTrue(reports[2].issues.any { it.contains("重复") })
        assertEquals(SkillHealthStatus.WARNING, reports[3].status)
        assertTrue(reports[3].issues.any { it.contains("已停用") })
    }

    private fun makeSkillArchive(): File {
        val file = File(Files.createTempDirectory("skill-zip").toFile(), "repo.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            val base = "skills-main/skills/.curated/pdf-tools"
            entry(
                "$base/SKILL.md",
                "---\nname: pdf-tools\ndescription: 处理 PDF\nallowed-tools: Bash, Read\n---\n正文",
            )
            entry("$base/scripts/run.py", "print('hi')")
            entry("$base/references/guide.md", "指南")
        }
        return file
    }

    private fun installedEntry(
        id: String,
        rootPath: String = "/tmp/$id",
        skillFilePath: String = "/tmp/$id/SKILL.md",
        description: String = "描述",
        enabled: Boolean = true,
    ) = SkillIndexEntry(
        id = id,
        name = id,
        description = description,
        rootPath = rootPath,
        skillFilePath = skillFilePath,
        hasScripts = false,
        hasReferences = false,
        hasAssets = false,
        hasEvals = false,
        enabled = enabled,
        source = "user",
        installed = true,
    )

    @Test
    fun searchExpandsViaGitHubWhenCuratedMisses() {
        // ponytail 不在精选源 openai/skills：GitHub 扩源搜仓库并确认候选。
        val ponytailInspection = GitHubSkillInspection(
            repository = "someone/ponytail",
            ref = "main",
            commitSha = "deadbeef1234567",
            prefix = null,
            candidates = listOf(
                GitHubSkillCandidate(name = "ponytail", path = "skills/ponytail"),
                GitHubSkillCandidate(name = "other", path = "skills/other"),
            ),
        )
        val service = service(
            inspectRepository = { ponytailInspection },
            searchGitHubRepositories = { query ->
                assertEquals("ponytail", query)
                listOf(GitHubSkillRepository(owner = "someone", repository = "ponytail"))
            },
        )
        val result = service.search(query = "ponytail")
        val entries = (result as SkillMarketSearchResult.Success).entries
        assertTrue(entries.any { it.name == "ponytail" && it.repository == "someone/ponytail" })
    }

    @Test
    fun keywordCacheShowsFirstAndRateLimitKeepsCacheWithNotice() {
        val cacheFile = File(Files.createTempDirectory("skill-market").toFile(), "cache.json")
        val ponytailInspection = GitHubSkillInspection(
            repository = "someone/ponytail",
            ref = "main",
            commitSha = "deadbeef1234567",
            prefix = null,
            candidates = listOf(GitHubSkillCandidate(name = "ponytail", path = "skills/ponytail")),
        )
        val online = service(
            cacheFile = cacheFile,
            inspectRepository = { ponytailInspection },
            searchGitHubRepositories = {
                listOf(GitHubSkillRepository(owner = "someone", repository = "ponytail"))
            },
        )
        assertTrue(online.search(query = "ponytail") is SkillMarketSearchResult.Success)
        // 关键词结果缓存带时间戳落盘。
        val cacheText = cacheFile.readText()
        assertTrue(cacheText.contains("__query__:ponytail"))
        assertTrue(cacheText.contains("savedAt"))

        // 同词再搜：缓存先分段显示；扩源限流时保留缓存并明示，不清空。
        val partials = mutableListOf<SkillMarketSearchResult>()
        val limited = service(
            cacheFile = cacheFile,
            searchGitHubRepositories = {
                throw GitHubSkillSourceException("GITHUB_RATE_LIMITED", "limited")
            },
        )
        val result = limited.search(query = "ponytail", onPartial = { partials += it })
        val firstPartial = partials.first() as SkillMarketSearchResult.Success
        assertFalse(firstPartial.complete)
        assertTrue(firstPartial.entries.any { it.name == "ponytail" })
        val success = result as SkillMarketSearchResult.Success
        assertTrue(success.entries.any { it.name == "ponytail" })
        assertTrue(success.notice.orEmpty().contains("限流"))
        assertTrue(success.notice.orEmpty().contains("缓存"))
    }

    @Test
    fun expandInspectsTopFourInParallelAndSkipsSlowRepo() {
        val inspected = AtomicInteger(0)
        val concurrent = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val service = service(
            inspectTimeoutMs = 800,
            searchTimeoutMs = 5_000,
            searchGitHubRepositories = {
                (0 until 6).map {
                    GitHubSkillRepository(owner = "someone", repository = "ponytail-$it")
                }
            },
            inspectRepository = { repository ->
                inspected.incrementAndGet()
                val now = concurrent.incrementAndGet()
                maxConcurrent.updateAndGet { maxOf(it, now) }
                try {
                    // 首仓故意慢过单仓时限，其余并行应先到。
                    Thread.sleep(if (repository.repository.endsWith("-0")) 3_000 else 300)
                } finally {
                    concurrent.decrementAndGet()
                }
                GitHubSkillInspection(
                    repository = repository.slug,
                    ref = "main",
                    commitSha = "deadbeef1234567",
                    prefix = null,
                    candidates = listOf(
                        GitHubSkillCandidate(name = "ponytail", path = "skills/ponytail"),
                    ),
                )
            },
        )
        val startedAt = System.currentTimeMillis()
        val result = service.search(query = "ponytail") as SkillMarketSearchResult.Success
        val elapsed = System.currentTimeMillis() - startedAt
        assertEquals(4, inspected.get()) // 只 inspect 前 4 仓
        assertTrue("maxConcurrent=${maxConcurrent.get()}", maxConcurrent.get() >= 3)
        assertEquals(3, result.entries.count { it.name == "ponytail" }) // 慢仓跳过
        assertTrue(result.notice.orEmpty().contains("超时"))
        assertTrue("elapsed=$elapsed", elapsed < 2_500)
    }

    private fun service(
        installed: List<SkillIndexEntry> = emptyList(),
        cacheFile: File? = null,
        inspectCurated: () -> GitHubSkillInspection = { inspection },
        downloadArchive: (GitHubSkillRepository) -> PublicGitHubSkillSource.DownloadedGitHubArchive =
            { throw IOException("no archive in this test") },
        inspectArchive: (File) -> SkillArchiveInspectionResult =
            { SkillArchiveInspectionResult.Success(emptyList()) },
        installArchive: (File, List<String>, Boolean, Set<String>) -> SkillInstallResult =
            { _, _, _, _ -> SkillInstallResult.Success(emptyList()) },
        inspectRepository: (GitHubSkillRepository) -> GitHubSkillInspection = { inspection },
        searchGitHubRepositories: (String) -> List<GitHubSkillRepository> = { emptyList() },
        searchTimeoutMs: Long = 15_000,
        inspectTimeoutMs: Long = 8_000,
    ) = SkillMarketplaceService(
        inspectCurated = inspectCurated,
        inspectRepository = inspectRepository,
        searchGitHubRepositories = searchGitHubRepositories,
        downloadArchive = downloadArchive,
        inspectArchive = inspectArchive,
        installArchive = installArchive,
        installedSkills = { installed },
        cacheFile = cacheFile,
        searchTimeoutMs = searchTimeoutMs,
        inspectTimeoutMs = inspectTimeoutMs,
    )
}
