package io.github.mangi.eta.agent.appknowledge

import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
* 应用知识库（纯 JVM 逻辑，无 Android 依赖，可单测）。
*
* 借鉴 Mika 的「应用知识 + 一句话直达」思路独立实现，不复制其代码：
* 内置知识以 assets/app_knowledge/ 下的 txt 纯文本随包发布，运行时按目标匹配后
* 只注入相关应用；直达优先深链、失败按节点文本路径复跑兜底；成功路径写入
* 用户知识文件（filesDir/app_knowledge/<id>.txt）并覆盖内置同 id 条目。
*
* 纯文本格式（每行 key: value，# 为注释，route 块以 route: 起始）：
* ```
* id: douyin
* name: 抖音
* package: com.ss.android.ugc.aweme
* aliases: 抖音短视频, douyin
* keywords: 刷视频, 博主, 主页
* notes: 一句话说明
* route: profile
* title: 博主主页
* keywords: 博主, 主页, 作者
* deeplink: snssdk1128://user/profile/{uid}
* path: 搜索 > 输入:{query} > {query}
* verify: 关注, 粉丝
* ```
* path 步骤以 `>` 分隔：普通文本=按节点文本点击；`输入:<文本>`=输入并提交；
* `等待:<文本>`=等待文本出现。{占位符} 由调用参数填充。
*/
internal data class AppRoute(
val id: String,
val title: String,
val keywords: List<String> = emptyList(),
val deeplinkTemplate: String? = null,
val pathSteps: List<String> = emptyList(),
val verifyTexts: List<String> = emptyList(),
/** 成功复跑/直达后记录的次数（用户知识文件里累加，内置为 0）。 */
val successCount: Int = 0,
val lastSuccessNote: String = "",
)

internal data class AppKnowledgeEntry(
val id: String,
val name: String,
val packageName: String,
val aliases: List<String> = emptyList(),
val keywords: List<String> = emptyList(),
val notes: String = "",
val routes: List<AppRoute> = emptyList(),
/** builtin / user，用户条目覆盖内置同 id。 */
val source: String = SOURCE_BUILTIN,
) {
companion object {
const val SOURCE_BUILTIN = "builtin"
const val SOURCE_USER = "user"
}
}

