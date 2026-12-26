package io.github.mangi.eta.agent.device

import io.github.mangi.eta.agent.virtualdisplay.RealtimeObservation
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.media.AgentImageCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.terminal.ShellProcessSupervisor
import io.github.mangi.eta.agent.virtualdisplay.CanvasRoutingPolicy
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.core.AgentLogger

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

internal class RootShellDeviceController(
    private val logger: AgentLogger,
    private val screenshotExcludedPackages: () -> Set<String> = { emptySet() },
    private val rootAvailable: () -> Boolean = { RootAccess.isGranted },
    private val isClosed: () -> Boolean = { false },
) : AutoCloseable {
    private val processSupervisor = ShellProcessSupervisor(rootAvailable = rootAvailable)

    override fun close() {
        processSupervisor.beginClosing()
        val processes = processSupervisor.takeRemainingProcesses()
        if (processes.isEmpty()) return
        thread(name = "agent-gui-cleanup", isDaemon = true) {
            processes.forEach(::finishProcess)
        }
    }

    data class Observation(
        val content: String,
        val image: AgentModelClient.ModelImage?,
        val elementObservation: ElementObservation?,
        val coordinateSpace: CoordinateSpace?,
    )

    data class ElementObservation(
        val id: String,
        val source: ElementSource,
        val packageName: String,
        val windowId: Int?,
        val nodes: List<UiNode>,
        val maxNodes: Int,
        val truncated: Boolean,
        val treeSignature: String = "",
        internal val accessibilitySnapshot: AgentAccessibilityService.NodeSnapshot? = null,
        /** 观察时整屏像素尺寸，用于把部分屏外节点的中心裁剪到可见区域；0 表示未知。 */
        val screenWidth: Int = 0,
        val screenHeight: Int = 0,
        /** 观察所在 display，透视原生节点坐标注入必须落回同一屏（1.7.6）。 */
        val displayId: Int = Display.DEFAULT_DISPLAY,
    )

    enum class ElementSource(val wireName: String) {
        ACCESSIBILITY("accessibility"),
        UIAUTOMATOR("uiautomator"),
        /** 应用透视原生 View 层级节点（默认观察链自动补读，1.7.6）。 */
        NATIVE_INSPECT("native_inspect"),
    }

    data class CoordinateSpace(
        val screenWidth: Int,
        val screenHeight: Int,
        val screenshotWidth: Int,
        val screenshotHeight: Int,
        /** 本次截图为区域放大图时，该区域在整屏像素中的位置；null 表示整屏截图。 */
        val zoomRegion: GuiCoordinatePolicy.BoundsI? = null,
    ) {
        fun fromScreenshot(x: Int, y: Int): ScreenPoint {
            // 放大图只覆盖 zoomRegion，截图像素先映射到区域内再落到整屏。
            val region = zoomRegion
            val point = if (region == null) {
                GuiCoordinatePolicy.screenshotToScreen(
                    x, y, screenshotWidth, screenshotHeight, screenWidth, screenHeight,
                )
            } else {
                val inRegion = GuiCoordinatePolicy.screenshotToScreen(
                    x, y, screenshotWidth, screenshotHeight, region.width, region.height,
                )
                GuiCoordinatePolicy.PointI(region.left + inRegion.x, region.top + inRegion.y)
            }
            return ScreenPoint(point.x, point.y)
        }

        fun fromZoom(x: Int, y: Int): ScreenPoint {
            val region = requireNotNull(zoomRegion) { "最近一次观察不是区域放大图，没有 zoom 坐标系" }
            val point = GuiCoordinatePolicy.zoomToScreen(x, y, region)
            return ScreenPoint(point.x, point.y)
        }

        fun summary(): String =
            "screen=${screenWidth}x$screenHeight,screenshot=${screenshotWidth}x$screenshotHeight" +
                (zoomRegion?.let { ",zoom=[${it.left},${it.top}][${it.right},${it.bottom}]" } ?: "")
    }

    data class ScreenPoint(val x: Int, val y: Int)

    fun screenDimensions(displayId: Int = Display.DEFAULT_DISPLAY): Pair<Int, Int> = screenSize(displayId)

    data class UiNode(
        val index: Int,
        val text: String,
        val desc: String,
        val className: String,
        val packageName: String,
        val viewId: String,
        val bounds: Rect,
        val clickable: Boolean,
        val longClickable: Boolean,
        val scrollable: Boolean,
        val focused: Boolean,
        val editable: Boolean,
        val password: Boolean,
        val enabled: Boolean,
        val checked: Boolean? = null,
        val selected: Boolean = false,
        val hint: String = "",
    ) {
        val centerX: Int get() = bounds.centerX()
        val centerY: Int get() = bounds.centerY()

        /** 模型可读标签：文本优先，其次描述与输入提示。 */
        val label: String get() = text.ifBlank { desc }.ifBlank { hint }

        fun boundsI(): GuiCoordinatePolicy.BoundsI =
            GuiCoordinatePolicy.BoundsI(bounds.left, bounds.top, bounds.right, bounds.bottom)

        /** 可见区域中心：节点部分在屏外时裁剪后再取中心，避免点到屏外或贴边。 */
        fun visibleCenter(screenWidth: Int, screenHeight: Int): ScreenPoint {
            val visible = if (screenWidth > 0 && screenHeight > 0) {
                boundsI().clippedTo(screenWidth, screenHeight)
            } else {
                null
            }
            val center = visible?.center ?: boundsI().center
            return ScreenPoint(center.x, center.y)
        }

        fun candidate(): GuiCoordinatePolicy.NodeCandidate =
            GuiCoordinatePolicy.NodeCandidate(
                index = index,
                text = text,
                desc = desc,
                hint = hint,
                bounds = boundsI(),
                clickable = clickable,
                longClickable = longClickable,
                scrollable = scrollable,
                editable = editable,
                focused = focused,
                enabled = enabled,
                checked = checked,
            )
    }

    fun observe(
        includeScreenshot: Boolean,
        includeUiTree: Boolean,
        maxNodes: Int,
        displayId: Int = Display.DEFAULT_DISPLAY,
        zoomRegion: io.github.mangi.eta.agent.model.AgentScreenObservationContract.ZoomRegion? = null,
        screenshotMaxLongEdge: Int =
            io.github.mangi.eta.agent.model.AgentScreenObservationContract.DEFAULT_SCREENSHOT_MAX_LONG_EDGE,
        screenshotQuality: Int =
            io.github.mangi.eta.agent.model.AgentScreenObservationContract.DEFAULT_SCREENSHOT_QUALITY,
        forceScreenshot: Boolean = false,
    ): Observation {
        val accessibility = AgentAccessibilityService.current()
        if (accessibility == null && !rootAvailable()) {
            return Observation(accessibilityUnavailable(), null, null, null)
        }
        val nodeLimit = maxNodes.coerceIn(1, 120)
        val display = screenSize(displayId)
        val zoomRect = zoomRegion?.let { region ->
            GuiCoordinatePolicy.zoomRegionToScreen(
                region.x1, region.y1, region.x2, region.y2, display.first, display.second,
            )
        }
        if (zoomRegion != null && zoomRect == null) {
            return Observation(
                errorJson(
                    "INVALID_ZOOM_REGION",
                    "zoom_region 必须是 0–999 的整屏 normalized 矩形且宽高至少约占屏幕 5%，" +
                        "例如 {\"x1\":0,\"y1\":700,\"x2\":999,\"y2\":999} 放大底部区域",
                ),
                null,
                null,
                null,
            )
        }
        val isVirtual = CanvasRoutingPolicy.isVirtualDisplay(displayId)
        val accessibilityObservation = accessibility?.observeNodeSnapshot(
            maxNodes = nodeLimit,
            displayId = displayId,
            includeNodes = includeUiTree,
        )
        // 系统 uiautomator 会暂时抑制其他无障碍服务，不能因活跃服务返回空树而反复启动它。
        val mayUseUiAutomator = ScreenObservationMetadata.mayUseUiAutomator(
            requested = includeUiTree,
            accessibilityConnected = accessibility != null,
            rootAvailable = rootAvailable(),
            virtualDisplay = isVirtual,
        )
        val uiAutomatorDump = if (mayUseUiAutomator) {
            readUiNodeDump(nodeLimit)
        } else {
            null
        }
        val focus = ScreenObservationMetadata.focus(
            window = accessibilityObservation?.window,
            uiAutomatorPackageName = uiAutomatorDump?.nodes?.firstOrNull()?.packageName,
        )
        val elementObservation = if (includeUiTree) {
            val accessibilitySnapshot = accessibilityObservation?.snapshot
            if (accessibilitySnapshot != null) {
                ElementObservation(
                    id = accessibilitySnapshot.id,
                    source = ElementSource.ACCESSIBILITY,
                    packageName = accessibilitySnapshot.packageName,
                    windowId = accessibilitySnapshot.windowId,
                    nodes = accessibilitySnapshot.nodes.map { it.toUiNode() },
                    maxNodes = nodeLimit,
                    truncated = accessibilitySnapshot.truncated,
                    accessibilitySnapshot = accessibilitySnapshot,
                    screenWidth = display.first,
                    screenHeight = display.second,
                    displayId = displayId,
                )
            } else if (uiAutomatorDump?.outcome == ShellActionOutcomePolicy.Outcome.SUCCEEDED) {
                val rootNodes = uiAutomatorDump.nodes
                ElementObservation(
                    id = "u${ROOT_OBSERVATION_IDS.incrementAndGet()}",
                    source = ElementSource.UIAUTOMATOR,
                    packageName = rootNodes.firstOrNull()?.packageName.orEmpty(),
                    windowId = null,
                    nodes = rootNodes,
                    maxNodes = nodeLimit,
                    truncated = rootNodes.size >= nodeLimit,
                    treeSignature = uiTreeSignature(rootNodes),
                    screenWidth = display.first,
                    screenHeight = display.second,
                    displayId = displayId,
                )
            } else {
                null
            }
        } else {
            null
        }
        val nodes = elementObservation?.nodes.orEmpty()
        val uiTreeStatus = ScreenObservationMetadata.uiTreeStatus(
            requested = includeUiTree,
            accessibilityStatus = accessibilityObservation?.status,
            dumpOutcome = uiAutomatorDump?.outcome,
            nodeCount = nodes.size,
        )
        if (isVirtual) {
            val topPkg = accessibilityObservation?.window?.packageName
            if (!topPkg.isNullOrBlank()) {
                io.github.mangi.eta.agent.runtime.AgentAppContext.resolve()?.let { ctx ->
                    VirtualDisplayController.onTopPackageObserved(ctx, topPkg, rootAvailable)
                }
            }
        }
        // 点击组合第 4 级：节点读不到时 root 补读窗口层级（dumpsys window），
        // 只补窗口/包名/bounds，不伪造节点；uiautomator 只能读主屏且会抑制
        // 无障碍，虚拟屏上不用它。补读仍无节点时才落到第 5 级截图兜底。
        val rootSupplement = if (includeUiTree && nodes.isEmpty() && rootAvailable()) {
            // 只回传解析需要的行，避免整份 dumpsys 大输出拖慢观察。
            val dump = runSuText(
                "dumpsys window windows | grep -E 'Window #|mDisplayId=|frame=|mCurrentFocus=|mFocusedApp='",
                timeoutSeconds = 8,
            )
            RootWindowSupplementParser.parse(dump.output, displayId)
                .takeIf { it.windows.isNotEmpty() || it.focusedPackage.isNotBlank() }
        } else {
            null
        }
        // 节点优先：节点树已足够丰富且非强制/非 zoom 时抑制截图，
        // 省整图编码与图片 token；结果明示 suppressed 与逃生口。
        val suppressScreenshot =
            io.github.mangi.eta.agent.model.AgentScreenObservationContract.shouldSuppressScreenshot(
                options = io.github.mangi.eta.agent.model.AgentScreenObservationContract.Options(
                    includeScreenshot = includeScreenshot,
                    includeUiTree = includeUiTree,
                    maxNodes = maxNodes,
                    zoomRegion = zoomRegion,
                    screenshotMaxLongEdge = screenshotMaxLongEdge,
                    screenshotQuality = screenshotQuality,
                    forceScreenshot = forceScreenshot,
                ),
                nodeCount = nodes.size,
                labeledOrActionableCount = nodes.count { node ->
                    node.label.isNotBlank() || node.clickable || node.longClickable ||
                        node.scrollable || node.editable
                },
            )
        val capture = when {
            suppressScreenshot -> ScreenCapture.suppressedByUiTree()
            includeScreenshot || zoomRect != null -> captureScreenshot(
                displayId = displayId,
                zoomRect = zoomRect,
                screenshotMaxLongEdge = screenshotMaxLongEdge,
                screenshotQuality = screenshotQuality,
                // 帧缓存盐：同屏同包同节点树才可能复用，像素采样哈希再兜底确认画面未变。
                frameCacheSalt = "$displayId|${elementObservation?.packageName.orEmpty()}|" +
                    uiTreeSignature(nodes),
            )
            else -> ScreenCapture.notRequested()
        }
        val image = capture.image
        val coordinateSpace = if (image?.width != null && image.height != null) {
            CoordinateSpace(
                screenWidth = display.first,
                screenHeight = display.second,
                screenshotWidth = image.width,
                screenshotHeight = image.height,
                zoomRegion = zoomRect,
            )
        } else {
            null
        }
        val json = JSONObject()
            .put("ok", true)
            .put("tool", "observe_screen")
            .put("canvas", if (isVirtual) CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY.wireName else CanvasRoutingPolicy.CanvasTarget.MAIN_DISPLAY.wireName)
            .put("display_id", displayId)
            .put("screen", JSONObject().put("width", display.first).put("height", display.second))
            .put(
                "accessibility",
                JSONObject()
                    .put(
                        "available",
                        accessibility != null &&
                            accessibilityObservation?.status != AgentAccessibilityService.NodeSnapshotStatus.SERVICE_UNAVAILABLE,
                    )
                    .put("package", accessibilityObservation?.window?.packageName.orEmpty())
                    .put(
                        "note",
                        if (elementObservation?.source == ElementSource.ACCESSIBILITY && nodes.isNotEmpty()) {
                            "节点来自无障碍服务，支持 tap_element、type_text、scroll_element 等稳定节点动作"
                        } else if (elementObservation?.source == ElementSource.UIAUTOMATOR && nodes.isNotEmpty()) {
                            "节点来自 uiautomator，节点动作通过 Root Shell 执行"
                        } else {
                            ScreenObservationMetadata.uiTreeNote(uiTreeStatus, image != null)
                        }
                    )
            )
            .put("coordinate_contract", coordinateContractJson(coordinateSpace, nodes.isNotEmpty()))
            .put("focus", focus)
            .put("observation_id", elementObservation?.id ?: JSONObject.NULL)
            .put("observation_source", elementObservation?.source?.wireName ?: JSONObject.NULL)
            .put("window_id", elementObservation?.windowId ?: JSONObject.NULL)
            .put("node_limit", elementObservation?.maxNodes ?: 0)
            .put("ui_tree_status", uiTreeStatus)
            .put(
                "ui_tree_note",
                ScreenObservationMetadata.uiTreeNote(uiTreeStatus, image != null) +
                    if (rootSupplement != null) {
                        "；已自动用 root 补读窗口层级（root_window_supplement，第4级），" +
                            "节点仍不可用时再带截图走第5级视觉坐标"
                    } else {
                        ""
                    },
            )
            .apply {
                rootSupplement?.let { supplement ->
                    put(
                        "root_window_supplement",
                        JSONObject()
                            .put("source", "dumpsys_window")
                            .put("click_level", ClickLadderPolicy.Level.ROOT_SUPPLEMENT.rank)
                            .put("display_id", displayId)
                            .put("focused_package", supplement.focusedPackage)
                            .put(
                                "windows",
                                JSONArray().also { array ->
                                    supplement.windows.forEach { window ->
                                        array.put(
                                            JSONObject()
                                                .put("title", window.title.take(160))
                                                .put("package", window.packageName)
                                                .put("display_id", window.displayId ?: JSONObject.NULL)
                                                .put("bounds", window.bounds),
                                        )
                                    }
                                },
                            ),
                    )
                }
            }
            .put("ui_tree_truncated", elementObservation?.truncated ?: false)
            .put("ui_nodes", nodes.toJsonArray(display.first, display.second))
            .put(
                "screenshot",
                if (image == null) {
                    capture.toJson().put("attached", false)
                } else {
                    capture.toJson()
                        .put("attached", true)
                        .put("mime_type", image.mimeType)
                        .put("bytes", image.bytes)
                        .put("width", image.width)
                        .put("height", image.height)
                }
            )
        return Observation(json.toString(), image, elementObservation, coordinateSpace)
    }

    fun tap(x: Int, y: Int, displayId: Int = Display.DEFAULT_DISPLAY): String {
        if (AgentAccessibilityService.current() == null && !rootAvailable()) return accessibilityUnavailable()
        validatePoint(x, y, displayId)
        AgentAccessibilityService.current()?.let { service ->
            val settleAnchor = service.currentUiActivitySequence()
            val result = service.gestureTap(x.toFloat(), y.toFloat(), displayId = displayId)
            if (result.ok) {
                waitForUiSettle("tap", service, settleAnchor)
                return nodeActionJson("tap", result)
            }
            if (!GestureFallbackPolicy.mayFallbackToRoot(result.code)) {
                return nodeActionJson("tap", result)
            }
            if (!rootAvailable()) return nodeActionJson("tap", result)
        }
        return inputCommand("${inputCommandPrefix(displayId)} tap $x $y", "tap")
    }

    fun longPress(x: Int, y: Int, durationMs: Int, displayId: Int = Display.DEFAULT_DISPLAY): String {
        if (AgentAccessibilityService.current() == null && !rootAvailable()) return accessibilityUnavailable()
        validatePoint(x, y, displayId)
        val duration = durationMs.coerceIn(300, 3_000)
        AgentAccessibilityService.current()?.let { service ->
            val settleAnchor = service.currentUiActivitySequence()
            val result = service.gestureTap(x.toFloat(), y.toFloat(), duration.toLong(), displayId = displayId)
            if (result.ok) {
                waitForUiSettle("long_press", service, settleAnchor)
                return nodeActionJson("long_press", result.copy(method = "GESTURE_LONG_PRESS"))
            }
            if (!GestureFallbackPolicy.mayFallbackToRoot(result.code)) {
                return nodeActionJson("long_press", result)
            }
            if (!rootAvailable()) return nodeActionJson("long_press", result)
        }
        return inputCommand("${inputCommandPrefix(displayId)} swipe $x $y $x $y $duration", "long_press")
    }

    fun swipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String {
        if (AgentAccessibilityService.current() == null && !rootAvailable()) return accessibilityUnavailable()
        validatePoint(x1, y1, displayId)
        validatePoint(x2, y2, displayId)
        val duration = durationMs.coerceIn(100, 2_000)
        AgentAccessibilityService.current()?.let { service ->
            val settleAnchor = service.currentUiActivitySequence()
            val result = service.gestureSwipe(
                x1.toFloat(),
                y1.toFloat(),
                x2.toFloat(),
                y2.toFloat(),
                duration.toLong(),
                displayId = displayId,
            )
            if (result.ok) {
                waitForUiSettle("swipe", service, settleAnchor)
                return nodeActionJson("swipe", result)
            }
            if (!GestureFallbackPolicy.mayFallbackToRoot(result.code)) {
                return nodeActionJson("swipe", result)
            }
            if (!rootAvailable()) return nodeActionJson("swipe", result)
        }
        return inputCommand("${inputCommandPrefix(displayId)} swipe $x1 $y1 $x2 $y2 $duration", "swipe")
    }

    fun scroll(
        direction: String,
        amount: String = "",
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String {
        val parsed = ScrollDirection.parse(direction)
            ?: return scrollErrorJson(
                "scroll",
                null,
                "INVALID_ARGUMENT",
                "direction 仅支持 up/down/left/right",
            )
        val parsedAmount = ScrollAmount.parse(amount)
            ?: return scrollErrorJson("scroll", parsed, "INVALID_ARGUMENT", "amount 仅支持 small/page")
        AgentAccessibilityService.current()?.let { service ->
            return scrollActionJson("scroll", service.scrollCurrent(parsed, parsedAmount, displayId = displayId))
        }
        if (CanvasRoutingPolicy.isVirtualDisplay(displayId) || !rootAvailable()) return accessibilityUnavailable()
        val beforeNodes = dumpUiNodes(120)
        val targetBounds = beforeNodes
            .asSequence()
            .filter(UiNode::scrollable)
            .maxByOrNull { node -> node.bounds.width().toLong() * node.bounds.height().toLong() }
            ?.bounds
            ?: screenContentBounds(displayId)
        return rootScroll(
            tool = "scroll",
            direction = parsed,
            bounds = targetBounds,
            beforeNodes = beforeNodes,
            maxNodes = 120,
            targetIndex = null,
            amount = parsedAmount,
            displayId = displayId,
        )
    }

    fun inputText(text: String, displayId: Int = Display.DEFAULT_DISPLAY): String {
        if (text.isEmpty()) return errorJson("INVALID_ARGUMENT", "text 不能为空")
        if (text.length > MAX_INPUT_TEXT_CHARS) {
            return errorJson("TEXT_TOO_LONG", "input_text 最多支持 $MAX_INPUT_TEXT_CHARS 个字符")
        }
        AgentAccessibilityService.current()?.let { service ->
            val settleAnchor = service.currentUiActivitySequence()
            val result = service.inputTextFocused(text, displayId = displayId)
            if (result.ok) {
                waitForUiSettle("input_text", service, settleAnchor)
                return nodeActionJson("input_text", result)
            }
            return nodeActionJson("input_text", result)
        }
        return errorJson(
            "ACCESSIBILITY_UNAVAILABLE",
            "input_text 需要无障碍服务确认真实输入焦点；本次未发送任何按键",
        )
    }

    fun replaceText(
        text: String,
        index: Int?,
        observation: ElementObservation?,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String {
        if (text.length > MAX_REPLACE_TEXT_CHARS) {
            return errorJson("TEXT_TOO_LONG", "replace_text 最多支持 $MAX_REPLACE_TEXT_CHARS 个字符")
        }
        AgentAccessibilityService.current()?.let { service ->
            val settleAnchor = service.currentUiActivitySequence()
            val snapshot = observation?.accessibilitySnapshot
            val result = service.setTextNode(snapshot, index, text, displayId = displayId)
            if (result.ok) {
                waitForUiSettle("replace_text", service, settleAnchor)
                return nodeActionJson("replace_text", result)
            }
            return nodeActionJson("replace_text", result)
        }
        return errorJson("ACCESSIBILITY_UNAVAILABLE", "replace_text 需要先启用 Eta Agent 无障碍服务")
    }

    fun clearText(
        index: Int?,
        observation: ElementObservation?,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String =
        replaceText("", index, observation, displayId = displayId).let { result ->
            val json = JSONObject(result)
            json.put("tool", "clear_text").toString()
        }

    fun tapElement(observation: ElementObservation, index: Int): String {
        val snapshot = observation.accessibilitySnapshot
        if (snapshot != null) {
            val service = AgentAccessibilityService.current()
                ?: return errorJson("ACCESSIBILITY_UNAVAILABLE", "无障碍服务已断开，请重新观察屏幕")
            val settleAnchor = service.currentUiActivitySequence()
            val result = service.clickNode(snapshot, index)
            if (result.ok) {
                waitForUiSettle("tap", service, settleAnchor)
                return nodeActionJson("tap_element", result)
            }
            // 第2级节点动作确认未派发时自动降第3级：root 按节点 bounds 中心
            // 坐标注入（同一 display，虚拟屏不切主屏）；结果未知绝不重放。
            rootCoordinateFallback(observation, index, longPress = false, durationMs = 0, code = result.code)
                ?.let { return it }
            return nodeActionJson("tap_element", result)
        }
        if (!rootAvailable()) return rootRequired()
        if (observation.source == ElementSource.NATIVE_INSPECT) {
            val node = observation.nodes.firstOrNull { it.index == index }
                ?: return errorJson("STALE_NODE", "透视节点已失效，请重新观察屏幕")
            val center = node.visibleCenter(observation.screenWidth, observation.screenHeight)
            return tap(center.x, center.y, observation.displayId).rewriteTool("tap_element")
        }
        val resolved = resolveUiAutomatorNode(observation, index)
            ?: return errorJson("STALE_NODE", "无法在当前界面唯一确认目标节点，请重新观察屏幕")
        val node = resolved.node
        val center = node.visibleCenter(observation.screenWidth, observation.screenHeight)
        return tap(center.x, center.y, observation.displayId).rewriteTool("tap_element")
    }

    fun longPressElement(
        observation: ElementObservation,
        index: Int,
        durationMs: Int,
    ): String {
        val snapshot = observation.accessibilitySnapshot
        if (snapshot != null) {
            val service = AgentAccessibilityService.current()
                ?: return errorJson("ACCESSIBILITY_UNAVAILABLE", "无障碍服务已断开，请重新观察屏幕")
            val settleAnchor = service.currentUiActivitySequence()
            val result = service.longClickNode(snapshot, index, durationMs.toLong())
            if (result.ok) {
                waitForUiSettle("long_press", service, settleAnchor)
                return nodeActionJson("long_press_element", result)
            }
            rootCoordinateFallback(observation, index, longPress = true, durationMs = durationMs, code = result.code)
                ?.let { return it }
            return nodeActionJson("long_press_element", result)
        }
        if (!rootAvailable()) return rootRequired()
        if (observation.source == ElementSource.NATIVE_INSPECT) {
            val node = observation.nodes.firstOrNull { it.index == index }
                ?: return errorJson("STALE_NODE", "透视节点已失效，请重新观察屏幕")
            val center = node.visibleCenter(observation.screenWidth, observation.screenHeight)
            return longPress(center.x, center.y, durationMs, observation.displayId)
                .rewriteTool("long_press_element")
        }
        val resolved = resolveUiAutomatorNode(observation, index)
            ?: return errorJson("STALE_NODE", "无法在当前界面唯一确认目标节点，请重新观察屏幕")
        val node = resolved.node
        val center = node.visibleCenter(observation.screenWidth, observation.screenHeight)
        return longPress(center.x, center.y, durationMs, observation.displayId)
            .rewriteTool("long_press_element")
    }

    /**
     * 第3级坐标注入回退：仅当节点动作确认未派发（旧 bounds 仍可信）且 root
     * 可用时，按节点可见中心在原 display 注入；STALE 类界面已变不在此盲点，
     * 交 GuiInteractionTools 重观察重匹配。回退成功标 self_healed，
     * 任务线不显示可自愈的红色失败；回退也失败则返回 null 保留原结果。
     */
    private fun rootCoordinateFallback(
        observation: ElementObservation,
        index: Int,
        longPress: Boolean,
        durationMs: Int,
        code: String,
    ): String? {
        if (!ClickLadderPolicy.mayRetryWithOldBounds(code) || !rootAvailable()) return null
        val node = observation.nodes.firstOrNull { it.index == index } ?: return null
        if (node.bounds.isEmpty) return null
        val displayId = observation.accessibilitySnapshot?.displayId ?: Display.DEFAULT_DISPLAY
        val center = node.visibleCenter(observation.screenWidth, observation.screenHeight)
        val tool = if (longPress) "long_press_element" else "tap_element"
        val command = if (longPress) {
            val duration = durationMs.coerceIn(300, 3_000)
            "${inputCommandPrefix(displayId)} swipe ${center.x} ${center.y} ${center.x} ${center.y} $duration"
        } else {
            "${inputCommandPrefix(displayId)} tap ${center.x} ${center.y}"
        }
        val raw = inputCommand(command, tool)
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (!json.optBoolean("ok")) return null
        return json
            .put("executor", "root")
            .put("method", "ROOT_COORDINATE_INJECTION")
            .put("click_level", ClickLadderPolicy.Level.COORDINATE_INJECTION.rank)
            .put("self_healed", true)
            .put("degraded_from_code", code)
            .put("display_id", displayId)
            .toString()
    }

    fun scrollElement(
        observation: ElementObservation,
        index: Int,
        direction: String,
        amount: String = "",
    ): String {
        val parsed = ScrollDirection.parse(direction)
            ?: return scrollErrorJson(
                "scroll_element",
                null,
                "INVALID_ARGUMENT",
                "direction 仅支持 up/down/left/right",
            )
        val parsedAmount = ScrollAmount.parse(amount)
            ?: return scrollErrorJson("scroll_element", parsed, "INVALID_ARGUMENT", "amount 仅支持 small/page")
        val snapshot = observation.accessibilitySnapshot
        if (snapshot != null) {
            val service = AgentAccessibilityService.current()
                ?: return scrollErrorJson(
                    "scroll_element",
                    parsed,
                    "ACCESSIBILITY_UNAVAILABLE",
                    "无障碍服务已断开，请重新观察屏幕",
                )
            return scrollActionJson(
                tool = "scroll_element",
                result = service.scrollNode(snapshot, index, parsed, parsedAmount),
            )
        }
        if (!rootAvailable()) return rootRequired()
        if (observation.source == ElementSource.NATIVE_INSPECT) {
            // 透视节点无无障碍动作通道：报 NOT_SCROLLABLE，上层自动坐标滑动回退。
            return scrollErrorJson(
                "scroll_element", parsed, "NOT_SCROLLABLE", "透视节点走坐标滑动",
            )
        }
        val resolved = resolveUiAutomatorNode(observation, index)
            ?: return scrollErrorJson(
                "scroll_element",
                parsed,
                "STALE_NODE",
                "无法在当前界面唯一确认滚动目标，请重新观察屏幕",
            )
        val node = resolved.node
        if (!node.scrollable) {
            return scrollErrorJson(
                "scroll_element",
                parsed,
                "NOT_SCROLLABLE",
                "指定节点不可滚动",
            )
        }
        return rootScroll(
            tool = "scroll_element",
            direction = parsed,
            bounds = node.bounds,
            beforeNodes = resolved.currentNodes,
            maxNodes = observation.maxNodes,
            targetIndex = index,
            amount = parsedAmount,
        )
    }

    fun pressKey(
        button: String,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String {
        val normalized = button.uppercase()
        // 先校验按键名，否则无效值会落到末尾的 Root 检查，被误报为无障碍未连接
        if (normalized !in PRESS_KEY_BUTTONS) return invalidPressKeyButton()
        if (normalized == "PASTE" && !rootAvailable()) return rootRequired()
        val isVirtual = CanvasRoutingPolicy.isVirtualDisplay(displayId)
        AgentAccessibilityService.current()?.let { service ->
            val settleAnchor = service.currentUiActivitySequence()
            when (normalized) {
                "BACK", "HOME", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS" -> {
                    // 虚拟屏上若存在 Root，优先通过 input -d 定向发送按键，避免 GLOBAL_ACTION 误作用于物理主屏。
                    if (!isVirtual || !rootAvailable()) {
                        val actionResult = service.globalActionResult(normalized)
                        if (actionResult.ok) {
                            waitForUiSettle("press_key", service, settleAnchor)
                            return okJson("press_key", "accessibility").let {
                                JSONObject(it).put("button", normalized).toString()
                            }
                        }
                        if (actionResult.code == "ACTION_OUTCOME_UNKNOWN") {
                            return nodeActionJson("press_key", actionResult).let {
                                JSONObject(it).put("button", normalized).toString()
                            }
                        }
                        if (!rootAvailable()) return nodeActionJson("press_key", actionResult)
                    }
                }
                "ENTER" -> {
                    val result = service.imeEnter(displayId = displayId)
                    if (result.ok) {
                        waitForUiSettle("press_key", service, settleAnchor)
                        return nodeActionJson("press_key", result).let {
                            JSONObject(it).put("button", normalized).toString()
                        }
                    }
                    // 虚拟屏隐藏了软键盘（DISPLAY_IME_POLICY_HIDE），若节点不响应 ACTION_IME_ENTER，有 Root 时继续回退发送 KEYCODE_ENTER。
                    if (!rootAvailable()) {
                        return nodeActionJson("press_key", result).let {
                            JSONObject(it).put("button", normalized).toString()
                        }
                    }
                }
            }
        }
        if (!rootAvailable()) return accessibilityUnavailable()
        val keyCode = when (normalized) {
            "BACK" -> 4
            "HOME" -> 3
            "ENTER" -> 66
            "DEL", "BACKSPACE" -> 67
            "DPAD_DOWN" -> 20
            "RECENTS" -> 187
            "PASTE" -> 279
            "NOTIFICATIONS" -> return inputCommand(
                "cmd statusbar expand-notifications",
                "press_key",
            ).let { JSONObject(it).put("button", normalized).toString() }
            "QUICK_SETTINGS" -> return inputCommand(
                "cmd statusbar expand-settings",
                "press_key",
            ).let { JSONObject(it).put("button", normalized).toString() }
            else -> return invalidPressKeyButton()
        }
        return inputCommand("${inputCommandPrefix(displayId)} keyevent $keyCode", "press_key")
    }

    /** 可打断睡眠：50ms 切片查取消，点停止立即打断等待（1.5.3）。 */
    private fun interruptibleSleep(ms: Long) {
        var remaining = ms
        while (remaining > 0) {
            if (isClosed() || Thread.currentThread().isInterrupted) {
                throw AgentRunCancelledException()
            }
            val slice = minOf(remaining, 50L)
            try {
                Thread.sleep(slice)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw AgentRunCancelledException()
            }
            remaining -= slice
        }
    }

    /**
     * 等待轮询间隔：目标通常在动作后很快出现，前 2 秒密查（150ms）缩短
     * 发现延迟，之后放宽到 350ms 省节点遍历；睡眠不越过截止时间。
     * 返回 false 表示已到截止时间，调用方应结束循环报超时。
     */
    private fun waitPollSleep(startedAtMs: Long, deadlineMs: Long): Boolean {
        val now = System.currentTimeMillis()
        val remaining = deadlineMs - now
        if (remaining <= 0L) return false
        if (RealtimeObservation.enabled()) {
            // 实时观察：事件唤醒优先（无障碍/通知/帧变化），2 秒无事件
            // 超时兜底复查；唤醒后防抖合并连发消息再读。
            val since = RealtimeObservation.currentGeneration()
            val woke = RealtimeObservation.awaitChange(since, minOf(2_000L, remaining))
            if (isClosed() || Thread.currentThread().isInterrupted) {
                throw AgentRunCancelledException()
            }
            if (woke) {
                val debounce = Prefs.vdRealtimeDebounceMs()
                if (debounce > 0) {
                    val left = deadlineMs - System.currentTimeMillis()
                    if (left > 0) interruptibleSleep(minOf(debounce, left))
                }
            }
            return System.currentTimeMillis() <= deadlineMs
        }
        val interval = if (now - startedAtMs < 2_000L) 150L else 350L
        interruptibleSleep(minOf(interval, remaining))
        return true
    }

    /** 实时观察命中后：随机延迟（拟人节奏）+ 回复前确认标记。 */
    private fun realtimeHitExtras(json: JSONObject): JSONObject {
        if (!RealtimeObservation.enabled()) return json
        val maxSec = Prefs.vdRealtimeRandomDelayMaxSec()
        if (maxSec > 0) {
            val delayMs = (0..maxSec * 1000).random().toLong()
            if (delayMs > 0) interruptibleSleep(delayMs)
            json.put("random_delay_ms", delayMs)
        }
        if (Prefs.isEnabled(Prefs.Keys.VD_REALTIME_CONFIRM_BEFORE_REPLY)) {
            json.put("confirm_before_reply", true)
            json.put("note_confirm", "回复前先向用户确认内容，不要直接发送")
        }
        json.put("realtime_observe", true)
        return json
    }

    fun waitMs(durationMs: Int): String {
        val duration = durationMs.coerceIn(100, 30_000)
        interruptibleSleep(duration.toLong())
        return JSONObject()
            .put("ok", true)
            .put("tool", "wait")
            .put("duration_ms", duration)
            .toString()
    }

    fun waitForText(
        text: String,
        timeoutMs: Int,
        includeDesc: Boolean,
        matchMode: String,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String {
        val needle = text.trim()
        if (needle.isBlank()) return errorJson("INVALID_ARGUMENT", "text 不能为空")
        val timeout = timeoutMs.coerceIn(500, 60_000)
        val startedAtMs = System.currentTimeMillis()
        val deadline = startedAtMs + timeout
        var attempts = 0
        val isVirtual = CanvasRoutingPolicy.isVirtualDisplay(displayId)
        while (System.currentTimeMillis() <= deadline) {
            attempts++
            val service = AgentAccessibilityService.current()
            if (service == null && (isVirtual || !rootAvailable())) return accessibilityUnavailable()
            val nodes = if (service != null) {
                service.queryNodes(120, displayId).map { it.toUiNode() }
            } else if (
                ScreenObservationMetadata.mayUseUiAutomator(
                    requested = true,
                    accessibilityConnected = false,
                    rootAvailable = rootAvailable(),
                    virtualDisplay = isVirtual,
                )
            ) {
                dumpUiNodes(120)
            } else {
                emptyList()
            }
            val match = nodes.firstOrNull { node ->
                val haystacks = if (includeDesc) listOf(node.text, node.desc) else listOf(node.text)
                haystacks.any { value -> matches(value, needle, matchMode) }
            }
            if (match != null) {
                val (screenWidth, screenHeight) = screenSize(displayId)
                val matchedNode = match.toJson(screenWidth, screenHeight)
                matchedNode.remove("index")
                matchedNode.put("actionable", false)
                return realtimeHitExtras(JSONObject()
                    .put("ok", true)
                    .put("tool", "wait_for_text")
                    .put("attempts", attempts)
                    .put("matched_node", matchedNode)
                    .put("note", "等待查询不会发布元素快照；如需节点动作，请重新调用 observe_screen"))
                    .toString()
            }
            if (!waitPollSleep(startedAtMs, deadline)) break
        }
        return JSONObject()
            .put("ok", false)
            .put("tool", "wait_for_text")
            .put("code", "TIMEOUT")
            .put("message", "等待文本超时：$needle")
            .put("attempts", attempts)
            .toString()
    }

    fun waitForPackage(
        packageName: String,
        timeoutMs: Int,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String {
        val target = packageName.trim()
        if (target.isBlank()) return errorJson("INVALID_ARGUMENT", "package_name 不能为空")
        val timeout = timeoutMs.coerceIn(500, 60_000)
        val startedAtMs = System.currentTimeMillis()
        val deadline = startedAtMs + timeout
        var attempts = 0
        var lastPackage = ""
        val isVirtual = CanvasRoutingPolicy.isVirtualDisplay(displayId)
        while (System.currentTimeMillis() <= deadline) {
            attempts++
            val service = AgentAccessibilityService.current()
            if (service == null && !rootAvailable()) return accessibilityUnavailable()
            lastPackage = service?.currentPackageName(displayId).orEmpty()
            if (lastPackage == target) {
                return realtimeHitExtras(JSONObject()
                    .put("ok", true)
                    .put("tool", "wait_for_package")
                    .put("package_name", target)
                    .put("attempts", attempts))
                    .toString()
            }
            if (!isVirtual) {
                val focus = focusedWindow()
                if (focus.optString("package") == target) {
                    return JSONObject()
                        .put("ok", true)
                        .put("tool", "wait_for_package")
                        .put("package_name", target)
                        .put("attempts", attempts)
                        .put("focus", focus)
                        .toString()
                }
            }
            if (!waitPollSleep(startedAtMs, deadline)) break
        }
        return JSONObject()
            .put("ok", false)
            .put("tool", "wait_for_package")
            .put("code", "TIMEOUT")
            .put("message", "等待应用前台超时：$target")
            .put("last_package", lastPackage)
            .put("attempts", attempts)
            .toString()
    }

    fun clipboardSet(context: Context, text: String): String {
        if (text.length > MAX_CLIPBOARD_TEXT_CHARS) {
            return errorJson("TEXT_TOO_LONG", "剪贴板文本最多支持 $MAX_CLIPBOARD_TEXT_CHARS 个字符")
        }
        val serviceResult = AgentAccessibilityService.current()?.copyToClipboard(text)
        val ok = serviceResult?.ok ?: runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("eta_agent", text))
            true
        }.getOrDefault(false)
        val json = JSONObject()
            .put("ok", ok)
            .put("tool", "set_clipboard")
            .put("chars", text.length)
        if (!ok) {
            json
                .put("code", serviceResult?.code?.ifBlank { null } ?: "CLIPBOARD_WRITE_FAILED")
                .put(
                    "message",
                    serviceResult?.message?.ifBlank { null } ?: "写入系统剪贴板失败",
                )
        }
        return json.toString()
    }

    /** 输入完恢复原剪贴板/清残留（1.7.6）。 */
    fun clipboardRestore(context: Context): String {
        val serviceResult = AgentAccessibilityService.current()?.restoreSavedClipboard()
        val ok = serviceResult?.ok ?: runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val label = clipboard.primaryClip?.description?.label?.toString().orEmpty()
            if (label.startsWith("eta_agent")) clipboard.clearPrimaryClip()
            true
        }.getOrDefault(false)
        return JSONObject()
            .put("ok", ok)
            .put("tool", "restore_clipboard")
            .toString()
    }

    fun clipboardGet(context: Context): String {
        val serviceResult = AgentAccessibilityService.current()?.readClipboard()
        val result = serviceResult ?: run {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = runCatching { clipboard.primaryClip }.getOrNull()
            if (clip == null || clip.itemCount <= 0) {
                AgentAccessibilityService.ClipboardReadResult.failure()
            } else {
                AgentAccessibilityService.ClipboardReadResult(
                    ok = true,
                    text = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty(),
                )
            }
        }
        val json = JSONObject()
            .put("ok", result.ok)
            .put("tool", "get_clipboard")
            .put("text", result.text.take(8_000))
            .put("truncated", result.text.length > 8_000)
        if (!result.ok) {
            json
                .put("code", result.code)
                .put("message", "剪贴板为空，或当前应用无权读取剪贴板")
        }
        return json.toString()
    }

    fun pasteText(
        text: String,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String {
        if (text.length > MAX_CLIPBOARD_TEXT_CHARS) {
            return errorJson("TEXT_TOO_LONG", "paste_text 最多支持 $MAX_CLIPBOARD_TEXT_CHARS 个字符")
        }
        AgentAccessibilityService.current()?.let { service ->
            val settleAnchor = service.currentUiActivitySequence()
            val result = service.pasteText(text, displayId = displayId)
            if (result.ok) {
                waitForUiSettle("input_text", service, settleAnchor)
                return nodeActionJson("paste_text", result)
            }
            return nodeActionJson("paste_text", result)
        }
        return errorJson(
            "ACCESSIBILITY_UNAVAILABLE",
            "paste_text 需要无障碍服务确认真实输入焦点；本次未修改剪贴板",
        )
    }

    fun openSystemPanel(panel: String): String {
        val normalized = panel.lowercase()
        val accessibilityAction = when (normalized) {
            "notifications", "notification" -> "NOTIFICATIONS"
            "quick_settings", "quicksettings", "settings" -> "QUICK_SETTINGS"
            else -> return errorJson("INVALID_ARGUMENT", "panel 仅支持 notifications/quick_settings")
        }
        AgentAccessibilityService.current()?.let { service ->
            val settleAnchor = service.currentUiActivitySequence()
            val actionResult = service.globalActionResult(accessibilityAction)
            if (actionResult.ok) {
                waitForUiSettle("press_key", service, settleAnchor)
                return okJson("open_system_panel", "accessibility").let {
                    JSONObject(it).put("panel", normalized).toString()
                }
            }
            if (actionResult.code == "ACTION_OUTCOME_UNKNOWN") {
                return nodeActionJson("open_system_panel", actionResult).let {
                    JSONObject(it).put("panel", normalized).toString()
                }
            }
            if (!rootAvailable()) return nodeActionJson("open_system_panel", actionResult)
        }
        if (!rootAvailable()) return accessibilityUnavailable()
        val command = when (accessibilityAction) {
            "NOTIFICATIONS" -> "cmd statusbar expand-notifications"
            else -> "cmd statusbar expand-settings"
        }
        return inputCommand(command, "open_system_panel")
    }

    private data class EncodedFrame(
        val image: AgentModelClient.ModelImage,
        val cached: Boolean,
    )

    private data class CachedFrame(
        val key: String,
        val image: AgentModelClient.ModelImage,
        val encodedAtMs: Long,
    )

    /** 最近一次已编码帧：画面未变化时复用，省重复缩小/JPEG/base64。 */
    @Volatile
    private var cachedFrame: CachedFrame? = null

    /**
     * 编码截图（提速）：整屏长边缩小 + JPEG 压缩，不再回传原尺寸 PNG；
     * zoom 时先裁剪区域再适度放大并以更高质量编码，让小字小图标仍可辨。
     * 同屏同包同节点树且像素采样哈希一致、TTL 内的重复观察直接复用已编码帧。
     * 调用方负责回收原图，本函数回收裁剪图。
     */
    private fun encodeScreenBitmap(
        bitmap: Bitmap,
        zoomRect: GuiCoordinatePolicy.BoundsI?,
        screenshotMaxLongEdge: Int,
        screenshotQuality: Int,
        frameCacheSalt: String,
    ): EncodedFrame {
        val cacheKey = if (frameCacheSalt.isBlank()) {
            null
        } else {
            "$frameCacheSalt|${bitmap.width}x${bitmap.height}|$zoomRect|" +
                "$screenshotMaxLongEdge|$screenshotQuality|${samplePixelHash(bitmap)}"
        }
        if (cacheKey != null) {
            cachedFrame?.takeIf {
                it.key == cacheKey &&
                    SystemClock.elapsedRealtime() - it.encodedAtMs <= FRAME_CACHE_TTL_MS
            }?.let { return EncodedFrame(it.image, cached = true) }
        }
        val image = encodeScreenBitmapUncached(
            bitmap, zoomRect, screenshotMaxLongEdge, screenshotQuality,
        )
        if (cacheKey != null) {
            cachedFrame = CachedFrame(cacheKey, image, SystemClock.elapsedRealtime())
        }
        return EncodedFrame(image, cached = false)
    }

    private fun encodeScreenBitmapUncached(
        bitmap: Bitmap,
        zoomRect: GuiCoordinatePolicy.BoundsI?,
        screenshotMaxLongEdge: Int,
        screenshotQuality: Int,
    ): AgentModelClient.ModelImage {
        if (zoomRect == null) {
            return AgentImageCodec.fromObserveScreenBitmap(
                bitmap, source = "screen",
                maxLongEdge = screenshotMaxLongEdge, quality = screenshotQuality,
            )
        }
        val region = zoomRect.clippedTo(bitmap.width, bitmap.height)
            ?: return AgentImageCodec.fromObserveScreenBitmap(
                bitmap, source = "screen",
                maxLongEdge = screenshotMaxLongEdge, quality = screenshotQuality,
            )
        val cropped = Bitmap.createBitmap(
            bitmap, region.left, region.top, region.width, region.height,
        )
        try {
            val longEdge = maxOf(cropped.width, cropped.height)
            val scale = (ZOOM_TARGET_LONG_EDGE_PX.toFloat() / longEdge).coerceIn(1f, 3f)
            // zoom 是明确的细节请求：不被整屏长边上限压小，质量下限更高。
            val zoomQuality = maxOf(screenshotQuality, ZOOM_MIN_QUALITY)
            if (scale <= 1.01f) {
                return AgentImageCodec.fromObserveScreenBitmap(
                    cropped, source = "screen",
                    maxLongEdge = ZOOM_MAX_LONG_EDGE_PX, quality = zoomQuality,
                )
            }
            val scaled = Bitmap.createScaledBitmap(
                cropped,
                (cropped.width * scale).toInt().coerceAtLeast(1),
                (cropped.height * scale).toInt().coerceAtLeast(1),
                true,
            )
            try {
                return AgentImageCodec.fromObserveScreenBitmap(
                    scaled, source = "screen",
                    maxLongEdge = ZOOM_MAX_LONG_EDGE_PX, quality = zoomQuality,
                )
            } finally {
                if (scaled !== cropped) scaled.recycle()
            }
        } finally {
            cropped.recycle()
        }
    }

    /**
     * 帧变化采样哈希：24×24 网格 FNV-1a。只用于帧缓存命中判定，
     * 且缓存键同时含节点树签名；采样点外的微小变化可能漏检，
     * 由短 TTL 与节点签名变化兜底，视频/动画的采样点通常会变。
     */
    private fun samplePixelHash(bitmap: Bitmap): Long {
        if (bitmap.width <= 0 || bitmap.height <= 0) return 0L
        var hash = -3750763034362895579L // FNV-1a 64 offset basis
        val cols = 24
        val rows = 24
        for (row in 0 until rows) {
            val y = ((row + 0.5) * bitmap.height / rows).toInt()
                .coerceIn(0, bitmap.height - 1)
            for (col in 0 until cols) {
                val x = ((col + 0.5) * bitmap.width / cols).toInt()
                    .coerceIn(0, bitmap.width - 1)
                hash = hash xor bitmap.getPixel(x, y).toLong()
                hash *= 1099511628211L // FNV prime
            }
        }
        return hash
    }

    private fun captureScreenshot(
        displayId: Int = Display.DEFAULT_DISPLAY,
        zoomRect: GuiCoordinatePolicy.BoundsI? = null,
        screenshotMaxLongEdge: Int =
            io.github.mangi.eta.agent.model.AgentScreenObservationContract.DEFAULT_SCREENSHOT_MAX_LONG_EDGE,
        screenshotQuality: Int =
            io.github.mangi.eta.agent.model.AgentScreenObservationContract.DEFAULT_SCREENSHOT_QUALITY,
        frameCacheSalt: String = "",
    ): ScreenCapture {
        if (CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
            val vdBitmap = VirtualDisplayController.captureScreenshotBitmap()
            if (vdBitmap != null) {
                val encoded = try {
                    runCatching {
                        encodeScreenBitmap(
                            vdBitmap, zoomRect, screenshotMaxLongEdge,
                            screenshotQuality, frameCacheSalt,
                        )
                    }.getOrNull()
                } finally {
                    vdBitmap.recycle()
                }
                if (encoded != null && encoded.image.bytes > 0) {
                    return ScreenCapture(
                        image = encoded.image,
                        source = "virtual_display",
                        complete = true,
                        partial = false,
                        expectedWindows = 1,
                        capturedWindows = 1,
                        frameCached = encoded.cached,
                    )
                }
            }
            val a11yResult = AgentAccessibilityService.current()?.captureDisplayScreenshot(displayId)
            val a11yBitmap = a11yResult?.bitmap
            if (a11yBitmap != null) {
                val encoded = try {
                    runCatching {
                        encodeScreenBitmap(
                            a11yBitmap, zoomRect, screenshotMaxLongEdge,
                            screenshotQuality, frameCacheSalt,
                        )
                    }.getOrNull()
                } finally {
                    a11yBitmap.recycle()
                }
                if (encoded != null && encoded.image.bytes > 0) {
                    return ScreenCapture(
                        image = encoded.image,
                        source = "accessibility",
                        complete = a11yResult.complete,
                        partial = a11yResult.partial,
                        expectedWindows = 1,
                        capturedWindows = 1,
                        frameCached = encoded.cached,
                    )
                }
            }
            return ScreenCapture.failed(source = "virtual_display", code = "SCREENSHOT_UNAVAILABLE")
        }
        val excludedPackages = screenshotExcludedPackages()
        // 优先逐窗口截图以排除 Eta 浮层。
        val service = AgentAccessibilityService.current()
        if (service != null) {
            val captureStartedAt = SystemClock.elapsedRealtime()
            val result = runCatching {
                service.captureScreenshotExcludingOverlays(excludedPackages)
            }.getOrNull()
            val bitmap = result?.bitmap
            if (bitmap != null) {
                val capturedAt = SystemClock.elapsedRealtime()
                val encoded = try {
                    runCatching {
                        encodeScreenBitmap(
                            bitmap, zoomRect, screenshotMaxLongEdge,
                            screenshotQuality, frameCacheSalt,
                        )
                    }.onFailure { throwable ->
                        logger.warn(
                            "Agent device action=encode_screenshot outcome=failed " +
                                "source=accessibility type=${throwable.javaClass.simpleName}"
                        )
                    }.getOrNull()
                } finally {
                    bitmap.recycle()
                }
                val image = encoded?.image
                if (image != null) {
                    logger.debug {
                        "Agent device action=capture_screenshot outcome=completed source=accessibility " +
                            "capture_ms=${capturedAt - captureStartedAt} " +
                            "encode_ms=${SystemClock.elapsedRealtime() - capturedAt} " +
                            "image=${image.width}x${image.height} bytes=${image.bytes} " +
                            "frame_cached=${encoded.cached}"
                    }
                }
                if (image != null && image.bytes > 0) {
                    return ScreenCapture(
                        image = image,
                        source = "accessibility",
                        complete = result.complete,
                        partial = result.partial,
                        expectedWindows = result.expectedWindows,
                        capturedWindows = result.capturedWindows,
                        missingWindowIds = result.missingWindowIds,
                        failureCodes = result.failureCodes,
                        timedOut = result.timedOut,
                        criticalWindowMissing = result.criticalWindowMissing,
                        frameCached = encoded.cached,
                    )
                }
            }
            if (result?.criticalWindowMissing == true) {
                logger.warn(
                    "Agent device action=capture_screenshot outcome=failed " +
                        "reason=critical_window_missing failures=${result.failureCodes.size}"
                )
                return ScreenCapture(
                    image = null,
                    source = "accessibility",
                    complete = false,
                    partial = false,
                    expectedWindows = result.expectedWindows,
                    capturedWindows = result.capturedWindows,
                    missingWindowIds = result.missingWindowIds,
                    failureCodes = result.failureCodes,
                    timedOut = result.timedOut,
                    criticalWindowMissing = true,
                )
            }
        }
        if (
            !rootAvailable() ||
            !ScreenshotOutcomePolicy.mayFallbackToRoot(
                excludedPackagesPresent = excludedPackages.isNotEmpty(),
                criticalWindowMissing = false,
            )
        ) {
            val code = "SCREENSHOT_UNAVAILABLE"
            logger.debug {
                "Agent device action=capture_screenshot outcome=unavailable " +
                    "code=$code excludedPackages=${excludedPackages.size}"
            }
            return ScreenCapture.failed(source = "accessibility", code = code)
        }
        logger.debug {
            "Agent device action=capture_screenshot outcome=fallback source=root"
        }
        // 无需排除入口窗口时才回退 root screencap；否则宁可返回无图，也不把错误浮窗交给模型。
        val result = runSuBytes("screencap -p", timeoutSeconds = 8)
        if (result.exitCode != 0 || result.output.isEmpty()) {
            logger.warn(
                "Agent device action=capture_screenshot outcome=failed source=root " +
                    "exitCode=${result.exitCode} outputBytes=${result.output.size} " +
                    "errorChars=${result.stderr.length}"
            )
            return ScreenCapture.failed(source = "root")
        }
        val encodeStartedAt = SystemClock.elapsedRealtime()
        // root screencap 也不再透传整屏 PNG：解码后走同一缩小压缩+帧缓存，
        // 解码失败才回退原字节透传，避免因提速丢图。
        val encoded = runCatching {
            val decoded = BitmapFactory.decodeByteArray(result.output, 0, result.output.size)
                ?: error("screencap 图片无法解码")
            try {
                encodeScreenBitmap(
                    decoded, zoomRect, screenshotMaxLongEdge,
                    screenshotQuality, frameCacheSalt,
                )
            } finally {
                decoded.recycle()
            }
        }.onFailure { throwable ->
            logger.warn(
                "Agent device action=encode_screenshot outcome=failed source=root " +
                    "type=${throwable.javaClass.simpleName}"
            )
        }.getOrNull()
        val image = encoded?.image ?: runCatching {
            AgentImageCodec.fromScreenBytes(result.output, source = "screen")
        }.getOrNull() ?: return ScreenCapture.failed(source = "root")
        logger.debug {
            "Agent device action=capture_screenshot outcome=completed source=root " +
                "encode_ms=${SystemClock.elapsedRealtime() - encodeStartedAt} " +
                "image=${image.width}x${image.height} bytes=${image.bytes} " +
                "frame_cached=${encoded?.cached == true}"
        }
        return ScreenCapture(
            image = image,
            source = "root",
            complete = true,
            partial = false,
            expectedWindows = 1,
            capturedWindows = 1,
            frameCached = encoded?.cached == true,
        )
    }

    private data class UiNodeDump(
        val nodes: List<UiNode>,
        val outcome: ShellActionOutcomePolicy.Outcome,
    )

    private fun dumpUiNodes(maxNodes: Int): List<UiNode> = readUiNodeDump(maxNodes).nodes

    private fun readUiNodeDump(maxNodes: Int): UiNodeDump {
        // 旧 uiautomator 观察的节点验证也会到达这里，服务重连后必须停止该通道。
        if (AgentAccessibilityService.current() != null) {
            logger.debug { "Agent device action=dump_ui outcome=skipped code=ACCESSIBILITY_CONNECTED" }
            return UiNodeDump(emptyList(), ShellActionOutcomePolicy.Outcome.FAILED)
        }
        if (!rootAvailable()) return UiNodeDump(emptyList(), ShellActionOutcomePolicy.Outcome.FAILED)
        val result = runSuText(
            "uiautomator dump --compressed /data/local/tmp/eta_window.xml >/dev/null && " +
                "cat /data/local/tmp/eta_window.xml && rm -f /data/local/tmp/eta_window.xml",
            timeoutSeconds = 10
        )
        if (result.exitCode != 0 || result.output.isBlank()) {
            logger.warn(
                "Agent device action=dump_ui outcome=failed source=root " +
                    "exitCode=${result.exitCode} outputChars=${result.output.length}"
            )
            val outcome = ShellActionOutcomePolicy.classify(result.exitCode)
                .takeUnless { it == ShellActionOutcomePolicy.Outcome.SUCCEEDED }
                ?: ShellActionOutcomePolicy.Outcome.FAILED
            return UiNodeDump(emptyList(), outcome)
        }
        return try {
            val parsed = parseUiNodes(result.output, maxNodes)
            logger.info(
                "Agent device action=dump_ui outcome=succeeded source=root " +
                    "exitCode=${result.exitCode} nodeCount=${parsed.size} outputChars=${result.output.length}"
            )
            UiNodeDump(parsed, ShellActionOutcomePolicy.Outcome.SUCCEEDED)
        } catch (_: org.xmlpull.v1.XmlPullParserException) {
            logger.warn("Agent device action=dump_ui outcome=failed source=root code=INVALID_XML")
            UiNodeDump(emptyList(), ShellActionOutcomePolicy.Outcome.FAILED)
        } catch (_: IOException) {
            logger.warn("Agent device action=dump_ui outcome=failed source=root code=XML_READ_FAILED")
            UiNodeDump(emptyList(), ShellActionOutcomePolicy.Outcome.FAILED)
        }
    }

    private fun parseUiNodes(xml: String, maxNodes: Int): List<UiNode> {
        val nodes = mutableListOf<UiNode>()
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && nodes.size < maxNodes) {
            if (event == XmlPullParser.START_TAG && parser.name == "node") {
                val visible = parser.attr("visible-to-user") != "false"
                val bounds = parser.attr("bounds").toRectOrNull()
                if (visible && bounds != null && bounds.width() > 2 && bounds.height() > 2) {
                    val text = parser.attr("text").take(120)
                    val desc = parser.attr("content-desc").take(120)
                    val clickable = parser.attr("clickable").toBoolean()
                    val scrollable = parser.attr("scrollable").toBoolean()
                    val focused = parser.attr("focused").toBoolean()
                    val enabled = parser.attr("enabled") != "false"
                    if (text.isNotBlank() || desc.isNotBlank() || clickable || scrollable || focused) {
                        nodes += UiNode(
                            index = nodes.size,
                            text = text,
                            desc = desc,
                            className = parser.attr("class"),
                            packageName = parser.attr("package"),
                            viewId = parser.attr("resource-id"),
                            bounds = bounds,
                            clickable = clickable,
                            longClickable = parser.attr("long-clickable").toBoolean(),
                            scrollable = scrollable,
                            focused = focused,
                            editable = parser.attr("class").contains("EditText", ignoreCase = true),
                            password = parser.attr("password").toBoolean(),
                            enabled = enabled,
                            checked = parser.attr("checked").toBoolean()
                                .takeIf { parser.attr("checkable").toBoolean() },
                            selected = parser.attr("selected").toBoolean(),
                        )
                    }
                }
            }
            event = parser.next()
        }
        return nodes
    }

    private fun focusedWindow(): JSONObject {
        if (!rootAvailable()) return JSONObject().put("source", "unavailable")
        val result = runSuText("dumpsys window", timeoutSeconds = 8)
        val focused = FocusedWindowParser.parse(result.output)
        return JSONObject()
            .put("raw", focused?.rawLine?.take(240).orEmpty())
            .put("component", focused?.component.orEmpty())
            .put("package", focused?.packageName.orEmpty())
    }

    private fun screenSize(displayId: Int = Display.DEFAULT_DISPLAY): Pair<Int, Int> {
        if (CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
            val vd = VirtualDisplayController.snapshots.value
            if (vd.active && vd.displayId == displayId && vd.width > 0 && vd.height > 0) {
                return vd.width to vd.height
            }
        }
        AgentAccessibilityService.current()?.displaySize(displayId)?.let { return it }
        if (!rootAvailable()) throw DeviceControlUnavailableException()
        val result = runSuText("wm size", timeoutSeconds = 5)
        return AndroidDisplaySizeParser.parse(result.output)
            ?: error("无法读取屏幕尺寸：${result.output.take(160)}")
    }

    private fun screenContentBounds(displayId: Int = Display.DEFAULT_DISPLAY): Rect {
        val (width, height) = screenSize(displayId)
        return Rect(
            0,
            (height * 0.1f).toInt(),
            width,
            (height * 0.9f).toInt(),
        )
    }

    private fun rootScroll(
        tool: String,
        direction: ScrollDirection,
        bounds: Rect,
        beforeNodes: List<UiNode>,
        maxNodes: Int,
        targetIndex: Int?,
        amount: ScrollAmount = ScrollAmount.PAGE,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): String {
        val startedAt = SystemClock.elapsedRealtime()
        val gesture = direction.gestureWithin(bounds, amount)
            ?: return scrollErrorJson(
                tool,
                direction,
                "INVALID_NODE_BOUNDS",
                "滚动区域过小或不在屏幕内",
            )
        val result = runSuText(
            "${inputCommandPrefix(displayId)} swipe ${gesture.start.x} ${gesture.start.y} " +
                "${gesture.end.x} ${gesture.end.y} 300",
            timeoutSeconds = 8,
        )
        if (result.output == "ROOT_REQUIRED" && result.exitCode == -1) return rootRequired()
        val commandOutcome = ShellActionOutcomePolicy.classify(result.exitCode)
        if (commandOutcome == ShellActionOutcomePolicy.Outcome.FAILED) {
            return scrollErrorJson(
                tool,
                direction,
                "COMMAND_FAILED",
                result.output.ifBlank { "exit=${result.exitCode}" },
            )
        }
        if (commandOutcome == ShellActionOutcomePolicy.Outcome.SUCCEEDED) {
            // 手势本身 300ms，dump 又耗时；250ms 足够让惯性滚动显现位移。
            Thread.sleep(250L)
        }
        val afterNodes = dumpUiNodes(maxNodes)
        val inferredDelta = inferRootScrollDelta(beforeNodes, afterNodes, bounds, direction)
        val evidence = ScrollEvidenceContract.classify(
            direction = direction,
            delta = inferredDelta,
            movementSource = inferredDelta?.let { ScrollMovementSource.ANCHOR_MOTION },
            atBoundary = false,
        )
        val moved = evidence == ScrollEvidence.MOVED_BY_ANCHOR_MOTION
        val json = JSONObject()
            .put("ok", moved)
            .put("tool", tool)
            .put("direction", direction.name.lowercase())
            .put("moved", moved)
            .put("at_boundary", JSONObject.NULL)
            .put("executor", "root")
            .put("method", "INPUT_SWIPE")
            .put("verified_by", if (moved) "ui_node_motion" else "none")
            .put("elapsed_ms", SystemClock.elapsedRealtime() - startedAt)
        inferredDelta?.let { delta ->
            if (direction.axis == ScrollAxis.VERTICAL) {
                json.put("delta_y", delta)
            } else {
                json.put("delta_x", delta)
            }
        }
        if (targetIndex != null) json.put("target_index", targetIndex)
        if (!moved) {
            if (commandOutcome == ShellActionOutcomePolicy.Outcome.TIMED_OUT) {
                json
                    .put("code", "ACTION_OUTCOME_UNKNOWN")
                    .put(
                        "message",
                        "Root 滚动命令超时，动作可能已经执行但位移无法确认；请先重新观察",
                    )
            } else if (evidence == ScrollEvidence.DIRECTION_MISMATCH) {
                json
                    .put("code", "DIRECTION_MISMATCH")
                    .put("message", "界面向请求方向的反方向移动")
            } else {
                json
                    .put("code", "ACTION_OUTCOME_UNKNOWN")
                    .put(
                        "message",
                        "滚动手势已发出，但无法确认方向或位移；请先重新观察，禁止直接重试",
                    )
            }
        }
        return json.toString()
    }

    private fun resolveUiAutomatorNode(
        observation: ElementObservation,
        index: Int,
    ): ResolvedUiAutomatorNode? {
        if (observation.source != ElementSource.UIAUTOMATOR) return null
        val original = observation.nodes.firstOrNull { node -> node.index == index } ?: return null
        val currentNodes = dumpUiNodes(observation.maxNodes)
        if (uiTreeSignature(currentNodes) != observation.treeSignature) return null
        val current = currentNodes.firstOrNull { node -> node.index == index } ?: return null
        val matched = current.takeIf { candidate ->
            candidate.packageName == original.packageName &&
                candidate.className == original.className &&
                candidate.viewId == original.viewId &&
                candidate.text == original.text &&
                candidate.desc == original.desc &&
                candidate.bounds == original.bounds &&
                candidate.clickable == original.clickable &&
                candidate.longClickable == original.longClickable &&
                candidate.scrollable == original.scrollable &&
                candidate.editable == original.editable &&
                candidate.password == original.password &&
                candidate.enabled == original.enabled
        }
        return matched?.let { node -> ResolvedUiAutomatorNode(node, currentNodes) }
    }

    /**
     * Root 滚动只能用滚动前后都唯一存在的稳定节点证明方向；任意树变化不足以证明滚动。
     * 屏幕内容向上移动代表滚动位置向下，因此最后要反转节点位移符号。
     */
    private fun inferRootScrollDelta(
        beforeNodes: List<UiNode>,
        afterNodes: List<UiNode>,
        region: Rect,
        direction: ScrollDirection,
    ): Int? {
        if (beforeNodes.isEmpty() || afterNodes.isEmpty()) return null

        fun UiNode.motionKey(): String? {
            if (viewId.isBlank() && text.isBlank() && desc.isBlank()) return null
            return "$packageName|$className|$viewId|$text|$desc"
        }

        fun uniqueNodes(nodes: List<UiNode>): Map<String, UiNode> = nodes
            .asSequence()
            .filter { node -> Rect.intersects(node.bounds, region) }
            .mapNotNull { node -> node.motionKey()?.let { key -> key to node } }
            .groupBy({ pair -> pair.first }, { pair -> pair.second })
            .mapNotNull { (key, matches) ->
                matches.singleOrNull()?.let { node -> key to node }
            }
            .toMap()

        val before = uniqueNodes(beforeNodes)
        val after = uniqueNodes(afterNodes)
        val contentDeltas = before.mapNotNull { (key, oldNode) ->
            val newNode = after[key] ?: return@mapNotNull null
            val oldAxis = if (direction.axis == ScrollAxis.VERTICAL) oldNode.centerY else oldNode.centerX
            val newAxis = if (direction.axis == ScrollAxis.VERTICAL) newNode.centerY else newNode.centerX
            newAxis - oldAxis
        }
        return RootScrollMotionContract.inferScrollDelta(contentDeltas)
    }

    private fun uiTreeSignature(nodes: List<UiNode>, region: Rect? = null): String =
        nodes.asSequence()
            .filter { node -> region == null || Rect.intersects(node.bounds, region) }
            .joinToString(separator = "\u001f") { node ->
            "${node.packageName}|${node.className}|${node.viewId}|${node.text}|" +
                "${node.desc}|${node.bounds.toShortString()}"
        }

    private fun inputCommand(command: String, tool: String): String {
        if (!rootAvailable()) return rootRequired()
        val service = AgentAccessibilityService.current()
        val settleAnchor = service?.currentUiActivitySequence()
        val result = runSuText(command, timeoutSeconds = 8)
        if (result.output == "ROOT_REQUIRED" && result.exitCode == -1) return rootRequired()
        return when (ShellActionOutcomePolicy.classify(result.exitCode)) {
            ShellActionOutcomePolicy.Outcome.SUCCEEDED -> {
                waitForUiSettle(tool, service, settleAnchor)
                JSONObject()
                    .put("ok", true)
                    .put("tool", tool)
                    .toString()
            }
            ShellActionOutcomePolicy.Outcome.TIMED_OUT -> errorJson(
                "ACTION_OUTCOME_UNKNOWN",
                "Root 动作命令超时，动作可能已经执行；请先重新观察，避免重复操作",
            )
            ShellActionOutcomePolicy.Outcome.FAILED ->
                errorJson("COMMAND_FAILED", result.output.ifBlank { "exit=${result.exitCode}" })
        }
    }

    /**
     * 动作后先等一小段让界面开始响应；后续由 GuiInteractionTools.afterAction
     * 轮询节点树直至稳定（有上限），这里不再用长固定等待赌动画时长。
     */
    private fun waitForUiSettle(
        tool: String,
        accessibility: AgentAccessibilityService? = null,
        settleAnchor: Long? = null,
    ) {
        // 有无障碍事件流时按静默期自适应收敛（UiSettleGate），无服务时保留原固定等待兜底。
        if (accessibility != null && settleAnchor != null) {
            accessibility.awaitUiSettle(settleAnchor, tool)
            return
        }
        // 无事件流兜底也缩短：后续 afterAction 还会轮询节点树至稳定，
        // 这里只等界面开始响应，不再用长固定等待赌动画时长。
        val delayMs = when (tool) {
            "tap", "long_press", "press_key" -> 120L
            "swipe" -> 220L
            "input_text" -> 200L
            else -> 120L
        }
        Thread.sleep(delayMs)
    }

    private fun inputCommandPrefix(displayId: Int): String =
        if (CanvasRoutingPolicy.isVirtualDisplay(displayId)) "input -d $displayId" else "input"

    private fun validatePoint(x: Int, y: Int, displayId: Int = Display.DEFAULT_DISPLAY) {
        val (width, height) = screenSize(displayId)
        require(x in 0 until width && y in 0 until height) {
            "坐标超出屏幕范围：($x,$y) not in ${width}x$height"
        }
    }

    /**
     * 定位合同：节点编号 > 文本匹配 > 视觉坐标。节点在树里时软件按 bounds 精确注入，
     * 不依赖模型估算像素；只有节点缺失（自绘界面/游戏/WebView 内部）才回退截图坐标。
     */
    private fun coordinateContractJson(
        coordinateSpace: CoordinateSpace?,
        hasNodes: Boolean,
    ): JSONObject {
        val priority = if (hasNodes) {
            "点击组合五级顺序：1) 深链直达（open_uri 带确定有效的 deep link，少点步）；" +
                "2) 无障碍节点动作 tap_element（index 优先，其次 text）；" +
                "3) 节点 bounds 中心坐标注入（软件自动，含节点动作未派发时的 root 注入）；" +
                "4) root 补读窗口层级与保活（节点读不到时软件自动）；" +
                "5) 截图兜底 tap 视觉坐标（游戏/自绘/WebView 内部才用）。" +
                "clickable/long_clickable 已含可点击祖先，为 true 的节点都可直接 tap_element；" +
                "center 为可见区域中心（screen 像素），center_normalized 为其 0–999 整屏坐标，可与截图位置互校。"
        } else {
            "本次没有可用节点（自绘界面/游戏/WebView 内部常见）：软件已按第4级 root 补读窗口层级" +
                "（见 root_window_supplement，如有）；仍定位不到才用第5级 tap 视觉坐标，" +
                "小字小图标看不清时用 observe_screen 的 zoom_region 放大区域再定位。"
        }
        if (coordinateSpace == null) {
            return JSONObject()
                .put("note", "$priority 坐标工具必须显式填写 coordinate_space：ui_nodes 的 center/bounds 用 screen；本次未附图")
        }
        val zoom = coordinateSpace.zoomRegion
        return JSONObject()
            .put("recommended_coordinate_space", if (zoom != null) "zoom" else "normalized")
            .put(
                "screenshot",
                JSONObject()
                    .put("width", coordinateSpace.screenshotWidth)
                    .put("height", coordinateSpace.screenshotHeight)
            )
            .put(
                "screen",
                JSONObject()
                    .put("width", coordinateSpace.screenWidth)
                    .put("height", coordinateSpace.screenHeight)
            )
            .apply {
                if (zoom != null) {
                    put(
                        "zoom_region",
                        JSONObject()
                            .put("left", zoom.left)
                            .put("top", zoom.top)
                            .put("right", zoom.right)
                            .put("bottom", zoom.bottom),
                    )
                } else {
                    put(
                        "scale_to_screen",
                        JSONObject()
                            .put("x", coordinateSpace.screenWidth.toDouble() / coordinateSpace.screenshotWidth)
                            .put("y", coordinateSpace.screenHeight.toDouble() / coordinateSpace.screenshotHeight)
                    )
                }
            }
            .put(
                "note",
                priority + if (zoom != null) {
                    " 本次附图是 zoom_region 区域放大图：看图定位用 coordinate_space=zoom（0–999 相对放大区域），" +
                        "软件换算为整屏像素注入；normalized 仍相对整屏。"
                } else {
                    " 看截图定位用 normalized（0–999，相对整屏），不受模型侧图片缩放影响；ui_nodes 的 center/bounds 用 screen。"
                },
            )
    }

    private fun List<UiNode>.toJsonArray(screenWidth: Int, screenHeight: Int): JSONArray =
        JSONArray().also { array ->
            forEach { node -> array.put(node.toJson(screenWidth, screenHeight)) }
        }

    private fun UiNode.toJson(screenWidth: Int, screenHeight: Int): JSONObject {
        val visibleCenter = visibleCenter(screenWidth, screenHeight)
        return JSONObject()
            .put("index", index)
            .put("text", text)
            .put("desc", desc)
            .apply { if (label.isNotBlank()) put("label", label) }
            .put("class", className)
            .put("package", packageName)
            .put("view_id", viewId)
            .put("bounds", bounds.toShortString())
            .put("center", JSONObject().put("x", visibleCenter.x).put("y", visibleCenter.y))
            .apply {
                if (screenWidth > 1 && screenHeight > 1) {
                    val normalized = GuiCoordinatePolicy.screenToNormalized(
                        visibleCenter.x, visibleCenter.y, screenWidth, screenHeight,
                    )
                    put(
                        "center_normalized",
                        JSONObject().put("x", normalized.x).put("y", normalized.y),
                    )
                    if (boundsI().exceedsScreen(screenWidth, screenHeight)) {
                        put("partially_offscreen", true)
                    }
                }
            }
            .put("clickable", clickable)
            .put("long_clickable", longClickable)
            .put("scrollable", scrollable)
            .put("focused", focused)
            .put("editable", editable)
            .put("password", password)
            .put("enabled", enabled)
            .apply {
                checked?.let { put("checked", it) }
                if (selected) put("selected", true)
                if (hint.isNotBlank()) put("hint", hint)
            }
    }

    private fun XmlPullParser.attr(name: String): String =
        getAttributeValue(null, name).orEmpty()

    private fun String.toRectOrNull(): Rect? {
        val match = Regex("""\[(\-?\d+),(\-?\d+)]\[(\-?\d+),(\-?\d+)]""").find(this) ?: return null
        return Rect(
            match.groupValues[1].toIntOrNull() ?: return null,
            match.groupValues[2].toIntOrNull() ?: return null,
            match.groupValues[3].toIntOrNull() ?: return null,
            match.groupValues[4].toIntOrNull() ?: return null,
        )
    }

    private fun runSuText(command: String, timeoutSeconds: Long): ShellTextResult {
        if (!rootAvailable()) return ShellTextResult(-1, "ROOT_REQUIRED")
        val result = runRootProcess(command, timeoutSeconds)
        val output = listOf(result.output.decodeToString(), result.stderr.decodeToString())
            .filter(String::isNotBlank).joinToString("\n").trim()
        return ShellTextResult(result.exitCode, output)
    }

    private fun runSuBytes(command: String, timeoutSeconds: Long): ShellBytesResult {
        if (!rootAvailable()) return ShellBytesResult(-1, ByteArray(0), "ROOT_REQUIRED")
        val result = runRootProcess(command, timeoutSeconds)
        return ShellBytesResult(result.exitCode, result.output, result.stderr.decodeToString())
    }

    private fun runRootProcess(command: String, timeoutSeconds: Long): ProcessBytesResult {
        val envelope = RootCommandEnvelope(command)
        val result = runProcess(timeoutSeconds, envelope.script)
        val rootOutput = envelope.inspect(result.stderr.decodeToString())
        val completed = result.exitCode >= 0 && result.stderrComplete && !processSupervisor.isClosing
        if (rootOutput.denied(completed)) {
            RootAccess.markDenied()
            logger.warn("Agent root access outcome=denied code=ROOT_REQUIRED")
            return ProcessBytesResult(-1, ByteArray(0), "ROOT_REQUIRED".toByteArray())
        }
        return result.copy(stderr = rootOutput.stderr.toByteArray())
    }

    private fun runProcess(
        timeoutSeconds: Long,
        command: String,
    ): ProcessBytesResult {
        val process = processSupervisor.startShellProcess("root", command, mergeStderr = false)
            ?: return ProcessBytesResult(-1, ByteArray(0), "GUI_PROCESS_UNAVAILABLE".toByteArray())

        val output = ByteArrayOutputCollector()
        val stderr = ByteArrayOutputCollector()
        val outputThread = thread(name = "agent-root-stdout") {
            process.inputStream.use { input -> output.readFrom(input) }
        }
        val stderrThread = thread(name = "agent-root-stderr") {
            process.errorStream.use { input -> stderr.readFrom(input) }
        }

        try {
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                finishProcess(process)
                outputThread.join(500)
                stderrThread.join(500)
                return ProcessBytesResult(
                    ShellActionOutcomePolicy.PROCESS_TIMEOUT_EXIT_CODE,
                    output.bytes(),
                    "命令执行超时".toByteArray(),
                )
            }
            outputThread.join(500)
            stderrThread.join(500)
            return ProcessBytesResult(process.exitValue(), output.bytes(), stderr.bytes(), stderr.completed)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        } finally {
            finishProcess(process)
        }
    }

    private fun finishProcess(process: Process) {
        // 取消线程与执行线程可能同时回收；清理期间暂存中断，避免特权终止命令立即中断。
        val interrupted = Thread.interrupted()
        try {
            synchronized(process) {
                if (process.isAlive) processSupervisor.terminateAndReap(process)
                else processSupervisor.reapProcess(process)
                processSupervisor.unregisterProcess(process)
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun errorJson(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message.take(240))
            .toString()

    private fun accessibilityUnavailable(): String = errorJson(
        "ACCESSIBILITY_UNAVAILABLE",
        "Next 无障碍服务未连接；请开启服务后重新观察屏幕",
    )

    private fun rootRequired(): String = errorJson("ROOT_REQUIRED", "此操作需要设备 Root 权限")

    private fun invalidPressKeyButton(): String =
        errorJson("INVALID_ARGUMENT", "button 仅支持 ${PRESS_KEY_BUTTONS.joinToString("/")}")

    private fun scrollErrorJson(
        tool: String,
        direction: ScrollDirection?,
        code: String,
        message: String,
    ): String = JSONObject()
        .put("ok", false)
        .put("tool", tool)
        .put("direction", direction?.name?.lowercase() ?: JSONObject.NULL)
        .put("moved", false)
        .put("at_boundary", JSONObject.NULL)
        .put("code", code)
        .put("message", message.take(240))
        .toString()

    private fun nodeActionJson(
        tool: String,
        result: AgentAccessibilityService.NodeActionResult,
    ): String {
        val json = JSONObject()
            .put("ok", result.ok)
            .put("tool", tool)
            .put("executor", "accessibility")
        if (result.method.isNotBlank()) json.put("method", result.method)
        if (result.clipboardWritten) json.put("clipboard_written", true)
        result.verified?.let { verified -> json.put("verified", verified) }
        if (!result.ok) {
            json
                .put("code", result.code)
                .put("message", result.message.take(240))
        }
        return json.toString()
    }

    private fun scrollActionJson(
        tool: String,
        result: AgentAccessibilityService.ScrollActionResult,
    ): String {
        val json = JSONObject()
            .put("ok", result.ok)
            .put("tool", tool)
            .put("direction", result.direction.name.lowercase())
            .put("moved", result.moved)
            .put("at_boundary", result.atBoundary ?: JSONObject.NULL)
            .put("executor", "accessibility")
            .put("method", result.method)
            .put("verified_by", result.verifiedBy)
            .put("elapsed_ms", result.elapsedMs)
        result.deltaX?.let { json.put("delta_x", it) }
        result.deltaY?.let { json.put("delta_y", it) }
        result.targetIndex?.let { json.put("target_index", it) }
        if (!result.ok) {
            json
                .put("code", result.code)
                .put("message", result.message.take(240))
        }
        return json.toString()
    }

    private fun String.rewriteTool(tool: String): String =
        runCatching { JSONObject(this).put("tool", tool).toString() }.getOrDefault(this)

    private fun okJson(tool: String, executor: String): String =
        JSONObject()
            .put("ok", true)
            .put("tool", tool)
            .put("executor", executor)
            .toString()

    private fun matches(value: String, needle: String, matchMode: String): Boolean =
        when (matchMode.lowercase()) {
            "exact" -> value == needle
            "prefix" -> value.startsWith(needle)
            "regex" -> runCatching { Regex(needle).containsMatchIn(value) }.getOrDefault(false)
            else -> value.contains(needle, ignoreCase = true)
        }

    private fun AgentAccessibilityService.UiNode.toUiNode(): UiNode =
        UiNode(
            index = index,
            text = text,
            desc = desc,
            className = className,
            packageName = packageName,
            viewId = viewId,
            bounds = bounds,
            clickable = clickable,
            longClickable = longClickable,
            scrollable = scrollable,
            focused = focused,
            editable = editable,
            password = password,
            enabled = enabled,
            checked = checked,
            selected = selected,
            hint = hint,
        )

    private data class ShellTextResult(val exitCode: Int, val output: String)
    private data class ShellBytesResult(val exitCode: Int, val output: ByteArray, val stderr: String)
    private data class ProcessBytesResult(
        val exitCode: Int,
        val output: ByteArray,
        val stderr: ByteArray,
        val stderrComplete: Boolean = false,
    )
    private data class ResolvedUiAutomatorNode(
        val node: UiNode,
        val currentNodes: List<UiNode>,
    )

    private data class ScreenCapture(
        val image: AgentModelClient.ModelImage?,
        val source: String,
        val complete: Boolean,
        val partial: Boolean,
        val expectedWindows: Int,
        val capturedWindows: Int,
        val missingWindowIds: List<Int> = emptyList(),
        val failureCodes: Map<Int, Int> = emptyMap(),
        val timedOut: Boolean = false,
        val criticalWindowMissing: Boolean = false,
        val requested: Boolean = true,
        val code: String? = null,
        /** 节点树足够丰富而抑制附图（非失败）：模型可用 force_screenshot=true 重试。 */
        val suppressedByUiTree: Boolean = false,
        /** 附图复用了未变化帧的已编码缓存，省重复 JPEG+base64。 */
        val frameCached: Boolean = false,
    ) {
        fun toJson(): JSONObject {
            val failures = JSONArray()
            failureCodes.forEach { (windowId, errorCode) ->
                failures.put(
                    JSONObject()
                        .put("window_id", windowId)
                        .put("error_code", errorCode),
                )
            }
            return JSONObject()
                .put("requested", requested)
                .put("source", source)
                .put(
                    "quality",
                    ScreenshotOutcomePolicy.classify(
                        requested = requested,
                        hasImage = image != null,
                        complete = complete,
                        suppressed = suppressedByUiTree,
                    ).wireName,
                )
                .put("complete", complete)
                .put("partial", partial)
                .put("expected_windows", expectedWindows)
                .put("captured_windows", capturedWindows)
                .put("missing_window_ids", JSONArray(missingWindowIds))
                .put("failures", failures)
                .put("timed_out", timedOut)
                .put("critical_window_missing", criticalWindowMissing)
                .also { result ->
                    code?.let { result.put("code", it) }
                    if (suppressedByUiTree) {
                        result.put("suppressed", true)
                        result.put("suppressed_reason", "ui_tree_sufficient")
                        result.put(
                            "note",
                            "节点树已足够丰富，本次未附截图以提速；先用 ui_nodes 操作，" +
                                "确需看视觉内容（颜色/图片/布局）时传 force_screenshot=true 重新观察",
                        )
                    }
                    if (frameCached) result.put("frame_cached", true)
                }
        }

        companion object {
            fun notRequested(): ScreenCapture = ScreenCapture(
                image = null,
                source = "none",
                complete = false,
                partial = false,
                expectedWindows = 0,
                capturedWindows = 0,
                requested = false,
            )

            fun suppressedByUiTree(): ScreenCapture = ScreenCapture(
                image = null,
                source = "ui_tree",
                complete = false,
                partial = false,
                expectedWindows = 0,
                capturedWindows = 0,
                requested = true,
                suppressedByUiTree = true,
            )

            fun failed(source: String, code: String? = null): ScreenCapture = ScreenCapture(
                image = null,
                source = source,
                complete = false,
                partial = false,
                expectedWindows = 0,
                capturedWindows = 0,
                code = code,
            )
        }
    }

    private class ByteArrayOutputCollector {
        private val output = java.io.ByteArrayOutputStream()
        @Volatile var completed: Boolean = false
            private set

        fun readFrom(input: java.io.InputStream) {
            runCatching {
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) {
                        completed = true
                        break
                    }
                    output.write(buffer, 0, read)
                }
            }.onFailure { throwable ->
                if (throwable !is IOException) throw throwable
            }
        }

        fun bytes(): ByteArray = output.toByteArray()
    }

    companion object {
        /** zoom 放大图目标长边：兼顾小字可辨与图片 token 成本。 */
        private const val ZOOM_TARGET_LONG_EDGE_PX = 1_400
        private const val ZOOM_MAX_LONG_EDGE_PX = 1_920
        private const val ZOOM_MIN_QUALITY = 88

        /** 帧缓存 TTL：只覆盖重复观察/紧接着的再观察，画面变化由签名+采样哈希拦截。 */
        private const val FRAME_CACHE_TTL_MS = 15_000L
        private const val MAX_INPUT_TEXT_CHARS = 1_000
        private const val MAX_REPLACE_TEXT_CHARS = 4_000
        private const val MAX_CLIPBOARD_TEXT_CHARS = 20_000
        private val ROOT_OBSERVATION_IDS = AtomicLong(0)
        private val PRESS_KEY_BUTTONS = setOf("BACK", "HOME", "ENTER", "RECENTS", "PASTE", "NOTIFICATIONS", "QUICK_SETTINGS", "DEL", "BACKSPACE", "DPAD_DOWN")
    }
}
