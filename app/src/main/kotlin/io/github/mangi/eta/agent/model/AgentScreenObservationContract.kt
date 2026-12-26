package io.github.mangi.eta.agent.model

import org.json.JSONObject

/** 屏幕观察工具在模型 schema、执行器与运行轨迹之间共享的默认合同。 */
internal object AgentScreenObservationContract {
    const val DEFAULT_INCLUDE_SCREENSHOT = false
    const val DEFAULT_INCLUDE_UI_TREE = true
    const val DEFAULT_MAX_NODES = 60
    const val MIN_MAX_NODES = 1
    const val MAX_MAX_NODES = 120

    /**
     * observe_screen 附图默认缩小压缩：整屏原尺寸 PNG（如 1272×2772）base64
     * 常达数 MB，是虚拟屏每步观察的主要延迟与图片 token 来源；长边 1600 +
     * JPEG 82 仍可辨认界面结构与大字，小字小图标走 zoom_region 放大图。
     * 坐标合同不受影响：normalized 相对整屏，screenshot 坐标按回传图片尺寸换算。
     */
    const val DEFAULT_SCREENSHOT_MAX_LONG_EDGE = 1_600
    const val MIN_SCREENSHOT_MAX_LONG_EDGE = 640
    const val MAX_SCREENSHOT_MAX_LONG_EDGE = 2_560
    const val DEFAULT_SCREENSHOT_QUALITY = 82
    const val MIN_SCREENSHOT_QUALITY = 50
    const val MAX_SCREENSHOT_QUALITY = 95

    /** 节点树足够丰富时抑制非强制截图的门槛（见 [shouldSuppressScreenshot]）。 */
    const val SUPPRESS_MIN_NODES = 12
    const val SUPPRESS_MIN_LABELED_OR_ACTIONABLE = 6

    /** 放大区域：normalized（0–999 相对整屏）矩形，截图只截该区域并放大回传。 */
    data class ZoomRegion(val x1: Int, val y1: Int, val x2: Int, val y2: Int)

    data class Options(
        val includeScreenshot: Boolean,
        val includeUiTree: Boolean,
        val maxNodes: Int,
        val zoomRegion: ZoomRegion? = null,
        /** 附图长边上限（px），只缩小不放大；zoom 放大图不受此上限压小。 */
        val screenshotMaxLongEdge: Int = DEFAULT_SCREENSHOT_MAX_LONG_EDGE,
        /** 附图 JPEG 质量 50–95。 */
        val screenshotQuality: Int = DEFAULT_SCREENSHOT_QUALITY,
        /** 节点树可用时仍强制附图（视觉内容/颜色/布局任务）；默认 false 时丰富节点树会抑制截图。 */
        val forceScreenshot: Boolean = false,
    )

    /**
     * 节点优先：模型请求截图但同一次观察的节点树已足够丰富（节点多且有
     * 足够带标签/可操作节点）时不附图，省下整图编码、传输与图片 token；
     * 结果里明示 suppressed 与 force_screenshot 逃生口，视觉任务重试一次即可。
     * zoom_region（明确要看细节）、force、未请求节点树、节点稀疏时不抑制。
     */
    fun shouldSuppressScreenshot(
        options: Options,
        nodeCount: Int,
        labeledOrActionableCount: Int,
    ): Boolean =
        options.includeScreenshot &&
            !options.forceScreenshot &&
            options.zoomRegion == null &&
            options.includeUiTree &&
            nodeCount >= SUPPRESS_MIN_NODES &&
            labeledOrActionableCount >= SUPPRESS_MIN_LABELED_OR_ACTIONABLE

    fun resolve(arguments: JSONObject): Options {
        val zoom = arguments.optJSONObject("zoom_region")?.let { region ->
            if (
                region.has("x1") && region.has("y1") && region.has("x2") && region.has("y2")
            ) {
                ZoomRegion(
                    x1 = region.optInt("x1", -1),
                    y1 = region.optInt("y1", -1),
                    x2 = region.optInt("x2", -1),
                    y2 = region.optInt("y2", -1),
                )
            } else {
                // 字段不全也保留为非法区域，由执行层报错让模型改正，不静默当作未请求。
                ZoomRegion(-1, -1, -1, -1)
            }
        }
        return Options(
            // 请求放大区域即需要截图，不再要求模型同时写 include_screenshot=true。
            includeScreenshot = zoom != null || arguments.optBoolean(
                "include_screenshot",
                DEFAULT_INCLUDE_SCREENSHOT,
            ),
            includeUiTree = arguments.optBoolean(
                "include_ui_tree",
                DEFAULT_INCLUDE_UI_TREE,
            ),
            maxNodes = arguments.optInt("max_nodes", DEFAULT_MAX_NODES),
            zoomRegion = zoom,
            screenshotMaxLongEdge = arguments
                .optInt("screenshot_max_long_edge", DEFAULT_SCREENSHOT_MAX_LONG_EDGE)
                .coerceIn(MIN_SCREENSHOT_MAX_LONG_EDGE, MAX_SCREENSHOT_MAX_LONG_EDGE),
            screenshotQuality = arguments
                .optInt("screenshot_quality", DEFAULT_SCREENSHOT_QUALITY)
                .coerceIn(MIN_SCREENSHOT_QUALITY, MAX_SCREENSHOT_QUALITY),
            forceScreenshot = arguments.optBoolean("force_screenshot", false),
        )
    }
}