internal object AppKnowledgeParser {
fun parse(text: String, source: String = AppKnowledgeEntry.SOURCE_BUILTIN): AppKnowledgeEntry? {
var id = ""
var name = ""
var packageName = ""
var aliases = emptyList<String>()
var keywords = emptyList<String>()
var notes = ""
val routes = mutableListOf<AppRoute>()
var route: MutableMap<String, String>? = null

fun flushRoute() {
val current = route?: return
val routeId = current["route"].orEmpty().trim()
if (routeId.isNotBlank()) {
routes += AppRoute(
id = routeId,
title = current["title"].orEmpty().ifBlank { routeId},
keywords = splitList(current["keywords"]),
deeplinkTemplate = current["deeplink"]?.trim()?.takeIf { it.isNotBlank()},
pathSteps = current["path"].orEmpty()
.split('>')
.map { it.trim()}
.filter { it.isNotBlank()},
verifyTexts = splitList(current["verify"]),
successCount = current["success_count"]?.trim()?.toIntOrNull()?.coerceAtLeast(0)?: 0,
lastSuccessNote = current["last_success"].orEmpty().trim(),
)
}
route = null
}

text.lineSequence().forEach { rawLine ->
val line = rawLine.trim()
if (line.isBlank() || line.startsWith("#")) return@forEach
val separator = line.indexOf(':')
if (separator <= 0) return@forEach
val key = line.substring(0, separator).trim().lowercase(Locale.ROOT)
val value = line.substring(separator + 1).trim()
if (key == "route") {
flushRoute()
route = mutableMapOf("route" to value)
return@forEach
}
val currentRoute = route
if (currentRoute!= null && key in ROUTE_KEYS) {
currentRoute[key] = value
return@forEach
}
when (key) {
"id" -> id = value
"name" -> name = value
"package" -> packageName = value
"aliases" -> aliases = splitList(value)
"keywords" -> keywords = splitList(value)
"notes" -> notes = value
}
}
flushRoute()
if (id.isBlank() || packageName.isBlank()) return null
return AppKnowledgeEntry(
id = id,
name = name.ifBlank { id},
packageName = packageName,
aliases = aliases,
keywords = keywords,
notes = notes,
routes = routes,
source = source,
)
}

/** 序列化回纯文本（用户知识落盘用），与 [parse] 往返一致。 */
fun serialize(entry: AppKnowledgeEntry): String = buildString {
appendLine("# Next 应用知识（用户记录，覆盖内置同 id；可手动编辑，格式见内置文件头注释）")
appendLine("id: ${singleLine(entry.id)}")
appendLine("name: ${singleLine(entry.name)}")
appendLine("package: ${singleLine(entry.packageName)}")
if (entry.aliases.isNotEmpty()) appendLine("aliases: ${entry.aliases.joinToString(", ") { singleLine(it).replace(",", "、") }}")
if (entry.keywords.isNotEmpty()) appendLine("keywords: ${entry.keywords.joinToString(", ") { singleLine(it).replace(",", "、") }}")
if (entry.notes.isNotBlank()) appendLine("notes: ${singleLine(entry.notes)}")
entry.routes.forEach { route ->
appendLine()
appendLine("route: ${singleLine(route.id)}")
appendLine("title: ${singleLine(route.title)}")
if (route.keywords.isNotEmpty()) {
appendLine("keywords: ${route.keywords.joinToString(", ") { singleLine(it).replace(",", "、") }}")
}
route.deeplinkTemplate?.let { appendLine("deeplink: ${singleLine(it)}")}
if (route.pathSteps.isNotEmpty()) {
appendLine("path: ${route.pathSteps.joinToString(" > ") { singleLine(it).replace(">", "＞") }}")
}
if (route.verifyTexts.isNotEmpty()) {
appendLine("verify: ${route.verifyTexts.joinToString(", ") { singleLine(it).replace(",", "、") }}")
}
if (route.successCount > 0) appendLine("success_count: ${route.successCount}")
if (route.lastSuccessNote.isNotBlank()) {
appendLine("last_success: ${singleLine(route.lastSuccessNote)}")
}
}
}

/** 落盘前压成单行：模型记录的备注/步骤带换行会破坏纯文本格式，导致下次解析丢路由。 */
private fun singleLine(value: String): String =
value.replace(Regex("[\\r\\n]+") , " ").trim()

private val ROUTE_KEYS = setOf(
"title", "keywords", "deeplink", "path", "verify", "success_count", "last_success",
)

private fun splitList(raw: String?): List<String> =
raw.orEmpty().split(',', '，', ';', '；')
.map { it.trim()}
.filter { it.isNotBlank()}
}

