package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/**
 * app_inspect 工具 schema。仅在设置页启用透视且 Root 可用时进入目录
 * （AgentToolCatalog 参数门控 + AgentToolRequirements root 投影双层）。
 * 高级档动作只在高级档开启时出现在 enum 与说明里，默认档不暴露。
 */
internal object AgentAppInspectToolCatalog {
    const val TOOL_NAME = "app_inspect"

    fun appendTo(tools: JSONArray, advanced: Boolean) {
        // 2.1.9 引擎为 artseek 0.1.2 运行时透视（与 runtime_inspect
        // 同一引擎）：view_tree=tree、find_instances=instances、
        // inspect_object=dumpobj；extract_list 由 View 树层级聚合。
        val actions = if (advanced) {
            listOf("view_tree", "extract_list", "inspect_object", "find_instances")
        } else {
            listOf("view_tree", "extract_list")
        }
        val actionDescription = if (advanced) {
            "透视动作：view_tree 读取目标应用原生 View 树（仅有效可见节点，含文字/描述/bounds/view_id）；" +
                "extract_list 由 View 树层级聚合列表容器已挂载条目文本与链接（非 Adapter 未上屏数据）；" +
                "inspect_object 按 target_ref（对象 addr）下钻活跃内存对象字段/集合；" +
                "find_instances 按类名片段检索活跃内存实例（导入混淆映射表后可传原始类名）。"
        } else {
            "透视动作：view_tree 读取目标应用原生 View 树（仅有效可见节点，绕过反无障碍）；" +
                "extract_list 由 View 树层级聚合列表容器已挂载条目文本与链接（非 Adapter 未上屏数据）。"
        }
        val description =
            "需 Root。artseek 运行时透视：只读目标应用原生 View 树与活跃内存对象图，" +
                "用于反无障碍页面观察、不翻页提取已加载列表" +
                (if (advanced) "及运行时对象深度透视。" else "。") +
                "金融/支付/密码管理器黑名单与 FLAG_SECURE 窗口默认拦截，密码与敏感字段脱敏。" +
                "透视当前画面直接调用本工具读现有页面，禁止先 launch_app 重新打开（会回首页丢页面）；" +
                "package_name 可省略自动取虚拟屏前台，也可传应用名。" +
                "节点由软件分批自动取全（文本优先富节点 nodes + 结构骨架 skeleton 合起来为全量，" +
                "complete=true 表示完整），不要传 max_nodes 猜节点数。"

        val properties = JSONObject()
            .put(
                "action",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(actions))
                    .put("description", actionDescription),
            )
            .put(
                "package_name",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 255)
                    .put("description", "可选，目标应用包名或应用名；省略时自动取当前虚拟屏/活跃显示屏前台应用"),
            )
            .put(
                "display_id",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 0)
                    .put("maximum", Int.MAX_VALUE)
                    .put("description", "可选，Android 显示屏 ID；用于 FLAG_SECURE 校验定位，省略跨全部显示屏"),
            )
            .put(
                "filter",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 200)
                    .put("description", "action=view_tree 可选文本/类名/viewId 过滤词（query 为别名）"),
            )
            .put(
                "max_nodes",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 1)
                    .put("maximum", 2000)
                    .put(
                        "description",
                        "无需传：软件分批自动取全全部节点（文本优先+骨架压缩），" +
                            "传了也忽略，不要猜节点数",
                    ),
            )
            .put(
                "limit",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 1)
                    .put("maximum", 50)
                    .put("default", 20)
                    .put("description", "extract_list / find_instances 最多返回条数，默认 20，上限 50"),
            )
            .put(
                "offset",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 0)
                    .put("maximum", 10_000)
                    .put("default", 0)
                    .put("description", "action=extract_list 条目分页起始索引，默认 0"),
            )

        if (advanced) {
            properties.put(
                "class_query",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 300)
                    .put(
                        "description",
                        "action=find_instances 必填，要检索的类名片段（不区分大小写）；" +
                            "已导入混淆映射表时可传原始类名，自动反查混淆名检索",
                    ),
            )
            properties.put(
                "target_ref",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 32)
                    .put(
                        "description",
                        "action=inspect_object 必填，对象 addr（如 0x12c04800，" +
                            "来自 find_instances 或 view_tree 节点 target_ref）",
                    ),
            )
            properties.put(
                "max_depth",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 0)
                    .put("maximum", 4)
                    .put("default", 2)
                    .put("description", "action=inspect_object 嵌套对象展开深度，默认 2，上限 4"),
            )
        }

        tools.put(
            AgentToolSchema.function(
                name = TOOL_NAME,
                description = description,
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", properties)
                    .put("required", JSONArray().put("action"))
                    .put("additionalProperties", false),
            ),
        )
    }

    /** artseek runtime_inspect（0.1.2，MIT）：与 app_inspect 并行，
     * 默认档 ping/selfcheck/roots/tree，高级档加 instances/dumpobj/whorefs/strsearch/query/batch。 */
    fun appendRuntimeInspect(tools: JSONArray, advanced: Boolean) {
        val actions = mutableListOf("ping", "selfcheck", "roots", "tree")
        if (advanced) actions += listOf("instances", "dumpobj", "whorefs", "strsearch", "query", "batch")
        tools.put(
            AgentToolSchema.function(
                name = "runtime_inspect",
                description = "artseek 运行时透视（Root 只读、零注入、官方原生协议）。" +
                    "tree 读目标应用原生 View 树文字/描述/边界（坐标为屏幕坐标，非无障碍节点 id）；" +
                    "roots 列窗口根；selfcheck 校准自检；高级档 instances 按类找活跃对象、" +
                    "dumpobj 下钻对象、query 字段查询、strsearch 搜字符串、whorefs 查引用、batch 批量。" +
                    "与 app_inspect 同为 artseek 引擎：app_inspect 是兼容动作名（view_tree 等），本工具是原生动作名。黑名单与自身拦截同 app_inspect（selfcheck 除外）。" +
                    "tree 节点由软件分批自动取全（文本优先 native_views + 结构骨架 skeleton，complete=true 为完整），不要传 max_nodes 猜节点数。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject()
                        .put("action", JSONObject().put("type", "string")
                            .put("enum", JSONArray(actions)).put("description", "透视动作，必填；省略时默认 tree 读原生 View 树"))
                        .put("package_name", JSONObject().put("type", "string").put("maxLength", 255)
                            .put("description", "目标应用包名（ping/calibrate 可省）"))
                        .put("pid", JSONObject().put("type", "integer").put("minimum", 0)
                            .put("description", "可选目标进程 pid"))
                        .put("type", JSONObject().put("type", "string").put("maxLength", 300)
                            .put("description", "action=instances 必填类名片段（可通配 *Session）；query 时自动组装 scan root"))
                        .put("needle", JSONObject().put("type", "string").put("maxLength", 300)
                            .put("description", "action=strsearch 必填要搜的字符串"))
                        .put("addr", JSONObject().put("type", "string").put("maxLength", 32)
                            .put("description", "action=dumpobj/whorefs 必填对象地址，如 0x12c04800"))
                        .put("kind", JSONObject().put("type", "string")
                            .put("enum", JSONArray(listOf("scan", "view", "activity", "addr")))
                            .put("description", "action=query 的 root.kind；scan 需 type，view 需 text"))
                        .put("text", JSONObject().put("type", "string").put("maxLength", 300)
                            .put("description", "action=query 且 kind=view 时要找的 View 文字"))
                        .put("params", JSONObject().put("type", "object")
                            .put("description", "官方协议参数：instances{type,limit} strsearch{needle,limit} dumpobj{addr,depth} query{root{kind,type/text},steps}；顶层 type/needle/addr 也可，软件自动归一化"))
                        .put("max_nodes", JSONObject().put("type", "integer")
                            .put("minimum", 1).put("maximum", 2000)
                            .put("description", "无需传：软件分批自动取全全部节点，传了也忽略，不要猜节点数"))
                        .put("timeout_ms", JSONObject().put("type", "integer")
                            .put("minimum", 500).put("maximum", 25000)
                            .put("description", "超时毫秒，默认 8000")))
                    .put("required", JSONArray(listOf("action")))
                    .put("additionalProperties", false),
            ),
        )
    }
}
