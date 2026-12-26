package io.github.mangi.eta.agent.inspect

import android.content.Context
import io.github.mangi.eta.agent.artseek.ArtseekRuntime
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.device.DeviceToolContract
import io.github.mangi.eta.core.AgentLogger
import org.json.JSONArray
import org.json.JSONObject

/**
 * app_inspect 工具入口（2.1.9 用户定版：透视换回 artseek 那套）。
 *
 * 引擎为 artseek 0.1.2（MIT，libartseek_exec.so，Root 只读、
 * 零注入读目标进程 ART/View 树，与 runtime_inspect 同一引擎）：view_tree→
 * tree、find_instances→instances、inspect_object→dumpobj。2.1.8 的 eta
 * 原生引擎（libeta_inspect.so/校准探针/执行器）与更早的自写引擎
 * （无障碍全树+dumpsys 层级+堆文本助手+堆快照解析）均已移除、不再调用；
 * 子任务 E 的双引擎兜底随之取消，以 artseek 为准。
 *
 * 本层只做 Next 侧适配，不冒充引擎能力：
 * - tree 分批自动取全（2.2.1）：artseek 层文本优先富节点+结构骨架
 *   压缩拼全（不让模型猜 max_nodes、900–1000 节点不 OUTPUT_LIMIT），
 *   本层合并三层还原全量节点表，view_tree 输出 nodes[] 富节点 +
 *   skeleton/text_skeleton 骨架（合起来全量）供 app_direct 与观察解析
 *   沿用；artseek 树
 *   只含有效可见节点且不提供 selected/checked/editable/password/focused，
 *   这些字段为默认值并在 note 标注，勿据此判断。
 * - extract_list 无 artseek 等价动作：由 tree 节点层级聚合列表容器条目
 *   文本/链接（已挂载可见条目，非 Adapter 未上屏数据），如实标注。
 * - find_instances/inspect_object 为 artseek 活跃内存对象图口径；
 *   target_ref 即对象 addr，只在目标进程存活期间有效。
 * - 护栏不变：黑名单（更严包单并入准入）/自身恒拒绝、FLAG_SECURE
 *   dumpsys 校验（安全窗拦截、状态未知文本全掩）、密码与敏感字段脱敏
 *   + 出工具前末道脱敏、混淆映射表原始名检索与类名还原。
 */