internal object AppKnowledgeMatcher {
data class Match(val entry: AppKnowledgeEntry, val score: Int, val route: AppRoute?)

/** 用户条目按 id 覆盖内置；用户新增的未知应用也保留。 */
fun merge(
builtin: List<AppKnowledgeEntry>,
user: List<AppKnowledgeEntry>,
): List<AppKnowledgeEntry> {
val byId = linkedMapOf<String, AppKnowledgeEntry>()
builtin.forEach { byId[it.id] = it}
user.forEach { byId[it.id] = it}
return byId.values.toList()
}

/**
* 按一句话目标匹配应用：应用名/别名/包名命中权重最高，其次路由标题与关键词。
* 只返回 score>0 的条目，按分数降序；无命中返回空（调用方走通用 search_apps）。
*/
fun match(entries: List<AppKnowledgeEntry>, goal: String, limit: Int = 3): List<Match> {
val normalizedGoal = goal.trim().lowercase(Locale.ROOT)
if (normalizedGoal.isBlank()) return emptyList()
return entries.mapNotNull { entry ->
var score = 0
if (normalizedGoal.contains(entry.name.lowercase(Locale.ROOT))) score += 100
if (entry.aliases.any { normalizedGoal.contains(it.lowercase(Locale.ROOT))}) score += 90
if (normalizedGoal.contains(entry.packageName.lowercase(Locale.ROOT))) score += 100
if (normalizedGoal.contains(entry.id.lowercase(Locale.ROOT))) score += 60
score += entry.keywords.count { normalizedGoal.contains(it.lowercase(Locale.ROOT))} * 10
val bestRoute = entry.routes
.map { route -> route to routeScore(route, normalizedGoal)}
.filter { it.second > 0}
.maxByOrNull { it.second}
if (bestRoute!= null) score += bestRoute.second
if (score <= 0) null else Match(entry, score, bestRoute?.first)
}.sortedByDescending { it.score}.take(limit.coerceIn(1, 10))
}

/** 在已确定应用内按目标/routeId 选路由：显式 id 优先，其次关键词得分，最后首个可用路由。 */
fun selectRoute(entry: AppKnowledgeEntry, goal: String, routeId: String? = null): AppRoute? {
if (!routeId.isNullOrBlank()) {
entry.routes.firstOrNull { it.id.equals(routeId.trim(), ignoreCase = true)}
?.let { return it}
}
val normalizedGoal = goal.trim().lowercase(Locale.ROOT)
return entry.routes
.map { route -> route to routeScore(route, normalizedGoal)}
.filter { it.second > 0}
.maxByOrNull { it.second}
?.first
?: entry.routes.firstOrNull()
}

private fun routeScore(route: AppRoute, normalizedGoal: String): Int {
var score = 0
if (normalizedGoal.contains(route.title.lowercase(Locale.ROOT))) score += 40
if (normalizedGoal.contains(route.id.lowercase(Locale.ROOT))) score += 30
score += route.keywords.count { normalizedGoal.contains(it.lowercase(Locale.ROOT))} * 15
// 已验证成功的路径优先复跑，少走弯路。
if (route.successCount > 0) score += 5
return score
}
}

internal object AppKnowledgeDirect {
    /** 视频页/信息流也有的弱特征，单独命中不能证明到达目标页。 */
    private val WEAK_VERIFY_TEXTS = setOf("关注", "推荐", "消息", "通知", "首页", "综合", "视频", "用户")
private val PLACEHOLDER = Regex("\\{([A-Za-z0-9_]+)}")

fun placeholders(template: String): List<String> =
PLACEHOLDER.findAll(template).map { it.groupValues[1]}.distinct().toList()

/**
* 渲染深链模板：占位符全部有值才返回 URI（值做 URL 编码，空格转 %20）；
* 缺参返回 null，调用方降级为打开应用后按路径复跑，绝不编造参数。
*/
fun renderDeeplink(template: String, params: Map<String, String>): String? {
val missing = placeholders(template).any { params[it].isNullOrBlank()}
if (missing) return null
return PLACEHOLDER.replace(template) { match ->
URLEncoder.encode(params.getValue(match.groupValues[1]).trim(), StandardCharsets.UTF_8.name())
.replace("+", "%20")
}
}

/** 路径步骤占位符填充（节点文本不做 URL 编码）；缺参的步骤原样返回并由调用方跳过/报错。 */
fun renderStep(step: String, params: Map<String, String>): String =
PLACEHOLDER.replace(step) { match ->
params[match.groupValues[1]]?.trim()?.takeIf { it.isNotBlank()}?: match.value
}

fun stepHasUnfilledPlaceholder(step: String): Boolean = PLACEHOLDER.containsMatchIn(step)

/**
* 把一次成功（深链直达或路径复跑）合并进条目：同 route 累加 success_count 并
* 更新实际用过的深链/路径；新 route 追加。返回 source=user 的新条目供落盘覆盖内置。
*/
fun recordSuccess(
entry: AppKnowledgeEntry,
routeId: String,
title: String,
deeplinkTemplate: String?,
pathSteps: List<String>,
note: String,
): AppKnowledgeEntry {
val existing = entry.routes.firstOrNull { it.id == routeId}
val updated = if (existing == null) {
AppRoute(
id = routeId,
title = title.ifBlank { routeId},
deeplinkTemplate = deeplinkTemplate,
pathSteps = pathSteps,
successCount = 1,
lastSuccessNote = note,
)
} else {
existing.copy(
title = title.ifBlank { existing.title},
deeplinkTemplate = deeplinkTemplate?: existing.deeplinkTemplate,
pathSteps = pathSteps.ifEmpty { existing.pathSteps},
successCount = existing.successCount + 1,
lastSuccessNote = note.ifBlank { existing.lastSuccessNote},
)
}
val routes = if (existing == null) {
entry.routes + updated
} else {
entry.routes.map { if (it.id == routeId) updated else it}
}
return entry.copy(routes = routes, source = AppKnowledgeEntry.SOURCE_USER)
}


