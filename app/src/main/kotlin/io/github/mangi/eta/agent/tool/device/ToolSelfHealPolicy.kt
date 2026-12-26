package io.github.mangi.eta.agent.tool.device

import io.github.mangi.eta.agent.device.GuiCoordinatePolicy
import io.github.mangi.eta.agent.device.ScrollAmount
import io.github.mangi.eta.agent.device.ScrollAxis
import io.github.mangi.eta.agent.device.ScrollDirection
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 可自动恢复的工具错误的纯逻辑自愈策略（无 Android 依赖，可单测）。
 *
 * 三类自愈：
 * 1. 虚拟屏任务中本会话 activeDisplayId 丢失（新运行/子代理/重启后为 0）时，
 *    把变更动作自动路由到当前活跃的虚拟屏，绝不放行物理主屏；
 * 2. 节点动作报 STALE_*（窗口内容已变化）时，按旧节点的文本/描述/viewId
 *    在新观察中唯一重匹配后重试一次，匹配不到或歧义则不盲点；
 * 3. 节点不可滚动时，回退为按节点 bounds（或屏幕内容区）的坐标滑动手势。
 *
 * 1.3.1 扩展为通用失败自愈闭环的纯逻辑层：任意工具 ok=false 时做失败分类，
 * 给出「先查什么（日志/状态）、改哪个参数、换哪条替代路径、同路径最多重试几次」，
 * 运行时把建议附进工具结果并把经验沉淀进错误日志，下次任务注入时绕开旧路径。
 * 分类只看 code/message 的稳定信号，不改任何权限/安全默认：被拦截类明确不可重试、
 * 不可绕过，只能换不需要该权限的路径或请用户开启。
 */
internal object ToolSelfHealPolicy {

    data class RoutedDisplay(val displayId: Int, val selfHealed: Boolean)

    /**
     * 变更动作的画布路由。[activeDisplayId] 为本会话记录的画布（0=主屏），
     * [virtualDisplayId]/[virtualActive] 为虚拟屏控制器当前快照。
     * 死命令开启且虚拟屏活跃时，主屏记录视为丢失，自动接管虚拟屏；
     * 记录为已失效的旧虚拟屏 id 时同样接管当前虚拟屏（原意图就是虚拟屏）。
     * 虚拟屏不存在/正在移交主屏时不发明目标，保持原 id 交由上层拦截或报错。
     */
    fun routeMutationDisplay(
        forceVirtualDisplay: Boolean,
        mutation: Boolean,
        activeDisplayId: Int,
        virtualActive: Boolean,
        virtualDisplayId: Int,
        materializingToMain: Boolean,
    ): RoutedDisplay {
        val adopt = virtualActive && !materializingToMain &&
            virtualDisplayId > 0 && virtualDisplayId != activeDisplayId &&
            ((forceVirtualDisplay && mutation) || activeDisplayId > 0)
        return if (adopt) {
            RoutedDisplay(virtualDisplayId, selfHealed = true)
        } else {
            RoutedDisplay(activeDisplayId, selfHealed = false)
        }
    }

    private val APP_DIRECT_MANUAL_CODES = setOf(
        "APP_DIRECT_PARTIAL", "APP_DIRECT_FALLBACK", "APP_DIRECT_FAILED",
    )

    private val STALE_CODES = setOf(
        "STALE_CONTENT",
        "STALE_NODE",
        "STALE_ACTION_TARGET",
        "IDENTITY_CHANGED",
    )

    /** 内容变化类错误：动作未执行，可安全地重新观察后按身份重匹配重试一次。 */
    fun isStaleContentCode(code: String): Boolean = code in STALE_CODES

