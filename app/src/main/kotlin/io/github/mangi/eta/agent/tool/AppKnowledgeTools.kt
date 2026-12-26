package io.github.mangi.eta.agent.tool

import android.content.Context
import io.github.mangi.eta.agent.appknowledge.AppKnowledgeDirect
import io.github.mangi.eta.agent.appknowledge.AppKnowledgeEntry
import io.github.mangi.eta.agent.appknowledge.AppKnowledgeMatcher
import io.github.mangi.eta.agent.appknowledge.AppKnowledgeStore
import io.github.mangi.eta.agent.appknowledge.AppRoute
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import org.json.JSONArray
import org.json.JSONObject

/**
 * app_direct 实际用到的设备操作面（虚拟屏启动/深链/节点观察与动作）。
 * 生产实现由 AgentLocalTools 适配 AppLaunchTools+GuiInteractionTools；
 * 抽接口是为了单测能用假设备真跑 direct/record 全链路（E-001/E-006：
 * 1.3.4 只测纯逻辑、执行层从未被测，真机才暴露裸 TOOL_ERROR）。
 */
internal interface AppDirectDevice {
    fun launchApp(args: JSONObject): String
    fun openUri(args: JSONObject): String
    fun observeScreen(args: JSONObject, generation: Long?): AgentModelClient.ToolResult
    fun afterAction(raw: String): AgentModelClient.ToolResult
    fun tapElement(args: JSONObject): String
    fun tap(args: JSONObject): String
    fun longPress(args: JSONObject): String
    fun typeText(args: JSONObject): String
    fun setClipboard(args: JSONObject): String
    /** 输入完恢复原剪贴板（1.7.6）；假设备默认无操作。 */
    fun restoreClipboard(): String = JSONObject().put("ok", true).toString()
    fun pressKey(args: JSONObject): String
    fun waitForText(args: JSONObject): String
    /** app_inspect view_tree（1.6.3 接入选卡）：读目标应用节点树与 bounds，失败返回 ok=false JSON。 */
    fun inspectViewTree(args: JSONObject): String
}

/**
 * 应用知识库 + 应用直达工具执行器（块2）。
 *
 * app_knowledge：按目标匹配并返回相关应用知识（包名/深链模板/节点路径）。
 * app_direct：一句话直达——虚拟屏内深链优先（open_uri display=virtual），
 * 深链缺参/无人处理/未确认时降级为虚拟屏打开应用并按记录的节点文本路径复跑；
 * 全程不切主屏（路由策略与 launch_app/open_uri 同源，强制虚拟屏时失败阻断不回退）。
 * 成功（深链确认或路径走完）自动记录到用户知识文件覆盖内置。
 * app_knowledge_record：模型手动走通新路径后记录成功路径，下次直接复跑。
 */