    /** 直达路由计划：深链参数齐全才走深链；只有名字（query）时明确走搜索路径复跑。 */
    enum class PlanKind { DEEPLINK, PATH_SEARCH, PATH, MISSING_PARAMS, NO_ROUTE }

    data class Plan(
        val kind: PlanKind,
        val deeplink: String? = null,
        val missingParams: List<String> = emptyList(),
        val reason: String = "",
    )

    fun plan(route: AppRoute, params: Map<String, String>): Plan {
        val deeplink = route.deeplinkTemplate?.let { renderDeeplink(it, params) }
        if (deeplink != null) {
            return Plan(PlanKind.DEEPLINK, deeplink = deeplink, reason = "深链参数齐全，走深链直达")
        }
        val deeplinkMissing = route.deeplinkTemplate?.let { template ->
            placeholders(template).filter { params[it].isNullOrBlank() }
        }.orEmpty()
        if (route.pathSteps.isNotEmpty()) {
            val pathMissing = route.pathSteps
                .flatMap { placeholders(it) }
                .distinct()
                .filter { params[it].isNullOrBlank() }
            if (pathMissing.isEmpty()) {
                val isSearch = route.pathSteps.any {
                    it.startsWith("输入:") || it.startsWith("输入：")
                }
                val reason = when {
                    deeplinkMissing.isNotEmpty() && isSearch ->
                        "深链需要 ${deeplinkMissing.joinToString("、")}，当前只有名字/搜索词，" +
                            "改在虚拟屏打开应用后按搜索路径复跑（搜索、输入、点结果）"
                    deeplinkMissing.isNotEmpty() ->
                        "深链需要 ${deeplinkMissing.joinToString("、")}，改在虚拟屏打开应用后按记录路径复跑"
                    isSearch -> "在虚拟屏打开应用后按搜索路径复跑（搜索、输入、点结果）"
                    else -> "在虚拟屏打开应用后按记录路径复跑"
                }
                return Plan(
                    if (isSearch) PlanKind.PATH_SEARCH else PlanKind.PATH,
                    reason = reason,
                )
            }
            return Plan(
                PlanKind.MISSING_PARAMS,
                missingParams = pathMissing,
                reason = "缺少参数 ${pathMissing.joinToString("、")}" +
                    "（对象名字/搜索词），无法复跑搜索路径；请补 params.query 后重试",
            )
        }
        if (route.deeplinkTemplate != null) {
            return Plan(
                PlanKind.MISSING_PARAMS,
                missingParams = deeplinkMissing,
                reason = "深链缺少参数 ${deeplinkMissing.joinToString("、")} 且无记录路径可复跑",
            )
        }
        return Plan(PlanKind.NO_ROUTE, reason = "该路由既无深链也无记录路径")
    }

    /**
     * 参数归一：别名键收敛到 query/uid；uid/id 若填的是中文名字（模型常把博主名塞进 uid），
     * 移到 query 走搜索路径，绝不拿名字拼深链（抖音 profile 深链必须纯数字 uid）。
     */
    fun normalizeParams(raw: Map<String, String>): Map<String, String> {
        val params = linkedMapOf<String, String>()
        raw.forEach { (key, value) ->
            val cleanKey = key.trim().lowercase(Locale.ROOT)
            val cleanValue = value.trim()
            if (cleanKey.isNotBlank() && cleanValue.isNotBlank()) params[cleanKey] = cleanValue
        }
        listOf("keyword", "name", "author", "blogger", "nickname", "title", "博主", "名字", "名称")
            .forEach { alias -> params[alias]?.let { params.putIfAbsent("query", it) } }
        listOf("user_id", "author_id", "userid").forEach { alias ->
            params[alias]?.let { params.putIfAbsent("uid", it) }
        }
        listOf("uid", "id").forEach { key ->
            val value = params[key] ?: return@forEach
            val looksLikeName = value.any { it.code > 127 } || value.contains(' ')
            if (looksLikeName) {
                params.putIfAbsent("query", value)
                params.remove(key)
            }
        }
        return params
    }

