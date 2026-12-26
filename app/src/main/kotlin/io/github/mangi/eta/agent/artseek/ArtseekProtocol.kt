package io.github.mangi.eta.agent.artseek

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal object ArtseekProtocol {
    const val TOOL = "runtime_inspect"
    val actions = listOf("ping", "selfcheck", "calibrate", "roots", "tree", "instances", "dumpobj", "whorefs", "strsearch", "query", "batch")

    fun request(args: JSONObject): JSONObject {
        // 自愈：action 缺失/为空默认 tree；mode/op/type 参数名与 view_tree 别名纠正映射。
        val rawAction = listOf("action", "mode", "op", "type")
            .firstNotNullOfOrNull { args.optString(it).trim().lowercase().takeIf(String::isNotEmpty) }
            .orEmpty()
        val action = when (rawAction) {
            "", "view_tree", "viewtree", "ui_tree", "界面树" -> "tree"
            "self_check" -> "selfcheck"
            else -> rawAction
        }
        require(action in actions) { "Unknown runtime inspection action" }
        val pkg = listOf("package_name", "pkg", "package", "app_package")
            .firstNotNullOfOrNull { args.optString(it).trim().takeIf(String::isNotEmpty) }
            .orEmpty()
        val pid = args.optInt("pid", 0)
        require(pkg.isEmpty() || pkg.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+(?:[:][A-Za-z0-9_.]+)?"))) { "Invalid package_name" }
        require(pid >= 0) { "pid must be positive" }
        require(action in setOf("ping", "calibrate") || pkg.isNotBlank() || pid > 0) { "package_name or pid is required" }
        val params = JSONObject((args.optJSONObject("params") ?: JSONObject()).toString())
        // 2.2.0 参数自愈：模型常把 type/needle/addr/kind 写在顶层或用别名，
        // 自动归一化进 params 再执行，不让参数写错变成红字失败盲重试。
        fun lift(target: String, vararg aliases: String) {
            if (params.optString(target).isNotBlank()) return
            val value = (listOf(target) + aliases).firstNotNullOfOrNull { key ->
                args.optString(key).trim().takeIf(String::isNotEmpty)
                    ?: params.optString(key).trim().takeIf(String::isNotEmpty)
            }
            if (value != null) params.put(target, value)
        }
        when (action) {
            "instances" -> {
                lift("type", "class_query", "className", "class_name", "query", "filter", "name")
                require(params.optString("type").isNotBlank()) {
                    "instances 必须传 type=类名片段，如 {\"action\":\"instances\",\"type\":\"*Session\"}；不要只传 action"
                }
            }
            "strsearch" -> {
                lift("needle", "text", "query", "keyword", "search", "value")
                require(params.optString("needle").isNotBlank()) {
                    "strsearch 必须传 needle=要搜的字符串，如 {\"action\":\"strsearch\",\"needle\":\"token\"}"
                }
            }
            "dumpobj", "whorefs" -> {
                lift("addr", "target_ref", "address", "ref", "object_addr")
                require(params.optString("addr").isNotBlank()) {
                    "$action 必须传 addr=对象地址（如 0x12c04800，来自 instances/tree 结果）"
                }
            }
            "query" -> {
                // root/steps 写在顶层时提升；只给 type/text 时自动组装 root。
                for (key in listOf("root", "steps", "collection")) {
                    if (!params.has(key) && args.has(key)) params.put(key, args.get(key))
                }
                if (!params.has("root")) {
                    val type = listOf("type", "class_query").firstNotNullOfOrNull {
                        args.optString(it).trim().takeIf(String::isNotEmpty)
                    }
                    val text = listOf("text", "needle", "query").firstNotNullOfOrNull {
                        args.optString(it).trim().takeIf(String::isNotEmpty)
                    }
                    val kind = args.optString("kind").trim().lowercase()
                    when {
                        kind == "scan" || (kind.isEmpty() && type != null) -> params.put(
                            "root",
                            JSONObject().put("kind", "scan").put("type", type ?: "*")
                                .put("limit", 64),
                        )
                        kind == "view" || text != null -> params.put(
                            "root",
                            JSONObject().put("kind", "view").put("text", text.orEmpty()),
                        )
                        kind == "activity" -> params.put(
                            "root", JSONObject().put("kind", "activity"),
                        )
                        else -> throw IllegalArgumentException(
                            "query 必须传 params.root（含 kind=scan/view/activity/addr），" +
                                "如 {\"action\":\"query\",\"params\":{\"root\":{\"kind\":\"scan\",\"type\":\"*Session\"},\"steps\":[{\"op\":\"ref\"}]}}；" +
                                "或只传 type=类名片段自动组装 scan",
                        )
                    }
                }
                if (!params.has("steps")) params.put("steps", JSONArray().put(JSONObject().put("op", "ref")))
            }
            "batch" -> {
                if (!params.has("requests") && args.has("requests")) {
                    params.put("requests", args.get("requests"))
                }
            }
        }
        if (action == "tree") params.put("maxDepth", params.optInt("maxDepth", 16).coerceIn(1, 32))
        if (action in setOf("instances", "strsearch", "whorefs")) params.put("limit", params.optInt("limit", 64).coerceIn(1, 256))
        return JSONObject().put("id", UUID.randomUUID().toString()).put("op", action)
            .put("freeze", false).put("madvise", false)
            .put("timeoutMs", args.optInt("timeout_ms", 8_000).coerceIn(500, 25_000)).put("params", params)
            .also { if (pkg.isNotBlank()) it.put("pkg", pkg); if (pid > 0) it.put("pid", pid) }
    }

    /** 单次透视自动取全的节点上限（软件内部定，不让模型猜 max_nodes）。 */
    const val AUTO_MAX_NODES = 2_000

    /** 压缩后树 JSON 的字符预算，保证不撞运行时 64K OUTPUT_LIMIT。 */
    const val TREE_BUDGET_CHARS = 56_000

    private enum class NodeForm { RICH, SKELETON, TEXT_SKELETON }

    private class CollectedNode(
        val index: Int,
        val parent: Int,
        val depth: Int,
        val classIdx: Int,
        val raw: JSONObject,
        /** 0=有文字/描述 1=可点/可滚 2=有资源 id 3=纯结构骨架。 */
        val tier: Int,
        var form: NodeForm,
    )

    /**
     * 透视树分批自动取全（2.2.1）：不再按 max_nodes 截断、不用模型猜数。
     * 全量收集可见节点（上限 [AUTO_MAX_NODES]），文本优先：有文字/描述、
     * 可点/可滚、有资源 id 的节点进 native_views 富节点（类名驻留到
     * classes 表、只留非默认字段），纯结构节点进 skeleton 紧凑数组
     * [index,parent,depth,class_idx,left,top,right,bottom,flags,resourceIdInt]
     * （flags bit0=clickable bit1=scrollable；bounds/flags/资源 id 保留，
     * 供选卡祖先行框与列表容器判定）。拼装超 [budgetChars] 时按批降级
     * （资源 id→骨架、可点→骨架、文字→text_skeleton 数组保文字与 bounds、
     * 最后才缩单条文字长度），900–1000 节点也完整返回而非 OUTPUT_LIMIT；
     * 只有超过 [AUTO_MAX_NODES] 或深度 >32 才 truncated=true。
     * Native addresses are references for read queries, never accessibility node IDs.
     */
    fun compactTree(data: JSONObject, budgetChars: Int = TREE_BUDGET_CHARS): JSONObject {
        val classes = mutableListOf<String>()
        val classIndex = HashMap<String, Int>()
        fun intern(className: String): Int = classIndex.getOrPut(className) {
            classes += className
            classes.lastIndex
        }
        val collected = mutableListOf<CollectedNode>()
        var totalSeen = 0
        var truncated = false
        fun visit(node: JSONObject, depth: Int, parent: Int) {
            if (depth > 32) { truncated = true; return }
            var myIndex = parent
            if (node.optBoolean("effectiveVisible", true)) {
                totalSeen++
                if (collected.size >= AUTO_MAX_NODES) {
                    truncated = true
                } else {
                    val text = node.optString("text").trim()
                    val desc = node.optString("desc").trim()
                    val tier = when {
                        (text.isNotEmpty() && text != "null") ||
                            (desc.isNotEmpty() && desc != "null") -> 0
                        node.optBoolean("clickable") || node.optBoolean("scrollable") -> 1
                        node.optInt("resourceIdInt", 0) != 0 ||
                            node.optInt("a11yViewId", 0) != 0 -> 2
                        else -> 3
                    }
                    myIndex = collected.size
                    collected += CollectedNode(
                        index = myIndex,
                        parent = parent,
                        depth = depth,
                        classIdx = intern(node.optString("className")),
                        raw = node,
                        tier = tier,
                        form = if (tier < 3) NodeForm.RICH else NodeForm.SKELETON,
                    )
                }
            }
            val children = node.optJSONArray("children") ?: return
            for (index in 0 until children.length()) {
                children.optJSONObject(index)?.let { visit(it, depth + 1, myIndex) }
            }
        }
        val roots = data.optJSONArray("roots") ?: JSONArray()
        val rootSummaries = JSONArray()
        for (index in 0 until roots.length()) {
            val root = roots.optJSONObject(index) ?: continue
            rootSummaries.put(
                JSONObject()
                    .put("rootAddr", root.optString("rootAddr"))
                    .put("activityClass", root.optString("activityClass"))
                    .put("hasWindowFocus", root.optBoolean("hasWindowFocus"))
                    .put("winFrame", root.optJSONObject("winFrame") ?: JSONObject.NULL),
            )
            root.optJSONObject("tree")?.let { visit(it, 0, -1) }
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
                    val right = if (bounds.has("right")) bounds.optInt("right")
                        else left + bounds.optInt("width")
                    val bottom = if (bounds.has("bottom")) bounds.optInt("bottom")
                        else top + bounds.optInt("height")
                    listOf(left, top, right, bottom)
                }
                else -> listOf(0, 0, 0, 0)
            }
        }
        fun capped(value: String, cap: Int): String =
            if (value.length <= cap) value else value.take(cap) + "…"

        fun assemble(textCap: Int): JSONObject {
            val rich = JSONArray()
            val skeleton = JSONArray()
            val textSkeleton = JSONArray()
            for (node in collected) {
                val raw = node.raw
                val bounds = boundsOf(raw)
                when (node.form) {
                    NodeForm.RICH -> {
                        val item = JSONObject()
                            .put("index", node.index)
                            .put("parent", node.parent)
                            .put("depth", node.depth)
                            .put("class_idx", node.classIdx)
                        raw.optString("addr").takeIf(String::isNotBlank)
                            ?.let { item.put("addr", it) }
                        raw.optInt("resourceIdInt", 0).takeIf { it != 0 }
                            ?.let { item.put("resourceIdInt", it) }
                        raw.optInt("a11yViewId", 0).takeIf { it != 0 }
                            ?.let { item.put("a11yViewId", it) }
                        raw.optString("text").trim()
                            .takeIf { it.isNotEmpty() && it != "null" }
                            ?.let { item.put("text", capped(it, textCap)) }
                        raw.optString("desc").trim()
                            .takeIf { it.isNotEmpty() && it != "null" }
                            ?.let { item.put("desc", capped(it, textCap)) }
                        if (raw.optBoolean("clickable")) item.put("clickable", true)
                        if (raw.optBoolean("scrollable")) item.put("scrollable", true)
                        if (raw.has("enabled") && !raw.optBoolean("enabled", true)) {
                            item.put("enabled", false)
                        }
                        if (bounds.any { it != 0 }) item.put("screenBounds", JSONArray(bounds))
                        rich.put(item)
                    }
                    NodeForm.SKELETON -> skeleton.put(
                        JSONArray(
                            listOf(
                                node.index, node.parent, node.depth, node.classIdx,
                                bounds[0], bounds[1], bounds[2], bounds[3],
                                (if (raw.optBoolean("clickable")) 1 else 0) or
                                    (if (raw.optBoolean("scrollable")) 2 else 0),
                                raw.optInt("resourceIdInt", 0),
                            ),
                        ),
                    )
                    NodeForm.TEXT_SKELETON -> textSkeleton.put(
                        JSONArray(
                            listOf(
                                node.index, node.parent, node.depth, node.classIdx,
                                capped(
                                    raw.optString("text").trim()
                                        .ifBlank { raw.optString("desc").trim() },
                                    textCap,
                                ),
                                raw.optInt("resourceIdInt", 0),
                                bounds[0], bounds[1], bounds[2], bounds[3],
                                (if (raw.optBoolean("clickable")) 1 else 0) or
                                    (if (raw.optBoolean("scrollable")) 2 else 0),
                            ),
                        ),
                    )
                }
            }
            return JSONObject()
                .put("native_views", rich)
                .put("skeleton", skeleton)
                .put("text_skeleton", textSkeleton)
                .put("classes", JSONArray(classes))
                .put("native_nodes_total", collected.size)
                .put("total_nodes_seen", totalSeen)
                .put("returned_nodes", collected.size)
                .put("rich_nodes", rich.length())
                .put("skeleton_nodes", skeleton.length() + textSkeleton.length())
                .put("text_nodes", collected.count { it.tier == 0 })
                .put("complete", !truncated)
                .put("truncated", truncated)
                .put("budget_chars", budgetChars)
                .put(
                    "skeleton_format",
                    "[index,parent,depth,class_idx,left,top,right,bottom,flags,resourceIdInt]" +
                        "（flags bit0=clickable bit1=scrollable），class_idx 查 classes 表；" +
                        "text_skeleton 为 [index,parent,depth,class_idx,text,resourceIdInt," +
                        "left,top,right,bottom,flags]",
                )
                .put("roots", rootSummaries)
                .put("transformSource", data.optString("transformSource"))
                .put("coordinate_space", "screen")
                .put("accessibility_node_ids", false)
        }

        // 分批降级拼全：每批最多降 64 个低优先节点，重新量体积，直到进预算。
        var textCap = 1_000
        var result = assemble(textCap)
        while (result.toString().length > budgetChars) {
            val demotable = collected.filter { it.form == NodeForm.RICH }
            val batch = when {
                demotable.any { it.tier == 2 } ->
                    demotable.filter { it.tier == 2 }.takeLast(64)
                demotable.any { it.tier == 1 } ->
                    demotable.filter { it.tier == 1 }.takeLast(64)
                demotable.isNotEmpty() -> demotable.takeLast(64)
                else -> emptyList()
            }
            when {
                batch.isNotEmpty() -> batch.forEach {
                    it.form = if (it.tier == 0) NodeForm.TEXT_SKELETON else NodeForm.SKELETON
                }
                textCap > 160 -> textCap = 160
                textCap > 80 -> textCap = 80
                else -> break
            }
            result = assemble(textCap)
        }
        return result
    }
}
