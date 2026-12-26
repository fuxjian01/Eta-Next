package io.github.mangi.eta.agent.skill

import android.content.Context
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

/**
 * 技能市场 + 技能体检（Next 1.3.2 P2）。
 *
 * 在线来源复用既有 [PublicGitHubSkillSource]（精选仓库 openai/skills + 任意公开 GitHub 仓库），
 * 安装复用 [SkillPackageInstaller] 的安全校验与事务；本层只补市场语义：
 * 搜索过滤、装前预览（来源/提交/权限，用户确认后才装）、离线兜底、已装体检。
 * 不新增权限、不绕过安装器校验；所有网络与文件操作均为阻塞调用，调用方放 IO 线程。
 */

/** 装前预览里向用户明示的能力面，全部来自归档实际内容，不做推测。 */
internal enum class SkillMarketPermission(val label: String, val detail: String) {
    SCRIPTS("包含可执行脚本", "技能自带 scripts/，Agent 使用该技能时可运行其中脚本"),
    REFERENCES("包含参考资料", "技能自带 references/ 文档，运行时按需读取"),
    ASSETS("包含资源文件", "技能自带 assets/ 资源文件"),
    DECLARED_TOOLS("声明了工具需求", "SKILL.md frontmatter 声明了 allowed-tools"),
}

internal data class SkillMarketEntry(
    val name: String,
    val path: String,
    val repository: String,
    val ref: String,
    val commitSha: String,
    val installed: Boolean = false,
) {
    val sourceLabel: String get() = "github.com/$repository@$ref（${commitSha.take(7)}）"
}

internal data class SkillMarketPreview(
    val entry: SkillMarketEntry,
    val skillId: String,
    val description: String,
    val permissions: List<SkillMarketPermission>,
    val declaredTools: String = "",
    val compatibility: String = "",
    val alreadyInstalled: Boolean = false,
    /** 模型翻译的中文说明（标注模型翻译）；为空表示未翻译/已是中文。 */
    val descriptionZh: String = "",
) {
    val sourceLabel: String get() = entry.sourceLabel
    val permissionSummary: String
        get() = if (permissions.isEmpty()) {
            "仅 SKILL.md 说明文档，无脚本与附属资源"
        } else {
            permissions.joinToString("；") { "${it.label}：${it.detail}" }
        }
}

internal sealed interface SkillMarketSearchResult {
    /**
     * [complete]=false 为分段先行结果（缓存/精选先显示，扩源还在跑），
     * 界面应保留已显示项并继续等最终结果；[notice] 为超时/限流等明示。
     */
    data class Success(
        val entries: List<SkillMarketEntry>,
        val notice: String? = null,
        val complete: Boolean = true,
    ) : SkillMarketSearchResult

    /** 来源不可达：返回上次成功缓存（可能为空）并明确提示，不假装是在线结果。 */
    data class OfflineFallback(
        val entries: List<SkillMarketEntry>,
        val message: String,
    ) : SkillMarketSearchResult
}

internal enum class SkillHealthStatus { OK, WARNING, ERROR }

internal data class SkillHealthReport(
    val skillId: String,
    val name: String,
    val status: SkillHealthStatus,
    val issues: List<String>,
)

