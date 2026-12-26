package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/** 应用知识库与一句话直达工具 schema（块2）；执行在 AppKnowledgeTools。 */
internal object AgentAppKnowledgeToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "app_knowledge",
                    description = "查询应用知识库（抖音/微信/美团/支付宝/淘宝/京东/小红书/B站等，含包名、深链模板、常见路径节点文本；用户成功路径覆盖内置）。操作某个应用前不确定包名/深链/路径时先查；只读，不打开应用。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "goal",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "一句话目标，例如「打开抖音某博主主页」；按应用名/别名/路由关键词匹配"),
                                )
                                .put(
                                    "app",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "可选，应用名/id/包名，精确指定要查的应用"),
                                ),
                        ),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "app_direct",
                    description = "一句话直达应用目标页（虚拟屏内执行、不切主屏）：按应用知识深链优先直达（如抖音博主主页传 params.uid），深链缺参/无人处理时自动降级为虚拟屏打开应用并按记录的节点文本路径复跑；成功路径自动记录更新用户知识。用户说「打开抖音XX博主主页/去淘宝搜XX/打开美团订单」等先用本工具，不要先手动 launch_app 逐步点。params 放 query/id/uid 等占位符实参，不要编造 id；只有名字时传 query（或 goal 里写清名字）走虚拟屏搜索路径自动搜索点用户卡片并验证目标页，不要把名字塞进 uid。返回 APP_DIRECT_PARTIAL 时已停在虚拟屏当前页，按 remaining_steps 用 tap_element 接手。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "goal",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "一句话目标原文，例如「打开抖音博主主页」"),
                                )
                                .put(
                                    "app",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "可选，应用名/id/包名；goal 里已含应用名可省略"),
                                )
                                .put(
                                    "route_id",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "可选，知识里的路由 id（如 profile/search/orders）；省略按 goal 自动选"),
                                )
                                .put(
                                    "params",
                                    JSONObject()
                                        .put("type", "object")
                                        .put("description", "深链/路径占位符实参，如 {\"uid\":\"123\"}、{\"query\":\"博主名\"}、{\"id\":\"BV...\"}"),
                                )
                                .put(
                                    "query",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "可选，搜索词/对象名，等价 params.query"),
                                )
                                .put(
                                    "replay_path",
                                    JSONObject()
                                        .put("type", "boolean")
                                        .put("description", "深链不可用时是否自动按节点路径复跑，默认 true；false 只打开应用返回路径"),
                                ),
                        )
                        .put("required", JSONArray().put("goal")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "app_knowledge_record",
                    description = "记录一条已走通的成功路径到用户应用知识（覆盖内置，下次 app_direct 优先复跑）。手动用节点动作到达目标页后调用：传 app（或新应用的 package_name）、route_id、实际点过的节点文本 path_steps（输入步骤写「输入:<文本>」）和/或 deeplink_template。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "app",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "应用名/id；知识库外的新应用传应用名并同时传 package_name"),
                                )
                                .put(
                                    "package_name",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "应用包名；新应用必填，已知应用可省略"),
                                )
                                .put(
                                    "route_id",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "路由 id，如 profile/search/orders/custom"),
                                )
                                .put(
                                    "title",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "路由标题，如「博主主页」"),
                                )
                                .put(
                                    "path_steps",
                                    JSONObject()
                                        .put("type", "array")
                                        .put("items", JSONObject().put("type", "string"))
                                        .put("description", "实际走通的节点文本步骤，占位符用 {query}/{uid} 等模板形式"),
                                )
                                .put(
                                    "deeplink_template",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "可选，已验证可用的深链模板（占位符形式）"),
                                )
                                .put(
                                    "query",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "可选，本次实际对象名；步骤里的该名字会自动换成 {query} 模板，下次换人也能复跑"),
                                )
                                .put(
                                    "note",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "可选，成功备注"),
                                ),
                        )
                        .put("required", JSONArray().put("app")),
                ),
            )
    }
}