    /** 参与重匹配的节点身份投影；bounds 用于歧义判定与父子同名时选小者。 */
    data class NodeIdentity(
        val index: Int,
        val text: String,
        val desc: String,
        val hint: String = "",
        val viewId: String = "",
        val className: String = "",
        val bounds: GuiCoordinatePolicy.BoundsI,
        val clickable: Boolean = false,
        val longClickable: Boolean = false,
        val enabled: Boolean = true,
    ) {
        val label: String get() = text.ifBlank { desc }.ifBlank { hint }
    }

    /**
     * 在新观察节点中按旧节点身份唯一重匹配。
     * 必须有确切证据：文本/描述/提示任一字段精确相等，或 viewId 精确相等；
     * 无标签又无 viewId 的节点无法确认身份，返回 null 不盲点。
     * 同分候选位置相距较远视为歧义返回 null；父子同名（位置接近）取面积小者。
     */
    fun rematchNode(
        old: NodeIdentity,
        candidates: List<NodeIdentity>,
        longPress: Boolean = false,
    ): NodeIdentity? {
        val oldLabels = listOf(old.text, old.desc, old.hint)
            .map(::normalize).filter { it.isNotEmpty() }.toSet()
        val oldViewId = old.viewId.trim()
        if (oldLabels.isEmpty() && oldViewId.isEmpty()) return null
        val scored = candidates
            .filter { it.enabled && !it.bounds.isEmpty }
            .mapNotNull { candidate ->
                val candidateLabels = listOf(candidate.text, candidate.desc, candidate.hint)
                    .map(::normalize).filter { it.isNotEmpty() }.toSet()
                val labelExact = oldLabels.intersect(candidateLabels).isNotEmpty()
                val viewIdExact = oldViewId.isNotEmpty() && candidate.viewId.trim() == oldViewId
                if (!labelExact && !viewIdExact) return@mapNotNull null
                var score = 0
                if (labelExact) score += 50
                if (viewIdExact) score += 60
                if (old.className.isNotBlank() && candidate.className == old.className) score += 10
                if (if (longPress) old.longClickable && candidate.longClickable
                    else old.clickable && candidate.clickable
                ) {
                    score += 10
                }
                candidate to score
            }
            .sortedWith(
                compareByDescending<Pair<NodeIdentity, Int>> { it.second }
                    .thenBy { it.first.bounds.area }
                    .thenBy { it.first.index },
            )
        val best = scored.firstOrNull() ?: return null
        val ambiguous = scored.any { (candidate, score) ->
            candidate.index != best.first.index &&
                score >= best.second - AMBIGUITY_SCORE_GAP &&
                !candidate.bounds.containsBounds(best.first.bounds) &&
                !best.first.bounds.containsBounds(candidate.bounds) &&
                centerDistance(candidate.bounds.center, best.first.bounds.center) >
                AMBIGUITY_MIN_CENTER_DISTANCE_PX
        }
        return if (ambiguous) null else best.first
    }

    data class FallbackGesture(
        val start: GuiCoordinatePolicy.PointI,
        val end: GuiCoordinatePolicy.PointI,
        /** node_bounds 或 screen_center，写入结果 JSON 说明手势区域来源。 */
        val regionSource: String,
    )