internal class SkillMarketplaceService internal constructor(
    private val inspectCurated: () -> GitHubSkillInspection,
    private val inspectRepository: (GitHubSkillRepository) -> GitHubSkillInspection,
    private val downloadArchive: (GitHubSkillRepository) -> PublicGitHubSkillSource.DownloadedGitHubArchive,
    private val inspectArchive: (File) -> SkillArchiveInspectionResult,
    private val installArchive: (File, List<String>, Boolean, Set<String>) -> SkillInstallResult,
    private val installedSkills: () -> List<SkillIndexEntry>,
    private val cacheFile: File? = null,
    /** GitHub 仓库搜索扩源：精选源搜不到关键词时用，默认不扩（单测注入假源）。 */
    private val searchGitHubRepositories: (String) -> List<GitHubSkillRepository> = { emptyList() },
    /** 取消在途的 GitHub 搜索请求（不含归档下载），新搜索取消旧搜索时用。 */
    private val cancelSearchRequests: () -> Unit = {},
    /** 整轮搜索总时限；单请求 callTimeout 在 PublicGitHubSkillSource（约 8 秒）。 */
    private val searchTimeoutMs: Long = 15_000,
    /** 扩源单仓 inspect 时限，超时跳过该仓不拖整批。 */
    private val inspectTimeoutMs: Long = 8_000,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val searchGeneration = AtomicInteger(0)
    private val cacheLock = Any()

    @Volatile
    private var activeSearchExecutor: ExecutorService? = null

    /** 新搜索前调用：作废旧搜索的分段回调并取消其在途请求。 */
    fun cancelActiveSearch() {
        searchGeneration.incrementAndGet()
        activeSearchExecutor?.shutdownNow()
        runCatching { cancelSearchRequests() }
    }

    /**
     * 在线搜技能（1.5.3 加速：分段出结果，不等最慢那仓）：
     * 关键词/精选缓存先经 [onPartial] 显示 → 精选源在线刷新再显示 →
     * GitHub 扩源（前 4 仓并行 inspect）回来追加为最终结果。
     * 整轮受 [searchTimeoutMs] 总时限约束；超时/限流保留已出结果并人话明示。
     * [repositoryInput] 为空搜精选仓库，否则解析为 owner/repo 或 GitHub URL 搜该仓库。
     */
    fun search(
        query: String = "",
        repositoryInput: String = "",
        onPartial: (SkillMarketSearchResult) -> Unit = {},
    ): SkillMarketSearchResult {
        val generation = searchGeneration.incrementAndGet()
        val deadline = nowMillis() + searchTimeoutMs
        val cacheKey = repositoryInput.trim().ifBlank { CURATED_CACHE_KEY }
        val queryCacheKey = if (repositoryInput.isBlank() && query.isNotBlank()) {
            QUERY_CACHE_PREFIX + query.trim().lowercase()
        } else {
            null
        }
        val installedIds = installedSkills()
            .filter { it.installed }
            .mapTo(mutableSetOf()) { SkillParser.normalizeSkillLookup(it.id) }
        fun refreshInstalled(entries: List<SkillMarketEntry>) = entries.map { entry ->
            val installed = SkillParser.normalizeSkillLookup(entry.name) in installedIds
            if (entry.installed == installed) entry else entry.copy(installed = installed)
        }
        val queryCached = queryCacheKey?.let { refreshInstalled(loadCache(it)) }.orEmpty()
        val cachedForQuery = queryCached.ifEmpty {
            filterEntries(refreshInstalled(loadCache(cacheKey)), query)
        }
        fun emitPartial(entries: List<SkillMarketEntry>, notice: String) {
            if (entries.isEmpty() || generation != searchGeneration.get()) return
            onPartial(
                SkillMarketSearchResult.Success(entries, notice = notice, complete = false),
            )
        }
        // 同词再搜秒出缓存，后台继续刷新；精选 tree 按 commit 的进程缓存
        // 在 PublicGitHubSkillSource 内先命中（commit 未变则不重拉 tree）。
        emitPartial(cachedForQuery, "已先显示缓存结果，正在后台刷新…")

        val executor = Executors.newFixedThreadPool(MAX_EXPAND_REPOSITORIES) { runnable ->
            Thread(runnable, "skill-market-search").apply { isDaemon = true }
        }
        activeSearchExecutor = executor
        try {
            val inspection = try {
                awaitWithTimeout(
                    executor.submit(
                        Callable {
                            if (repositoryInput.isBlank()) {
                                inspectCurated()
                            } else {
                                inspectRepository(
                                    GitHubSkillRepositoryParser.parse(repositoryInput),
                                )
                            }
                        },
                    ),
                    deadline - nowMillis(),
                )
            } catch (failure: TimeoutException) {
                return SkillMarketSearchResult.OfflineFallback(
                    entries = cachedForQuery,
                    message = if (cachedForQuery.isNotEmpty()) {
                        "搜索超时，已保留先显示的缓存结果；请稍后再试。"
                    } else {
                        "搜索超时，暂未拿到结果；请稍后再试，或在上方填仓库 owner/repo 直达。"
                    },
                )
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (generation != searchGeneration.get()) throw CancellationException()
                val rateLimited =
                    (failure as? GitHubSkillSourceException)?.code == "GITHUB_RATE_LIMITED"
                return SkillMarketSearchResult.OfflineFallback(
                    entries = cachedForQuery,
                    message = if (rateLimited && cachedForQuery.isNotEmpty()) {
                        "GitHub 接口限流，已显示缓存结果（可能不是最新）；稍后再试。"
                    } else {
                        offlineMessage(failure, cachedForQuery.isNotEmpty())
                    },
                )
            }
            if (generation != searchGeneration.get()) throw CancellationException()
            val entries = inspection.candidates.map { candidate ->
                SkillMarketEntry(
                    name = candidate.name,
                    path = candidate.path,
                    repository = inspection.repository,
                    ref = inspection.ref,
                    commitSha = inspection.commitSha,
                    installed = SkillParser.normalizeSkillLookup(candidate.name) in installedIds,
                )
            }
            saveCache(cacheKey, entries)
            val curated = filterEntries(entries, query)
            if (queryCacheKey == null) {
                return SkillMarketSearchResult.Success(curated)
            }
            // 精选先显示且不清空已显示的扩源缓存，扩源回来再追加合并。
            emitPartial(
                (queryCached + curated).distinctBy { "${it.repository}|${it.path}" },
                "已先显示精选/缓存结果，正在搜索 GitHub 更多技能…",
            )
            val (expanded, expandFailure, expandComplete) =
                expandViaGitHubSearch(query, installedIds, executor, deadline, generation)
            if (generation != searchGeneration.get()) throw CancellationException()
            val merged = if (expandFailure != null) {
                // 扩源超时/限流（含单仓跳过）：新命中与缓存/精选已出结果合并保留，不清空。
                (expanded + queryCached + curated).distinctBy { "${it.repository}|${it.path}" }
            } else {
                (expanded + curated).distinctBy { "${it.repository}|${it.path}" }
            }
            if (merged.isEmpty() && expandFailure != null) {
                return SkillMarketSearchResult.OfflineFallback(
                    entries = emptyList(),
                    message = expandFailure,
                )
            }
            // 只缓存完整一轮的结果，超时跳仓的不完整结果不写关键词缓存。
            if (expandComplete) saveCache(queryCacheKey, merged)
            return SkillMarketSearchResult.Success(merged, notice = expandFailure)
        } finally {
            executor.shutdownNow()
            if (activeSearchExecutor === executor) activeSearchExecutor = null
        }
    }

    private fun <T> awaitWithTimeout(future: Future<T>, timeoutMs: Long): T {
        if (timeoutMs <= 0) {
            future.cancel(true)
            throw TimeoutException()
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (failure: ExecutionException) {
            throw (failure.cause as? Exception) ?: failure
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException()
        }
    }

    /**
     * 装前预览：按搜索时锁定的 commit 下载归档，核对候选并扫描实际内容得出权限面。
     * 只读不安装；用户确认后把返回的预览传给 [install]。
     */
    fun preview(entry: SkillMarketEntry): SkillMarketPreview {
        val repository = pinnedRepository(entry)
        downloadArchive(repository).use { archive ->
            val candidate = when (val inspected = inspectArchive(archive.file)) {
                is SkillArchiveInspectionResult.Success ->
                    inspected.candidates.firstOrNull { it.relativePath == entry.path }
                        ?: throw IOException("归档中未找到所选技能路径：${entry.path}")
                is SkillArchiveInspectionResult.Failure ->
                    throw IOException(inspected.error.message)
            }
            val scan = scanArchiveSkill(archive.file, entry.path)
            val installed = installedSkills().any {
                it.installed && SkillParser.normalizeSkillLookup(it.id) ==
                    SkillParser.normalizeSkillLookup(candidate.id)
            }
            return SkillMarketPreview(
                entry = entry,
                skillId = candidate.id,
                description = candidate.description,
                permissions = scan.permissions,
                declaredTools = scan.declaredTools,
                compatibility = scan.compatibility,
                alreadyInstalled = installed,
            )
        }
    }

    /**
     * 确认后安装。必须传入 [preview] 的结果，确保装的是预览过的同一 commit；
     * 已装同 id 时返回安装器的 Conflict，[replaceExisting] 为真才替换用户技能。
     */
    fun install(preview: SkillMarketPreview, replaceExisting: Boolean = false): SkillInstallResult {
        val repository = pinnedRepository(preview.entry)
        downloadArchive(repository).use { archive ->
            return installArchive(
                archive.file,
                listOf(preview.entry.path),
                replaceExisting,
                if (replaceExisting) setOf(preview.skillId) else emptySet(),
            )
        }
    }

    /** 已装技能体检：文件完整性、frontmatter、兼容性、重复 id。只读，不自动修复。 */
    fun healthCheck(): List<SkillHealthReport> =
        evaluateHealth(installedSkills().filter { it.installed })

    /**
     * GitHub 扩源：搜仓库 → 只 inspect 前 4 仓（并行、限并发 4）→ 只收名称/路径
     * 命中关键词、或仓库名命中关键词的候选。单仓失败/超时跳过，不整批失败。
     * 返回 (命中, 人话提示, 是否完整跑完)；不完整结果不写关键词缓存。
     */
    private fun expandViaGitHubSearch(
        query: String,
        installedIds: Set<String>,
        executor: ExecutorService,
        deadline: Long,
        generation: Int,
    ): Triple<List<SkillMarketEntry>, String?, Boolean> {
        val repositories = try {
            awaitWithTimeout(
                executor.submit(Callable { searchGitHubRepositories(query) }),
                deadline - nowMillis(),
            ).take(MAX_EXPAND_REPOSITORIES)
        } catch (failure: TimeoutException) {
            return Triple(
                emptyList(),
                "GitHub 扩源搜索超时，已保留先显示的结果；稍后再试。",
                false,
            )
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            if (generation != searchGeneration.get()) throw CancellationException()
            val rateLimited =
                (failure as? GitHubSkillSourceException)?.code == "GITHUB_RATE_LIMITED"
            return Triple(
                emptyList(),
                if (rateLimited) {
                    "GitHub 接口限流，已显示缓存/精选结果；稍后再试，或在上方填仓库 owner/repo 直达。"
                } else {
                    "GitHub 技能搜索暂时不可用（未登录接口限流或网络问题），" +
                        "已保留先显示的结果；稍后再试，或在上方填仓库 owner/repo 直达。"
                },
                false,
            )
        }
        if (repositories.isEmpty()) return Triple(emptyList(), null, true)
        val normalized = query.trim().lowercase()
        val futures = repositories.map { repository ->
            executor.submit(Callable { inspectRepository(repository) })
        }
        var timedOut = false
        val found = mutableListOf<SkillMarketEntry>()
        for (future in futures) {
            val inspection = try {
                awaitWithTimeout(
                    future,
                    minOf(inspectTimeoutMs, deadline - nowMillis()),
                )
            } catch (failure: TimeoutException) {
                future.cancel(true)
                timedOut = true
                continue
            } catch (failure: CancellationException) {
                if (generation != searchGeneration.get()) throw failure
                continue
            } catch (failure: Exception) {
                continue // 单仓失败跳过，不整批失败
            }
            val repoMatches = inspection.repository.lowercase().contains(normalized)
            inspection.candidates
                .filter { candidate ->
                    repoMatches ||
                        candidate.name.lowercase().contains(normalized) ||
                        candidate.path.lowercase().contains(normalized)
                }
                .forEach { candidate ->
                    found += SkillMarketEntry(
                        name = candidate.name,
                        path = candidate.path,
                        repository = inspection.repository,
                        ref = inspection.ref,
                        commitSha = inspection.commitSha,
                        installed = SkillParser.normalizeSkillLookup(candidate.name) in
                            installedIds,
                    )
                }
        }
        // 技能名与关键词完全一致的排最前，便于一键装原版。
        val sorted = found.sortedByDescending {
            it.name.equals(query.trim(), ignoreCase = true)
        }
        return Triple(
            sorted,
            if (timedOut) {
                "部分 GitHub 仓库响应超时已跳过，已显示先到的结果；稍后再搜可补全。"
            } else {
                null
            },
            !timedOut,
        )
    }

    private fun pinnedRepository(entry: SkillMarketEntry): GitHubSkillRepository {
        val parsed = GitHubSkillRepositoryParser.parse(entry.repository)
        return parsed.copy(ref = entry.commitSha)
    }

    /** 缓存带时间戳落盘；关键词缓存只保留最近 [MAX_QUERY_CACHE_KEYS] 个词。 */
    private fun saveCache(key: String, entries: List<SkillMarketEntry>) {
        val file = cacheFile ?: return
        synchronized(cacheLock) {
            runCatching {
                val root = readCacheRoot(file)
                val array = JSONArray()
                entries.forEach { entry ->
                    array.put(
                        JSONObject()
                            .put("name", entry.name)
                            .put("path", entry.path)
                            .put("repository", entry.repository)
                            .put("ref", entry.ref)
                            .put("commitSha", entry.commitSha)
                            .put("installed", entry.installed),
                    )
                }
                root.put(
                    key,
                    JSONObject().put("savedAt", nowMillis()).put("entries", array),
                )
                val queryKeys = root.keys().asSequence()
                    .filter { it.startsWith(QUERY_CACHE_PREFIX) }
                    .sortedBy { root.optJSONObject(it)?.optLong("savedAt") ?: 0L }
                    .toList()
                queryKeys.dropLast(MAX_QUERY_CACHE_KEYS).forEach { root.remove(it) }
                file.parentFile?.mkdirs()
                file.writeText(root.toString())
            }
        }
    }

    private fun loadCache(key: String): List<SkillMarketEntry> {
        val file = cacheFile ?: return emptyList()
        return synchronized(cacheLock) {
            runCatching {
                val value = readCacheRoot(file).opt(key)
                // 兼容旧格式：root[key] 直接是 JSONArray（无时间戳）。
                val array = when (value) {
                    is JSONObject -> value.optJSONArray("entries")
                    is JSONArray -> value
                    else -> null
                } ?: return@runCatching emptyList()
                (0 until array.length()).mapNotNull { index ->
                    val item = array.optJSONObject(index) ?: return@mapNotNull null
                    SkillMarketEntry(
                        name = item.optString("name"),
                        path = item.optString("path"),
                        repository = item.optString("repository"),
                        ref = item.optString("ref"),
                        commitSha = item.optString("commitSha"),
                        installed = item.optBoolean("installed"),
                    ).takeIf { it.name.isNotBlank() && it.repository.isNotBlank() }
                }
            }.getOrDefault(emptyList())
        }
    }

    private fun readCacheRoot(file: File): JSONObject =
        if (file.isFile) {
            runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        } else {
            JSONObject()
        }

    companion object {
        private const val CURATED_CACHE_KEY = "__curated__"
        private const val MAX_EXPAND_REPOSITORIES = 4
        private const val QUERY_CACHE_PREFIX = "__query__:"
        private const val MAX_QUERY_CACHE_KEYS = 20

        /** 协调者接线入口：与 AgentSkillTools 相同的来源/安装器装配。 */
        fun create(context: Context): SkillMarketplaceService {
            val appContext = context.applicationContext
            val source = PublicGitHubSkillSource(
                cacheRoot = appContext.cacheDir,
                baseClient = AgentHttpClient.client,
                // 进程级共享：精选 tree 按 commit 缓存先命中，commit 未变不重拉 tree。
                sharedCache = PublicGitHubSkillSource.processCache,
            )
            val installer = SkillRuntime.createPackageInstaller(appContext)
            val indexService = SkillRuntime.createIndexService(appContext)
            return SkillMarketplaceService(
                inspectCurated = source::listCurated,
                inspectRepository = source::inspect,
                downloadArchive = source::downloadArchive,
                inspectArchive = { file -> installer.inspectRepositoryZip({ file.inputStream() }) },
                installArchive = { file, paths, replace, expectedIds ->
                    installer.installRepositoryZip(
                        openStream = { file.inputStream() },
                        selectedPaths = paths,
                        replaceUserSkills = replace,
                        expectedReplacementIds = expectedIds,
                    )
                },
                installedSkills = { indexService.listSkillsForManagement() },
                cacheFile = File(appContext.cacheDir, "skill-market-cache.json"),
                searchGitHubRepositories = source::searchRepositories,
                cancelSearchRequests = source::cancelSearchCalls,
            )
        }

        internal fun filterEntries(
            entries: List<SkillMarketEntry>,
            query: String,
        ): List<SkillMarketEntry> {
            val normalized = query.trim().lowercase()
            if (normalized.isBlank()) return entries
            return entries.filter {
                it.name.lowercase().contains(normalized) ||
                    it.path.lowercase().contains(normalized)
            }
        }

        internal fun offlineMessage(failure: Exception, hasCache: Boolean): String {
            val reason = (failure as? GitHubSkillSourceException)?.let {
                "来源返回 ${it.code}"
            } ?: "网络不可达"
            return if (hasCache) {
                "技能来源暂时不可达（$reason），以下为上次成功获取的缓存列表，可能不是最新；已安装技能不受影响。"
            } else {
                "技能来源暂时不可达（$reason），且没有可用缓存；请检查网络后重试。已安装技能不受影响，也可通过本地 ZIP 导入。"
            }
        }

        internal data class ArchiveSkillScan(
            val permissions: List<SkillMarketPermission>,
            val declaredTools: String,
            val compatibility: String,
        )

        /**
         * 只列归档条目名并读取目标 SKILL.md（限长），不解压落盘；
         * 兼容 GitHub codeload 的单顶层目录 envelope。
         */
        internal fun scanArchiveSkill(archive: File, skillPath: String): ArchiveSkillScan {
            val normalizedPath = skillPath.trim().trim('/')
            ZipFile(archive).use { zip ->
                val entries = zip.entries().toList()
                require(entries.size <= MAX_SCAN_ENTRIES) { "归档条目过多，无法预览" }
                val skillMdSuffix = if (normalizedPath.isBlank() || normalizedPath == ".") {
                    "SKILL.md"
                } else {
                    "$normalizedPath/SKILL.md"
                }
                val skillMd = entries.firstOrNull { entry ->
                    val name = entry.name.trim('/')
                    name == skillMdSuffix || name.endsWith("/$skillMdSuffix")
                } ?: throw IOException("归档中未找到 $skillMdSuffix")
                val skillRoot = skillMd.name.trim('/').removeSuffix("SKILL.md")
                val permissions = mutableSetOf<SkillMarketPermission>()
                for (entry in entries) {
                    val name = entry.name.trim('/')
                    if (!name.startsWith(skillRoot)) continue
                    val relative = name.removePrefix(skillRoot)
                    when {
                        relative.startsWith("scripts/") -> permissions += SkillMarketPermission.SCRIPTS
                        relative.startsWith("references/") -> permissions += SkillMarketPermission.REFERENCES
                        relative.startsWith("assets/") -> permissions += SkillMarketPermission.ASSETS
                    }
                }
                val text = zip.getInputStream(skillMd).use { input ->
                    input.readNBytes(MAX_SKILL_MD_BYTES).toString(Charsets.UTF_8)
                }
                val frontmatter = if (text.startsWith("---")) {
                    val end = text.indexOf("\n---", startIndex = 3)
                    if (end > 0) {
                        SkillParser.parseSimpleFrontmatter(text.substring(3, end).trim('\n', '\r'))
                    } else {
                        emptyMap()
                    }
                } else {
                    emptyMap()
                }
                val declaredTools = frontmatter["allowed-tools"].orEmpty().trim()
                if (declaredTools.isNotBlank()) permissions += SkillMarketPermission.DECLARED_TOOLS
                return ArchiveSkillScan(
                    permissions = SkillMarketPermission.entries.filter { it in permissions },
                    declaredTools = declaredTools,
                    compatibility = frontmatter["compatibility"].orEmpty().trim(),
                )
            }
        }

        internal fun evaluateHealth(entries: List<SkillIndexEntry>): List<SkillHealthReport> {
            val duplicateIds = entries.groupingBy { it.id }.eachCount()
                .filterValues { it > 1 }.keys
            return entries.map { entry ->
                val issues = mutableListOf<String>()
                var status = SkillHealthStatus.OK
                fun error(message: String) {
                    issues += message
                    status = SkillHealthStatus.ERROR
                }
                fun warning(message: String) {
                    issues += message
                    if (status == SkillHealthStatus.OK) status = SkillHealthStatus.WARNING
                }
                val skillFile = File(entry.skillFilePath)
                if (!skillFile.isFile) {
                    error("SKILL.md 不存在，技能无法加载")
                } else {
                    val parsed = SkillParser.parseSkillFile(skillFile)
                    if (parsed == null || parsed.frontmatter["name"].isNullOrBlank()) {
                        warning("SKILL.md frontmatter 缺少 name")
                    }
                    if (entry.description.isBlank()) warning("缺少技能描述，Agent 难以判断何时使用")
                    if (parsed != null && parsed.body.isBlank()) warning("SKILL.md 正文为空")
                }
                if (entry.hasScripts && !File(entry.rootPath, "scripts").isDirectory) {
                    error("索引记录有 scripts/ 但目录不存在")
                }
                if (entry.id in duplicateIds) error("存在重复的技能 id：${entry.id}")
                val compatibility = SkillCompatibilityChecker.evaluate(entry)
                if (!compatibility.available) {
                    warning(compatibility.reason ?: "当前设备不兼容")
                }
                if (!entry.enabled) warning("技能已停用")
                SkillHealthReport(
                    skillId = entry.id,
                    name = entry.name,
                    status = status,
                    issues = issues,
                )
            }
        }

        private const val MAX_SCAN_ENTRIES = 4_096
        private const val MAX_SKILL_MD_BYTES = 512 * 1024
    }
}
