package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

internal object AgentToolSchema {
    fun coordinateSpace(): JSONObject =
        JSONObject()
            .put("type", "string")
            .put("enum", JSONArray().put("normalized").put("screen").put("screenshot").put("zoom"))
            .put(
                "description",
                "必填。定位优先顺序：节点编号 tap_element(index) > 文本匹配 tap_element(text) > 本坐标工具。" +
                    "normalized（视觉定位推荐）：x、y 取 0–999，相对整块屏幕的比例，看整屏截图时用它，不受图片缩放影响；" +
                    "zoom：0–999 相对最近一次 observe_screen 的 zoom_region 放大区域，看放大图时用它；" +
                    "screen：真实屏幕像素，ui_nodes 的 center/bounds 就是这个坐标；" +
                    "screenshot：最近一次附图的原始像素，仅当你确定看到的是未缩放原图时使用。" +
                    "结果会回显 injected_point（实际注入的整屏像素）供核对。",
            )

    fun snapToElement(): JSONObject =
        JSONObject()
            .put("type", "boolean")
            .put("default", true)
            .put(
                "description",
                "默认 true：落点位于最近观察的某个可点击节点内时，软件改点该节点可见中心，消除估算擦边。" +
                    "滑块、地图、画布等位置本身即意图时设 false。",
            )

    fun function(
        name: String,
        description: String,
        parameters: JSONObject,
    ): JSONObject =
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put("parameters", parameters),
            )
}