internal class AppInspectTool(
    private val context: Context,
    private val logger: AgentLogger,
    private val root: BoundedRootCommandExecutor,
    private val rootAvailable: () -> Boolean,
    private val settings: () -> AppInspectSettings.State = AppInspectSettings::read,
    private val mappingStore: ObfuscationMappingStore = ObfuscationMappingStore(context),
) {
    fun execute(args: JSONObject): JSONObject {
        val state = settings()
        if (!state.enabled) {
            return failure(
                "APP_INSPECT_DISABLED",
                "应用运行时透视未开启，请先在设置页「应用运行时透视」启用",
            )
        }
        if (!rootAvailable()) {
            return failure("ROOT_REQUIRED", "应用运行时透视需要 Root 授权，本次未执行")
        }
        // 自愈：action 缺失/为空默认 view_tree，参数名 mode/op/type 与
        // tree/list 别名纠正映射，不报错给用户看红。
        val rawAction = listOf("action", "mode", "op", "type")
            .firstNotNullOfOrNull { args.optString(it).trim().lowercase().takeIf(String::isNotEmpty) }
            .orEmpty()
        val action = when (rawAction) {
            "", "tree", "viewtree", "ui_tree", "界面树" -> "view_tree"
            "list", "extractlist" -> "extract_list"
            else -> rawAction
        }
        val result = when (action) {
            "view_tree" -> viewTree(args, state)
            "extract_list" -> extractList(args, state)
            "find_instances", "inspect_object" -> {
                if (!state.advanced) {
                    failure(
                        "APP_INSPECT_ADVANCED_REQUIRED",
                        "$action 属于高级透视档；需在设置页确认风险并切换至高级档后方可使用",
                    )
                } else if (action == "find_instances") {
                    findInstances(args, state)
                } else {
                    inspectObject(args, state)
                }
            }
            else -> failure(
                "INVALID_ARGUMENT",
                "不支持的透视动作：${action.ifEmpty { "(空)" }}；可用 view_tree / extract_list" +
                    if (state.advanced) " / inspect_object / find_instances" else "",
            )
        }
        if (result.optBoolean("ok")) {
            val restored = runCatching { mappingStore.restoreClassNames(result) }
                .onFailure { logger.warn("app_inspect mapping restore failed: ${it.message}") }
                .getOrDefault(0)
            if (restored > 0) result.put("mapping_restored_count", restored)
        }
        // 出工具前末道脱敏：密码键恒掩，脱敏开时敏感键整值掩、其余字符串
        // 再过形态掩；源头已掩的不受影响。
        return AppInspectPolicy.redactJson(result, state.effectiveRedact)
    }

    // ---- 目标解析与护栏 ----

    /** 解析目标包名并过黑名单；失败写 lastError 返回 null。 */
    private fun resolveTarget(
        args: JSONObject,
        state: AppInspectSettings.State,
    ): String? {
        val pkg = InspectTargetResolver.resolve(context, args)
        if (pkg.isEmpty()) {
            lastError = failure(
                "APP_NOT_IN_FOREGROUND",
                "没找到可透视的目标应用：请先在虚拟屏打开目标应用再透视，或显式传 " +
                    "package_name=目标包名；不要传 io.github.mangi.eta，不要重复同一调用",
            )
            return null
        }
        if (!DeviceToolContract.validPackageName(pkg)) {
            lastError = failure("INVALID_PACKAGE", "包名格式无效")
            return null
        }
        AppInspectSettings.denialReason(state, pkg, context.packageName)?.let {
            lastError = failure("APP_INSPECT_BLOCKED", "「$pkg」$it，已拒绝透视")
                .put("package_name", pkg)
            return null
        }
        return pkg
    }

    private var lastError: JSONObject = failure("APP_INSPECT_FAILED", "透视失败")

    private fun secureStatusOf(
        packageName: String,
        displayId: Int?,
    ): AppInspectPolicy.SecureStatus {
        val result = root.execute(
            "dumpsys window windows | grep -E 'Window #|mDisplayId=|fl='",
            timeoutMillis = 10_000,
            maxOutputBytes = 1024 * 1024,
        )
        if (!result.ok) return AppInspectPolicy.SecureStatus.UNKNOWN
        return AppInspectPolicy.secureStatus(result.stdout, packageName, displayId)
    }

    // ---- artseek tree ----

    private data class TreeCapture(
        val packageName: String,
        val nodes: List<Node>,
        val truncated: Boolean,
        val secureStatus: AppInspectPolicy.SecureStatus,
        val maskAllText: Boolean,
        val totalSeen: Int = nodes.size,
    )

    internal data class Node(
        val index: Int,
        val parentIndex: Int,
        val depth: Int,
        val className: String,
        val viewId: String,
        val text: String,
        val desc: String,
        val bounds: List<Int>,
        val clickable: Boolean,
        val scrollable: Boolean,
        val enabled: Boolean,
        val addr: String,
        val resourceIdInt: Int = 0,
        val a11yViewId: Int = 0,
        var childCount: Int = 0,
    )

    /**
     * 分批自动取全（2.2.1）：不传 max_nodes，artseek 层文本优先+骨架
     * 压缩拼全（上限见 ArtseekProtocol.AUTO_MAX_NODES），模型无需猜数，
     * 900–1000 节点不撞 OUTPUT_LIMIT。本层合并富节点/骨架/文字骨架
     * 还原完整节点表（含 bounds/flags/view_id），内部选卡与列表聚合
     * 拿到的是全量，不受模型侧压缩分级影响。
     */
    private fun captureTree(
        args: JSONObject,
        state: AppInspectSettings.State,
    ): TreeCapture? {
        val pkg = resolveTarget(args, state) ?: return null
        val displayId = if (args.has("display_id")) args.optInt("display_id") else null
        val secureStatus = secureStatusOf(pkg, displayId)
        if (secureStatus == AppInspectPolicy.SecureStatus.SECURE &&
            !state.effectiveAllowSecure
        ) {
            lastError = failure(
                "FLAG_SECURE_BLOCKED",
                "「$pkg」当前窗口带 FLAG_SECURE 安全标记，已拦截透视；" +
                    "高级档可在设置页放行安全窗口",
            ).put("package_name", pkg)
            return null
        }
        val response = runCatching {
            ArtseekRuntime.execute(
                context,
                root,
                JSONObject()
                    .put("action", "tree")
                    .put("package_name", pkg)
                    .put("timeout_ms", args.optInt("timeout_ms", 15_000).coerceIn(500, 25_000)),
            )
        }.getOrElse { error ->
            lastError = failure(
                "MAPLE_INSPECT_FAILED",
                "artseek 透视引擎执行失败：${error.message}；确认目标应用在虚拟屏前台、" +
                    "Root 可用后只重试一次，不要盲重试",
            ).put("package_name", pkg)
            return null
        }
        if (!response.optBoolean("ok")) {
            val error = response.optJSONObject("error")
            lastError = failure(
                error?.optString("code")?.takeIf(String::isNotBlank) ?: "MAPLE_INSPECT_FAILED",
                (error?.optString("message")?.takeIf(String::isNotBlank)
                    ?: "artseek 透视引擎未读到目标界面") +
                    "；确认「$pkg」在虚拟屏前台打开后只重试一次，不要盲重试",
            ).put("package_name", pkg)
            return null
        }
        val data = response.optJSONObject("data") ?: JSONObject()
        return TreeCapture(
            packageName = pkg,
            nodes = nodesFromCompact(data, resourceNameResolver(pkg)),
            truncated = data.optBoolean("truncated"),
            secureStatus = secureStatus,
            // 安全状态未知时宁可文本全掩，也不把未知当安全。
            maskAllText = secureStatus == AppInspectPolicy.SecureStatus.UNKNOWN,
            totalSeen = data.optInt("total_nodes_seen", 0),
        )
    }

    /**
     * artseek 节点只有 resourceIdInt（整数）与 a11yViewId（无障碍虚拟 id），
     * 没有资源名；view_id 兼容字段须解析成资源入口名（如 tb_xxx），
     * app_direct 选卡靠它。解析不到留空，不拿整数冒充资源名。
     */
    private fun resourceNameResolver(pkg: String): (Int) -> String {
        val resources = runCatching {
            context.packageManager.getResourcesForApplication(pkg)
        }.getOrNull() ?: return { "" }
        val cache = HashMap<Int, String>()
        return { id ->
            if (id == 0) {
                ""
            } else {
                cache.getOrPut(id) {
                    runCatching { resources.getResourceEntryName(id) }
                        .getOrDefault("")
                }
            }
        }
    }

    private fun viewTree(args: JSONObject, state: AppInspectSettings.State): JSONObject {
        // max_nodes 忽略：软件分批自动取全，模型不猜数（2.2.1）。
        val tree = captureTree(args, state) ?: return lastError
        // filter 为旧参数名，query 为 2.1.8 目录名，两者都认。
        val filter = args.optString("filter").trim()
            .ifEmpty { args.optString("query").trim() }
        val matched = tree.nodes.filter { node ->
            filter.isEmpty() || filter in node.text || filter in node.desc ||
                filter in node.className || filter in node.viewId
        }
        val texts = tree.nodes.mapNotNull { nodeText(it, state, tree.maskAllText) }.distinct()
        // 文本优先分级拼装：富节点进 nodes，纯结构进 skeleton 紧凑数组；
        // 超预算按批降级（资源 id→骨架、可点→骨架、文字→text_skeleton
        // 保文字/bounds/view_id），全量节点一个不少，不 OUTPUT_LIMIT。
        val classes = mutableListOf<String>()
        val classIndex = HashMap<String, Int>()
        fun intern(className: String): Int = classIndex.getOrPut(className) {
            classes += className
            classes.lastIndex
        }
        matched.forEach { intern(it.className) }
        fun tierOf(node: Node): Int = when {
            (node.text.isNotBlank() && node.text != "null") ||
                (node.desc.isNotBlank() && node.desc != "null") -> 0
            node.clickable || node.scrollable -> 1
            node.viewId.isNotEmpty() || node.resourceIdInt != 0 -> 2
            else -> 3
        }
        // form: 0=富节点 1=骨架 2=文字骨架
        val forms = matched.associate { it.index to if (tierOf(it) < 3) 0 else 1 }
            .toMutableMap()
        fun assemble(): JSONObject {
            val nodesJson = JSONArray()
            val skeleton = JSONArray()
            val textSkeleton = JSONArray()
            for (node in matched) {
                val flags = (if (node.clickable) 1 else 0) or
                    (if (node.scrollable) 2 else 0)
                when (forms[node.index]) {
                    0 -> nodesJson.put(nodeJson(node, state, tree.maskAllText))
                    2 -> textSkeleton.put(
                        JSONArray(
                            listOf(
                                node.index, node.parentIndex, node.depth,
                                intern(node.className),
                                nodeText(node, state, tree.maskAllText).orEmpty(),
                                node.resourceIdInt,
                                node.bounds[0], node.bounds[1],
                                node.bounds[2], node.bounds[3], flags,
                                node.viewId,
                            ),
                        ),
                    )
                    else -> skeleton.put(
                        JSONArray(
                            listOf(
                                node.index, node.parentIndex, node.depth,
                                intern(node.className),
                                node.bounds[0], node.bounds[1],
                                node.bounds[2], node.bounds[3],
                                flags, node.resourceIdInt, node.viewId,
                            ),
                        ),
                    )
                }
            }
            return baseResult("view_tree", tree)
                .put("nodes", nodesJson)
                .put("node_count", nodesJson.length())
                .put("skeleton", skeleton)
                .put("text_skeleton", textSkeleton)
                .put("skeleton_nodes", skeleton.length() + textSkeleton.length())
                .put("classes", JSONArray(classes))
                .put(
                    "skeleton_format",
                    "[index,parent,depth,class_idx,left,top,right,bottom,flags,resourceIdInt]" +
                        "（flags bit0=clickable bit1=scrollable），class_idx 查 classes 表；" +
                        "text_skeleton 为 [index,parent,depth,class_idx,text,resourceIdInt," +
                        "left,top,right,bottom,flags,view_id]，skeleton 末位同为 view_id",
                )
                .put("texts", JSONArray(texts))
                .put("text_count", texts.size)
                .put("matched_count", matched.size)
                .put("total_nodes", tree.nodes.size)
                .put("returned_nodes", matched.size)
                .put("complete", !tree.truncated)
                .put("truncated", tree.truncated)
                .put(
                    "note",
                    "artseek 原生 View 树（仅有效可见节点）已自动取全：nodes 为文字/" +
                        "可点/有 view_id 的富节点，skeleton 为纯结构骨架，两者合起来是全量；" +
                        "selected/checked/editable/password/focused 引擎不提供，未输出勿据此判断",
                )
        }
        var result = assemble()
        while (result.toString().length > VIEW_TREE_BUDGET_CHARS) {
            val rich = matched.filter { forms[it.index] == 0 }
            val batch = when {
                rich.any { tierOf(it) == 2 } -> rich.filter { tierOf(it) == 2 }.takeLast(64)
                rich.any { tierOf(it) == 1 } -> rich.filter { tierOf(it) == 1 }.takeLast(64)
                rich.isNotEmpty() -> rich.takeLast(64)
                else -> emptyList()
            }
            if (batch.isEmpty()) break
            batch.forEach { forms[it.index] = if (tierOf(it) == 0) 2 else 1 }
            result = assemble()
        }
        return result
    }

    private fun extractList(args: JSONObject, state: AppInspectSettings.State): JSONObject {
        val tree = captureTree(args, state) ?: return lastError
        val limit = args.optInt("limit", 20).coerceIn(1, 50)
        val offset = args.optInt("offset", 0).coerceAtLeast(0)
        val items = extractItems(tree.nodes, state, tree.maskAllText, offset, limit)
        val texts = tree.nodes.mapNotNull { nodeText(it, state, tree.maskAllText) }.distinct()
        return baseResult("extract_list", tree)
            .put("container_class", items.containerClass ?: JSONObject.NULL)
            .put("items", items.items)
            .put("item_count", items.items.length())
            .put("total_items", items.totalItems)
            .put("offset", offset)
            .put("has_more", offset + items.items.length() < items.totalItems)
            .put("texts", JSONArray(texts))
            .put("text_count", texts.size)
            .put("truncated", tree.truncated)
            .put(
                "note",
                if (items.items.length() > 0) {
                    "条目由 artseek View 树层级聚合（已挂载可见条目），" +
                        "非 Adapter 未上屏数据；不翻页只能读到当前已加载部分"
                } else {
                    "未提取到列表条目：artseek 树共 ${tree.nodes.size} 个节点且无带文字条目；" +
                        "请确认目标应用在虚拟屏前台打开到列表页后重试，或改用 view_tree 看 texts"
                },
            )
    }

    internal data class ExtractedItems(
        val containerClass: String?,
        val items: JSONArray,
        val totalItems: Int,
    )

    // ---- 高级档：活跃内存实例与对象下钻（Artseek instances/dumpobj） ----

    private fun findInstances(args: JSONObject, state: AppInspectSettings.State): JSONObject {
        val classQuery = args.optString("class_query").trim()
        if (classQuery.isEmpty()) {
            return failure("INVALID_ARGUMENT", "find_instances 需要 class_query（类名片段）")
        }
        val pkg = resolveTarget(args, state) ?: return lastError
        val limit = args.optInt("limit", 20).coerceIn(1, 50)
        // 混淆映射表原始名检索：query 命中原始类名且本身不是混淆名时，
        // 反查混淆名逐个检索合并；候选 >5 只取前 5 并标注。
        val candidates = runCatching { mappingStore.findByOriginal(classQuery, limit = 6) }
            .getOrDefault(emptyList())
        val queryIsObfuscated =
            runCatching { mappingStore.originalOf(classQuery) }.getOrNull() != null
        val searches: List<Pair<String, String?>> =
            if (candidates.isEmpty() || queryIsObfuscated) {
                listOf(classQuery to null)
            } else {
                candidates.take(MAX_MAPPING_CANDIDATES).map { (original, obfuscated) ->
                    obfuscated to original
                }
            }
        val instances = JSONArray()
        val seenRefs = mutableSetOf<String>()
        var matchedTotal = 0
        var rawData: JSONObject? = null
        var lastFailure: JSONObject? = null
        for ((searchQuery, original) in searches) {
            if (instances.length() >= limit) break
            val response = artseek(
                "instances", pkg,
                JSONObject().put("type", searchQuery).put("limit", limit),
                args,
            )
            if (!response.optBoolean("ok")) {
                lastFailure = artseekFailure(response, pkg)
                continue
            }
            val data = response.optJSONObject("data") ?: JSONObject()
            if (rawData == null) rawData = data
            // artseek instances 返回 {type,total,items:[{addr,className}]}
            matchedTotal += data.optInt("total", 0)
            for (item in instanceItems(data)) {
                if (instances.length() >= limit) break
                val ref = item.optString("target_ref")
                if (ref.isNotEmpty() && !seenRefs.add(ref)) continue
                if (original != null && !item.has("_class_original")) {
                    item.put("_class_original", original)
                }
                instances.put(item)
            }
        }
        if (rawData == null) return lastFailure ?: failure("MAPLE_INSPECT_FAILED", "find_instances 未返回结果")
        val result = JSONObject()
            .put("ok", true)
            .put("engine", ENGINE)
            .put("tool", "app_inspect")
            .put("action", "find_instances")
            .put("package_name", pkg)
            .put("class_query", classQuery)
            .put("instances", instances)
            .put("matched_count", maxOf(matchedTotal, instances.length()))
            .put("returned_count", instances.length())
            .put("has_more", matchedTotal > instances.length())
            .put("data", rawData)
            .put("read_only", true)
            .put(
                "note",
                "实例为 artseek 活跃内存对象图；target_ref 为对象 addr，" +
                    "只在目标进程存活且对象未回收期间有效，下钻用 inspect_object",
            )
        if (candidates.isNotEmpty() && !queryIsObfuscated) {
            result.put(
                "mapping_candidates",
                JSONArray(candidates.map { (original, obfuscated) ->
                    JSONObject().put("original", original).put("obfuscated", obfuscated)
                }),
            )
            if (candidates.size > MAX_MAPPING_CANDIDATES) {
                result.put("mapping_candidates_truncated", true)
            }
        }
        return result
    }

    private fun inspectObject(args: JSONObject, state: AppInspectSettings.State): JSONObject {
        val ref = args.optString("target_ref").trim()
        if (ref.isEmpty()) {
            return failure(
                "INVALID_ARGUMENT",
                "inspect_object 需要 target_ref（对象 addr，来自 find_instances 或 view_tree 节点）",
            )
        }
        val pkg = resolveTarget(args, state) ?: return lastError
        // artseek dumpobj 协议参数：addr/depth/expandCollections/maxArrayItems
        // （protocol.md），不是 maxDepth。
        val params = JSONObject()
            .put("addr", ref)
            .put("depth", args.optInt("max_depth", 2).coerceIn(0, 4))
            .put("expandCollections", true)
            .put("maxArrayItems", args.optInt("limit", 20).coerceIn(1, 50))
        val response = artseek("dumpobj", pkg, params, args)
        if (!response.optBoolean("ok")) return artseekFailure(response, pkg)
        return JSONObject()
            .put("ok", true)
            .put("engine", ENGINE)
            .put("tool", "app_inspect")
            .put("action", "inspect_object")
            .put("package_name", pkg)
            .put("target_ref", ref)
            .put("object", response.optJSONObject("data") ?: JSONObject())
            .put("read_only", true)
            .put("note", "对象为 artseek 活跃内存下钻结果，非堆快照")
    }

    private fun artseek(
        action: String,
        pkg: String,
        params: JSONObject,
        args: JSONObject,
    ): JSONObject = runCatching {
        ArtseekRuntime.execute(
            context,
            root,
            JSONObject()
                .put("action", action)
                .put("package_name", pkg)
                .put("params", params)
                .put("timeout_ms", args.optInt("timeout_ms", 15_000).coerceIn(500, 25_000)),
        )
    }.getOrElse { error ->
        JSONObject()
            .put("ok", false)
            .put(
                "error",
                JSONObject()
                    .put("code", "MAPLE_INSPECT_FAILED")
                    .put("message", "artseek 透视引擎执行失败：${error.message}"),
            )
    }

    private fun artseekFailure(response: JSONObject, pkg: String): JSONObject {
        val error = response.optJSONObject("error")
        return failure(
            error?.optString("code")?.takeIf(String::isNotBlank) ?: "MAPLE_INSPECT_FAILED",
            (error?.optString("message")?.takeIf(String::isNotBlank)
                ?: "artseek 透视引擎执行失败") +
                "；确认「$pkg」在虚拟屏前台打开后只重试一次，不要盲重试",
        ).put("package_name", pkg)
    }

    /** Artseek instances data 形态不固定：认常见数组键，统一补 target_ref/class_name。 */
    internal fun instanceItems(data: JSONObject): List<JSONObject> {
        val array = listOf("instances", "items", "results", "objects")
            .firstNotNullOfOrNull { data.optJSONArray(it) }
            ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val raw = array.optJSONObject(i) ?: return@mapNotNull null
            val item = JSONObject(raw.toString())
            val ref = listOf("addr", "ref", "target_ref", "address")
                .firstNotNullOfOrNull { item.optString(it).takeIf(String::isNotBlank) }
            if (ref != null) item.put("target_ref", ref)
            if (!item.has("class_name")) {
                item.optString("className").takeIf(String::isNotBlank)
                    ?.let { item.put("class_name", it) }
            }
            item
        }
    }

    // ---- 节点转换与文本脱敏 ----

    private fun baseResult(action: String, tree: TreeCapture): JSONObject = JSONObject()
        .put("ok", true)
        .put("engine", ENGINE)
        .put("tool", "app_inspect")
        .put("action", action)
        .put("package_name", tree.packageName)
        .put("secure_status", tree.secureStatus.name.lowercase())
        .put("source", "artseek_tree")
        .put("native_node_count", tree.nodes.size)
        .put("native_nodes_total", tree.nodes.size)
        .put("total_nodes_seen", maxOf(tree.totalSeen, tree.nodes.size))
        .put("complete", !tree.truncated)
        .put("summary", "共透视 ${tree.nodes.size} 个原生节点（artseek）")
        .put("read_only", true)

    private fun nodeText(
        node: Node,
        state: AppInspectSettings.State,
        maskAllText: Boolean,
    ): String? {
        val raw = node.text.ifBlank { node.desc }.trim()
        if (raw.isEmpty() || raw == "null") return null
        return maskNodeText(node, raw, state, maskAllText)
    }

    /** 安全状态未知全掩；其余敏感形态按过滤开关脱敏（密码标记引擎不提供，
     * 靠敏感 view_id 上下文 + 末道脱敏兜底）。 */
    private fun maskNodeText(
        node: Node,
        raw: String,
        state: AppInspectSettings.State,
        maskAllText: Boolean,
    ): String {
        if (maskAllText) return AppInspectPolicy.MASK
        if (!state.effectiveRedact) return raw
        return AppInspectPolicy.maskText(raw, AppInspectPolicy.isSensitiveName(node.viewId))
    }

    /**
     * 富节点 JSON（2.2.1 瘦身）：只输出非默认字段。visible=true、
     * editable/password/focused/selected=false、checked=null、enabled=true
     * 为引擎默认值不输出，内部解析方按缺省还原；空 text/desc/view_id、
     * 零资源 id 同样省略，900–1000 节点拼装不超预算。
     */
    private fun nodeJson(
        node: Node,
        state: AppInspectSettings.State,
        maskAllText: Boolean,
    ): JSONObject {
        val json = JSONObject()
            .put("index", node.index)
            .put("parent", node.parentIndex)
            .put("depth", node.depth)
            .put("class_name", node.className)
            .put("bounds", JSONArray(node.bounds))
        if (node.viewId.isNotEmpty()) json.put("view_id", node.viewId)
        node.text.takeIf { it.isNotEmpty() && it != "null" }
            ?.let { json.put("text", maskNodeText(node, it, state, maskAllText)) }
        node.desc.takeIf { it.isNotEmpty() && it != "null" }
            ?.let { json.put("desc", maskNodeText(node, it, state, maskAllText)) }
        if (node.clickable) json.put("clickable", true)
        if (node.scrollable) json.put("scrollable", true)
        if (!node.enabled) json.put("enabled", false)
        if (node.childCount > 0) json.put("child_count", node.childCount)
        if (node.resourceIdInt != 0) json.put("resource_id_int", node.resourceIdInt)
        if (node.a11yViewId != 0) json.put("a11y_view_id", node.a11yViewId)
        if (node.addr.isNotEmpty()) json.put("target_ref", node.addr)
        return json
    }

    private fun failure(code: String, message: String): JSONObject = JSONObject()
        .put("ok", false)
        .put("engine", ENGINE)
        .put("tool", "app_inspect")
        .put("code", code)
        .put("message", message)

    internal companion object {
        const val ENGINE = "artseek"

        /** 自动取全上限，与 ArtseekProtocol.AUTO_MAX_NODES 同步。 */
        const val MAX_TREE_NODES = 2_000

        /** view_tree 模型侧拼装预算（字符），超了分批降级到骨架。 */
        const val VIEW_TREE_BUDGET_CHARS = 60_000
        const val MAX_MAPPING_CANDIDATES = 5
        val LIST_CLASS_HINTS = listOf(
            "RecyclerView", "ListView", "GridView", "ViewPager", "ScrollView",
        )
        val URL_REGEX = Regex("""https?://[^\s"'<>）)]+""")

        /**
         * artseek compactTree native_views（深度优先、depth 标注）→ 兼容节点：
         * parent 由 depth 栈推导，bounds 兼容数组/对象两种形态。
         */
        fun nodesFromNativeViews(
            nativeViews: JSONArray,
            resolveViewId: (Int) -> String = { "" },
        ): List<Node> {
            val nodes = mutableListOf<Node>()
            val stack = mutableListOf<Int>() // stack[depth] = 该深度最近节点 index
            for (i in 0 until nativeViews.length()) {
                val raw = nativeViews.optJSONObject(i) ?: continue
                val depth = raw.optInt("depth", 0).coerceAtLeast(0)
                while (stack.size > depth) stack.removeAt(stack.lastIndex)
                val parent = if (depth == 0) -1 else stack.getOrElse(depth - 1) { -1 }
                val node = Node(
                    index = nodes.size,
                    parentIndex = parent,
                    depth = depth,
                    className = raw.optString("className"),
                    viewId = resolveViewId(raw.optInt("resourceIdInt", 0)),
                    text = raw.optString("text"),
                    desc = raw.optString("desc"),
                    bounds = boundsOf(raw),
                    clickable = raw.optBoolean("clickable"),
                    scrollable = raw.optBoolean("scrollable"),
                    enabled = raw.optBoolean("enabled", true),
                    addr = raw.optString("addr"),
                    resourceIdInt = raw.optInt("resourceIdInt", 0),
                    a11yViewId = raw.optInt("a11yViewId", 0),
                )
                if (parent >= 0) nodes[parent].childCount++
                nodes += node
                if (stack.size == depth) stack += node.index else stack[depth] = node.index
            }
            return nodes
        }

        /**
         * artseek compactTree 三层（native_views 富节点 + skeleton 骨架 +
         * text_skeleton 文字骨架，类名驻留 classes 表）→ 全量兼容节点：
         * 按 index 排序、parent 原样保留、child_count 由 parent 关系重算。
         * 骨架保留 bounds/flags/resourceIdInt，内部选卡祖先行框、列表
         * 容器与 view_id 判定不因模型侧压缩丢信息；仅 addr 在骨架层没有。
         */
        fun nodesFromCompact(
            data: JSONObject,
            resolveViewId: (Int) -> String = { "" },
        ): List<Node> {
            val classes = data.optJSONArray("classes") ?: JSONArray()
            fun classOf(raw: JSONObject): String =
                raw.optString("className").ifBlank {
                    classes.optString(raw.optInt("class_idx", -1))
                }
            fun classOfIdx(idx: Int): String = classes.optString(idx)
            val nodes = mutableListOf<Node>()
            val rich = data.optJSONArray("native_views") ?: JSONArray()
            for (i in 0 until rich.length()) {
                val raw = rich.optJSONObject(i) ?: continue
                val resourceId = raw.optInt("resourceIdInt", 0)
                nodes += Node(
                    index = raw.optInt("index", nodes.size),
                    parentIndex = raw.optInt("parent", -1),
                    depth = raw.optInt("depth", 0),
                    className = classOf(raw),
                    viewId = resolveViewId(resourceId),
                    text = raw.optString("text"),
                    desc = raw.optString("desc"),
                    bounds = boundsOf(raw),
                    clickable = raw.optBoolean("clickable"),
                    scrollable = raw.optBoolean("scrollable"),
                    enabled = raw.optBoolean("enabled", true),
                    addr = raw.optString("addr"),
                    resourceIdInt = resourceId,
                    a11yViewId = raw.optInt("a11yViewId", 0),
                )
            }
            val skeleton = data.optJSONArray("skeleton") ?: JSONArray()
            for (i in 0 until skeleton.length()) {
                val row = skeleton.optJSONArray(i) ?: continue
                if (row.length() < 8) continue
                val flags = row.optInt(8, 0)
                val resourceId = row.optInt(9, 0)
                nodes += Node(
                    index = row.optInt(0),
                    parentIndex = row.optInt(1, -1),
                    depth = row.optInt(2),
                    className = classOfIdx(row.optInt(3, -1)),
                    viewId = resolveViewId(resourceId),
                    text = "",
                    desc = "",
                    bounds = listOf(row.optInt(4), row.optInt(5), row.optInt(6), row.optInt(7)),
                    clickable = flags and 1 != 0,
                    scrollable = flags and 2 != 0,
                    enabled = true,
                    addr = "",
                    resourceIdInt = resourceId,
                )
            }
            val textSkeleton = data.optJSONArray("text_skeleton") ?: JSONArray()
            for (i in 0 until textSkeleton.length()) {
                val row = textSkeleton.optJSONArray(i) ?: continue
                if (row.length() < 10) continue
                val flags = row.optInt(10, 0)
                val resourceId = row.optInt(5, 0)
                nodes += Node(
                    index = row.optInt(0),
                    parentIndex = row.optInt(1, -1),
                    depth = row.optInt(2),
                    className = classOfIdx(row.optInt(3, -1)),
                    viewId = resolveViewId(resourceId),
                    text = row.optString(4),
                    desc = "",
                    bounds = listOf(row.optInt(6), row.optInt(7), row.optInt(8), row.optInt(9)),
                    clickable = flags and 1 != 0,
                    scrollable = flags and 2 != 0,
                    enabled = true,
                    addr = "",
                    resourceIdInt = resourceId,
                )
            }
            nodes.sortBy { it.index }
            val byIndex = nodes.associateBy { it.index }
            nodes.forEach { node -> byIndex[node.parentIndex]?.let { it.childCount++ } }
            return nodes
        }

        fun boundsOf(raw: JSONObject): List<Int> {
            val bounds = raw.opt("screenBounds") ?: raw.opt("visibleBounds") ?: raw.opt("bounds")
            return when (bounds) {
                is JSONArray -> (0 until minOf(4, bounds.length()))
                    .map { bounds.optInt(it) }
                    .let { if (it.size == 4) it else listOf(0, 0, 0, 0) }
                is JSONObject -> {
                    val left = bounds.optInt("left", bounds.optInt("x"))
                    val top = bounds.optInt("top", bounds.optInt("y"))
                    val right = if (bounds.has("right")) {
                        bounds.optInt("right")
                    } else {
                        left + bounds.optInt("width")
                    }
                    val bottom = if (bounds.has("bottom")) {
                        bounds.optInt("bottom")
                    } else {
                        top + bounds.optInt("height")
                    }
                    listOf(left, top, right, bottom)
                }
                else -> listOf(0, 0, 0, 0)
            }
        }
    }

    /** extract_list 纯聚合：最大列表容器直接子项逐条聚合后代文本。 */
    internal fun extractItems(
        nodes: List<Node>,
        state: AppInspectSettings.State,
        maskAllText: Boolean,
        offset: Int,
        limit: Int,
    ): ExtractedItems {
        val childrenOf = nodes.groupBy { it.parentIndex }
        fun descendants(index: Int): List<Node> {
            val out = mutableListOf<Node>()
            val stack = ArrayDeque(childrenOf[index].orEmpty())
            while (stack.isNotEmpty()) {
                val node = stack.removeLast()
                out += node
                stack.addAll(childrenOf[node.index].orEmpty())
            }
            return out
        }
        val containers = nodes.filter { node ->
            node.childCount > 0 &&
                (node.scrollable || LIST_CLASS_HINTS.any { it in node.className })
        }.sortedByDescending { it.childCount }
        val items = JSONArray()
        if (containers.isNotEmpty()) {
            val container = containers.first()
            val itemNodes = childrenOf[container.index].orEmpty()
            for (item in itemNodes.drop(offset).take(limit)) {
                val texts = (listOf(item) + descendants(item.index))
                    .mapNotNull { nodeText(it, state, maskAllText) }
                    .distinct()
                items.put(
                    JSONObject()
                        .put("index", item.index)
                        .put("class_name", item.className)
                        .put("bounds", JSONArray(item.bounds))
                        .put("clickable", item.clickable)
                        .put("target_ref", item.addr.ifEmpty { JSONObject.NULL })
                        .put("texts", JSONArray(texts.take(12)))
                        .put("urls", JSONArray(extractUrls(texts).take(8))),
                )
            }
            return ExtractedItems(container.className, items, itemNodes.size)
        }
        // 无列表容器时退化为可见文本行批量提取，不伪造列表结构。
        val rows = nodes.mapNotNull { node ->
            nodeText(node, state, maskAllText)?.let { node to it }
        }
        for ((node, text) in rows.drop(offset).take(limit)) {
            items.put(
                JSONObject()
                    .put("index", node.index)
                    .put("class_name", node.className)
                    .put("bounds", JSONArray(node.bounds))
                    .put("clickable", node.clickable)
                    .put("target_ref", node.addr.ifEmpty { JSONObject.NULL })
                    .put("texts", JSONArray(listOf(text)))
                    .put("urls", JSONArray(extractUrls(listOf(text)).take(8))),
            )
        }
        return ExtractedItems(null, items, rows.size)
    }

    private fun extractUrls(texts: List<String>): List<String> =
        texts.flatMap { text -> URL_REGEX.findAll(text).map { it.value } }.distinct()
}
