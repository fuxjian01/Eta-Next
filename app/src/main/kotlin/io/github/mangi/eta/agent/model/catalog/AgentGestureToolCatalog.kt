package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/** 屏幕手势与节点交互工具 schema。 */
internal object AgentGestureToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "tap",
                    description = "点击坐标（第5级截图兜底，最后手段）。点击组合五级顺序：1) open_uri 深链直达；2) tap_element 节点动作（index 优先，其次 text）；3) 节点 bounds 中心坐标注入（软件自动）；4) root 补读窗口层级与保活（软件自动）；5) 本工具截图视觉坐标。" +
                        "目标不在 ui_nodes 里（自绘界面/游戏/WebView 内部）时才用：看整屏截图用 coordinate_space=normalized（0–999），" +
                        "看 zoom_region 放大图用 zoom，坐标来自 ui_nodes 用 screen。落点在可点击节点内时默认吸附到节点中心，结果回显 injected_point。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("x", JSONObject().put("type", "integer"))
                                .put("y", JSONObject().put("type", "integer"))
                                .put("coordinate_space", AgentToolSchema.coordinateSpace())
                                .put("snap_to_element", AgentToolSchema.snapToElement())
                        )
                        .put("required", JSONArray().put("x").put("y").put("coordinate_space"))
                )
            )
            .put(
                AgentToolSchema.function(
                    name = "tap_area",
                    description = "点击矩形区域中心。目标在 ui_nodes 里时优先 tap_element（index 或 text）；本工具用于节点缺失的大按钮、大列表项和可见文字区域。" +
                        "坐标系同 tap，必须显式填写 coordinate_space；中心落在可点击节点内时默认吸附到节点中心。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("x1", JSONObject().put("type", "integer"))
                                .put("y1", JSONObject().put("type", "integer"))
                                .put("x2", JSONObject().put("type", "integer"))
                                .put("y2", JSONObject().put("type", "integer"))
                                .put("coordinate_space", AgentToolSchema.coordinateSpace())
                                .put("snap_to_element", AgentToolSchema.snapToElement())
                        )
                        .put("required", JSONArray().put("x1").put("y1").put("x2").put("y2").put("coordinate_space"))
                )
            )
            .put(
                AgentToolSchema.function(
                    name = "tap_element",
                    description = "点击 UI 节点（第2级无障碍节点动作，最准；仅次于第1级 open_uri 深链直达）。传 index（节点编号，最优先）或 text（按文本/描述匹配，精确>前缀>包含；歧义时返回候选清单不执行），" +
                        "软件先对元素发 ACTION_CLICK，动作未派发时自动降第3级按节点 bounds 中心坐标注入（root 只补读保活不当主力），不依赖坐标估算；文本未找到时软件先扩大节点上限自动重观察。" +
                        "index/text 与 observation_id 必须来自同一次最近的 observe_screen；" +
                        "若观察已过期，先重新观察。clickable=true（含可点击祖先）的节点都可点。Runtime 会在执行前确认 Next 无障碍服务已经连接。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "index",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "同一次 observe_screen 返回的 UI 节点 index（最优先）。与 text 二选一。")
                                )
                                .put(
                                    "text",
                                    JSONObject()
                                        .put("type", "string")
                                        .put(
                                            "description",
                                            "按节点文本/描述匹配目标（index 不确定时用）；精确>前缀>包含，多个同名远距离节点时返回 candidates 让你改用 index。",
                                        )
                                )
                                .put(
                                    "observation_id",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "与 index/text 来自同一次最近 observe_screen 的 observation_id。")
                                )
                        )
                        .put("required", JSONArray().put("observation_id"))
                )
            )
            .put(
                AgentToolSchema.function(
                    name = "long_press",
                    description = "长按坐标（视觉定位，最后手段）。优先 long_press_element 传 index 或 text；坐标系同 tap，必须显式填写 coordinate_space，落点默认吸附到可长按节点中心。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("x", JSONObject().put("type", "integer"))
                                .put("y", JSONObject().put("type", "integer"))
                                .put(
                                    "duration_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "长按时长，300 到 3000，默认 800")
                                )
                                .put("coordinate_space", AgentToolSchema.coordinateSpace())
                                .put("snap_to_element", AgentToolSchema.snapToElement())
                        )
                        .put("required", JSONArray().put("x").put("y").put("coordinate_space"))
                )
            )
            .put(
                AgentToolSchema.function(
                    name = "long_press_element",
                    description = "长按 UI 节点（优先用）。传 index（节点编号，最优先）或 text（按文本/描述匹配；歧义时返回候选清单不执行），软件按节点 bounds 精确注入。" +
                        "index/text 与 observation_id 必须来自同一次最近的 observe_screen；若观察已过期，先重新观察。Runtime 会在执行前确认 Next 无障碍服务已经连接。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "index",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "同一次 observe_screen 返回的 UI 节点 index（最优先）。与 text 二选一。")
                                )
                                .put(
                                    "text",
                                    JSONObject()
                                        .put("type", "string")
                                        .put(
                                            "description",
                                            "按节点文本/描述匹配目标（index 不确定时用）；多个同名远距离节点时返回 candidates 让你改用 index。",
                                        )
                                )
                                .put(
                                    "observation_id",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "与 index/text 来自同一次最近 observe_screen 的 observation_id。")
                                )
                                .put(
                                    "duration_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "长按时长，300 到 3000，默认 800")
                                )
                        )
                        .put("required", JSONArray().put("observation_id"))
                )
            )
            .put(
                AgentToolSchema.function(
                    name = "swipe",
                    description = "从一个坐标拖到另一个坐标（手指方向），用于拖动滑块、轮播、地图等精确手势。浏览列表请用 scroll。坐标系同 tap，必须显式填写 coordinate_space。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("x1", JSONObject().put("type", "integer"))
                                .put("y1", JSONObject().put("type", "integer"))
                                .put("x2", JSONObject().put("type", "integer"))
                                .put("y2", JSONObject().put("type", "integer"))
                                .put(
                                    "duration_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "滑动时长，100 到 2000，默认 500")
                                )
                                .put("coordinate_space", AgentToolSchema.coordinateSpace())
                        )
                        .put("required", JSONArray().put("x1").put("y1").put("x2").put("y2").put("coordinate_space"))
                )
            )
            .put(
                AgentToolSchema.function(
                    name = "scroll",
                    description = "按内容浏览方向滚动当前屏幕的主列表：down 显示下方内容，up 显示上方内容，left/right 同理。结果里 moved=false 且 at_boundary=true 表示已到底，换方向或结束；页面有多个列表时用 scroll_element 指定目标。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "direction",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("up").put("down").put("left").put("right"))
                                )
                                .put(
                                    "amount",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("page").put("small"))
                                        .put("description", "page 约翻一屏（默认），small 只露出少量新内容，用于把目标项微调进视野。"),
                                )
                        )
                        .put("required", JSONArray().put("direction"))
                )
            )
            .put(
                AgentToolSchema.function(
                    name = "scroll_element",
                    description = "按内容浏览方向滚动指定观察快照中的可滚动 UI 节点：down 显示下方内容，up 显示上方内容，left 显示左侧内容，right 显示右侧内容。index 与 observation_id 必须来自同一次最近的 observe_screen；若观察已过期，先重新观察。Runtime 会在执行前确认 Next 无障碍服务已经连接。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "index",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "同一次 observe_screen 返回的可滚动 UI 节点 index。")
                                )
                                .put(
                                    "observation_id",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "与 index 来自同一次最近 observe_screen 的 observation_id。")
                                )
                                .put(
                                    "direction",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("up").put("down").put("left").put("right"))
                                        .put("description", "内容浏览方向；down 显示下方内容，up 显示上方内容。")
                                )
                                .put(
                                    "amount",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("page").put("small"))
                                        .put("description", "page 约翻一屏（默认），small 只露出少量新内容，用于把目标项微调进视野。"),
                                )
                        )
                        .put("required", JSONArray().put("index").put("observation_id").put("direction"))
                )
            )
            .put(
                AgentToolSchema.function(
                    name = "gui_batch",
                    description = "批量连续 GUI 动作（提速）：一串可预见的连续动作一次调用在本地顺序执行，省每步模型往返，只在整批后附一次 after 新界面。" +
                        "actions 为 1–8 步，每步 {tool, ...该工具原参数}，tool 仅限 tap/tap_area/tap_element/long_press/long_press_element/swipe/scroll/scroll_element/type_text/press_key/wait/wait_for_text/wait_for_package。" +
                        "界面变化后的元素步用 text 匹配（软件步前自动重观察注入新 observation_id）；index 步只能用于界面未变时且须带当前 observation_id。" +
                        "典型：点搜索框(text)→type_text(submit=true)→wait_for_text；或连续 scroll。任一步失败默认停批并返回 failed_step 与 after，禁止整批重放；" +
                        "下一步依赖上一步结果判断（要看新界面再决定）时不要批量，改单步。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "actions",
                                    JSONObject()
                                        .put("type", "array")
                                        .put("minItems", 1)
                                        .put("maxItems", 8)
                                        .put(
                                            "items",
                                            JSONObject()
                                                .put("type", "object")
                                                .put(
                                                    "properties",
                                                    JSONObject().put(
                                                        "tool",
                                                        JSONObject()
                                                            .put("type", "string")
                                                            .put(
                                                                "enum",
                                                                JSONArray()
                                                                    .put("tap").put("tap_area")
                                                                    .put("tap_element").put("long_press")
                                                                    .put("long_press_element").put("swipe")
                                                                    .put("scroll").put("scroll_element")
                                                                    .put("type_text").put("press_key")
                                                                    .put("wait").put("wait_for_text")
                                                                    .put("wait_for_package"),
                                                            ),
                                                    ),
                                                )
                                                .put("required", JSONArray().put("tool"))
                                                .put("additionalProperties", true),
                                        )
                                        .put(
                                            "description",
                                            "每步除 tool 外直接平铺该工具的原参数，如 {\"tool\":\"tap_element\",\"text\":\"搜索\"}、" +
                                                "{\"tool\":\"type_text\",\"text\":\"关键词\",\"submit\":true}、{\"tool\":\"wait_for_text\",\"text\":\"用户\"}。",
                                        ),
                                )
                                .put(
                                    "continue_on_error",
                                    JSONObject()
                                        .put("type", "boolean")
                                        .put("default", false)
                                        .put("description", "某步失败后是否继续其余步，默认 false 停批"),
                                )
                        )
                        .put("required", JSONArray().put("actions"))
                )
            )
    }
}