    /**
     * goal 里没带 params.query 时从原话提取对象名，如
     * 「打开抖音人民日报博主主页」→「人民日报」。只在路由确实需要 {query} 时提取；
     * 提取不到返回 null，调用方报缺参人话，不拿整句 goal 硬搜。
     */
    fun extractQuery(entry: AppKnowledgeEntry, route: AppRoute, goal: String): String? {
        val needsQuery = route.pathSteps.any { "query" in placeholders(it) } ||
            (route.deeplinkTemplate?.let { "query" in placeholders(it) } == true)
        if (!needsQuery) return null
        Regex("[「『\"']([^「『\"']{1,40})[」』\"']").find(goal)?.groupValues?.getOrNull(1)
            ?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        var rest = goal.trim()
        val removals = (
            listOf(entry.name, entry.id, entry.packageName, route.title) +
                entry.aliases + route.keywords +
                listOf(
                    "帮我打开", "请打开", "打开一下", "打开", "进入", "跳转到", "跳转",
                    "去看", "查看", "看看", "搜索", "搜一下", "搜", "查找", "找一下", "找",
                    "帮我", "麻烦", "请", "一下", "的", "去", "到", "看",
                )
            ).filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }
        removals.forEach { rest = rest.replace(it, "") }
        rest = rest.replace(Regex("[，。！？、；：,.!?;:\\s「」『』\"\"''《》()（）【】\\[\\]<>-]"), "")
        return rest.takeIf { it.length in 1..30 }
    }

    /** 目标页验证：verify 文本至少命中 min(2, 总数) 个，且带 query 时页面须出现该名字。 */
    fun verifyHits(verifyTexts: List<String>, observedTexts: List<String>): List<String> =
        verifyTexts.filter { verify -> observedTexts.any { it.contains(verify) } }

    fun isVerified(
        route: AppRoute,
        params: Map<String, String>,
        observedTexts: List<String>,
    ): Boolean {
        if (route.verifyTexts.isEmpty()) return true
        val hits = verifyHits(route.verifyTexts, observedTexts)
        if (hits.size < minOf(2, route.verifyTexts.size)) return false
        // 1.6.2：弱特征（关注/推荐等视频页也有）单独命中不算到目标页，
        // verify 含强特征（粉丝/获赞）时必须命中至少一个强特征。
        val strong = route.verifyTexts.filter { it !in WEAK_VERIFY_TEXTS }
        if (strong.isNotEmpty() && hits.none { it in strong }) return false
        val query = params["query"]?.trim().orEmpty()
        return query.isBlank() || observedTexts.any { it.contains(query) }
    }

    data class Candidate(val index: Int, val label: String, val centerX: Int, val centerY: Int)

    /**
     * 节点文本歧义时挑一个：优先标签与步骤完全一致者；搜索入口取靠上靠右的图标，
     * 其余（如用户卡片）取靠上者。挑不到返回 null，调用方停在原地交模型接手。
     */
    fun pickCandidate(step: String, candidates: List<Candidate>): Candidate? {
        if (candidates.isEmpty()) return null
        // 1.6.2：优先带「粉丝」的用户卡，避免点综合页同名视频作者行进视频页。
        val userCard = candidates.filter {
            it.label.contains(step.trim()) && it.label.contains("粉丝")
        }
        val exact = candidates.filter { it.label.trim() == step.trim() }
        val pool = userCard.ifEmpty { exact }
            .ifEmpty { candidates.filter { it.label.contains(step.trim()) } }
            .ifEmpty { candidates }
        return if (step.trim() == "搜索") {
            pool.sortedWith(compareBy<Candidate> { it.centerY }.thenByDescending { it.centerX })
                .firstOrNull()
        } else {
            pool.sortedWith(compareBy<Candidate> { it.centerY }.thenBy { it.centerX })
                .firstOrNull()
        }
    }

    /** 异常转人话：不外露混淆代号（如 ph0），只给类别与可行动信息。 */
    fun humanReason(throwable: Throwable): String {
        val message = throwable.message?.trim().orEmpty()
        val readable = message.takeIf { it.length >= 4 && it.any { ch -> ch.code > 127 } }
            ?.take(100)
        return when (throwable) {
            is InterruptedException -> "等待被打断（插话/接管/停止）"
            // 类/方法链接失败不是设备/组件版本不兼容；直达通道不可用时改走手动路径。
            is LinkageError -> "直达通道暂时不可用"
            is SecurityException -> "没有写入权限" + (readable?.let { "（$it）" } ?: "")
            is IOException -> "存储读写失败" + (readable?.let { "（$it）" } ?: "，请稍后重试")
            is IllegalArgumentException -> readable ?: "参数不合法"
            is IllegalStateException -> readable ?: "当前状态不允许此操作，请先观察虚拟屏当前页后重试"
            else -> readable ?: "内部异常，请先观察虚拟屏当前页后重试"
        }
    }