    /**
     * 不可滚动节点的坐标滑动回退：优先在节点可见 bounds 内按方向滑动
     * （手势落在列表项上同样能滚动其父容器）；bounds 过小/屏外时改用
     * 屏幕内容区（纵向 10%–90%）中心滑动。屏幕尺寸未知返回 null。
     */
    fun scrollFallbackGesture(
        nodeBounds: GuiCoordinatePolicy.BoundsI?,
        screenWidth: Int,
        screenHeight: Int,
        direction: ScrollDirection,
        amount: ScrollAmount,
    ): FallbackGesture? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val clipped = nodeBounds?.clippedTo(screenWidth, screenHeight)
        val axisSpan = clipped?.let {
            if (direction.axis == ScrollAxis.VERTICAL) it.height else it.width
        } ?: 0
        val region: GuiCoordinatePolicy.BoundsI
        val source: String
        if (clipped != null && axisSpan >= MIN_NODE_AXIS_SPAN_PX) {
            region = clipped
            source = "node_bounds"
        } else {
            region = GuiCoordinatePolicy.BoundsI(
                left = 0,
                top = screenHeight / 10,
                right = screenWidth,
                bottom = screenHeight * 9 / 10,
            )
            source = "screen_center"
        }
        if (region.isEmpty) return null
        val vertical = direction.axis == ScrollAxis.VERTICAL
        val axisStart = if (vertical) region.top else region.left
        val axisEndExclusive = if (vertical) region.bottom else region.right
        if (axisEndExclusive - axisStart < 2) return null
        val near = pointOnAxis(axisStart, axisEndExclusive, amount.nearFraction)
        val far = pointOnAxis(axisStart, axisEndExclusive, amount.farFraction)
        val perpendicular = if (vertical) region.center.x else region.center.y
        val startAxis = if (direction.scrollDeltaSign > 0) far else near
        val endAxis = if (direction.scrollDeltaSign > 0) near else far
        return if (vertical) {
            FallbackGesture(
                start = GuiCoordinatePolicy.PointI(perpendicular, startAxis),
                end = GuiCoordinatePolicy.PointI(perpendicular, endAxis),
                regionSource = source,
            )
        } else {
            FallbackGesture(
                start = GuiCoordinatePolicy.PointI(startAxis, perpendicular),
                end = GuiCoordinatePolicy.PointI(endAxis, perpendicular),
                regionSource = source,
            )
        }
    }


    // ---- 4. 通用工具失败分类、替代路径与重试上限 ----

    enum class FailureKind(val label: String) {
        STALE_CONTENT("界面已变化"),
        OUTCOME_UNKNOWN("结果不确定"),
        BLOCKED("被权限/开关拦截"),
        INVALID_ARGUMENT("参数不合法"),
        NOT_FOUND("目标不存在"),
        TIMEOUT("超时"),
        TRANSIENT("网络/服务暂时不可用"),
        DISPLAY_LOST("虚拟屏失效"),
        NOT_SCROLLABLE("节点不可滚动"),
        UNKNOWN("未分类失败"),
    }

    data class FailureAdvice(
        val kind: FailureKind,
        /** 同一路径（同工具同参数思路）是否允许再试；false 表示必须先换路径或先确认状态。 */
        val retrySamePath: Boolean,
        /** 同一失败签名在本轮任务内最多再试次数（不含首次失败）。 */
        val maxRetries: Int,
        /** 重试/换路前先查的证据：日志、状态或观察，避免盲重试。 */
        val checkFirst: String,
        /** 具体的替代路径建议（改参数或换工具/换方式）。 */
        val alternativePath: String,
    )

    /**
     * 按错误码优先、消息关键词兜底分类。[toolName] 用于给出贴合该工具的替代路径。
     * 顺序即优先级：结果不确定与拦截类必须先于可重试类判定，绝不鼓励重放或绕过。
     */
    fun classifyFailure(toolName: String, code: String, message: String): FailureAdvice {
        val normalizedCode = code.trim().uppercase()
        // 分工模式指挥官误调执行类工具不是权限拦截：替代路径是立即派 coder，
        // 不能套 BLOCKED 的「不要绕过/请用户开启」话术。
        if (normalizedCode == "COMMANDER_TOOL_NOT_ALLOWED" ||
            normalizedCode == "COMMANDER_TOOL_REDIRECT"
        ) {
            return FailureAdvice(
                FailureKind.BLOCKED, retrySamePath = false, maxRetries = 0,
                checkFirst = "无需查权限：这是分工边界，执行类工具归 coder 工人",
                alternativePath = "立即调用 subagent(subagent_type=\"coder\") 派发同一终端/文件任务，" +
                    "等工人回结果后验收汇总；不要重试亲自调用 $toolName，也不要声称该能力未接入。",
            )
        }
        // app_direct 自愈回执不是死胡同：已停在/改走虚拟屏手动路径。
        // 同路径重试直达只会再撞同一异常，明确换手动搜索点卡片，绝不切主屏。
        if (toolName == "app_direct" && normalizedCode in APP_DIRECT_MANUAL_CODES) {
            return FailureAdvice(
                FailureKind.UNKNOWN, retrySamePath = false, maxRetries = 0,
                checkFirst = "先 observe_screen 确认虚拟屏当前页，旧观察作废，不要重开应用回推荐流",
                alternativePath = if (normalizedCode == "APP_DIRECT_PARTIAL") {
                    "不要重试 app_direct；按回执 remaining_steps 在虚拟屏手动继续" +
                        "（点搜索、输入对象名、点用户标签与目标卡片），走通后 app_knowledge_record 记录，绝不切主屏。"
                } else {
                    "不要重试 app_direct；改走虚拟屏手动路径：launch_app（display=virtual）打开应用后 " +
                        "observe_screen，点搜索、输入对象名、点用户标签与目标卡片，" +
                        "走通后 app_knowledge_record 记录，绝不切主屏。"
                },
            )
        }
        val haystack = "$normalizedCode ${message.lowercase()}"
        val kind = when {
            normalizedCode in STALE_CODES || normalizedCode.contains("STALE") ->
                FailureKind.STALE_CONTENT
            normalizedCode.contains("OUTCOME_UNKNOWN") ||
                normalizedCode.contains("DIRECTION_MISMATCH") ->
                FailureKind.OUTCOME_UNKNOWN
            normalizedCode.contains("DISPLAY_UNAVAILABLE") ||
                normalizedCode.contains("VIRTUAL_DISPLAY") && normalizedCode.contains("FAILED") ->
                FailureKind.DISPLAY_LOST
            normalizedCode == "NOT_SCROLLABLE" -> FailureKind.NOT_SCROLLABLE
            BLOCKED_MARKERS.any { it in haystack } -> FailureKind.BLOCKED
            INVALID_MARKERS.any { it in haystack } -> FailureKind.INVALID_ARGUMENT
            NOT_FOUND_MARKERS.any { it in haystack } -> FailureKind.NOT_FOUND
            TIMEOUT_MARKERS.any { it in haystack } -> FailureKind.TIMEOUT
            TRANSIENT_MARKERS.any { it in haystack } -> FailureKind.TRANSIENT
            else -> FailureKind.UNKNOWN
        }
        return adviceFor(kind, toolName)
    }

    private fun adviceFor(kind: FailureKind, toolName: String): FailureAdvice {
        val toolHint = toolAlternativeHint(toolName)
        return when (kind) {
            FailureKind.STALE_CONTENT -> FailureAdvice(
                kind, retrySamePath = true, maxRetries = 2,
                checkFirst = "先重新观察当前界面，确认目标还在、位置/文案是否已变",
                alternativePath = "按新观察的节点编号或文本重新匹配后再动作；匹配不到就换入口，不要沿用旧坐标盲点。$toolHint",
            )
            FailureKind.OUTCOME_UNKNOWN -> FailureAdvice(
                kind, retrySamePath = false, maxRetries = 0,
                checkFirst = "先重新观察/读取当前状态，确认上一步到底生效没有",
                alternativePath = "确认未生效才可换一种方式补做；已生效就继续下一步，禁止原样重放该动作。$toolHint",
            )
            FailureKind.BLOCKED -> FailureAdvice(
                kind, retrySamePath = false, maxRetries = 0,
                checkFirst = "先确认是哪个开关/权限/策略拦截，不要换工具绕过同一拦截",
                alternativePath = "改走不需要该权限的路径；没有替代路径就如实告诉用户需开启什么、为什么，再等用户决定。$toolHint",
            )
            FailureKind.INVALID_ARGUMENT -> FailureAdvice(
                kind, retrySamePath = true, maxRetries = 2,
                checkFirst = "先对照工具参数说明与报错细节（日志/stderr）定位是哪个参数错",
                alternativePath = "只改出错的那一个参数（格式/范围/必填/路径写法）再试；两次仍错就换工具或拆小步骤。$toolHint",
            )
            FailureKind.NOT_FOUND -> FailureAdvice(
                kind, retrySamePath = true, maxRetries = 2,
                checkFirst = "先核实目标是否真的存在：扩大观察/列目录/搜索确认，不要假设它在",
                alternativePath = "换定位方式（文本匹配、搜索、深链、父目录逐级找）；确认不存在就改走能达成同一目的的其他入口。$toolHint",
            )
            FailureKind.TIMEOUT -> FailureAdvice(
                kind, retrySamePath = true, maxRetries = 2,
                checkFirst = "先查当前状态与日志，确认是卡住、还在跑还是已完成一半",
                alternativePath = "缩小单步规模、改后台任务或分段执行；不要把同一个长操作原样再发一遍。$toolHint",
            )
            FailureKind.TRANSIENT -> FailureAdvice(
                kind, retrySamePath = true, maxRetries = 3,
                checkFirst = "先看状态码/日志区分限流、服务端错误与本地网络问题",
                alternativePath = "间隔后重试并降低频率；限流时尊重等待要求，或换数据源/换入口达成同一目的。$toolHint",
            )
            FailureKind.DISPLAY_LOST -> FailureAdvice(
                kind, retrySamePath = false, maxRetries = 0,
                checkFirst = "先确认虚拟屏当前状态，旧观察与旧坐标一律作废",
                alternativePath = "在虚拟屏重新启动目标应用并重新观察后再操作，绝不改到主屏执行。$toolHint",
            )
            FailureKind.NOT_SCROLLABLE -> FailureAdvice(
                kind, retrySamePath = true, maxRetries = 2,
                checkFirst = "先确认可滚动的是哪个容器（父节点/列表区）",
                alternativePath = "改用坐标滑动手势滚动容器，或先点进可滚动页面再滚动。$toolHint",
            )
            FailureKind.UNKNOWN -> FailureAdvice(
                kind, retrySamePath = true, maxRetries = 1,
                checkFirst = "先读完整报错与相关日志/状态，定位失败发生在哪一步，不要直接原样重试",
                alternativePath = "只改一个变量（参数、路径、工具或顺序）再试一次；仍失败就换一条能达成同一目的的路径，并把教训记入错误日志。$toolHint",
            )
        }
    }

    /** 按工具族给出替代路径尾巴，让建议可直接执行而不是空话。 */
    private fun toolAlternativeHint(toolName: String): String = when {
        toolName.contains("terminal") || toolName.contains("shell") ->
            "终端类：先读 stderr 与退出码，核对 cwd/environment/命令是否存在，可先跑最小验证命令。"
        toolName.contains("file") || toolName.contains("directory") ||
            toolName.contains("glob") || toolName.contains("grep") ->
            "文件类：先 list_directory/stat_file 确认真实路径与权限，再换相对/绝对路径写法。"
        toolName.contains("browser") || toolName.contains("web") ||
            toolName.contains("search") || toolName.contains("fetch") ->
            "网页类：换搜索词、换数据源或直达已知 URL，不要反复刷新同一失败页面。"
        toolName.contains("memory") ->
            "记忆类：先 memory_get 查现有要点与 revision，再按相同分类+键覆盖写入。"
        toolName.contains("subagent") ->
            "子代理类：缩小粒度重派一次，或由主 Agent 直接接手这一份。"
        toolName.contains("tap") || toolName.contains("observe") ||
            toolName.contains("scroll") || toolName.contains("type") ||
            toolName.contains("launch") || toolName.contains("gui") ->
            "界面类：以最新 observe_screen 的节点为准，节点动作优先于坐标，坐标只作兜底。"
        else -> ""
    }

    /** 同一失败的去重签名：同工具+同分类+同错误码视为同一路径失败，累计重试次数。 */
    fun failureSignature(toolName: String, advice: FailureAdvice, code: String): String =
        "${toolName.trim().lowercase()}|${advice.kind.name}|${code.trim().uppercase().ifBlank { "-" }}"

    /**
     * [attempt] 为本轮内该签名已失败次数（含本次，首次=1）。
     * 超过上限或本类不许同路径重试时返回 false，运行时据此标注 do_not_retry_same_path。
     */
    fun shouldRetrySamePath(advice: FailureAdvice, attempt: Int): Boolean =
        advice.retrySamePath && attempt in 1..advice.maxRetries

    /**
     * 技能沉淀提示：同一失败签名反复出现（跨轮累计 [totalCount] 次）说明这是可复用的
     * 避坑经验；同一流程多次成功靠提示词引导。此处只给提示，不自动创建技能。
     */
    fun skillSedimentHint(toolName: String, advice: FailureAdvice, totalCount: Int): String? =
        if (totalCount >= SKILL_SEDIMENT_THRESHOLD) {
            "工具 $toolName 的「${advice.kind.label}」已累计失败 $totalCount 次：" +
                "把这次的替代路径沉淀为可复用经验（记入错误日志已自动完成）；" +
                "若这是反复出现的完整流程，建议用户确认后沉淀为技能，下次直接按技能走。"
        } else {
            null
        }

    const val SKILL_SEDIMENT_THRESHOLD = 3

    private val BLOCKED_MARKERS = listOf(
        "PERMISSION", "NOT_ALLOWED", "DISABLED", "ACCESSIBILITY_UNAVAILABLE",
        "ACCESSIBILITY_PROTECTION", "ROOT_REQUIRED", "ACCESS_REQUIRED",
        "GUI_DISABLED", "COMMANDER_TOOL", "TOOL_NOT_AVAILABLE", "未开启", "已关闭", "无权限", "权限不足",
    )
    private val INVALID_MARKERS = listOf(
        "INVALID", "ARGUMENT", "PARAM", "VALIDATION", "SCHEMA", "BAD_REQUEST",
        "参数", "格式不正确",
    )
    private val NOT_FOUND_MARKERS = listOf(
        "NOT_FOUND", "NO_SUCH", "NOT_EXIST", "不存在", "未找到", "找不到",
    )
    private val TIMEOUT_MARKERS = listOf("TIMEOUT", "TIMED_OUT", "超时")
    private val TRANSIENT_MARKERS = listOf(
        "NETWORK", "CONNECTION", "UNAVAILABLE", "RATE_LIMIT", "429",
        "502", "503", "504", "网络", "连接失败",
    )

    private fun pointOnAxis(start: Int, endExclusive: Int, fraction: Float): Int {
        val endInclusive = endExclusive - 1
        return (start + (endInclusive - start) * fraction)
            .roundToInt()
            .coerceIn(start, endInclusive)
    }

    /** 父子同名节点 bounds 嵌套，不算歧义（取面积小者）。 */
    private fun GuiCoordinatePolicy.BoundsI.containsBounds(
        other: GuiCoordinatePolicy.BoundsI,
    ): Boolean =
        left <= other.left && top <= other.top &&
            right >= other.right && bottom >= other.bottom

    private fun normalize(value: String): String =
        value.trim().replace(WHITESPACE, " ").lowercase()

    private fun centerDistance(
        a: GuiCoordinatePolicy.PointI,
        b: GuiCoordinatePolicy.PointI,
    ): Int = maxOf(abs(a.x - b.x), abs(a.y - b.y))

    private const val AMBIGUITY_SCORE_GAP = 5
    private const val AMBIGUITY_MIN_CENTER_DISTANCE_PX = 48
    private const val MIN_NODE_AXIS_SPAN_PX = 24
    private val WHITESPACE = Regex("\\s+")
}