internal class AppKnowledgeTools(
    private val context: Context,
    private val device: AppDirectDevice,
    private val guiGeneration: () -> Long?,
    private val clearObservation: () -> Unit,
    /**
     * 名字→uid/sec_uid 联网解析（生产注入 iesdouyin 接口尝试，见
     * [resolveDouyinUidViaIesdouyin]）；null=未启用联网解析，诊断如实写明
     * 后回退搜索深链/点击链。单测注入假解析器，不真联网。
     */
    private val uidResolver: ((String, MutableList<String>) -> DouyinUidResolution?)? = null,
) {
    /**
     * 本轮直达的共享诊断列表（1.6.9 修）：深链诊断此前是 directInternal
     * 局部变量，深链/启动抛异常进 catch 后整表丢失，真机报告一条深链
     * 诊断都没有；多条 directResult/partialResult 返回路径也不带
     * diagnostics。现在全轮共用同一列表，catch/手动回退/每条返回都带
     * step_diagnostics。activeStage 记当前环节，direct_error_reason 写
     * 具体失败环节而非笼统「暂时不可用」。
     */
    private var activeDiagnostics: MutableList<String>? = null
    private var activeStage: String = "直达准备"
    private var activeDeeplinkFailures: MutableList<String> = mutableListOf()

    private fun specificDirectError(cause: Throwable): String =
        "失败环节[$activeStage]：${safeHumanReason(cause)}" +
            if (activeDeeplinkFailures.isNotEmpty()) {
                "；深链失败项：${activeDeeplinkFailures.joinToString("；")}"
            } else {
                ""
            }

    // 三个工具统一兜底：除用户取消外任何异常都转人话回执（带 tool/method），
    // 绝不逃逸到通用工具层变成裸 TOOL_ERROR（E-006 复发根因：
    // record/knowledge 原先无兜底，direct 重抛 InterruptedException）。
    fun knowledge(args: JSONObject): String = try {
        knowledgeInternal(args)
    } catch (throwable: Throwable) {
        if (throwable is AgentRunCancelledException) throw throwable
        errorResult(
            tool = "app_knowledge",
            method = "query",
            code = "APP_KNOWLEDGE_FAILED",
            message = "查询应用知识失败（${safeHumanReason(throwable)}）；" +
                "可改用 search_apps 查包名后 launch_app 虚拟屏打开",
        )
    }

    private fun knowledgeInternal(args: JSONObject): String {
        val goal = args.optString("goal").ifBlank { args.optString("query") }.trim()
        val app = args.optString("app").trim()
        val matches = when {
            app.isNotBlank() -> AppKnowledgeStore.find(context, app)
                ?.let { listOf(AppKnowledgeMatcher.Match(it, 100, AppKnowledgeMatcher.selectRoute(it, goal))) }
                .orEmpty()
            goal.isNotBlank() -> AppKnowledgeStore.match(context, goal, limit = 3)
            else -> AppKnowledgeStore.entries(context).map {
                AppKnowledgeMatcher.Match(it, 0, null)
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("tool", "app_knowledge")
            .put("method", "query")
            .put("count", matches.size)
            .put("apps", JSONArray().also { array -> matches.forEach { array.put(it.entry.toJson()) } })
            .apply {
                if (matches.isEmpty()) {
                    put(
                        "note",
                        "知识库未匹配到应用；用 search_apps 查包名后 launch_app 虚拟屏打开并节点操作，" +
                            "走通后用 app_knowledge_record 记录，下次即可直达",
                    )
                }
            }
            .toString()
    }

    fun direct(args: JSONObject): String = try {
        directInternal(args)
    } catch (throwable: Throwable) {
        // 用户取消绝不吞：吞掉会误报 launch_fallback 并重开应用打断用户停止。
        // InterruptedException 不重抛：插话/接管中断等待（sleep/waitForText）时
        // 重抛会逃逸到通用层变裸 TOOL_ERROR 无 method（1.3.5 真机三次）；
        // 真取消时上层 runController 检查点仍会终止整轮，这里转人话回执即可。
        if (throwable is AgentRunCancelledException) {
            throw throwable
        }
        val interrupted = throwable is InterruptedException
        // 路由/深链环节抛异常（包括 LinkageError 这类组件加载异常）不外露内部
        // 代号、不整轮报红：先自动改走虚拟屏手动路径完整复跑一遍
        // （launch_app 虚拟屏打开→搜索→输入→点用户卡片），走通直接报成功；
        // 复跑中途停下则回 partial+剩余步骤交模型接手，绝不切主屏。
        // 人话原因用本地 safeHumanReason，不依赖可能正是加载失败的直达类，
        // 避免 catch 里二次抛错逐层逃逸成整轮失败（真机「组件版本不兼容」）。
        val app = args.optString("app").trim()
        val goal = args.optString("goal").trim()
        val entry = runCatching {
            if (app.isNotBlank()) AppKnowledgeStore.find(context, app)
            else AppKnowledgeStore.match(context, goal, limit = 1).firstOrNull()?.entry
        }.getOrNull()
        if (!interrupted && entry != null) {
            val manual = try {
                manualFallback(args, entry, throwable)
            } catch (fallbackThrowable: Throwable) {
                if (fallbackThrowable is AgentRunCancelledException) throw fallbackThrowable
                null
            }
            if (manual != null) return manual
        }
        // 手动复跑也无法启动（无知识条目/无路径/打开应用失败）时的最后回执：
        // 仍停在虚拟屏语境给模型明确手动步骤，不报死胡同、不切主屏。
        // 被中断时不重开应用（用户插话/接管），停在虚拟屏当前页交模型接手。
        val launched = if (interrupted) null else entry?.let {
            runCatching {
                JSONObject(
                    device.launchApp(
                        JSONObject()
                            .put("package_name", it.packageName)
                            .put("app_name", it.name)
                            .put("display", "virtual"),
                    ),
                )
            }.getOrNull()
        }
        val knownPackage = entry?.packageName
            ?: args.optString("package_name").trim().takeIf { it.isNotBlank() }
            ?: app.takeIf { it.contains('.') }
            ?: ""
        JSONObject()
            .put("ok", launched?.optBoolean("ok") == true)
            .put("tool", "app_direct")
            .put("code", "APP_DIRECT_FALLBACK")
            .put("method", "launch_fallback")
            .put("canvas", "virtual")
            .put("app_name", entry?.name ?: app)
            .put("package_name", knownPackage)
            .apply { launched?.let { put("detail", it) } }
            .put(
                "reason",
                if (interrupted) "直达等待被打断（插话/接管/停止）"
                else safeHumanReason(throwable),
            )
            .put("do_not_retry_same_path", true)
            .put("direct_error_reason", specificDirectError(throwable))
            .apply {
                val diag = activeDiagnostics.orEmpty()
                if (diag.isNotEmpty()) put("step_diagnostics", JSONArray(diag))
            }
            .put(
                "self_heal_alternative",
                "不要重试 app_direct；改走虚拟屏手动路径：launch_app（display=virtual）打开应用后 " +
                    "observe_screen，点搜索、输入对象名、点用户标签与目标卡片，绝不切主屏",
            )
            .put(
                "message",
                if (interrupted) {
                    "直达等待被打断，已停在虚拟屏当前页（未重开应用、未切主屏）；" +
                        "observe_screen 确认当前页后按搜索/节点路径继续，不要切主屏"
                } else if (launched?.optBoolean("ok") == true) {
                    "直达通道异常（${safeHumanReason(throwable)}），" +
                        "已自动改为在虚拟屏打开${entry?.name ?: "目标应用"}；" +
                        "observe_screen 后手动走完：点搜索、输入对象名、点用户标签与目标卡片，" +
                        "走通后 app_knowledge_record 记录，不要切主屏"
                } else {
                    "直达通道异常（${safeHumanReason(throwable)}），自动打开应用也未成功，未切主屏；" +
                        "请改走虚拟屏手动路径：search_apps 查包名后 launch_app（display=virtual）打开，" +
                        "再点搜索、输入对象名、点用户卡片，不要重试 app_direct、不要切主屏"
                },
            )
            .toString()
    }

    /**
     * 直达异常后的自动手动回退：在虚拟屏打开应用并按记录路径完整复跑
     * （搜索→输入→点用户→点卡片）。成功/partial 都返回回执（带 self_healed
     * 标记）；无可用路径或打开应用失败返回 null，交调用方给最后回执。
     * 本函数自身异常由调用方兜底，绝不逃逸成整轮失败。
     */
    private fun manualFallback(
        args: JSONObject,
        entry: AppKnowledgeEntry,
        cause: Throwable,
    ): String? {
        val goal = args.optString("goal").trim()
        // 本地选路由/归一参数，不依赖 AppKnowledgeDirect/Matcher：
        // 直达异常正是 LinkageError 时，复跑链再碰同一类会二次抛错停在 partial。
        val wantedRouteId = args.optString("route_id").trim()
        val route = entry.routes.firstOrNull {
            it.pathSteps.isNotEmpty() && wantedRouteId.isNotBlank() && it.id == wantedRouteId
        } ?: entry.routes.firstOrNull { candidate ->
            candidate.pathSteps.isNotEmpty() &&
                (candidate.keywords + candidate.title).any { it.isNotBlank() && goal.contains(it) }
        } ?: entry.routes.firstOrNull { it.pathSteps.isNotEmpty() }
            ?: return null
        val params = paramsFrom(args).toMutableMap().apply {
            // 别名收敛到 query；uid/id 填中文名字时移到 query 走搜索路径。
            for (alias in listOf("keyword", "name", "author")) {
                this[alias]?.takeIf { it.isNotBlank() }?.let { putIfAbsent("query", it) }
            }
            for (key in listOf("uid", "id")) {
                val value = this[key] ?: continue
                if (value.any { it.code > 127 } || value.contains(' ')) {
                    putIfAbsent("query", value)
                    remove(key)
                }
            }
            if (this["query"].isNullOrBlank()) {
                extractQueryLocal(entry, route, goal)?.let { put("query", it) }
            }
        }
        runCatching { clearObservation() }
        val launched = runCatching {
            JSONObject(
                device.launchApp(
                    JSONObject()
                        .put("package_name", entry.packageName)
                        .put("app_name", entry.name)
                        .put("display", "virtual"),
                ),
            )
        }.getOrNull() ?: return null
        if (!launched.optBoolean("ok")) return null
        val method = if (route.pathSteps.any {
                it.startsWith("输入:") || it.startsWith("输入：")
            }
        ) {
            "path_search"
        } else {
            "path"
        }
        val diagnostics = activeDiagnostics ?: mutableListOf<String>().also {
            activeDiagnostics = it
        }
        // 深链异常发生时的环节必须在复跑前定格：复跑会把 activeStage 推到
        // 路径步骤，事后再算会把深链环节丢成路径环节。
        val causeReason = specificDirectError(cause)
        diagnostics += "直达异常后自动手动回退：$causeReason"
        val replayed = try {
            replayRoute(
                entry, route, params,
                replayPath = args.optBoolean("replay_path", true),
                launchDetail = launched,
                method = method,
                routeReason = "直达通道异常后自动改走虚拟屏手动路径",
                initialDiagnostics = diagnostics,
            )
        } catch (throwable: Throwable) {
            if (throwable is AgentRunCancelledException) throw throwable
            // 复跑内部再抛错也停在虚拟屏当前页交模型按剩余步骤接手，不逃逸。
            return JSONObject()
                .put("ok", false)
                .put("tool", "app_direct")
                .put("code", "APP_DIRECT_PARTIAL")
                .put("app_id", entry.id)
                .put("app_name", entry.name)
                .put("package_name", entry.packageName)
                .put("route_id", route.id)
                .put("method", method)
                .put("canvas", "virtual")
                .put("self_healed", true)
                .put("direct_error_reason", causeReason)
                .apply {
                    if (diagnostics.isNotEmpty()) {
                        put("step_diagnostics", JSONArray(diagnostics))
                    }
                }
                .put(
                    "remaining_steps",
                    JSONArray(route.pathSteps.map { step ->
                        params.entries.fold(step) { text, (key, value) ->
                            text.replace("{$key}", value)
                        }
                    }),
                )
                .put("do_not_retry_same_path", true)
                .put(
                    "message",
                    "${entry.name}已在虚拟屏打开，但手动复跑中断" +
                        "（${safeHumanReason(throwable)}），已停在虚拟屏当前页（未切主屏）；" +
                        "observe_screen 后按 remaining_steps 手动点搜索/用户卡片继续，不要重试 app_direct",
                )
                .toString()
        }
        val result = runCatching { JSONObject(replayed) }.getOrNull() ?: return replayed
        result.put("self_healed", true)
        result.put("direct_error_reason", causeReason)
        // 深链诊断不许在手动回退合并时丢失（1.6.9 真机一条没有）。
        if (!result.has("step_diagnostics") && diagnostics.isNotEmpty()) {
            result.put("step_diagnostics", JSONArray(diagnostics))
        }
        val prefix = "直达通道异常（${safeHumanReason(cause)}），已自动改走虚拟屏手动路径" +
            "（打开应用→搜索→点用户卡片）；"
        if (result.optBoolean("ok")) {
            result.put("note", prefix + result.optString("note"))
        } else {
            result.put("message", prefix + result.optString("message"))
            result.put("do_not_retry_same_path", true)
        }
        return result.toString()
    }

    // ---- 复跑链本地实现（不依赖 AppKnowledgeDirect，防 LinkageError 二次抛错） ----
    private data class CandidateLocal(
        val index: Int, val label: String, val centerX: Int, val centerY: Int,
        val left: Int = centerX, val top: Int = centerY,
        val right: Int = centerX, val bottom: Int = centerY,
    )

    private fun renderStepLocal(step: String, params: Map<String, String>): String {
        var result = step
        for ((key, value) in params) {
            if (value.isNotBlank()) result = result.replace("{$key}", value.trim())
        }
        return result
    }

    private fun stepHasUnfilledPlaceholderLocal(step: String): Boolean =
        step.contains('{') && step.contains('}')

    private fun verifyHitsLocal(
        verifyTexts: List<String>,
        observedTexts: List<String>,
    ): List<String> = verifyTexts.filter { verify ->
        observedTexts.any { it.contains(verify) }
    }

    /**
     * 验证与错页判定共用同一函数 [judgePage]（1.6.9 修）：此前 verify
     * 只看纯文本命中、错页判定另看标签集合，[关注,粉丝,获赞] 一处算
     * 命中强特征、另一处判错页返回重选，自相矛盾。现在两处都读同一
     * PageJudgment：结构证据齐才 verified，粉丝指数页一票否决。
     */
    private fun isVerifiedLocal(
        route: AppRoute,
        params: Map<String, String>,
        observedTexts: List<String>,
    ): Boolean {
        if (route.verifyTexts.isEmpty()) return true
        return judgePage(
            nodes = emptyList(),
            texts = observedTexts,
            query = params["query"]?.trim().orEmpty(),
            verifyTexts = route.verifyTexts,
            profileRoute = isProfileRoute(route),
        ).verified
    }

    private fun judgeTexts(
        route: AppRoute?,
        params: Map<String, String>,
        texts: List<String>,
    ): PageJudgment = judgePage(
        nodes = emptyList(),
        texts = texts,
        query = params["query"]?.trim().orEmpty(),
        verifyTexts = route?.verifyTexts ?: listOf("关注", "粉丝", "获赞"),
        profileRoute = route?.let { isProfileRoute(it) } ?: true,
    )

    /** 候选签名：标签+中心粗格，同一元素重选时排除，避免每轮点同一张错卡（1.6.2 实证）。 */
    private fun candidateKey(candidate: CandidateLocal): String =
        "${candidate.label.trim()}|${candidate.centerX / 40}|${candidate.centerY / 40}"

    /**
     * 昵称精确匹配（1.6.5）：标签本身就是昵称，或昵称后跟分隔符/粉丝数
     * （「人民日报 粉丝 2.0亿」）。标题/文案以目标名开头但昵称不符
     * （「人民日报曲阜王声相声」）一律不算，防搜到无关作品。
     */
    private fun isExactNicknameLabel(label: String, query: String): Boolean =
        AppKnowledgeTools.isExactNicknameLabel(label, query)

    private fun pickCandidateLocal(
        step: String,
        candidates: List<CandidateLocal>,
        excludeKeys: Set<String> = emptySet(),
        strictUserCard: Boolean = false,
    ): CandidateLocal? {
        // 1.6.3：已点失败的候选整格排除；带播放/点赞等视频行特征的同名行降到最后，
        // 优先带「粉丝」的用户卡，其次精确昵称、短标签（昵称区），长标签多半是视频标题行。
        // 1.6.7：点位级排除——候选整张被排除，或四个点位都试过，才算试完；
        // 只点过昵称中心不跳转时，同一张卡还要能换头像/卡片中心等点位重试。
        val fresh = candidates.filter { cand ->
            val key = candidateKey(cand)
            key !in excludeKeys &&
                !CARD_TAP_SPOTS.all { spot -> "$key#$spot" in excludeKeys }
        }
        if (fresh.isEmpty()) return null
        // 1.6.5：用户卡只认昵称精确等于目标且带粉丝数；标题含目标名
        // 但昵称不符的作品/相声行不进候选池。
        val userCard = fresh.filter {
            isExactNicknameLabel(it.label, step) && it.label.contains("粉丝")
        }
        val exact = fresh.filter { it.label.trim() == step.trim() }
        val contains = fresh.filter { it.label.contains(step.trim()) }
            .sortedWith(
                compareBy<CandidateLocal> {
                    if (VIDEO_ROW_HINTS.any { hint -> hint in it.label }) 1 else 0
                }.thenBy { it.label.length },
            )
        // 1.6.4 主页选卡严格模式：只认带「粉丝」的用户卡或精确昵称，
        // 综合页同名作品/视频行绝不点（1.6.3 点中图文作品实证）。
        val pool = if (strictUserCard) {
            userCard.ifEmpty { exact }
        } else {
            userCard.ifEmpty { exact }.ifEmpty { contains }.ifEmpty { fresh }
        }
        if (pool.isEmpty()) return null
        return if (step.trim() == "搜索") {
            pool.sortedWith(compareBy<CandidateLocal> { it.centerY }.thenByDescending { it.centerX })
                .firstOrNull()
        } else {
            pool.sortedWith(compareBy<CandidateLocal> { it.centerY }.thenBy { it.centerX })
                .firstOrNull()
        }
    }


    /** 博主主页类路由：「用户」标签必选、选卡只认用户卡。 */
    private fun isProfileRoute(route: AppRoute): Boolean =
        route.id == "profile" || route.title.contains("主页") ||
            route.verifyTexts.any { it.contains("粉丝") || it.contains("获赞") }

    /**
     * 已在用户列表（或已越过列表到达主页）：与验证共用 [judgePage]，
     * 不再另算一套标签集合（1.6.9 自相矛盾根因之一）。
     */
    private fun looksLikeUserList(texts: List<String>, query: String): Boolean =
        judgePage(emptyList(), texts, query, listOf("关注", "粉丝", "获赞"), true).kind in
            setOf(PageKind.USER_LIST, PageKind.PROFILE)

    private fun pageStateLabel(texts: List<String>, query: String): String =
        judgePage(emptyList(), texts, query, listOf("关注", "粉丝", "获赞"), true).label

    private fun extractQueryLocal(
        entry: AppKnowledgeEntry,
        route: AppRoute,
        goal: String,
    ): String? {
        val needsQuery = route.pathSteps.any { it.contains("{query}") }
        if (!needsQuery) return null
        var rest = goal.trim()
        val removals = (
            listOf(entry.name, entry.id, route.title) + entry.aliases + route.keywords +
                listOf(
                    "帮我打开", "请打开", "打开一下", "打开", "进入", "跳转到", "跳转",
                    "去看", "查看", "看看", "搜索", "搜一下", "搜", "查找", "找一下", "找",
                    "帮我", "麻烦", "请", "一下", "的", "去", "到", "看",
                )
            ).filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }
        for (word in removals) rest = rest.replace(word, "")
        rest = rest.filter { it.code > 127 || it.isLetterOrDigit() }
        return rest.takeIf { it.length in 1..30 }
    }

    /**
     * 本地人话原因：不引用 AppKnowledgeDirect，避免直达类本身加载失败时
     * catch 里二次抛 LinkageError 逃逸。混淆代号（li0/ph0）绝不外露。
     */
    private fun safeHumanReason(throwable: Throwable): String {
        val message = throwable.message?.trim().orEmpty()
        val readable = message.takeIf { it.length >= 4 && it.any { ch -> ch.code > 127 } }
            ?.take(100)
        return when (throwable) {
            is InterruptedException -> "等待被打断（插话/接管/停止）"
            is LinkageError -> "直达组件加载失败（${throwable.javaClass.simpleName}" +
                (readable?.let { "：$it" } ?: "") + "）"
            is SecurityException -> "没有写入权限" + (readable?.let { "（$it）" } ?: "")
            is java.io.IOException -> "存储读写失败" + (readable?.let { "（$it）" } ?: "，请稍后重试")
            is IllegalArgumentException -> readable ?: "参数不合法"
            is IllegalStateException -> readable ?: "当前状态不允许此操作，请先观察虚拟屏当前页后重试"
            else -> readable ?: "内部异常，请先观察虚拟屏当前页后重试"
        }
    }

    private fun directInternal(args: JSONObject): String {
        val goal = args.optString("goal").trim()
        if (goal.isBlank()) {
            return errorResult(
                tool = "app_direct", method = "none",
                code = "INVALID_ARGUMENT",
                message = "goal 不能为空（一句话目标，如「打开抖音人民日报博主主页」）",
            )
        }
        val app = args.optString("app").trim()
        val entry = if (app.isNotBlank()) {
            AppKnowledgeStore.find(context, app)
        } else {
            AppKnowledgeStore.match(context, goal, limit = 1).firstOrNull()?.entry
        } ?: return JSONObject()
            .put("ok", false)
            .put("tool", "app_direct")
            .put("code", "APP_KNOWLEDGE_NOT_FOUND")
            .put("method", "none")
            .put("canvas", "virtual")
            .put(
                "message",
                "应用知识库未匹配到目标应用，未打开任何应用；请用 search_apps 查包名、launch_app 在虚拟屏打开后节点操作，" +
                    "走通后 app_knowledge_record 记录成功路径",
            )
            .toString()
        val route = AppKnowledgeMatcher.selectRoute(entry, goal, args.optString("route_id"))
            ?: return errorResult(
                tool = "app_direct", method = "none",
                code = "APP_ROUTE_NOT_FOUND",
                message = "${entry.name} 知识里没有可用路由，未打开应用；" +
                    "launch_app 虚拟屏打开后节点操作，走通后 app_knowledge_record 记录",
            )
        // 参数归一：名字塞进 uid 的移到 query；query 缺省时从 goal 原话提取对象名
        //（如「打开抖音人民日报博主主页」→人民日报），提取不到才报缺参，不硬搜整句。
        val rawParams = paramsFrom(args)
        val params = AppKnowledgeDirect.normalizeParams(rawParams).toMutableMap().apply {
            if (this["query"].isNullOrBlank()) {
                AppKnowledgeDirect.extractQuery(entry, route, goal)?.let { put("query", it) }
            }
        }
        val replayPath = args.optBoolean("replay_path", true)
        val plan = AppKnowledgeDirect.plan(route, params)
        if (plan.kind == AppKnowledgeDirect.PlanKind.MISSING_PARAMS ||
            plan.kind == AppKnowledgeDirect.PlanKind.NO_ROUTE
        ) {
            // 缺参不开应用停在推荐流误导模型；如实说明缺什么，补参后重试即可。
            return JSONObject()
                .put("ok", false)
                .put("tool", "app_direct")
                .put("code", "APP_DIRECT_MISSING_PARAMS")
                .put("method", "none")
                .put("app_id", entry.id)
                .put("app_name", entry.name)
                .put("package_name", entry.packageName)
                .put("route_id", route.id)
                .put("route_title", route.title)
                .put("canvas", "virtual")
                .put("missing_params", JSONArray(plan.missingParams))
                .put("route_reason", plan.reason)
                .put("verify_texts", JSONArray(route.verifyTexts))
                .put(
                    "remaining_steps",
                    JSONArray(route.pathSteps.map { AppKnowledgeDirect.renderStep(it, params) }),
                )
                .put("message", "${entry.name}「${route.title}」${plan.reason}；未打开应用、未切主屏")
                .toString()
        }
        val pathMethod = if (plan.kind == AppKnowledgeDirect.PlanKind.PATH_SEARCH) {
            "path_search"
        } else {
            "path"
        }

        // 1) 深链探测（1.6.9 真修）：uid/sec_uid 解析尝试与来源全程
        // 诊断；每条深链发起→落页→判定留痕；失败才回退 path_search。
        // diagnostics 是全轮共享列表（activeDiagnostics），异常进
        // catch/手动回退也不丢，step_diagnostics 必带深链诊断。
        val diagnostics = mutableListOf<String>()
        activeDiagnostics = diagnostics
        activeDeeplinkFailures = mutableListOf()
        activeStage = "uid/sec_uid解析"
        val queryParam = params["query"]?.trim().orEmpty()
        val isDouyinProfile = entry.packageName == "com.ss.android.ugc.aweme" &&
            isProfileRoute(route)
        var resolvedUid: String? = null
        var resolvedSecUid: String? = null
        var uidSource = ""
        if (isDouyinProfile) {
            for (key in listOf("uid", "id", "user_id", "author_id")) {
                val value = params[key]?.trim().orEmpty()
                if (value.isEmpty()) continue
                if (value.all { it.isDigit() }) {
                    resolvedUid = value; uidSource = "params.$key"
                } else if (resolvedSecUid == null) {
                    resolvedSecUid = value; uidSource = "params.$key(sec_uid形态)"
                }
                if (resolvedUid != null) break
            }
            for (key in listOf("sec_uid", "secuid")) {
                val value = params[key]?.trim().orEmpty()
                if (value.isNotEmpty() && resolvedSecUid == null) {
                    resolvedSecUid = value; uidSource = "params.$key"
                }
            }
            diagnostics += "uid解析：params uid=${resolvedUid ?: "(无)"}、" +
                "sec_uid=${resolvedSecUid?.take(12)?.plus("…") ?: "(无)"}、来源=${uidSource.ifBlank { "(无)" }}"
            if (resolvedUid == null && resolvedSecUid != null) {
                if (uidResolver == null) {
                    diagnostics += "uid解析：联网解析器未注入，未尝试 iesdouyin user/info 换 uid，" +
                        "改用 sec_uid 主页链接探测"
                } else {
                    val converted = runCatching {
                        resolveSecUidViaIesdouyin(resolvedSecUid!!, diagnostics)
                    }.getOrElse { throwable ->
                        diagnostics += "uid解析：iesdouyin user/info 异常" +
                            "（${throwable.javaClass.simpleName}：${safeHumanReason(throwable)}）"
                        null
                    }
                    if (converted?.uid != null) {
                        resolvedUid = converted.uid; uidSource = converted.source
                    }
                }
            }
            if (resolvedUid == null && resolvedSecUid == null && queryParam.isNotBlank()) {
                if (uidResolver == null) {
                    diagnostics += "uid解析：只有名字「$queryParam」、联网解析器未注入，" +
                        "未尝试 iesdouyin 接口，uid 解析不到，不拼假深链"
                } else {
                    diagnostics += "uid解析：只有名字「$queryParam」，尝试 iesdouyin 接口解析 uid/sec_uid"
                    val resolved = runCatching {
                        uidResolver!!.invoke(queryParam, diagnostics)
                    }.getOrElse { throwable ->
                        diagnostics += "uid解析：iesdouyin 接口尝试异常" +
                            "（${throwable.javaClass.simpleName}：${safeHumanReason(throwable)}）"
                        null
                    }
                    if (resolved != null) {
                        resolvedUid = resolved.uid
                        resolvedSecUid = resolved.secUid
                        uidSource = resolved.source.ifBlank { "iesdouyin接口" }
                    }
                }
            }
            diagnostics += "uid解析结果：uid=${resolvedUid ?: "(无)"}、" +
                "sec_uid=${resolvedSecUid?.take(12)?.plus("…") ?: "(无)"}、" +
                "来源=${uidSource.ifBlank { "(未解析到)" }}"
            if (resolvedUid == null && resolvedSecUid == null) {
                activeDeeplinkFailures += "主页深链 snssdk1128://user/profile/{uid} 需要纯数字 uid，" +
                    "uid/sec_uid 解析不到（只有名字「$queryParam」）"
            }
        }
        val deeplinkCandidates = mutableListOf<String>()
        plan.deeplink?.let { deeplinkCandidates += it }
        if (isDouyinProfile && resolvedUid != null) {
            val uri = "snssdk1128://user/profile/$resolvedUid"
            if (uri !in deeplinkCandidates) deeplinkCandidates += uri
        }
        if (isDouyinProfile && resolvedSecUid != null) {
            val uri = "https://www.douyin.com/user/$resolvedSecUid"
            if (uri !in deeplinkCandidates) deeplinkCandidates += uri
        }
        for ((candidateIndex, uri) in deeplinkCandidates.withIndex()) {
            val probe = probeDeeplink(entry, route, params, uri, diagnostics)
            val opened = probe.opened
            if (!opened.optBoolean("ok") &&
                opened.optString("code").startsWith("VIRTUAL_DISPLAY")
            ) {
                return directResult(
                    entry, route, method = "deeplink", ok = false,
                    confirmed = false, recorded = false, detail = opened,
                    routeReason = plan.reason,
                    diagnostics = diagnostics,
                    directErrorReason = "深链失败项：${activeDeeplinkFailures.joinToString("；")}",
                    note = "虚拟屏不可用已阻断，未切主屏",
                )
            }
            if (probe.judgment?.verified == true) {
                val recorded = recordSuccessWithFallback(
                    context, entry, route.id, route.title,
                    route.deeplinkTemplate, route.pathSteps,
                    note = "deeplink 直达确认",
                )
                return directResult(
                    entry = entry, route = route, method = "deeplink",
                    ok = true, confirmed = true, recorded = recorded.file != null,
                    detail = opened, routeReason = plan.reason,
                    diagnostics = diagnostics,
                    note = "已在虚拟屏深链直达并结构验证目标页" +
                        if (recorded.file != null) {
                            "，成功路径已记录；observe_screen 确认目标页内容后继续"
                        } else {
                            "，但成功路径记录失败（${recorded.reason}）；observe_screen 确认后继续"
                        },
                )
            }
            val degraded = opened.has("degraded_from_code")
            val isLastCandidate = candidateIndex == deeplinkCandidates.lastIndex
            if (opened.optBoolean("ok") && route.pathSteps.isEmpty()) {
                return directResult(
                    entry = entry, route = route, method = "deeplink",
                    ok = true,
                    confirmed = opened.optString("launch_status") == "window_observed",
                    recorded = false, detail = opened, routeReason = plan.reason,
                    diagnostics = diagnostics,
                    note = "深链已在虚拟屏提交但未结构验证到目标页，且无路径步骤可复跑；" +
                        "先 observe_screen 确认，不要重放深链",
                )
            }
            if (opened.optBoolean("ok") && isLastCandidate && route.pathSteps.isNotEmpty()) {
                diagnostics += "深链已拉起但未验证目标页，回退 path_search 按路径复跑" +
                    "（失败项：${probe.failure.orEmpty()}）"
                return replayRoute(
                    entry, route, params, replayPath, opened,
                    if (degraded) "deeplink_degraded" else "deeplink_unverified",
                    plan.reason,
                    initialDiagnostics = diagnostics,
                )
            }
            if (!isLastCandidate) {
                diagnostics += "深链 $uri 未达目标页，继续下一条深链候选"
            }
        }
        // 1.5) 主页深链不可用/未拉起：试抖音搜索深链落搜索结果页，
        // 成功跳过搜索/输入步；全失败回退 path_search 点击链。
        if (isDouyinProfile && queryParam.isNotBlank()) {
            val encoded = java.net.URLEncoder.encode(queryParam, "UTF-8").replace("+", "%20")
            val searchUris = listOf(
                "snssdk1128://search?keyword=$encoded",
                "snssdk1128://search/tabs?keyword=$encoded",
                "snssdk1128://search/result?keyword=$encoded",
            )
            for (uri in searchUris) {
                val probe = probeDeeplink(
                    entry, route, params, uri, diagnostics, expectSearchPage = true,
                )
                if (probe.judgment?.verified == true) {
                    return directResult(
                        entry = entry, route = route, method = "deeplink",
                        ok = true, confirmed = true, recorded = false,
                        detail = probe.opened, routeReason = plan.reason,
                        diagnostics = diagnostics,
                        note = "搜索深链后已结构验证到主页，一键直达",
                    )
                }
                if (probe.failure == null) {
                    diagnostics += "搜索深链落地判定：已落搜索结果页（${probe.judgment?.label}）"
                    val skip = route.pathSteps.indexOfFirst {
                        it.startsWith("输入:") || it.startsWith("输入：")
                    }.let { if (it >= 0) it + 1 else 0 }
                    return replayRoute(
                        entry, route, params, replayPath, probe.opened,
                        "deeplink_search", plan.reason,
                        initialDiagnostics = diagnostics,
                        skipStepCount = skip,
                    )
                }
                diagnostics += "搜索深链落地判定：未落搜索页（${probe.failure}）"
            }
            diagnostics += "搜索深链三种形态均未落搜索页，回退 path_search" +
                "（打开应用→搜索→输入→用户→选卡）"
        }

        // 2) 路径复跑兜底：虚拟屏打开应用后按节点文本逐步点击/输入。
        activeStage = "虚拟屏打开应用（path_search回退）"
        if (activeDeeplinkFailures.isNotEmpty()) {
            diagnostics += "回退 path_search：深链失败项=" +
                activeDeeplinkFailures.joinToString("；")
        }
        clearObservation()
        val launched = JSONObject(
            device.launchApp(
                JSONObject()
                    .put("package_name", entry.packageName)
                    .put("app_name", entry.name)
                    .put("display", "virtual"),
            ),
        )
        if (!launched.optBoolean("ok")) {
            diagnostics += "虚拟屏打开应用失败：code=${launched.optString("code")}" +
                " message=${launched.optString("message")}"
            return directResult(
                entry, route, method = pathMethod, ok = false,
                confirmed = false, recorded = false, detail = launched,
                routeReason = plan.reason,
                diagnostics = diagnostics,
                directErrorReason = "深链失败项：${activeDeeplinkFailures.joinToString("；")}" +
                    "；虚拟屏打开应用失败（code=${launched.optString("code")}）",
                note = "虚拟屏打开应用失败，未切主屏；按 detail 的 code/message 处理",
            )
        }
        return replayRoute(
            entry, route, params, replayPath, launched, pathMethod, plan.reason,
            initialDiagnostics = diagnostics,
        )
    }

    fun record(args: JSONObject): String = try {
        recordInternal(args)
    } catch (throwable: Throwable) {
        if (throwable is AgentRunCancelledException) throw throwable
        // 原先 record 无兜底：find/serialize/写文件任一异常都逃逸成裸
        // TOOL_ERROR 且未落盘（1.3.5 真机两次）。现在人话说明未落盘原因。
        errorResult(
            tool = "app_knowledge_record",
            method = "record",
            code = "RECORD_FAILED",
            message = "成功路径未落盘（${safeHumanReason(throwable)}）；" +
                "路径本身不受影响，可稍后重试 app_knowledge_record",
        )
    }

    private fun recordInternal(args: JSONObject): String {
        val app = args.optString("app").trim()
        val packageName = args.optString("package_name").trim()
        val existing = when {
            app.isNotBlank() -> AppKnowledgeStore.find(context, app)
            packageName.isNotBlank() -> AppKnowledgeStore.find(context, packageName)
            else -> null
        }
        val entry = existing ?: run {
            if (packageName.isBlank()) {
                return errorResult(
                    tool = "app_knowledge_record", method = "record",
                    code = "INVALID_ARGUMENT",
                    message = "知识库外的新应用记录成功路径时必须传 package_name（app 传应用名），本次未落盘",
                )
            }
            AppKnowledgeEntry(
                id = args.optString("app_id").trim().ifBlank {
                    packageName.substringAfterLast('.').lowercase()
                },
                name = app.ifBlank { packageName },
                packageName = packageName,
            )
        }
        val routeId = args.optString("route_id").trim()
            .ifBlank { args.optString("route").trim() }
            .ifBlank { "custom" }
        // path_steps 接受数组，也接受「搜索 > 输入:{query} > 用户」单字符串。
        val rawSteps = args.optJSONArray("path_steps")?.let { array ->
            (0 until array.length()).mapNotNull {
                array.optString(it).trim().takeIf { step -> step.isNotBlank() }
            }
        } ?: args.optString("path_steps").split('>', '→')
            .map { it.trim() }.filter { it.isNotBlank() }
        // 实际名字模板化：传了 query 时把步骤里的名字换成 {query}，下次换人也能复跑；
        // 输入步骤统一成「输入:{query}」形式（原样保留无 query 时的实际文本）。
        var query: String? = null
        for (key in listOf("query", "name", "author", "keyword")) {
            val value = args.optString(key).trim()
            if (value.isNotBlank()) { query = value; break }
        }
        val pathSteps = rawSteps.map { step ->
            val templated = if (query != null && query.length >= 2) {
                step.replace(query, "{query}")
            } else {
                step
            }
            templated.replace(Regex("^输入\\s*[:：]\\s*"), "输入:")
        }
        val deeplink = args.optString("deeplink_template").trim()
            .ifBlank { args.optString("deeplink").trim() }
            .takeIf { it.isNotBlank() }
        if (pathSteps.isEmpty() && deeplink == null) {
            return errorResult(
                tool = "app_knowledge_record", method = "record",
                code = "INVALID_ARGUMENT",
                message = "path_steps 与 deeplink_template 至少提供一个，本次未落盘",
            )
        }
        val outcome = recordSuccessWithFallback(
            context = context,
            entry = entry,
            routeId = routeId,
            title = args.optString("title").trim().ifBlank { routeId },
            deeplinkTemplate = deeplink,
            pathSteps = pathSteps,
            note = args.optString("note").trim().ifBlank { "手动记录成功路径" },
        )
        val file = outcome.file ?: return errorResult(
            tool = "app_knowledge_record", method = "record",
            code = "RECORD_FAILED",
            message = "成功路径未落盘：${outcome.reason.ifBlank { "用户知识文件写入失败" }}。" +
                "路径本身不受影响，可稍后重试 app_knowledge_record",
        )
        // 落盘后读回验证：失效缓存重读知识库，确认该路由真能被下次
        // app_direct 读到（source=user 且 success_count>=1），读不到不报成功。
        AppKnowledgeStore.invalidate()
        val reread = AppKnowledgeStore.find(context, entry.id)
            ?.routes?.firstOrNull { it.id == routeId }
        if (reread == null || reread.successCount < 1) {
            return errorResult(
                tool = "app_knowledge_record", method = "record",
                code = "RECORD_FAILED",
                message = "知识文件已写到 ${file.absolutePath}，但读回校验未找到路由 $routeId，" +
                    "下次无法复用；请重试 app_knowledge_record",
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("tool", "app_knowledge_record")
            .put("method", "record")
            .put("verified", true)
            .put("success_count", reread.successCount)
            .put("app_id", entry.id)
            .put("app_name", entry.name)
            .put("package_name", entry.packageName)
            .put("route_id", routeId)
            .put("user_knowledge_file", file.absolutePath)
            .put("message", "成功路径已记录到用户知识并覆盖内置，下次 app_direct 优先复跑")
            .toString()
    }


    /**
     * 记录成功路径：先走 AppKnowledgeStore；其抛 LinkageError 或返回失败时
     * （1.3.9 真机 record 两次 RECORD_FAILED、files/app_knowledge 目录从未建出），
     * 改走本类内直写兜底——手动合并路由、手动序列化、建目录写文件、读回校验，
     * 不依赖 Store.recordSuccess/Direct.recordSuccess 的方法链接。两条都失败才报失败。
     */
    private fun recordSuccessWithFallback(
        context: Context,
        entry: AppKnowledgeEntry,
        routeId: String,
        title: String,
        deeplinkTemplate: String?,
        pathSteps: List<String>,
        note: String,
    ): AppKnowledgeStore.RecordOutcome {
        val primary = try {
            AppKnowledgeStore.recordSuccess(
                context, entry, routeId, title, deeplinkTemplate, pathSteps, note,
            )
        } catch (throwable: Throwable) {
            if (throwable is AgentRunCancelledException) throw throwable
            AppKnowledgeStore.RecordOutcome(null, safeHumanReason(throwable))
        }
        if (primary.file != null) return primary
        val manual = manualRecord(entry, routeId, title, deeplinkTemplate, pathSteps, note)
        return if (manual.file != null) {
            manual
        } else {
            AppKnowledgeStore.RecordOutcome(
                null,
                listOf(primary.reason, manual.reason)
                    .filter { it.isNotBlank() }.distinct().joinToString("；"),
            )
        }
    }

    /** 直写用户知识文件：filesDir 优先、noBackupFilesDir 兜底，写后读回确认路由在。 */
    private fun manualRecord(
        entry: AppKnowledgeEntry,
        routeId: String,
        title: String,
        deeplinkTemplate: String?,
        pathSteps: List<String>,
        note: String,
    ): AppKnowledgeStore.RecordOutcome {
        return try {
            val existing = entry.routes.firstOrNull { it.id == routeId }
            val updatedRoute = if (existing == null) {
                AppRoute(
                    id = routeId,
                    title = title.ifBlank { routeId },
                    deeplinkTemplate = deeplinkTemplate,
                    pathSteps = pathSteps,
                    successCount = 1,
                    lastSuccessNote = note,
                )
            } else {
                existing.copy(
                    title = title.ifBlank { existing.title },
                    deeplinkTemplate = deeplinkTemplate ?: existing.deeplinkTemplate,
                    pathSteps = pathSteps.ifEmpty { existing.pathSteps },
                    successCount = existing.successCount + 1,
                    lastSuccessNote = note.ifBlank { existing.lastSuccessNote },
                )
            }
            val routes = if (existing == null) {
                entry.routes + updatedRoute
            } else {
                entry.routes.map { if (it.id == routeId) updatedRoute else it }
            }
            val content = serializeKnowledge(entry, routes)
            val fileName = entry.id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".txt"
            val roots = listOfNotNull(
                runCatching { context.filesDir }.getOrNull(),
                runCatching { context.noBackupFilesDir }.getOrNull(),
            ).distinctBy { it.absolutePath }
            if (roots.isEmpty()) {
                return AppKnowledgeStore.RecordOutcome(
                    null, "拿不到应用私有目录，知识文件无处落盘",
                )
            }
            val reasons = mutableListOf<String>()
            for (root in roots) {
                try {
                    val dir = java.io.File(root, "app_knowledge")
                    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                        reasons += "无法创建知识目录 ${dir.absolutePath}"
                        continue
                    }
                    val target = java.io.File(dir, fileName)
                    target.writeText(content, Charsets.UTF_8)
                    val reread = target.readText(Charsets.UTF_8)
                    if (reread.contains("route: $routeId") &&
                        reread.contains("success_count: ${updatedRoute.successCount}")
                    ) {
                        runCatching { AppKnowledgeStore.invalidate() }
                        return AppKnowledgeStore.RecordOutcome(target)
                    }
                    reasons += "写入后读回校验失败（${target.absolutePath}）"
                } catch (throwable: Throwable) {
                    if (throwable is AgentRunCancelledException) throw throwable
                    reasons += safeHumanReason(throwable)
                }
            }
            AppKnowledgeStore.RecordOutcome(
                null, reasons.distinct().joinToString("；").ifBlank { "直写知识文件失败" },
            )
        } catch (throwable: Throwable) {
            if (throwable is AgentRunCancelledException) throw throwable
            AppKnowledgeStore.RecordOutcome(null, safeHumanReason(throwable))
        }
    }

    /** 手动序列化为内置同款纯文本格式，避免依赖解析器序列化方法的链接状态。 */
    private fun serializeKnowledge(
        entry: AppKnowledgeEntry,
        routes: List<AppRoute>,
    ): String = buildString {
        fun line(value: String) = value.replace(Regex("[\\r\\n]+"), " ").trim()
        appendLine("# Next 应用知识（用户记录，覆盖内置同 id）")
        appendLine("id: ${line(entry.id)}")
        appendLine("name: ${line(entry.name)}")
        appendLine("package: ${line(entry.packageName)}")
        if (entry.aliases.isNotEmpty()) {
            appendLine("aliases: ${entry.aliases.joinToString(", ") { line(it).replace(",", "、") }}")
        }
        if (entry.keywords.isNotEmpty()) {
            appendLine("keywords: ${entry.keywords.joinToString(", ") { line(it).replace(",", "、") }}")
        }
        if (entry.notes.isNotBlank()) appendLine("notes: ${line(entry.notes)}")
        routes.forEach { route ->
            appendLine()
            appendLine("route: ${line(route.id)}")
            appendLine("title: ${line(route.title)}")
            if (route.keywords.isNotEmpty()) {
                appendLine(
                    "keywords: ${route.keywords.joinToString(", ") { line(it).replace(",", "、") }}",
                )
            }
            route.deeplinkTemplate?.let { appendLine("deeplink: ${line(it)}") }
            if (route.pathSteps.isNotEmpty()) {
                appendLine(
                    "path: ${route.pathSteps.joinToString(" > ") { line(it).replace(">", "＞") }}",
                )
            }
            if (route.verifyTexts.isNotEmpty()) {
                appendLine(
                    "verify: ${route.verifyTexts.joinToString(", ") { line(it).replace(",", "、") }}",
                )
            }
            if (route.successCount > 0) appendLine("success_count: ${route.successCount}")
            if (route.lastSuccessNote.isNotBlank()) {
                appendLine("last_success: ${line(route.lastSuccessNote)}")
            }
        }
    }

    /**
     * 应用已在虚拟屏打开后按节点路径复跑；任一步失败/抛异常都停在原地返回
     * APP_DIRECT_PARTIAL + 剩余步骤供模型接手，绝不重开应用回推荐流、绝不切主屏。
     * 全部步骤走完后还要用 verify_texts 验证目标页，验证不过不报成功、不记录。
     */
    private fun replayRoute(
        entry: AppKnowledgeEntry,
        route: AppRoute,
        params: Map<String, String>,
        replayPath: Boolean,
        launchDetail: JSONObject,
        method: String,
        routeReason: String = "",
        initialDiagnostics: MutableList<String> = mutableListOf(),
        skipStepCount: Int = 0,
    ): String {
        if (!replayPath || route.pathSteps.isEmpty()) {
            return directResult(
                entry, route, method = method, ok = true,
                confirmed = launchDetail.optString("launch_status") == "window_observed",
                recorded = false, detail = launchDetail,
                routeReason = routeReason,
                diagnostics = initialDiagnostics,
                note = "应用已在虚拟屏打开；按知识路径用 tap_element/type_text 继续：" +
                    route.pathSteps.joinToString(" > ") { renderStepLocal(it, params) },
            )
        }
        val completed = route.pathSteps.take(skipStepCount)
            .map { renderStepLocal(it, params) }.toMutableList()
        // 共享同一列表：深链诊断与复跑诊断同表，异常/partial 不丢（1.6.9）。
        val diagnostics = initialDiagnostics
        if (skipStepCount > 0) {
            diagnostics += "深链已落搜索页，跳过前 $skipStepCount 步（搜索/输入）"
        }
        // 搜索路径（搜索→输入→用户→卡片）：中间步在空节点树下失败不等于走不通，
        // 默认结果卡/坐标兜底仍可能到达；继续走完由 verify_texts 把关，绝不假成功。
        val isSearchRoute = route.pathSteps.any {
            it.startsWith("输入:") || it.startsWith("输入：")
        }
        var observedTexts: List<String> = emptyList()
        val firstObserved = try {
            observeWithRetry(entry)
        } catch (throwable: Throwable) {
            if (throwable is AgentRunCancelledException) {
                throw throwable
            }
            return partialResult(
                entry, route, method, completed, route.pathSteps, params,
                "${entry.name}已在虚拟屏打开，但观察画面失败" +
                    "（${safeHumanReason(throwable)}），未执行路径点击；" +
                    "先 observe_screen 确认虚拟屏画面再按剩余步骤继续，不要切主屏",
                routeReason, diagnostics,
            )
        }
        var observationId = firstObserved?.optString("observation_id").orEmpty()
        if ((firstObserved?.optBoolean("ok") != true ||
            observationId.isBlank() || observationId == "null") && !isSearchRoute
        ) {
            return partialResult(
                entry, route, method, completed, route.pathSteps, params,
                "${entry.name}已在虚拟屏打开，但暂时读不到节点（可能还在启动/闪屏），未执行路径点击；" +
                    "先 observe_screen 确认虚拟屏画面再按剩余步骤继续，不要切主屏",
                routeReason, diagnostics,
            )
        }
        if (firstObserved != null) observedTexts = nodeTexts(firstObserved)
        if (observationId.isBlank() || observationId == "null") {
            diagnostics += "初始观察无节点 id，搜索路径改走坐标兜底"
            observationId = ""
        }
        val profileRoute = isProfileRoute(route)
        val queryParam = params["query"]?.trim().orEmpty()
        var userTabCode = ""
        val mainTriedCardKeys = mutableSetOf<String>()
        for ((index, rawStep) in route.pathSteps.withIndex().drop(skipStepCount)) {
            val step = renderStepLocal(rawStep, params)
            activeStage = "path_search第${index + 1}步「$step」"
            if (stepHasUnfilledPlaceholderLocal(step)) {
                return partialResult(entry, route, method, completed, route.pathSteps.drop(index), params,
                    "路径步骤缺少参数：$rawStep，请补 params.query 后重试或手动节点操作",
                    routeReason, diagnostics)
            }
            val actionJson = try {
                when {
                    step.startsWith("输入:") || step.startsWith("输入：") -> {
                        val text = step.removePrefix("输入:").removePrefix("输入：").trim()
                        typeStep(text, entry, diagnostics)
                    }
                    step.startsWith("等待:") || step.startsWith("等待：") -> {
                        val text = step.removePrefix("等待:").removePrefix("等待：").trim()
                        JSONObject(
                            device.waitForText(
                                JSONObject().put("text", text).put("timeout_ms", 8_000),
                            ),
                        )
                    }
                    // 1.6.4：主页类「用户」必选并核对，不许跳过。
                    step.trim() == "用户" && profileRoute -> {
                        val ensured = ensureUserTab(
                            entry, observationId, queryParam, observedTexts, diagnostics,
                        )
                        userTabCode = ensured.optString("code")
                        ensured
                    }
                    // 1.6.4：主页选卡只认用户卡；综合页禁止点作品卡，
                    // 透视无粉丝/精确候选就延后到重选自愈，不盲点。
                    profileRoute && queryParam.isNotBlank() && step.trim() == queryParam -> {
                        if (userTabCode == "USER_TAB_NOT_CONFIRMED") {
                            val ensured = ensureUserTab(
                                entry, observationId, queryParam, observedTexts, diagnostics,
                            )
                            userTabCode = ensured.optString("code")
                            ensured.optJSONObject("after")?.let {
                                observedTexts = nodeTexts(it)
                            }
                        }
                        when {
                            userTabCode == "USER_TAB_NOT_CONFIRMED" ->
                                return partialResult(
                                    entry, route, method, completed,
                                    route.pathSteps.drop(index), params,
                                    "未切到「用户」标签，已停在虚拟屏当前页，未在综合页点作品卡；" +
                                        "observe_screen 后手动点「用户」标签再点目标卡片，不要切主屏",
                                    routeReason, diagnostics,
                                )
                            // 1.6.5：主页选卡绝不走 tapStep 文本匹配——
                            // 文本匹配是精确>前缀>包含，唯一包含候选
                            // （如相声标题）会被直接点中；只走透视严格选卡。
                            looksLikeUserList(observedTexts, queryParam) ->
                                inspectTapUserCard(
                                    entry, queryParam, mainTriedCardKeys, diagnostics, route, params,
                                    observationId = observationId,
                                ) ?: JSONObject().put("ok", true)
                                    .put("code", "CARD_DEFERRED_TO_RESELECTION")
                                    .put("message", "用户列表无昵称精确候选，延后重选")
                            observedTexts.any { it.trim() in setOf("综合", "视频") } ->
                                inspectTapUserCard(
                                    entry, queryParam, mainTriedCardKeys, diagnostics, route, params,
                                    observationId = observationId,
                                ) ?: JSONObject().put("ok", true)
                                    .put("code", "CARD_DEFERRED_TO_RESELECTION")
                                    .put("message", "综合页无用户卡候选，延后重选")
                            else ->
                                inspectTapUserCard(
                                    entry, queryParam, mainTriedCardKeys, diagnostics, route, params,
                                    observationId = observationId,
                                ) ?: JSONObject().put("ok", true)
                                    .put("code", "CARD_DEFERRED_TO_RESELECTION")
                                    .put("message", "无昵称精确候选，延后重选，不点包含匹配作品")
                        }
                    }
                    else -> tapStep(step, observationId)
                }
            } catch (throwable: Throwable) {
                if (throwable is AgentRunCancelledException) {
                    throw throwable
                }
                diagnostics += "第${index + 1}步「$step」异常：${safeHumanReason(throwable)}"
                if (isSearchRoute && index < route.pathSteps.lastIndex) {
                    null
                } else {
                    return partialResult(
                        entry, route, method, completed, route.pathSteps.drop(index), params,
                        "路径第 ${index + 1} 步「$step」执行异常" +
                            "（${safeHumanReason(throwable)}），" +
                            "已停在虚拟屏当前页（未重开应用）；observe_screen 后按剩余步骤接手，不要切主屏",
                        routeReason, diagnostics,
                    )
                }
            }
            if (actionJson?.optBoolean("ok") != true) {
                val code = actionJson?.optString("code").orEmpty()
                // 1.6.6：搜索框清不掉/污染词未提交是终局失败，不继续切标签选卡。
                // 读不到搜索框导致未粘贴不是污染提交：可能已有默认结果卡，
                // 继续走「用户/选卡 + verify」仍可能到达目标页，由 verify 把关。
                if (code in setOf("SEARCH_BOX_CLEAR_FAILED", "QUERY_POLLUTED_NOT_SUBMITTED")) {
                    return partialResult(entry, route, method, completed,
                        route.pathSteps.drop(index), params,
                        "搜索框残留文本未能真清空，已停在虚拟屏当前页，未提交污染搜索词；" +
                            "observe_screen 后手动清空搜索框再搜，不要切主屏",
                        routeReason, diagnostics)
                }
                val human = actionJson?.optString("message").orEmpty()
                    .takeIf { it.any { ch -> ch.code > 127 } }
                diagnostics += "第${index + 1}步「$step」未成功" +
                    (if (code.isNotBlank()) "（$code）" else "") +
                    (human?.let { "：$it" } ?: "")
                if (!(isSearchRoute && index < route.pathSteps.lastIndex)) {
                    return partialResult(
                        entry, route, method, completed, route.pathSteps.drop(index), params,
                        "路径第 ${index + 1} 步「$step」未成功" +
                            (if (code.isNotBlank()) "（$code）" else "") +
                            (human?.let { "：$it" } ?: "") +
                            "。已停在虚拟屏当前页；observe_screen 后按剩余步骤手动接手，不要切主屏",
                        routeReason, diagnostics,
                    )
                }
                // 搜索路径中间步失败继续：可能已在搜索页/默认结果卡已出现，
                // 后续坐标点卡片 + verify 把关。
                continue
            }
            completed += step
            diagnostics += "第${index + 1}步「$step」ok" +
                (actionJson.optString("code").takeIf { it.isNotBlank() }
                    ?.let { "（$it）" } ?: "")
            val after = actionJson.optJSONObject("after")
            if (after != null) observedTexts = nodeTexts(after)
            val nextId = after?.optString("observation_id").orEmpty()
                .ifBlank { actionJson.optString("observation_id").orEmpty() }
            if (nextId.isNotBlank() && nextId != "null") {
                observationId = nextId
            } else if (index < route.pathSteps.lastIndex) {
                val refreshed = runCatching { observeWithRetry(entry) }.getOrNull()
                observationId = refreshed?.optString("observation_id").orEmpty()
                if (refreshed != null) observedTexts = nodeTexts(refreshed)
                if (observationId.isBlank() || observationId == "null") {
                    diagnostics += "第${index + 1}步后观察无节点 id"
                    if (!isSearchRoute) {
                        return partialResult(entry, route, method, completed,
                            route.pathSteps.drop(index + 1), params,
                            "动作后观察失效，已停在虚拟屏当前页；observe_screen 后按剩余步骤接手",
                            routeReason, diagnostics)
                    }
                    observationId = ""
                }
            }
        }
        // 验证目标页：动作后快照可能还是过渡页，未命中时再观察两次确认。
        var verified = isVerifiedLocal(route, params, observedTexts)
        var verifyAttempts = 0
        while (!verified && verifyAttempts < 2) {
            verifyAttempts++
            Thread.sleep(700)
            val refreshed = runCatching { observeWithRetry(entry) }.getOrNull() ?: break
            observedTexts = nodeTexts(refreshed)
            verified = isVerifiedLocal(route, params, observedTexts)
        }
        if (!verified) {
            // 1.6.7：无障碍空节点树判不了主页时，用透视树验证
            // （粉丝/获赞/博主名），透视证据足够即报 ok。
            val inspectVerified = verifyWithInspect(entry, route, params, diagnostics, "点卡后")
            if (inspectVerified != null) {
                observedTexts = inspectVerified
                verified = true
            }
        }
        if (!verified && isSearchRoute) {
            // 停错页自愈（1.6.4）：每轮先报页面状态；返回没落搜索页就
            // 重走搜索→输入→用户；候选为 0 先切用户 Tab/滚动再读树，
            // 不空重选、不盲点坐标进作品页。最多三轮，仍不过才 partial。
            val query = params["query"]?.trim().orEmpty()
            val triedCardKeys = mutableSetOf<String>()
            var lastEmptySignature = ""
            for (round in 1..3) {
                if (verified) break
                // 错页判定与验证共用 judgePage（1.6.9）：粉丝指数页一票
                // 否决须返回；已验证主页绝不返回重选。
                val roundJudgment = judgeTexts(route, params, observedTexts)
                diagnostics += "第${round}轮重选前页面判定：${roundJudgment.label}" +
                    "（verified=${roundJudgment.verified}、证据=${roundJudgment.evidence}、" +
                    "缺=${roundJudgment.missing}）"
                if (roundJudgment.verified) {
                    verified = true
                    break
                }
                val onSearchTabs = roundJudgment.kind in
                    setOf(PageKind.SEARCH_RESULTS, PageKind.USER_LIST)
                if (observedTexts.isNotEmpty() && !onSearchTabs) {
                    runCatching {
                        device.afterAction(device.pressKey(JSONObject().put("button", "BACK")))
                    }
                    Thread.sleep(900)
                    val back = runCatching { observeWithRetry(entry) }.getOrNull()
                    if (back != null) {
                        observedTexts = nodeTexts(back)
                        val backId = back.optString("observation_id").orEmpty()
                        if (backId.isNotBlank() && backId != "null") observationId = backId
                    }
                    if (isVerifiedLocal(route, params, observedTexts)) {
                        verified = true
                        break
                    }
                    diagnostics += "第${round}轮返回后页面状态：${pageStateLabel(observedTexts, query)}"
                    if (observedTexts.isNotEmpty() &&
                        observedTexts.none { it.trim() in setOf("综合", "视频", "用户") } &&
                        !looksLikeUserList(observedTexts, query) && query.isNotBlank()
                    ) {
                        // 返回没落搜索页（如回了信息流）：重走搜索路径，
                        // 不在错页空重选（1.6.3 候选恒 0 实证）。
                        diagnostics += "第${round}轮返回未落搜索页，重走搜索→输入→用户"
                        tapStep("搜索", observationId)
                        Thread.sleep(700)
                        typeStep(query, entry, diagnostics)
                        Thread.sleep(900)
                        val refreshed = runCatching { observeWithRetry(entry) }.getOrNull()
                        if (refreshed != null) {
                            observedTexts = nodeTexts(refreshed)
                            val rid = refreshed.optString("observation_id").orEmpty()
                            if (rid.isNotBlank() && rid != "null") observationId = rid
                        }
                    }
                }
                if (profileRoute && query.isNotBlank()) {
                    val ensured = ensureUserTab(
                        entry, observationId, query, observedTexts, diagnostics,
                    )
                    ensured.optJSONObject("after")?.let {
                        observedTexts = nodeTexts(it)
                        val eid = it.optString("observation_id").orEmpty()
                        if (eid.isNotBlank() && eid != "null") observationId = eid
                    }
                    if (ensured.optString("code") == "USER_TAB_NOT_CONFIRMED") {
                        diagnostics += "第${round}轮用户标签未切成功，不点综合页作品卡"
                        continue
                    }
                }
                var inspectResult = if (query.isNotBlank()) {
                    inspectTapUserCard(
                        entry, query, triedCardKeys, diagnostics, route, params,
                        observationId = observationId,
                    )
                } else {
                    null
                }
                if (inspectResult == null && query.isNotBlank() && profileRoute) {
                    // 候选为 0：滚动加载后重读透视树一次，不原样空重选。
                    val signature = observedTexts.joinToString("|").hashCode().toString()
                    if (signature == lastEmptySignature) {
                        diagnostics += "第${round}轮候选仍为 0 且页面未变，停止空重选"
                        break
                    }
                    lastEmptySignature = signature
                    diagnostics += "第${round}轮候选为 0，滚动加载后重读透视树"
                    runCatching {
                        device.afterAction(
                            device.pressKey(JSONObject().put("button", "DPAD_DOWN")),
                        )
                    }
                    Thread.sleep(700)
                    inspectResult = inspectTapUserCard(
                        entry, query, triedCardKeys, diagnostics, route, params,
                        observationId = observationId,
                    )
                    if (inspectResult == null &&
                        !looksLikeUserList(observedTexts, query)
                    ) {
                        diagnostics += "第${round}轮滚动后仍无用户卡候选，不盲点坐标"
                        continue
                    }
                }
                // 1.6.5：主页类重选同样只认透视严格选卡，不走文本包含匹配。
                val cardResult = inspectResult
                    ?: if (query.isNotBlank() && !profileRoute) {
                        tapStep(query, observationId, triedCardKeys)
                    } else {
                        null
                    }
                if (cardResult?.optBoolean("ok") != true && !profileRoute) {
                    val spots = listOf(120 to 250, 320 to 250, 320 to 380)
                    val spot = spots[(round - 1).coerceIn(0, spots.lastIndex)]
                    diagnostics += "第${round}轮坐标兜底点头像/昵称区 (${spot.first},${spot.second})"
                    coordinateTap(spot.first, spot.second)
                }
                Thread.sleep(900)
                val refreshed = runCatching { observeWithRetry(entry) }.getOrNull() ?: continue
                observedTexts = nodeTexts(refreshed)
                val refreshedId = refreshed.optString("observation_id").orEmpty()
                if (refreshedId.isNotBlank() && refreshedId != "null") observationId = refreshedId
                verified = isVerifiedLocal(route, params, observedTexts)
                if (!verified) {
                    val inspectVerified = verifyWithInspect(
                        entry, route, params, diagnostics, "第${round}轮重选后",
                    )
                    if (inspectVerified != null) {
                        observedTexts = inspectVerified
                        verified = true
                    }
                }
                diagnostics += "第${round}轮重选卡片后 verified=$verified" +
                    " 页面状态：${pageStateLabel(observedTexts, query)}" +
                    " 命中 ${verifyHitsLocal(route.verifyTexts, observedTexts)}"
            }
        }
        if (!verified) {
            val hits = verifyHitsLocal(route.verifyTexts, observedTexts)
            val finalJudgment = judgeTexts(route, params, observedTexts)
            diagnostics += "最终判定：页面=${finalJudgment.label}、证据=${finalJudgment.evidence}、" +
                "缺=${finalJudgment.missing}" +
                (finalJudgment.veto?.let { "、否决=$it" } ?: "")
            return partialResult(
                entry, route, method, completed,
                listOf("确认已到达「${route.title}」（应看到 ${route.verifyTexts.joinToString("、")}）"),
                params,
                "路径步骤已走完，但当前页未验证到目标页特征" +
                    "（应看到 ${route.verifyTexts.joinToString("、")}，实际命中 ${hits.ifEmpty { listOf("无") }.joinToString("、")}），" +
                    "未报成功、未记录。已停在虚拟屏当前页；observe_screen 确认后手动点目标卡片，" +
                    "走通后 app_knowledge_record 记录，不要切主屏",
                routeReason, diagnostics,
                directErrorReason = listOf(
                    if (activeDeeplinkFailures.isNotEmpty()) {
                        "深链失败项：${activeDeeplinkFailures.joinToString("；")}"
                    } else {
                        ""
                    },
                    "path_search未验证主页：页面=${finalJudgment.label}，" +
                        "缺${finalJudgment.missing.joinToString("、")}" +
                        (finalJudgment.veto?.let { "，$it" } ?: ""),
                ).filter { it.isNotBlank() }.joinToString("；"),
            )
        }
        val outcome = recordSuccessWithFallback(
            context, entry, route.id, route.title,
            route.deeplinkTemplate, route.pathSteps,
            note = "路径复跑成功",
        )
        return directResult(
            entry, route, method = method, ok = true, confirmed = true,
            recorded = outcome.file != null, detail = launchDetail,
            routeReason = routeReason,
            note = "已在虚拟屏按记录路径到达「${route.title}」并验证目标页特征" +
                if (outcome.file != null) {
                    "，成功路径已记录；observe_screen 确认目标页内容后继续"
                } else {
                    "，但成功路径记录失败（${outcome.reason}）；observe_screen 确认目标页内容后继续"
                },
            completedSteps = completed,
            diagnostics = diagnostics,
        )
    }

    /** 观察虚拟屏：应用刚打开时节点可能为空/还是闪屏，短暂重试，不把空观察当失败抛给模型。 */
    private fun observeWithRetry(entry: AppKnowledgeEntry): JSONObject? {
        var latest: JSONObject? = null
        repeat(3) { attempt ->
            val observed = device.observeScreen(
                JSONObject().put("max_nodes", 120), guiGeneration(),
            )
            latest = runCatching { JSONObject(observed.content) }.getOrNull()
            val json = latest
            val observationId = json?.optString("observation_id").orEmpty()
            val nodeCount = json?.optJSONArray("ui_nodes")?.length() ?: 0
            if (json?.optBoolean("ok") == true &&
                observationId.isNotBlank() && observationId != "null" && nodeCount > 0
            ) {
                return json
            }
            if (attempt < 2) Thread.sleep(700)
        }
        return latest
    }

    /**
     * 1.6.3 透视选卡：app_inspect view_tree 读目标应用全部节点（无障碍观察为空时
     * 透视仍能读到搜索页节点，真机 119 节点实证），枚举含目标名的候选，
     * 排除已点失败签名与视频行，优先带「粉丝」的用户卡/精确昵称，
     * 按 bounds 中心以 screen 坐标点昵称区（关吸附，防吸到视频区）。
     * 透视未开启/被拦/无候选返回 null，调用方退回节点与坐标兜底，不假成功。
     */
    /** 搜索输入框节点：editable，或 view_id/类名带搜索输入特征（et_search_kw 等）。 */
    private fun isSearchInputNode(node: JSONObject): Boolean {
        if (node.optBoolean("editable")) return true
        val viewId = node.optString("view_id").lowercase()
        val className = node.optString("class_name").lowercase()
        return "et_search" in viewId || "search_kw" in viewId ||
            ("edittext" in className && "search" in viewId)
    }

    private fun isSearchInputNode(node: InspectNodeLocal): Boolean {
        if (node.editable) return true
        val viewId = node.viewId.lowercase()
        val className = node.className.lowercase()
        return "et_search" in viewId || "search_kw" in viewId ||
            ("edittext" in className && "search" in viewId)
    }

    private fun boundsIntersect(
        left: Int, top: Int, right: Int, bottom: Int, box: IntArray,
    ): Boolean = left < box[2] && right > box[0] && top < box[3] && bottom > box[1]

    /**
     * 选卡（1.6.9 真修）：按 view_id 精确取昵称(tb_)/抖音号(5ji)/头像
     * 三件套，遍历全树扁平收集，不爬 RecyclerView 子树、不按 Y 邻近
     * 猜行内节点；行 FrameLayout（昵称祖先行框）为点击目标。
     * 搜索框丢弃逻辑保留：候选/行框与输入框相交或落在顶栏区一律丢弃。
     * 无 view_id 昵称节点时退精确文本候选并诊断（旧版/非抖音页面），
     * 仍只认昵称精确，绝不点包含匹配作品行。
     */
    private fun inspectTapUserCard(
        entry: AppKnowledgeEntry,
        query: String,
        triedCardKeys: MutableSet<String>,
        diagnostics: MutableList<String>,
        route: AppRoute? = null,
        params: Map<String, String> = emptyMap(),
        observationId: String = "",
    ): JSONObject? {
        val tree = inspectTreeJson(entry)
        if (tree == null) {
            diagnostics += "透视选卡不可用，退回节点选卡"
            // 无障碍节点选卡兜底：透视不可用（未开启/被拦）时仍按同一次观察
            // 的节点文本点卡；点位结果照旧由 verify_texts 与重选自愈把关，
            // 不因透视缺失把整条路径停在用户列表。
            if (observationId.isNotBlank()) {
                return tapStep(query, observationId, triedCardKeys)
            }
            return null
        }
        val nodes = parseInspectNodes(tree)
        val byIndex = nodes.associateBy { it.index }
        // 搜索框 bounds/顶栏底边：候选与行框丢弃判定（保留 1.6.9 逻辑）。
        val inputBoxes = nodes.filter {
            (it.editable || isSearchInputNode(it)) &&
                it.right > it.left && it.bottom > it.top
        }
        val topBarBottom = inputBoxes.maxOfOrNull { it.bottom } ?: 0
        fun discardReason(node: InspectNodeLocal): String? = when {
            isSearchInputNode(node) || node.editable -> "搜索输入框本身"
            inputBoxes.any {
                boundsIntersect(node.left, node.top, node.right, node.bottom,
                    intArrayOf(it.left, it.top, it.right, it.bottom))
            } -> "与搜索框 bounds 相交"
            topBarBottom > 0 && node.bottom <= topBarBottom -> "落在顶栏区"
            node.right <= node.left || node.bottom <= node.top -> "bounds 无效"
            else -> null
        }
        // 昵称祖先行框：沿 parent 链找最近的 FrameLayout 行框
        // （宽>=500、高 100..700、非搜索框/顶栏）；无 FrameLayout 时
        // 取同尺寸约束下最宽祖先；再无则用昵称节点自身 bounds。
        fun rowFrameOf(nickname: InspectNodeLocal): InspectNodeLocal {
            var cursor = byIndex[nickname.parent]
            var hops = 0
            var widest: InspectNodeLocal? = null
            while (cursor != null && hops < 12) {
                val node = cursor
                val height = node.bottom - node.top
                val width = node.right - node.left
                if (discardReason(node) == null && width >= 500 && height in 100..700) {
                    if (node.className.endsWith("FrameLayout")) return node
                    if (widest == null || width > widest.right - widest.left) widest = node
                }
                cursor = byIndex[node.parent]
                hops++
            }
            return widest ?: nickname
        }
        data class Card(
            val nickname: InspectNodeLocal,
            val douyinId: InspectNodeLocal?,
            val avatar: InspectNodeLocal?,
            val row: InspectNodeLocal,
            val structural: Boolean,
        ) {
            val trioCount: Int get() =
                1 + (if (douyinId != null) 1 else 0) + (if (avatar != null) 1 else 0)
            val key: String get() =
                "${nickname.label.trim()}|${row.centerX / 40}|${row.centerY / 40}"
        }
        // 三件套全树扁平收集（不递归任何容器子树）。
        val douyinIdNodes = nodes.filter {
            it.visible && discardReason(it) == null &&
                (isDouyinIdViewId(it.viewId) || it.label.startsWith("抖音号"))
        }
        val avatarNodes = nodes.filter {
            it.visible && discardReason(it) == null && isAvatarViewId(it.viewId)
        }
        fun cardFor(nickname: InspectNodeLocal, structural: Boolean): Card {
            val row = rowFrameOf(nickname)
            fun insideRow(node: InspectNodeLocal): Boolean =
                node.centerX in row.left..row.right && node.centerY in row.top..row.bottom
            return Card(
                nickname = nickname,
                douyinId = douyinIdNodes.firstOrNull { insideRow(it) },
                avatar = avatarNodes.firstOrNull { insideRow(it) },
                row = row,
                structural = structural,
            )
        }
        val structuralNicknames = nodes.filter {
            it.visible && isNicknameViewId(it.viewId) &&
                isExactNicknameLabel(it.label, query)
        }
        val cards = mutableListOf<Card>()
        for (nickname in structuralNicknames) {
            val reason = discardReason(nickname)
            if (reason != null) {
                diagnostics += "透视候选丢弃「${nickname.label}」" +
                    "view_id=${nickname.viewIdSuffix} 原因：$reason"
                continue
            }
            cards += cardFor(nickname, structural = true)
        }
        if (cards.isEmpty()) {
            // 无 tb_ 昵称节点：退精确文本候选（带粉丝的用户卡优先），诊断写明。
            val textCandidates = nodes.filter {
                it.visible && it.label.contains(query)
            }
            for (node in textCandidates) {
                val reason = discardReason(node)
                if (reason != null) {
                    diagnostics += "透视候选丢弃「${node.label}」" +
                        "bounds=[${node.left},${node.top},${node.right},${node.bottom}] 原因：$reason"
                }
            }
            val exact = textCandidates.filter {
                discardReason(it) == null && isExactNicknameLabel(it.label, query)
            }.sortedWith(
                compareByDescending<InspectNodeLocal> { it.label.contains("粉丝") }
                    .thenBy { it.top },
            )
            diagnostics += "透视选卡：无 view_id(tb_) 昵称节点，退精确文本候选 ${exact.size} 个" +
                "（候选昵称 ${textCandidates.map { it.label.trim() }.distinct().take(8)}）"
            exact.forEach { cards += cardFor(it, structural = false) }
        }
        val fresh = cards.filter { card ->
            card.key !in triedCardKeys &&
                !CARD_TAP_SPOTS.all { spot -> "${card.key}#$spot" in triedCardKeys }
        }
        val picked = fresh.sortedWith(
            compareByDescending<Card> { it.structural }
                .thenByDescending { it.trioCount }
                .thenBy { it.row.top },
        ).firstOrNull()
        diagnostics += "透视选卡：节点 ${tree.optInt("total_nodes")}、" +
            "结构卡 ${cards.count { it.structural }}、候选卡 ${cards.size}、" +
            "已排除 ${triedCardKeys.size}、选中 ${picked?.nickname?.label ?: "无"}" +
            (picked?.let {
                "、三件套 昵称=${it.nickname.viewIdSuffix.ifBlank { "(文本)" }}" +
                    " 抖音号=${it.douyinId?.viewIdSuffix ?: "缺"}" +
                    " 头像=${it.avatar?.viewIdSuffix ?: "缺"}" +
                    "、行框 ${it.row.className.substringAfterLast('.')}" +
                    " bounds=[${it.row.left},${it.row.top},${it.row.right},${it.row.bottom}]"
            } ?: "")
        picked ?: return null
        val fansNode = nodes.firstOrNull {
            it.visible && it.label.contains("粉丝") &&
                it.centerX in picked.row.left..picked.row.right &&
                it.centerY in picked.row.top..picked.row.bottom
        }
        val rowWidth = (picked.row.right - picked.row.left).coerceAtLeast(1)
        val spots = listOf(
            "row_frame" to (picked.row.centerX to picked.row.centerY),
            "avatar" to (picked.avatar?.let { it.centerX to it.centerY }
                ?: (picked.row.left + rowWidth * 12 / 100 to picked.nickname.centerY)),
            "nickname" to (picked.nickname.centerX to picked.nickname.centerY),
            "fans_row" to (fansNode?.let { it.centerX to it.centerY }
                ?: (picked.row.centerX to picked.nickname.centerY + 40)),
        )
        var lastResult: JSONObject? = null
        val tappedCoordinates = mutableSetOf<Pair<Int, Int>>()
        for ((spotName, spot) in spots) {
            val spotKey = "${picked.key}#$spotName"
            if (spotKey in triedCardKeys) {
                diagnostics += "点卡点位 $spotName (${spot.first},${spot.second}) 已试过，跳过"
                continue
            }
            triedCardKeys += spotKey
            // 同坐标点位（row_frame 与 nickname 常重合）只真点一次，但四个
            // 点位键都要记账，否则 CARD_TAP_SPOTS 永远凑不齐导致同一张卡
            // 被反复选中、重选空转。
            if (!tappedCoordinates.add(spot)) {
                diagnostics += "点卡点位 $spotName 与已试点位同坐标，跳过重复点击"
                continue
            }
            diagnostics += "点卡点位 $spotName (${spot.first},${spot.second})" +
                " 候选「${picked.nickname.label}」"
            val tapped = runCatching {
                JSONObject(
                    device.afterAction(
                        device.tap(
                            JSONObject()
                                .put("x", spot.first)
                                .put("y", spot.second)
                                .put("coordinate_space", "screen")
                                .put("snap_to_element", false),
                        ),
                    ).content,
                )
            }.getOrNull()?.takeIf { it.optBoolean("ok") }
            if (tapped == null) {
                diagnostics += "点卡点位 $spotName 点击未成功，换点位"
                continue
            }
            lastResult = tapped
            Thread.sleep(900)
            // 点后判定与验证共用 judgePage：主页确认停手；粉丝指数页
            // 一票否决停手交重选返回；仍在搜索/用户列表才换点位；
            // 已离开列表的未知页停手不在新页乱点。
            val afterTree = inspectTreeJson(entry)
            val afterNodes = parseInspectNodes(afterTree)
            val afterTexts = afterNodes.filter { it.visible }
                .flatMap { listOf(it.text, it.desc) }
                .map { it.trim() }.filter { it.isNotEmpty() && it != "null" }
            val judgment = judgePage(
                afterNodes, afterTexts, query,
                route?.verifyTexts ?: listOf("关注", "粉丝", "获赞"),
                route?.let { isProfileRoute(it) } ?: true,
            )
            diagnostics += "点卡 $spotName 后判定：页面=${judgment.label}、" +
                "verified=${judgment.verified}、证据=${judgment.evidence}、缺=${judgment.missing}"
            when {
                judgment.verified -> return tapped.put("code", "CARD_TAP_VERIFIED")
                judgment.kind == PageKind.FAN_INDEX -> {
                    diagnostics += "点卡落粉丝指数页，一票否决，停止换点位交重选返回"
                    return tapped.put("code", "CARD_TAP_FAN_INDEX")
                }
                judgment.kind in setOf(PageKind.SEARCH_RESULTS, PageKind.USER_LIST) ->
                    diagnostics += "点卡 $spotName 后仍在${judgment.label}，换点位重试"
                afterNodes.isNotEmpty() -> {
                    diagnostics += "点卡 $spotName 后已离开搜索页（${judgment.label}）" +
                        "但未验证主页，停止换点位交验证判定"
                    return tapped
                }
                else -> diagnostics += "点卡 $spotName 后透视无节点，换点位重试"
            }
        }
        return lastResult
    }

    private data class DeeplinkProbe(
        val uri: String,
        val opened: JSONObject,
        val judgment: PageJudgment?,
        val failure: String?,
    )

    /**
     * 深链探测（1.6.9 真修）：发起前先写诊断（异常进 catch 也不丢），
     * 发起→落页包名/window/Activity（detail 有则记）→[judgePage] 判定
     * 全程留痕；失败项进 activeDeeplinkFailures 供 direct_error_reason
     * 写具体失败项，失败才由调用方回退 path_search。
     */
    private fun probeDeeplink(
        entry: AppKnowledgeEntry,
        route: AppRoute,
        params: Map<String, String>,
        uri: String,
        diagnostics: MutableList<String>,
        expectSearchPage: Boolean = false,
    ): DeeplinkProbe {
        activeStage = "深链发起 $uri"
        diagnostics += "深链发起 $uri（display=virtual，包名 ${entry.packageName}）"
        clearObservation()
        val opened = JSONObject(
            device.openUri(
                JSONObject()
                    .put("uri", uri)
                    .put("package_name", entry.packageName)
                    .put("display", "virtual"),
            ),
        )
        val degraded = opened.has("degraded_from_code")
        val activity = listOf("activity", "component", "current_activity", "foreground_package")
            .firstNotNullOfOrNull { key ->
                opened.optString(key).takeIf { it.isNotBlank() && it != "null" }
            }
        diagnostics += "深链发起结果 $uri：ok=${opened.optBoolean("ok")}" +
            " code=${opened.optString("code")} degraded=$degraded" +
            " launch_status=${opened.optString("launch_status")}" +
            (activity?.let { " activity=$it" } ?: "")
        if (!opened.optBoolean("ok") || degraded) {
            val failure = "深链 $uri 未拉起目标页（ok=${opened.optBoolean("ok")}、" +
                "code=${opened.optString("code").ifBlank { "(无)" }}、degraded=$degraded）"
            activeDeeplinkFailures += failure
            diagnostics += "深链判定 $uri：失败，$failure"
            return DeeplinkProbe(uri, opened, null, failure)
        }
        Thread.sleep(900)
        val tree = inspectTreeJson(entry)
        val nodes = parseInspectNodes(tree)
        val texts = nodes.filter { it.visible }
            .flatMap { listOf(it.text, it.desc) }
            .map { it.trim() }.filter { it.isNotEmpty() && it != "null" }
        val judgment = judgePage(
            nodes, texts, params["query"]?.trim().orEmpty(),
            route.verifyTexts, isProfileRoute(route),
        )
        diagnostics += "深链落页 $uri：包名=${tree?.optString("package_name")?.ifBlank { "(读不到)" } ?: "(透视不可用)"}" +
            " window_id=${tree?.optInt("window_id") ?: -1}、页面=${judgment.label}、" +
            "verified=${judgment.verified}、证据=${judgment.evidence}、缺=${judgment.missing}" +
            (judgment.veto?.let { "、否决=$it" } ?: "")
        val landed = if (expectSearchPage) {
            judgment.verified || judgment.kind in
                setOf(PageKind.SEARCH_RESULTS, PageKind.USER_LIST)
        } else {
            judgment.verified
        }
        if (landed) return DeeplinkProbe(uri, opened, judgment, null)
        val failure = if (expectSearchPage) {
            "搜索深链 $uri 落页${judgment.label}，未落搜索页"
        } else {
            "深链 $uri 落页${judgment.label}，未验证到目标页（缺${judgment.missing.joinToString("、")}）"
        }
        activeDeeplinkFailures += failure
        diagnostics += "深链判定 $uri：失败，$failure"
        return DeeplinkProbe(uri, opened, judgment, failure)
    }

    /**
     * 透视验证主页：与错页判定共用 [judgePage] 结构判定（昵称 tb_/
     * 抖音号 5ji view_id、获赞+粉丝独立统计节点、作品tab selected、
     * 粉丝指数一票否决）。命中返回透视文本，未命中返回 null；
     * 诊断写证据与缺项，不靠纯文本命中数自相矛盾。
     */
    private fun verifyWithInspect(
        entry: AppKnowledgeEntry,
        route: AppRoute,
        params: Map<String, String>,
        diagnostics: MutableList<String>,
        label: String,
    ): List<String>? {
        repeat(3) { attempt ->
            val tree = inspectTreeJson(entry)
            if (tree == null) {
                diagnostics += "$label 透视验证不可用"
                return null
            }
            val nodes = parseInspectNodes(tree)
            val texts = nodes.filter { it.visible }
                .flatMap { listOf(it.text, it.desc) }
                .map { it.trim() }.filter { it.isNotEmpty() && it != "null" }
            val judgment = judgePage(
                nodes, texts, params["query"]?.trim().orEmpty(),
                route.verifyTexts, isProfileRoute(route),
            )
            diagnostics += "$label 透视验证：节点 ${nodes.size}、页面=${judgment.label}、" +
                "verified=${judgment.verified}、证据=${judgment.evidence}、" +
                "缺=${judgment.missing}" +
                (judgment.veto?.let { "、否决=$it" } ?: "")
            if (judgment.verified) return texts
            if (attempt < 2) Thread.sleep(700)
        }
        return null
    }

    /** 透视树 JSON（含 package_name/window_id，供深链落页诊断）；不可用 null。 */
    private fun inspectTreeJson(entry: AppKnowledgeEntry?): JSONObject? {
        entry ?: return null
        val raw = runCatching {
            device.inspectViewTree(
                JSONObject().put("action", "view_tree")
                    .put("package_name", entry.packageName),
            )
        }.getOrNull() ?: return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return json.takeIf { it.optBoolean("ok") }
    }

    /**
     * 解析透视树为结构节点（2.2.1 分批取全）：合并 nodes 富节点 +
     * skeleton 骨架 + text_skeleton 文字骨架（类名查 classes 表），
     * 祖先行框 parent 链与 bounds 全量保留，选卡/判页不因压缩丢节点。
     * 富节点字段名以 AppInspectTool.nodeJson 为准，缺省字段按默认值还原。
     */
    private fun parseInspectNodes(tree: JSONObject?): List<InspectNodeLocal> {
        tree ?: return emptyList()
        val classes = tree.optJSONArray("classes")
        fun classOfIdx(idx: Int): String = classes?.optString(idx).orEmpty()
        return buildList {
            val array = tree.optJSONArray("nodes")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val node = array.optJSONObject(i) ?: continue
                    val bounds = node.optJSONArray("bounds")
                    fun text(key: String): String =
                        node.optString(key).takeIf { it != "null" }.orEmpty()
                    add(
                        InspectNodeLocal(
                            index = node.optInt("index", i),
                            parent = node.optInt("parent", -1),
                            className = text("class_name"),
                            viewId = text("view_id"),
                            text = text("text"),
                            desc = text("desc"),
                            left = bounds?.optInt(0) ?: 0,
                            top = bounds?.optInt(1) ?: 0,
                            right = bounds?.optInt(2) ?: 0,
                            bottom = bounds?.optInt(3) ?: 0,
                            visible = node.optBoolean("visible", true),
                            clickable = node.optBoolean("clickable"),
                            selected = node.optBoolean("selected"),
                            checked = if (node.has("checked") && !node.isNull("checked")) {
                                node.optBoolean("checked")
                            } else {
                                null
                            },
                            editable = node.optBoolean("editable"),
                        ),
                    )
                }
            }
            val skeleton = tree.optJSONArray("skeleton")
            if (skeleton != null) {
                for (i in 0 until skeleton.length()) {
                    val row = skeleton.optJSONArray(i) ?: continue
                    if (row.length() < 8) continue
                    add(
                        InspectNodeLocal(
                            index = row.optInt(0),
                            parent = row.optInt(1, -1),
                            className = classOfIdx(row.optInt(3, -1)),
                            viewId = row.optString(10),
                            text = "",
                            desc = "",
                            left = row.optInt(4),
                            top = row.optInt(5),
                            right = row.optInt(6),
                            bottom = row.optInt(7),
                            clickable = row.optInt(8, 0) and 1 != 0,
                        ),
                    )
                }
            }
            val textSkeleton = tree.optJSONArray("text_skeleton")
            if (textSkeleton != null) {
                for (i in 0 until textSkeleton.length()) {
                    val row = textSkeleton.optJSONArray(i) ?: continue
                    if (row.length() < 10) continue
                    add(
                        InspectNodeLocal(
                            index = row.optInt(0),
                            parent = row.optInt(1, -1),
                            className = classOfIdx(row.optInt(3, -1)),
                            viewId = row.optString(11),
                            text = row.optString(4),
                            desc = "",
                            left = row.optInt(6),
                            top = row.optInt(7),
                            right = row.optInt(8),
                            bottom = row.optInt(9),
                            clickable = row.optInt(10, 0) and 1 != 0,
                        ),
                    )
                }
            }
        }.sortedBy { it.index }
    }

    /** 透视读树点精确文本节点（如「用户」标签）：取最靠上一个，screen 坐标点中心。 */
    private fun inspectTapExactText(
        entry: AppKnowledgeEntry,
        text: String,
        diagnostics: MutableList<String>,
    ): Boolean {
        val raw = runCatching {
            device.inspectViewTree(
                JSONObject().put("action", "view_tree")
                    .put("package_name", entry.packageName),
            )
        }.getOrNull() ?: return false
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (json.optBoolean("ok") != true) {
            diagnostics += "透视点「$text」不可用（${json.optString("code")}）"
            return false
        }
        val nodes = json.optJSONArray("nodes") ?: return false
        var best: CandidateLocal? = null
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            if (!node.optBoolean("visible", true)) continue
            val label = listOf(node.optString("text"), node.optString("desc"))
                .firstOrNull { it.isNotBlank() && it != "null" }?.trim().orEmpty()
            if (label != text) continue
            val bounds = node.optJSONArray("bounds") ?: continue
            if (bounds.length() < 4) continue
            val l = bounds.optInt(0); val t = bounds.optInt(1)
            val r = bounds.optInt(2); val b = bounds.optInt(3)
            if (r <= l || b <= t) continue
            val cand = CandidateLocal(node.optInt("index", i), label, (l + r) / 2, (t + b) / 2)
            if (best == null || cand.centerY < best!!.centerY) best = cand
        }
        val picked = best ?: run {
            diagnostics += "透视树无「$text」标签节点（节点 ${json.optInt("total_nodes")}）"
            return false
        }
        diagnostics += "透视点「$text」标签 (${picked.centerX},${picked.centerY})"
        return runCatching {
            JSONObject(device.afterAction(device.tap(
                JSONObject().put("x", picked.centerX).put("y", picked.centerY)
                    .put("coordinate_space", "screen").put("snap_to_element", false),
            )).content).optBoolean("ok")
        }.getOrDefault(false)
    }

    /**
     * 1.6.4「用户」标签必选：节点点→透视坐标点→标签行坐标点，逐法点后
     * 观察核对已在用户列表（目标名+粉丝/用户选中态）。返回 code：
     * USER_TAB_CONFIRMED 已核对；USER_TAB_ATTEMPTED 已点但空树无法核对
     * （后续只认粉丝卡/坐标首卡+verify 把关）；USER_TAB_NOT_CONFIRMED
     * 未切成功，调用方禁止在综合页点作品卡。
     */
    private fun ensureUserTab(
        entry: AppKnowledgeEntry,
        observationId: String,
        query: String,
        currentTexts: List<String>,
        diagnostics: MutableList<String>,
    ): JSONObject {
        fun result(code: String, after: JSONObject?): JSONObject =
            JSONObject().put("ok", code != "USER_TAB_NOT_CONFIRMED").put("code", code)
                .put("message", "用户标签：$code")
                .also { if (after != null) it.put("after", after) }
        diagnostics += "切「用户」前页面状态：${pageStateLabel(currentTexts, query)}" +
            "、当前标签 ${currentTexts.map { it.trim() }.filter { it in setOf("综合", "视频", "用户") }.distinct()}"
        if (looksLikeUserList(currentTexts, query)) {
            diagnostics += "已在用户列表，不重复点「用户」"
            return result("USER_TAB_CONFIRMED", null)
        }
        // 1) 节点点
        val nodeTap = tapStep("用户", observationId, requireUserTab = true)
        if (nodeTap?.optBoolean("ok") == true) {
            Thread.sleep(700)
            val after = runCatching { observeWithRetry(entry) }.getOrNull()
            val texts = after?.let { nodeTexts(it) }.orEmpty()
            if (looksLikeUserList(texts, query)) {
                diagnostics += "节点点「用户」后已核对用户列表"
                return result("USER_TAB_CONFIRMED", after)
            }
            if (texts.isEmpty()) return result("USER_TAB_ATTEMPTED", after)
            diagnostics += "节点点「用户」后仍在${pageStateLabel(texts, query)}，换透视点"
        }
        // 2) 透视坐标点
        if (inspectTapExactText(entry, "用户", diagnostics)) {
            Thread.sleep(700)
            val after = runCatching { observeWithRetry(entry) }.getOrNull()
            val texts = after?.let { nodeTexts(it) }.orEmpty()
            if (looksLikeUserList(texts, query)) {
                diagnostics += "透视点「用户」后已核对用户列表"
                return result("USER_TAB_CONFIRMED", after)
            }
            if (texts.isEmpty()) return result("USER_TAB_ATTEMPTED", after)
            diagnostics += "透视点「用户」后仍在${pageStateLabel(texts, query)}，换标签行坐标"
        }
        // 3) 标签行坐标（综合/视频/用户横排，逐个点位点后核对）
        for ((x, y) in listOf(360 to 185, 280 to 185, 440 to 185)) {
            if (coordinateTap(x, y) == null) continue
            Thread.sleep(700)
            val after = runCatching { observeWithRetry(entry) }.getOrNull()
            val texts = after?.let { nodeTexts(it) }.orEmpty()
            when {
                looksLikeUserList(texts, query) -> {
                    diagnostics += "坐标($x,$y)点「用户」后已核对用户列表"
                    return result("USER_TAB_CONFIRMED", after)
                }
                texts.isEmpty() -> return result("USER_TAB_ATTEMPTED", after)
                texts.any { it.trim() in setOf("综合", "视频", "用户") } ->
                    diagnostics += "坐标($x,$y)未切到用户列表，换点位"
                else -> {
                    diagnostics += "坐标($x,$y)后落${pageStateLabel(texts, query)}，停坐标猜测"
                    return result("USER_TAB_NOT_CONFIRMED", after)
                }
            }
        }
        diagnostics += "「用户」标签未切成功，禁止在综合页点作品卡"
        return result("USER_TAB_NOT_CONFIRMED", null)
    }

    /**
     * 点节点步骤：文本歧义时按候选挑选（搜索入口靠上靠右、用户卡片靠上）用 index 重试；
     * 文本未出现时先等它出现（如搜索结果「用户」标签加载慢）再重新观察重试一次。
     */
    private fun tapStep(
        step: String,
        observationId: String,
        excludeKeys: MutableSet<String>? = null,
        requireUserTab: Boolean = false,
    ): JSONObject? {
        val first = runCatching {
            JSONObject(
                device.afterAction(
                    device.tapElement(
                        JSONObject().put("text", step).put("observation_id", observationId),
                    ),
                ).content,
            )
        }.getOrNull()
        if (first?.optBoolean("ok") == true) return first
        return when (first?.optString("code")) {
            "AMBIGUOUS_TEXT_MATCH" -> {
                val candidates = first?.optJSONArray("candidates")?.let { array ->
                    (0 until array.length()).mapNotNull { i ->
                        val item = array.optJSONObject(i) ?: return@mapNotNull null
                        val center = item.optJSONObject("center")
                        CandidateLocal(
                            index = item.optInt("index", -1),
                            label = item.optString("label"),
                            centerX = center?.optInt("x") ?: 0,
                            centerY = center?.optInt("y") ?: 0,
                        ).takeIf { it.index >= 0 }
                    }
                }.orEmpty()
                val picked = pickCandidateLocal(step, candidates, excludeKeys.orEmpty())
                    ?: return first
                excludeKeys?.add(candidateKey(picked))
                val retryObservationId = first?.optString("observation_id")
                    ?.takeIf { it.isNotBlank() && it != "null" } ?: observationId
                runCatching {
                    JSONObject(
                        device.afterAction(
                            device.tapElement(
                                JSONObject()
                                    .put("index", picked.index)
                                    .put("observation_id", retryObservationId),
                            ),
                        ).content,
                    )
                }.getOrNull() ?: first
            }
            "TEXT_NOT_FOUND", "STALE_OBSERVATION", "NO_OBSERVATION" -> {
                runCatching {
                    device.waitForText(
                        JSONObject().put("text", step).put("timeout_ms", 5_000),
                    )
                }
                val refreshed = runCatching {
                    device.observeScreen(JSONObject().put("max_nodes", 120), guiGeneration())
                }.getOrNull()
                val refreshedId = refreshed?.let {
                    runCatching { JSONObject(it.content) }.getOrNull()
                        ?.optString("observation_id").orEmpty()
                }.orEmpty()
                if (refreshedId.isBlank() || refreshedId == "null") {
                    coordinateTapFallback(step, first, requireUserTab)
                } else {
                    val retried = runCatching {
                        JSONObject(
                            device.afterAction(
                                device.tapElement(
                                    JSONObject()
                                        .put("text", step)
                                        .put("observation_id", refreshedId),
                                ),
                            ).content,
                        )
                    }.getOrNull()
                    if (retried?.optBoolean("ok") == true) {
                        retried
                    } else {
                        coordinateTapFallback(step, retried ?: first, requireUserTab)
                    }
                }
            }
            else -> coordinateTapFallback(step, first, requireUserTab)
        }
    }

    /**
     * 节点树为空（自绘/WebView 搜索页）时的第 5 级视觉坐标兜底：
     * 「用户」标签找不到就跳过（综合页首屏常直接是用户卡片，真机证据）；
     * 目标卡片按首张结果卡位置坐标点击。点错由 verify_texts 兜底不报成功。
     * 全程虚拟屏坐标（normalized 0–999），绝不落主屏。
     */
    private fun coordinateTapFallback(
        step: String,
        first: JSONObject?,
        requireUserTab: Boolean = false,
    ): JSONObject? {
        val code = first?.optString("code").orEmpty()
        if (code !in setOf(
                "TEXT_NOT_FOUND", "STALE_OBSERVATION", "NO_OBSERVATION",
                "OBSERVATION_ID_REQUIRED", "STALE_NODE", "",
            )
        ) {
            return first
        }
        if (step.trim() == "用户") {
            // 1.6.4：主页类路径「用户」必选，找不到绝不跳过后在综合页
            // 点作品卡（1.6.3 实证）；返回失败由 ensureUserTab 换点法。
            if (requireUserTab) return first
            return JSONObject()
                .put("ok", true)
                .put("code", "OPTIONAL_STEP_SKIPPED")
                .put("message", "未找到「用户」标签，已跳过，直接点目标卡片")
        }
        if (step.trim() == "搜索") {
            // 空节点树找不到搜索入口：坐标点右上搜索图标；若已在搜索页，
            // 该点位是搜索提交键，同样停留在搜索结果语境，后续输入/点卡继续。
            return coordinateTap(920, 110) ?: JSONObject()
                .put("ok", true)
                .put("code", "OPTIONAL_STEP_SKIPPED")
                .put("message", "未找到「搜索」入口，可能已在搜索页，继续输入/点卡片")
        }
        if (step.trim() in setOf("首页", "取消")) return first
        return coordinateTap(485, 265) ?: first
    }

    /** normalized 坐标点击（虚拟屏），返回带动作后快照的结果；失败返回 null。 */
    private fun coordinateTap(x: Int, y: Int): JSONObject? = runCatching {
        JSONObject(
            device.afterAction(
                device.tap(
                    JSONObject()
                        .put("x", x)
                        .put("y", y)
                        .put("coordinate_space", "normalized"),
                ),
            ).content,
        )
    }.getOrNull()?.takeIf { it.optBoolean("ok") }

    private data class SearchBox(val text: String, val bounds: IntArray?)

    /** 透视节点数组；不可用返回 null。 */
    private fun inspectNodes(entry: AppKnowledgeEntry?): JSONArray? =
        inspectTreeJson(entry)?.optJSONArray("nodes")

    /**
     * 读搜索框（1.6.6）：editable 节点存在即返回（文本可为空串=已验证
     * 为空）；透视不可用/无 editable 返回 null（读不到，不假报为空）。
     */
    private fun readSearchBox(entry: AppKnowledgeEntry?): SearchBox? {
        val nodes = inspectNodes(entry) ?: return null
        var best: SearchBox? = null
        var bestTop = Int.MAX_VALUE
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            if (!node.optBoolean("editable")) continue
            val rawText = node.optString("text")
            val text = if (rawText == "null") "" else rawText.trim()
            val b = node.optJSONArray("bounds")
            val bounds = if (b != null && b.length() >= 4) {
                intArrayOf(b.optInt(0), b.optInt(1), b.optInt(2), b.optInt(3))
            } else null
            val top = bounds?.get(1) ?: Int.MAX_VALUE
            if (node.optBoolean("focused")) return SearchBox(text, bounds)
            if (top < bestTop) { bestTop = top; best = SearchBox(text, bounds) }
        }
        return best
    }

    private fun readSearchBoxText(entry: AppKnowledgeEntry?): String? =
        readSearchBox(entry)?.text

    /**
     * 真清空搜索框（1.6.6）：逐法尝试，每法后读框验证为空才算成功。
     * 1.6.5 实证：框内残留「曲阜王声相声」时粘贴变追加、typeText 空
     * 文本清空未生效又没验证，最终污染词被提交。清不掉返回 false，
     * 调用方绝不在残留文本上追加、绝不提交污染词。
     */
    private fun clearSearchBox(
        entry: AppKnowledgeEntry?,
        diagnostics: MutableList<String>?,
    ): Boolean {
        fun now(): String? = readSearchBoxText(entry)
        fun verify(method: String, before: String?): Boolean {
            Thread.sleep(400)
            val after = now()
            diagnostics?.add(
                "清空法[$method]：框文本「${before ?: "读不到"}」→「${after ?: "读不到"}」" +
                    if (after == "") "（已验证为空）" else "（未空，换法）",
            )
            return after == ""
        }
        var before = now()
        if (before == "") return true
        // 1.6.9：抖音搜索框 set_text_empty 实证无效、btn_clear 才真清，
        // 先试浪费一轮还污染候选。透视树里有清除按钮（desc 清除/清空
        // 或 view_id btn_clear）时直接优先点它验证为空，通用兜底顺序
        // 保留：清除按钮→SET_TEXT 空→长按全选退格→逐字退格。
        fun tryClearButton(): Boolean {
            val boxBounds = readSearchBox(entry)?.bounds
            val nodes = inspectNodes(entry) ?: return false
            for (i in 0 until nodes.length()) {
                val node = nodes.optJSONObject(i) ?: continue
                val label = listOf(node.optString("text"), node.optString("desc"))
                    .firstOrNull { it.isNotBlank() && it != "null" }?.trim().orEmpty()
                val viewId = node.optString("view_id").lowercase()
                val isClear = label in setOf("清除", "清空", "清除搜索", "清空搜索", "删除全部") ||
                    label.contains("清除搜索") ||
                    "btn_clear" in viewId || viewId.endsWith("/clear") || "clear_btn" in viewId
                if (!isClear) continue
                val b = node.optJSONArray("bounds") ?: continue
                if (b.length() < 4) continue
                val cx = (b.optInt(0) + b.optInt(2)) / 2
                val cy = (b.optInt(1) + b.optInt(3)) / 2
                if (boxBounds != null && cy !in (boxBounds[1] - 80)..(boxBounds[3] + 80)) continue
                diagnostics?.add("透视定位清除按钮「$label」($cx,$cy)")
                runCatching {
                    device.afterAction(device.tap(
                        JSONObject().put("x", cx).put("y", cy)
                            .put("coordinate_space", "screen")
                            .put("snap_to_element", false),
                    ))
                }
                return verify("clear_button", before)
            }
            return false
        }
        if (tryClearButton()) return true
        // 法2：节点 ACTION_SET_TEXT 空（typeText replace 空文本）。
        before = now()
        if (before == "") return true
        runCatching {
            device.afterAction(
                device.typeText(JSONObject().put("text", "").put("submit", false)),
            )
        }
        if (verify("set_text_empty", before)) return true
        // 法3：长按搜索框→全选→退格删除。
        before = now()
        val bounds = readSearchBox(entry)?.bounds
        if (bounds != null && bounds[2] > bounds[0] && bounds[3] > bounds[1]) {
            runCatching {
                device.afterAction(device.longPress(
                    JSONObject()
                        .put("x", (bounds[0] + bounds[2]) / 2)
                        .put("y", (bounds[1] + bounds[3]) / 2)
                        .put("coordinate_space", "screen")
                        .put("snap_to_element", false)
                        .put("duration_ms", 700),
                ))
            }
            Thread.sleep(600)
            val menu = inspectNodes(entry)
            var selectedAll = false
            if (menu != null) {
                for (i in 0 until menu.length()) {
                    val node = menu.optJSONObject(i) ?: continue
                    val label = listOf(node.optString("text"), node.optString("desc"))
                        .firstOrNull { it.isNotBlank() && it != "null" }?.trim().orEmpty()
                    if (label != "全选") continue
                    val b = node.optJSONArray("bounds") ?: continue
                    if (b.length() < 4) continue
                    runCatching {
                        device.afterAction(device.tap(
                            JSONObject()
                                .put("x", (b.optInt(0) + b.optInt(2)) / 2)
                                .put("y", (b.optInt(1) + b.optInt(3)) / 2)
                                .put("coordinate_space", "screen")
                                .put("snap_to_element", false),
                        ))
                    }
                    selectedAll = true
                    break
                }
            }
            diagnostics?.add("长按搜索框后全选：${if (selectedAll) "已点全选" else "无全选菜单"}")
            if (selectedAll) {
                runCatching { device.pressKey(JSONObject().put("button", "DEL")) }
                if (verify("long_press_select_all_delete", before)) return true
            }
        }
        // 法4：逐字退格（残留长度+余量），中途读框为空即停。
        before = now()
        val count = (before?.length ?: 16) + 8
        for (i in 0 until count) {
            runCatching { device.pressKey(JSONObject().put("button", "DEL")) }
            if (i % 8 == 7 && now() == "") break
        }
        if (verify("backspace_x$count", before)) return true
        diagnostics?.add("搜索框四法清空均未验证为空，框文本「${now() ?: "读不到"}」")
        return false
    }

    /**
     * 精确 query 写入并提交（1.6.6）：输入前读框，非空先真清空验证
     * 为空；写入后核对与 query 精确一致，不一致重复清空重写（上限
     * 3 次）；仍不一致不按 ENTER、不提交污染词，报明确诊断。
     * requireVerifiedEmpty=true（粘贴，追加语义）时框读不到也不粘。
     */
    private fun writeExactQuery(
        text: String,
        entry: AppKnowledgeEntry?,
        diagnostics: MutableList<String>?,
        requireVerifiedEmpty: Boolean,
        write: () -> JSONObject?,
    ): JSONObject {
        fun failure(code: String, message: String) = JSONObject()
            .put("ok", false).put("code", code).put("message", message)
        val initial = readSearchBoxText(entry)
        diagnostics?.add("输入前搜索框实际文本：「${initial ?: "读不到"}」（目标「$text」）")
        if (initial == null && requireVerifiedEmpty) {
            return failure(
                "SEARCH_BOX_UNREADABLE_NOT_PASTED",
                "搜索框文本读不到，无法验证为空，未粘贴以免在残留文本上追加",
            )
        }
        if (!initial.isNullOrEmpty()) {
            diagnostics?.add("搜索框有残留文本，先真清空并验证为空再输入")
            if (!clearSearchBox(entry, diagnostics)) {
                return failure(
                    "SEARCH_BOX_CLEAR_FAILED",
                    "搜索框残留「$initial」未能真清空，未输入、未提交污染搜索词",
                )
            }
        }
        var lastActual: String? = null
        for (attemptNo in 1..3) {
            val written = write()
            if (written?.optBoolean("ok") != true) {
                return written?.put("code", written.optString("code")
                    .ifBlank { "WRITE_FAILED" })
                    ?: failure("WRITE_FAILED", "写入搜索框失败")
            }
            Thread.sleep(500)
            val actual = readSearchBoxText(entry)
            lastActual = actual
            diagnostics?.add(
                "第${attemptNo}次写入后搜索框实际文本：「${actual ?: "读不到"}」（目标「$text」）",
            )
            if (actual == text || actual == null) {
                runCatching {
                    device.afterAction(
                        device.pressKey(JSONObject().put("button", "ENTER")),
                    )
                }
                Thread.sleep(900)
                return written.put(
                    "code",
                    if (actual == text) "EXACT_QUERY_SUBMITTED"
                    else "QUERY_SUBMITTED_UNVERIFIED",
                )
            }
            diagnostics?.add("搜索框与 query 不一致，清空重写原文，不点联想词、不提交污染词")
            if (!clearSearchBox(entry, diagnostics)) {
                return failure(
                    "SEARCH_BOX_CLEAR_FAILED",
                    "搜索框「$actual」未能真清空，未提交污染搜索词",
                )
            }
        }
        return failure(
            "QUERY_POLLUTED_NOT_SUBMITTED",
            "搜索框多次写入仍与目标不一致（最后「${lastActual ?: "读不到"}」），未提交污染搜索词",
        )
    }

    /**
     * 输入步骤：replace 整体替换写入（框读不到时 ACTION_SET_TEXT 本身
     * 是替换语义可继续）；写不进（无焦点）坐标点搜索框聚焦重试；
     * 仍不行走剪贴板粘贴（粘贴前必须验证框为空）。
     */
    private fun typeStep(
        text: String,
        entry: AppKnowledgeEntry? = null,
        diagnostics: MutableList<String>? = null,
    ): JSONObject? {
        fun attempt(): JSONObject? = runCatching {
            JSONObject(
                device.afterAction(
                    device.typeText(
                        JSONObject().put("text", text).put("submit", false),
                    ),
                ).content,
            )
        }.getOrNull()
        fun observedNodeCount(): Int = runCatching {
            val observed = device.observeScreen(
                JSONObject().put("max_nodes", 120), guiGeneration(),
            )
            JSONObject(observed.content).optJSONArray("ui_nodes")?.length() ?: 0
        }.getOrDefault(-1)
        fun terminal(json: JSONObject): Boolean = json.optString("code") in setOf(
            "SEARCH_BOX_CLEAR_FAILED", "QUERY_POLLUTED_NOT_SUBMITTED",
            "SEARCH_BOX_UNREADABLE_NOT_PASTED",
        )
        val first = writeExactQuery(text, entry, diagnostics, false) { attempt() }
        if (first.optBoolean("ok") && observedNodeCount() != 0) return first
        if (terminal(first)) return first
        for ((x, y) in listOf(400 to 125, 568 to 125)) {
            if (coordinateTap(x, y) == null) continue
            Thread.sleep(500)
            val retried = writeExactQuery(text, entry, diagnostics, false) { attempt() }
            if (retried.optBoolean("ok") || terminal(retried)) return retried
            val pasted = pasteInput(
                text, entry, diagnostics,
                // 空节点树（自绘搜索页）读不到框，只能坐标聚焦后粘贴；
                // 有节点树时仍坚持先验证为空，绝不在残留文本上追加。
                allowUnreadableBox = observedNodeCount() == 0,
            )
            if (pasted != null && (pasted.optBoolean("ok") || terminal(pasted))) return pasted
        }
        if (first.optBoolean("ok")) return first
        Thread.sleep(700)
        runCatching {
            device.observeScreen(JSONObject().put("max_nodes", 120), guiGeneration())
        }
        val last = writeExactQuery(text, entry, diagnostics, false) { attempt() }
        return if (last.optBoolean("ok") || terminal(last)) last
        else pasteInput(
            text, entry, diagnostics,
            allowUnreadableBox = observedNodeCount() == 0,
        ) ?: last
    }

    /** 剪贴板粘贴输入：追加语义，默认粘贴前必须真清空并验证框为空；空节点树（allowUnreadableBox）时允许框读不到。 */
    private fun pasteInput(
        text: String,
        entry: AppKnowledgeEntry? = null,
        diagnostics: MutableList<String>? = null,
        allowUnreadableBox: Boolean = false,
    ): JSONObject? {
        fun pasteOnce(): JSONObject? {
            val copied = runCatching {
                JSONObject(device.setClipboard(JSONObject().put("text", text)))
            }.getOrNull()
            if (copied?.optBoolean("ok") != true) return null
            try {
                val pasted = runCatching {
                    JSONObject(
                        device.afterAction(
                            device.pressKey(JSONObject().put("button", "PASTE")),
                        ).content,
                    )
                }.getOrNull()
                return pasted?.takeIf { it.optBoolean("ok") }
            } finally {
                // 输入完恢复原剪贴板/清残留（1.7.6）。
                runCatching { device.restoreClipboard() }
            }
        }
        val result = writeExactQuery(
            text, entry, diagnostics,
            requireVerifiedEmpty = !allowUnreadableBox,
        ) { pasteOnce() }
        if (result.optBoolean("ok")) result.put("code", "PASTE_INPUT_EXACT")
        return result
    }

    /** 从观察/动作后快照 JSON 提取节点文本（text/desc/label），供 verify_texts 验证。 */
    private fun nodeTexts(json: JSONObject): List<String> {
        val nodes = json.optJSONArray("ui_nodes") ?: return emptyList()
        return buildList {
            for (i in 0 until nodes.length()) {
                val node = nodes.optJSONObject(i) ?: continue
                listOf("text", "desc", "label").forEach { key ->
                    node.optString(key).trim().takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }
    }

    private fun partialResult(
        entry: AppKnowledgeEntry,
        route: AppRoute,
        method: String,
        completed: List<String>,
        remainingRaw: List<String>,
        params: Map<String, String>,
        note: String,
        routeReason: String = "",
        diagnostics: List<String> = emptyList(),
        directErrorReason: String = "",
    ): String = JSONObject()
        .put("ok", false)
        .put("tool", "app_direct")
        .put("code", "APP_DIRECT_PARTIAL")
        .put("app_id", entry.id)
        .put("app_name", entry.name)
        .put("package_name", entry.packageName)
        .put("route_id", route.id)
        .put("method", method)
        .put("canvas", "virtual")
        .put("completed_steps", JSONArray(completed))
        .put(
            "remaining_steps",
            JSONArray(remainingRaw.map { renderStepLocal(it, params) }),
        )
        .put("verify_texts", JSONArray(route.verifyTexts))
        .put("do_not_retry_same_path", true)
        .put(
            "self_heal_alternative",
            "不要重试 app_direct、不要重开应用；已停在虚拟屏当前页，" +
                "observe_screen 后按 remaining_steps 手动点搜索/用户卡片继续，绝不切主屏",
        )
        .apply {
            if (routeReason.isNotBlank()) put("route_reason", routeReason)
            if (diagnostics.isNotEmpty()) put("step_diagnostics", JSONArray(diagnostics))
            val reason = directErrorReason.ifBlank {
                if (activeDeeplinkFailures.isNotEmpty()) {
                    "深链失败项：${activeDeeplinkFailures.joinToString("；")}"
                } else {
                    ""
                }
            }
            if (reason.isNotBlank()) put("direct_error_reason", reason)
            put("completed_steps", JSONArray(completed))
        }
        .put("message", note)
        .toString()

    private fun directResult(
        entry: AppKnowledgeEntry,
        route: AppRoute,
        method: String,
        ok: Boolean,
        confirmed: Boolean,
        recorded: Boolean,
        detail: JSONObject,
        note: String,
        completedSteps: List<String> = emptyList(),
        routeReason: String = "",
        diagnostics: List<String> = emptyList(),
        directErrorReason: String = "",
    ): String = JSONObject()
        .put("ok", ok)
        .put("tool", "app_direct")
        .put("app_id", entry.id)
        .put("app_name", entry.name)
        .put("package_name", entry.packageName)
        .put("route_id", route.id)
        .put("route_title", route.title)
        .put("method", method)
        .put("canvas", detail.optString("canvas").ifBlank { "virtual" })
        .put("confirmed", confirmed)
        .put("success_recorded", recorded)
        .put("knowledge_source", entry.source)
        .put("verify_texts", JSONArray(route.verifyTexts))
        .apply {
            if (routeReason.isNotBlank()) put("route_reason", routeReason)
            if (completedSteps.isNotEmpty()) put("completed_steps", JSONArray(completedSteps))
            if (diagnostics.isNotEmpty()) put("step_diagnostics", JSONArray(diagnostics))
            if (!ok && directErrorReason.isNotBlank()) {
                put("direct_error_reason", directErrorReason)
            }
            detail.optString("code").takeIf { it.isNotBlank() }?.let { put("code", it) }
            put("detail", detail)
        }
        .put("note", note)
        .toString()

    private fun paramsFrom(args: JSONObject): Map<String, String> {
        val params = mutableMapOf<String, String>()
        // params 接受对象，也接受 JSON 字符串或纯名字字符串（模型偶发传法）。
        val paramsObject = args.optJSONObject("params")
            ?: args.optString("params").trim().takeIf { it.isNotBlank() }?.let { raw ->
                runCatching { JSONObject(raw) }.getOrNull()
                    ?: JSONObject().put("query", raw)
            }
        paramsObject?.let { json ->
            json.keys().forEach { key ->
                json.optString(key).trim().takeIf { it.isNotBlank() }?.let { params[key] = it }
            }
        }
        // 顶层常用参数也接受，模型不必一定嵌套 params。
        listOf(
            "query", "id", "uid", "keyword", "name", "author", "user_id", "author_id", "sec_uid",
        ).forEach { key ->
            args.optString(key).trim().takeIf { it.isNotBlank() }
                ?.let { params.putIfAbsent(key, it) }
        }
        return params
    }

    private fun AppKnowledgeEntry.toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("package_name", packageName)
        .put("aliases", JSONArray(aliases))
        .put("source", source)
        .put("notes", notes)
        .put(
            "routes",
            JSONArray().also { array ->
                routes.forEach { route ->
                    array.put(
                        JSONObject()
                            .put("route_id", route.id)
                            .put("title", route.title)
                            .put("deeplink_template", route.deeplinkTemplate ?: JSONObject.NULL)
                            .put("path_steps", JSONArray(route.pathSteps))
                            .put("verify_texts", JSONArray(route.verifyTexts))
                            .put("success_count", route.successCount),
                    )
                }
            },
        )

    /** 失败回执统一带 tool+method+人话，绝不裸 code（E-006）。 */
    private fun errorResult(tool: String, method: String, code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("tool", tool)
            .put("method", method)
            .put("code", code)
            .put("message", message)
            .toString()

    companion object {
        /** 视频页/信息流也有的弱特征，单独命中不能证明到达目标页。 */
        val WEAK_VERIFY_TEXTS = setOf("关注", "推荐", "消息", "通知", "首页", "综合", "视频", "用户")

        /** 视频行特征：同名候选带这些词多半是视频标题/作者行，点了进视频页，选卡降级。 */
        val VIDEO_ROW_HINTS = listOf("播放", "点赞", "评论", "分享", "橱窗", "好物")

        /** 点卡点位顺序：行 FrameLayout→头像→昵称→粉丝数行。 */
        val CARD_TAP_SPOTS = listOf("row_frame", "avatar", "nickname", "fans_row")

        /** 透视树节点（AppInspectTool view_tree 输出格式：view_id/class_name/
         * parent/bounds 数组/selected/checked，字段名以 nodeJson 为准）。 */
        data class InspectNodeLocal(
            val index: Int,
            val parent: Int,
            val className: String,
            val viewId: String,
            val text: String,
            val desc: String,
            val left: Int,
            val top: Int,
            val right: Int,
            val bottom: Int,
            val visible: Boolean = true,
            val clickable: Boolean = false,
            val selected: Boolean = false,
            val checked: Boolean? = null,
            val editable: Boolean = false,
        ) {
            val label: String get() = text.ifBlank { desc }.trim()
            val centerX: Int get() = (left + right) / 2
            val centerY: Int get() = (top + bottom) / 2
            val viewIdSuffix: String get() = AppKnowledgeTools.viewIdSuffix(viewId)
        }

        enum class PageKind { PROFILE, FAN_INDEX, SEARCH_RESULTS, USER_LIST, UNKNOWN, EMPTY }

        /**
         * 页面判定唯一出口：验证（verified）、错页判定（kind/label）、
         * 点卡停手、深链落页判定全部读它，不再各算一套。
         */
        data class PageJudgment(
            val kind: PageKind,
            val verified: Boolean,
            val label: String,
            val evidence: List<String>,
            val missing: List<String>,
            val veto: String? = null,
            val hits: List<String> = emptyList(),
        )

        data class DouyinUidResolution(
            val uid: String? = null,
            val secUid: String? = null,
            val source: String = "",
        )

        fun viewIdSuffix(viewId: String): String =
            viewId.substringAfterLast('/').trim().lowercase()

        /**
         * 昵称节点 view_id 后缀匹配：抖音混淆 id 昵称为 tb_ 前缀形态
         * （如 id/tb_、id/tb_name），另兼容语义名。只认后缀，不认全串。
         */
        fun isNicknameViewId(viewId: String): Boolean {
            val suffix = viewIdSuffix(viewId)
            return suffix == "tb_" || suffix.startsWith("tb_") ||
                suffix in setOf("nickname", "nick_name", "user_name", "username") ||
                "nickname" in suffix || "nick_name" in suffix
        }

        /** 抖音号节点 view_id 后缀：混淆 id 为 5ji 形态，另兼容语义名。 */
        fun isDouyinIdViewId(viewId: String): Boolean {
            val suffix = viewIdSuffix(viewId)
            return suffix == "5ji" || suffix.startsWith("5ji_") ||
                suffix in setOf("douyin_id", "unique_id", "aweme_id", "user_unique_id") ||
                "douyin_id" in suffix || "unique_id" in suffix
        }

        /** 头像节点 view_id 后缀：语义名匹配（混淆名无稳定形态时靠行内位置兜底并诊断）。 */
        fun isAvatarViewId(viewId: String): Boolean {
            val suffix = viewIdSuffix(viewId)
            return "avatar" in suffix || suffix in setOf(
                "head", "head_image", "user_head", "head_icon", "icon_head",
            ) || suffix.startsWith("head_")
        }

        fun isExactNicknameLabel(label: String, query: String): Boolean {
            val text = label.trim()
            val target = query.trim()
            if (target.isEmpty()) return false
            if (text == target) return true
            if (!text.startsWith(target)) return false
            val rest = text.removePrefix(target).trimStart()
            return rest.isNotEmpty() && rest.first() in " ·|｜,，:：/／-—_（(【[" ||
                rest.startsWith("粉丝") || rest.startsWith("获赞")
        }

        // 统计行独立节点：标签本身就是「粉丝/获赞」或「粉丝 2.0亿」这类
        // 独立统计节点；「人民日报 粉丝 2.0亿」用户卡行、单节点拼
        // 「粉丝2亿 获赞196亿」都不算独立统计行。
        private val FANS_STAT = Regex("""^(粉丝\s*[\d.]+[万亿]?|[\d.]+[万亿]?\s*粉丝|粉丝)$""")
        private val LIKES_STAT = Regex("""^(获赞\s*[\d.]+[万亿]?|[\d.]+[万亿]?\s*获赞|获赞)$""")

        /**
         * 结构判定博主主页（1.6.9）：
         * - 粉丝指数页一票否决（哪怕关注/粉丝/获赞全在）；
         * - 昵称精确节点（view_id tb_ 昵称节点优先，纯文本精确节点亦可）；
         * - 获赞与粉丝为两个独立统计节点；
         * - 支撑证据至少一项：抖音号节点（view_id 5ji 或「抖音号：」文本）、
         *   作品 tab selected/checked、关注/已关注/私信动作节点。
         * 纯文本 [关注,粉丝,获赞] 缺昵称精确节点：verified=false 且
         * label 写明缺什么，验证与错页判定同源不再矛盾。
         */
        fun judgePage(
            nodes: List<InspectNodeLocal>,
            texts: List<String>,
            query: String,
            verifyTexts: List<String>,
            profileRoute: Boolean,
        ): PageJudgment {
            val allTexts = (texts + nodes.map { it.label })
                .map { it.trim() }.filter { it.isNotEmpty() && it != "null" }
            val hits = verifyTexts.filter { verify -> allTexts.any { it.contains(verify) } }
            if (allTexts.isEmpty()) {
                return PageJudgment(
                    PageKind.EMPTY, false, "空节点树",
                    evidence = emptyList(), missing = listOf("页面节点"), hits = hits,
                )
            }
            // 一票否决：粉丝指数页带粉丝/获赞数据但不是博主主页。
            if (allTexts.any { it.contains("粉丝指数") }) {
                return PageJudgment(
                    PageKind.FAN_INDEX, false, "粉丝指数页（一票否决，非博主主页）",
                    evidence = listOf("命中「粉丝指数」"),
                    missing = listOf("博主主页结构"),
                    veto = "粉丝指数页一票否决",
                    hits = hits,
                )
            }
            if (!profileRoute) {
                val strong = verifyTexts.filter { it !in WEAK_VERIFY_TEXTS }
                val verified = verifyTexts.isEmpty() ||
                    (hits.size >= minOf(2, verifyTexts.size) &&
                        (strong.isEmpty() || hits.any { it in strong }) &&
                        (query.isBlank() || allTexts.any { it.contains(query) }))
                return PageJudgment(
                    if (verified) PageKind.UNKNOWN else PageKind.UNKNOWN,
                    verified,
                    if (verified) "目标页特征已验证" else "未验证到目标页特征",
                    evidence = hits.map { "命中「$it」" },
                    missing = if (verified) emptyList() else listOf("目标页特征"),
                    hits = hits,
                )
            }
            val evidence = mutableListOf<String>()
            val missing = mutableListOf<String>()
            // 昵称：结构节点（tb_）优先，纯文本精确节点次之。
            val nicknameNode = nodes.firstOrNull {
                it.visible && isNicknameViewId(it.viewId) &&
                    query.isNotBlank() && isExactNicknameLabel(it.label, query)
            }
            val nicknameText = query.isNotBlank() &&
                allTexts.any { isExactNicknameLabel(it, query) }
            when {
                nicknameNode != null ->
                    evidence += "昵称节点 view_id=${nicknameNode.viewIdSuffix}「${nicknameNode.label}」"
                nicknameText -> evidence += "昵称精确文本节点「$query」"
                else -> missing += "昵称精确节点"
            }
            // 抖音号节点（5ji）。
            val douyinIdNode = nodes.firstOrNull {
                it.visible && (isDouyinIdViewId(it.viewId) ||
                    it.label.startsWith("抖音号"))
            }
            if (douyinIdNode != null) {
                evidence += "抖音号节点 view_id=${douyinIdNode.viewIdSuffix.ifBlank { "(无)" }}" +
                    "「${douyinIdNode.label.take(40)}」"
            }
            // 获赞+粉丝统计行独立节点（两个不同节点/文本）。
            val statLabels = if (nodes.isNotEmpty()) {
                nodes.filter { it.visible }.map { it.index to it.label }
            } else {
                allTexts.mapIndexed { index, text -> index to text }
            }
            val fansStat = statLabels.firstOrNull { FANS_STAT.matches(it.second) }
            val likesStat = statLabels.firstOrNull {
                LIKES_STAT.matches(it.second) && it.first != fansStat?.first
            }
            if (fansStat != null && likesStat != null) {
                evidence += "粉丝统计独立节点「${fansStat.second}」"
                evidence += "获赞统计独立节点「${likesStat.second}」"
            } else {
                if (fansStat == null) missing += "粉丝统计独立节点"
                if (likesStat == null) missing += "获赞统计独立节点"
            }
            // 作品 tab selected。
            val worksTab = nodes.firstOrNull {
                it.visible && (it.label == "作品" || it.label.startsWith("作品 ")) &&
                    (it.selected || it.checked == true)
            }
            if (worksTab != null) evidence += "作品tab selected"
            val followAction = allTexts.any { it in setOf("关注", "已关注", "私信", "互相关注") }
            if (followAction) evidence += "关注/私信动作节点"
            val support = douyinIdNode != null || worksTab != null || followAction
            if (!support) missing += "抖音号节点/作品tab选中/关注动作（至少一项）"
            val verified = (nicknameNode != null || nicknameText) &&
                fansStat != null && likesStat != null && support
            if (verified) {
                return PageJudgment(
                    PageKind.PROFILE, true, "博主主页（结构验证通过）",
                    evidence, missing = emptyList(), hits = hits,
                )
            }
            val hasTabs = allTexts.any { it in setOf("综合", "视频", "用户") }
            val kind = when {
                hasTabs && allTexts.any { it == "综合" || it == "视频" } ->
                    PageKind.SEARCH_RESULTS
                (allTexts.any { it == "用户" } && nicknameText) ||
                    (nicknameText && allTexts.any { it.contains("粉丝") } && likesStat == null) ->
                    PageKind.USER_LIST
                hasTabs -> PageKind.SEARCH_RESULTS
                else -> PageKind.UNKNOWN
            }
            val label = when (kind) {
                PageKind.SEARCH_RESULTS -> "搜索结果页"
                PageKind.USER_LIST -> "用户列表"
                else -> "未验证主页（缺${missing.joinToString("、")}）"
            }
            return PageJudgment(kind, false, label, evidence, missing, hits = hits)
        }

        /**
         * 解析 iesdouyin 接口返回：递归找昵称精确匹配且带 uid/sec_uid
         * 的用户对象；昵称不符的候选一律不用（防解析到同名无关账号）。
         */
        fun parseIesdouyinUid(jsonText: String, query: String): DouyinUidResolution? {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
            var found: DouyinUidResolution? = null
            fun visit(value: Any?) {
                if (found != null) return
                when (value) {
                    is JSONObject -> {
                        val nickname = value.optString("nickname").trim()
                        val uid = value.optString("uid").trim()
                            .ifBlank { value.optString("user_id").trim() }
                        val secUid = value.optString("sec_uid").trim()
                        if (nickname == query.trim() &&
                            (uid.all { it.isDigit() } && uid.isNotEmpty() || secUid.isNotBlank())
                        ) {
                            found = DouyinUidResolution(
                                uid = uid.takeIf { it.isNotEmpty() && it.all { c -> c.isDigit() } },
                                secUid = secUid.takeIf { it.isNotBlank() },
                                source = "iesdouyin接口昵称精确匹配",
                            )
                            return
                        }
                        val keys = value.keys()
                        while (keys.hasNext() && found == null) visit(value.opt(keys.next()))
                    }
                    is JSONArray -> {
                        for (i in 0 until value.length()) {
                            if (found != null) break
                            visit(value.opt(i))
                        }
                    }
                }
            }
            visit(root)
            return found
        }

        /**
         * 联网解析名字→uid/sec_uid：依次尝试 iesdouyin 搜索用户接口，
         * 每条尝试（接口、HTTP 结果、失败原因）写诊断；全失败返回 null
         * 由调用方回退搜索深链/点击链，绝不拼假 uid。
         */
        fun resolveDouyinUidViaIesdouyin(
            query: String,
            diagnostics: MutableList<String>,
        ): DouyinUidResolution? {
            val encoded = java.net.URLEncoder.encode(query, "UTF-8")
            val urls = listOf(
                "https://www.iesdouyin.com/web/api/v2/search/user/?keyword=$encoded&count=10",
                "https://www.iesdouyin.com/aweme/v1/web/general/search/single/" +
                    "?keyword=$encoded&search_channel=aweme_user_web&count=10",
            )
            for (url in urls) {
                val hostPath = url.substringBefore('?')
                val outcome = runCatching {
                    val connection = (java.net.URL(url).openConnection()
                        as java.net.HttpURLConnection).apply {
                        connectTimeout = 3_000
                        readTimeout = 3_000
                        setRequestProperty(
                            "User-Agent",
                            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                                "Chrome/120.0 Mobile Safari/537.36",
                        )
                        setRequestProperty("Referer", "https://www.douyin.com/")
                    }
                    try {
                        val code = connection.responseCode
                        val body = (if (code in 200..299) connection.inputStream
                        else connection.errorStream)
                            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                            .orEmpty()
                        code to body
                    } finally {
                        connection.disconnect()
                    }
                }
                val (code, body) = outcome.getOrElse { throwable ->
                    diagnostics += "uid解析尝试 $hostPath：联网失败" +
                        "（${throwable.javaClass.simpleName}：${throwable.message?.take(80).orEmpty()}）"
                    return@getOrElse null
                } ?: continue
                if (code !in 200..299) {
                    diagnostics += "uid解析尝试 $hostPath：HTTP $code，未解析到 uid"
                    continue
                }
                val parsed = parseIesdouyinUid(body, query)
                if (parsed != null) {
                    diagnostics += "uid解析尝试 $hostPath：HTTP $code，昵称精确匹配" +
                        " uid=${parsed.uid ?: "(无)"} sec_uid=${parsed.secUid?.take(12) ?: "(无)"}…"
                    return parsed
                }
                diagnostics += "uid解析尝试 $hostPath：HTTP $code 但响应无昵称精确匹配的" +
                    " uid/sec_uid（接口可能需登录态/签名）"
            }
            diagnostics += "uid解析：iesdouyin 接口尝试均未得到 uid/sec_uid"
            return null
        }

        /** 已知 sec_uid 时经 iesdouyin user/info 换纯数字 uid，失败写诊断。 */
        fun resolveSecUidViaIesdouyin(
            secUid: String,
            diagnostics: MutableList<String>,
        ): DouyinUidResolution? {
            val encoded = java.net.URLEncoder.encode(secUid, "UTF-8")
            val url = "https://www.iesdouyin.com/web/api/v2/user/info/?sec_uid=$encoded"
            val outcome = runCatching {
                val connection = (java.net.URL(url).openConnection()
                    as java.net.HttpURLConnection).apply {
                    connectTimeout = 3_000
                    readTimeout = 3_000
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                            "Chrome/120.0 Mobile Safari/537.36",
                    )
                }
                try {
                    val code = connection.responseCode
                    val body = (if (code in 200..299) connection.inputStream
                    else connection.errorStream)
                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    code to body
                } finally {
                    connection.disconnect()
                }
            }
            val (code, body) = outcome.getOrElse { throwable ->
                diagnostics += "sec_uid换uid尝试 iesdouyin user/info：联网失败" +
                    "（${throwable.javaClass.simpleName}：${throwable.message?.take(80).orEmpty()}）"
                return null
            }
            if (code !in 200..299) {
                diagnostics += "sec_uid换uid尝试 iesdouyin user/info：HTTP $code，未换到 uid"
                return null
            }
            val userInfo = runCatching {
                JSONObject(body).optJSONObject("user_info")
            }.getOrNull()
            val uid = userInfo?.optString("uid")?.trim().orEmpty()
            if (uid.isNotEmpty() && uid.all { it.isDigit() }) {
                diagnostics += "sec_uid换uid尝试 iesdouyin user/info：HTTP $code，uid=$uid"
                return DouyinUidResolution(uid, secUid, "iesdouyin user/info")
            }
            diagnostics += "sec_uid换uid尝试 iesdouyin user/info：HTTP $code 但无数字 uid"
            return null
        }
    }
}