/** 运行时提示词注入：只给相关应用的紧凑知识，引导先 app_direct、失败再节点操作。 */
fun promptContext(matches: List<AppKnowledgeMatcher.Match>): String {
if (matches.isEmpty()) return ""
return buildString {
appendLine("本轮目标可能涉及以下应用（内置知识，用户成功路径已覆盖优先）：")
matches.forEach { match ->
val entry = match.entry
appendLine("- ${entry.name}（${entry.packageName}，source=${entry.source}）${entry.notes}")
entry.routes.forEach { route ->
val deeplink = route.deeplinkTemplate?.let { "深链模板 $it"}?: "无深链"
val path = route.pathSteps.takeIf { it.isNotEmpty()}
?.joinToString(" > ")?.let { "路径 $it"}?: "无记录路径"
val verified = if (route.successCount > 0) "，已成功 ${route.successCount} 次" else ""
appendLine(" · route=${route.id} ${route.title}：$deeplink；$path$verified")
}
}
append(
"一句话直达目标页面优先调用 app_direct（goal 原话 + 已知参数如 query/uid/id），" +
"它在虚拟屏内深链优先、路径复跑兜底，不切主屏；需要先看知识细节用 app_knowledge 查询。" +
"深链模板是候选，失败会自动降级打开应用按路径走，不要编造模板外 URI。" +
"手动用节点动作走通一条新路径后，调用 app_knowledge_record 记录成功路径，下次直接复跑。",
)
}.trim()
}
}

/**
 * 用户知识文件写入（纯 JVM，可单测）：建目录、临时文件、改名覆盖、读回校验。
 * 任一步失败返回人话原因，调用方可换备用目录再试，绝不静默吞掉。
 */
internal object AppKnowledgeFileWriter {
    data class Outcome(val file: File?, val reason: String = "")

    fun write(dir: File, fileName: String, content: String, expectedId: String): Outcome {
        var temp: File? = null
        return try {
            if (dir.exists() && !dir.isDirectory) {
                return Outcome(null, "知识目录路径被同名文件占用（${dir.name}）")
            }
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                return Outcome(null, "无法创建知识目录（${dir.name}）")
            }
            val target = File(dir, fileName)
            val tempFile = File(dir, "$fileName.tmp-${System.nanoTime()}")
            temp = tempFile
            tempFile.writeText(content, Charsets.UTF_8)
            if (!tempFile.renameTo(target)) {
                // 改名覆盖失败（目标被占用等）：删旧目标再改名，仍失败则直写目标。
                if (target.exists()) target.delete()
                if (!tempFile.renameTo(target)) {
                    target.writeText(content, Charsets.UTF_8)
                    tempFile.delete()
                }
            }
            val reparsed = AppKnowledgeParser.parse(
                target.readText(Charsets.UTF_8),
                AppKnowledgeEntry.SOURCE_USER,
            )
            if (reparsed == null || (expectedId.isNotBlank() && reparsed.id != expectedId)) {
                Outcome(null, "知识文件写入后读回校验失败")
            } else {
                Outcome(target)
            }
        } catch (throwable: Throwable) {
            Outcome(null, AppKnowledgeDirect.humanReason(throwable))
        } finally {
            runCatching { temp?.delete() }
        }
    }
}

