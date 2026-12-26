package io.github.mangi.eta.agent.tool.device

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.device.ClickLadderPolicy
import io.github.mangi.eta.agent.device.GuiCoordinatePolicy
import io.github.mangi.eta.agent.device.RootShellDeviceController
import io.github.mangi.eta.agent.device.ScrollAmount
import io.github.mangi.eta.agent.device.ScrollDirection
import io.github.mangi.eta.agent.model.AgentScreenObservationContract
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.overlay.AgentHapticFeedback
import io.github.mangi.eta.agent.overlay.AgentOverlayClearance
import io.github.mangi.eta.agent.overlay.ui.GestureIndicator
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.tool.AgentAfterActionSummary
import io.github.mangi.eta.agent.tool.ObservationReferencePolicy
import io.github.mangi.eta.agent.tool.requiredText
import io.github.mangi.eta.agent.virtualdisplay.CanvasRoutingPolicy
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTakeoverPolicy
import io.github.mangi.eta.core.AgentLogger
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

internal class InvalidToolArgumentException(message: String) : IllegalArgumentException(message)

internal class ActiveDisplayUnavailableException : IllegalStateException(
    "当前虚拟屏已关闭，旧观察已失效；请重新启动目标应用后再观察和操作",
)

/**
 * 负责屏幕观察状态维护、坐标空间换算、GUI 触控/输入/剪贴板/等待动作以及动作后轻量 UI 树回读。
 */
internal class GuiInteractionTools(
    private val context: Context,
    private val logger: AgentLogger,
    private val deviceController: RootShellDeviceController,
    private val screenObservationProvider: (
        (AgentScreenObservationContract.Options) -> RootShellDeviceController.Observation
    )?,
    private val requireContext: () -> Context,
    private val activeDisplayId: () -> Int,
    private val setActiveDisplayId: (Int) -> Unit,
    private val isClosed: () -> Boolean,
    private val checkCancellation: () -> Unit,
    private val forceVirtualDisplayLaunch: () -> Boolean = { true },
    /** 透视原生节点补读（1.7.6）：无障碍节点稀疏时自动调用，参数为包名与 display。 */
    private val nativeInspectProvider: ((String, Int) -> JSONObject?)? = null,
) {

    private val publishedObservation = AtomicReference(PublishedObservation())

    /** 本次变更动作是否由自愈路由接管到虚拟屏，写入结果 JSON 后清除。 */
    private val routedToVirtualDisplay = AtomicBoolean(false)

    fun clearObservation() {
        publishedObservation.set(PublishedObservation())
    }

    fun matchesGeneration(generation: Long): Boolean =
        publishedObservation.get().generation == generation

    fun observeScreen(args: JSONObject, generation: Long?): AgentModelClient.ToolResult {
        clearObservation()
        val startedAt = SystemClock.elapsedRealtime()
        val options = AgentScreenObservationContract.resolve(args)
        val displayId = currentActiveDisplayId()
        val observation = screenObservationProvider?.invoke(options)
            ?: deviceController.observe(
                includeScreenshot = options.includeScreenshot,
                includeUiTree = options.includeUiTree,
                maxNodes = options.maxNodes,
                displayId = displayId,
                zoomRegion = options.zoomRegion,
                screenshotMaxLongEdge = options.screenshotMaxLongEdge,
                screenshotQuality = options.screenshotQuality,
                forceScreenshot = options.forceScreenshot,
            )
        // 节点优先真接入（1.7.6）：无障碍节点稀疏（<8 或带标签/可操作<3）时，
        // 自动用应用透视原生层级补节点进默认观察链，不再等模型单独调 app_inspect；
        // 补到的原生节点可直接 tap_element（坐标注入同一 display），
        // 且节点够用时抑制非强制截图。此前透视与观察是两条独立链，
        // 无障碍为空的应用观察必带截图，这是「节点优先没修好」的根因。
        val merged = mergeNativeInspectNodes(observation, options, displayId)
        val contentJson = runCatching { JSONObject(merged.content) }.getOrNull()
        publishObservation(
            PublishedObservation(
                elements = merged.elementObservation,
                coordinateSpace = merged.coordinateSpace,
                generation = generation.takeIf { contentJson?.optBoolean("ok") == true },
                screenWidth = contentJson?.optJSONObject("screen")?.optInt("width") ?: 0,
                screenHeight = contentJson?.optJSONObject("screen")?.optInt("height") ?: 0,
                displayId = displayId,
            ),
        )
        logger.debug {
            "Agent local tool action=observe_screen outcome=completed " +
                "display=$displayId observation=${merged.elementObservation?.id} " +
                "nodes=${merged.elementObservation?.nodes?.size ?: 0} " +
                "image=${merged.image?.bytes ?: 0} elapsed_ms=${SystemClock.elapsedRealtime() - startedAt} " +
                "coordinate=${merged.coordinateSpace?.summary()}"
        }
        return AgentModelClient.ToolResult(
            content = merged.content,
            images = listOfNotNull(merged.image),
        )
    }

    private fun mergeNativeInspectNodes(
        observation: RootShellDeviceController.Observation,
        options: AgentScreenObservationContract.Options,
        displayId: Int,
    ): RootShellDeviceController.Observation {
        val provider = nativeInspectProvider ?: return observation
        if (!options.includeUiTree) return observation
        val existing = observation.elementObservation
        val existingNodes = existing?.nodes.orEmpty()
        fun labeled(nodes: List<RootShellDeviceController.UiNode>) = nodes.count {
            it.label.isNotBlank() || it.clickable || it.longClickable || it.scrollable || it.editable
        }
        if (existingNodes.size >= AgentScreenObservationContract.SUPPRESS_MIN_NODES &&
            labeled(existingNodes) >= AgentScreenObservationContract.SUPPRESS_MIN_LABELED_OR_ACTIONABLE
        ) {
            return observation
        }
        val content = runCatching { JSONObject(observation.content) }.getOrNull()
            ?: return observation
        if (!content.optBoolean("ok")) return observation
        // 通用包名解析（1.7.6）：无障碍包名→root 窗口补充 focused_package→
        // 同 display 窗口包名→仍空则传空包名由透视通用定位 resumed 应用，
        // 不预设任何应用、不因无障碍为空就放弃补读。
        val pkg = existing?.packageName?.takeIf { it.isNotBlank() }
            ?: content.optJSONObject("accessibility")?.optString("package")
                ?.takeIf { it.isNotBlank() }
            ?: content.optJSONObject("root_supplement")?.optString("focused_package")
                ?.takeIf { it.isNotBlank() }
            ?: run {
                val windows = content.optJSONObject("root_supplement")
                    ?.optJSONArray("windows")
                var found = ""
                if (windows != null) {
                    for (i in 0 until windows.length()) {
                        val w = windows.optJSONObject(i) ?: continue
                        if (w.optInt("display_id", -1) == displayId) {
                            found = w.optString("package")
                            if (found.isNotBlank()) break
                        }
                    }
                }
                found
            }
        if (pkg == context.packageName) return observation
        val inspect = runCatching { provider(pkg, displayId) }.getOrNull()
            ?: return observation
        if (!inspect.optBoolean("ok")) {
            content.put(
                "native_inspect_note",
                "透视补读未成功：" + inspect.optString("message", inspect.optString("code")),
            )
            return observation.copy(content = content.toString())
        }
        val rawNodes = inspect.optJSONArray("nodes") ?: return observation
        val screenW = content.optJSONObject("screen")?.optInt("width") ?: 0
        val screenH = content.optJSONObject("screen")?.optInt("height") ?: 0
        val nativeNodes = ArrayList<RootShellDeviceController.UiNode>()
        for (i in 0 until rawNodes.length()) {
            val n = rawNodes.optJSONObject(i) ?: continue
            if (!n.optBoolean("visible", true)) continue
            val b = n.optJSONArray("bounds") ?: continue
            if (b.length() < 4) continue
            val bounds = android.graphics.Rect(b.optInt(0), b.optInt(1), b.optInt(2), b.optInt(3))
            if (bounds.width() <= 0 || bounds.height() <= 0) continue
            nativeNodes += RootShellDeviceController.UiNode(
                index = nativeNodes.size,
                text = n.optString("text").takeIf { it != "null" }.orEmpty(),
                desc = n.optString("desc").takeIf { it != "null" }.orEmpty(),
                className = n.optString("class_name"),
                packageName = inspect.optString("package_name", pkg),
                viewId = n.optString("view_id"),
                bounds = bounds,
                clickable = n.optBoolean("clickable"),
                longClickable = false,
                scrollable = n.optBoolean("scrollable"),
                focused = n.optBoolean("focused"),
                editable = n.optBoolean("editable"),
                password = n.optBoolean("password"),
                enabled = n.optBoolean("enabled", true),
                checked = if (n.has("checked") && !n.isNull("checked")) {
                    n.optBoolean("checked")
                } else {
                    null
                },
                selected = n.optBoolean("selected"),
                hint = n.optString("hint").takeIf { it != "null" }.orEmpty(),
            )
            if (nativeNodes.size >= 200) break
        }
        if (nativeNodes.isEmpty() || labeled(nativeNodes) <= labeled(existingNodes)) {
            content.put("native_node_count", inspect.optInt("native_node_count"))
            content.put(
                "native_inspect_note",
                "已自动透视补读，原生节点未比无障碍更丰富，保留无障碍节点",
            )
            return observation.copy(content = content.toString())
        }
        val element = RootShellDeviceController.ElementObservation(
            id = "n" + SystemClock.elapsedRealtime().toString(36),
            source = RootShellDeviceController.ElementSource.NATIVE_INSPECT,
            packageName = pkg,
            windowId = inspect.optInt("window_id").takeIf { it != 0 },
            nodes = nativeNodes,
            maxNodes = nativeNodes.size,
            truncated = inspect.optBoolean("truncated"),
            screenWidth = screenW,
            screenHeight = screenH,
            displayId = displayId,
        )
        val suppressImage = observation.image != null && !options.forceScreenshot &&
            options.zoomRegion == null &&
            nativeNodes.size >= AgentScreenObservationContract.SUPPRESS_MIN_NODES &&
            labeled(nativeNodes) >=
            AgentScreenObservationContract.SUPPRESS_MIN_LABELED_OR_ACTIONABLE
        content.put("observation_id", element.id)
        content.put("observation_source", element.source.wireName)
        content.put("native_node_count", inspect.optInt("native_node_count", nativeNodes.size))
        content.put("ui_tree_status", "native_inspect")
        content.put(
            "ui_tree_note",
            "无障碍节点稀疏，已自动透视原生层级补节点（共透视 " +
                inspect.optInt("native_node_count", nativeNodes.size) +
                " 个原生节点）；tap_element 按节点坐标注入同一虚拟屏",
        )
        content.put(
            "ui_nodes",
            org.json.JSONArray().also { array ->
                nativeNodes.forEach { node ->
                    val center = node.visibleCenter(screenW, screenH)
                    array.put(
                        JSONObject()
                            .put("index", node.index)
                            .put("text", node.text)
                            .put("desc", node.desc)
                            .apply { if (node.label.isNotBlank()) put("label", node.label) }
                            .put("class", node.className)
                            .put("package", node.packageName)
                            .put("view_id", node.viewId)
                            .put("bounds", node.bounds.toShortString())
                            .put(
                                "center",
                                JSONObject().put("x", center.x).put("y", center.y),
                            )
                            .put("clickable", node.clickable)
                            .put("scrollable", node.scrollable)
                            .put("editable", node.editable)
                            .put("enabled", node.enabled)
                            .put("selected", node.selected),
                    )
                }
            },
        )
        if (suppressImage) {
            content.put(
                "screenshot",
                JSONObject()
                    .put("attached", false)
                    .put("suppressed", true)
                    .put("reason", "native_nodes_sufficient")
                    .put(
                        "note",
                        "透视原生节点已足够，未附截图；确需视觉内容传 force_screenshot=true",
                    ),
            )
        }
        return observation.copy(
            content = content.toString(),
            image = if (suppressImage) null else observation.image,
            elementObservation = element,
            coordinateSpace = if (suppressImage) null else observation.coordinateSpace,
        )
    }

    /**
     * 成功的 GUI 动作附带轻量观察：只读 UI 树、不截图。
     * 模型据此确认动作生效并直接用新的 observation_id 继续操作，不必再单独 observe_screen；
     * 失败或结果未知的动作不附带，保持"先重新观察"的既有约束。
     * 观察轮询到节点树稳定（连续两次签名相同）或超时为止，避免动画/页面切换中途
     * 把中间态节点交给模型导致下一步点错；轮播/时钟等永不稳定的界面由上限兜底。
     */
    fun afterAction(
        raw: String,
        observeEvenIfFailed: Boolean = false,
    ): AgentModelClient.ToolResult {
        checkCancellation()
        val result = runCatching { JSONObject(raw) }.getOrNull()
        // gui_batch 部分执行后失败也附新观察：界面已变，旧快照比新观察更危险。
        if (result == null || (!result.optBoolean("ok") && !observeEvenIfFailed)) {
            return AgentModelClient.ToolResult(raw)
        }
        val before = publishedObservation.get().elements
        val after = runCatching {
            val displayId = currentActiveDisplayId()
            // 动作后观察同样节点优先：无障碍稀疏时透视补节点（1.7.6）。
            mergeNativeInspectNodes(observeUntilStable(displayId), AFTER_ACTION_OPTIONS, displayId)
        }.getOrElse { throwable ->
            clearObservation()
            checkCancellation()
            if (throwable is AgentRunCancelledException) throw throwable
            logger.debug { "Agent local tool after-action observation failed: type=${throwable.javaClass.simpleName}" }
            RootShellDeviceController.Observation(
                content = JSONObject()
                    .put("ok", false)
                    .put("ui_tree_status", "query_failed")
                    .put("code", if (throwable is ActiveDisplayUnavailableException) "DISPLAY_UNAVAILABLE" else "OBSERVATION_FAILED")
                    .put("ui_tree_note", "动作已执行，但后续观察失败；旧节点与坐标已失效，请先重新观察，不要重复动作")
                    .toString(),
                image = null,
                coordinateSpace = null,
                elementObservation = null,
            )
        }
        // 新快照取代动作前的快照：旧 index 在界面变化后本就不可靠，继续保留只会让模型误用。
        val afterContent = runCatching { JSONObject(after.content) }.getOrNull()
        publishObservation(
            if (after.elementObservation == null) {
                PublishedObservation()
            } else {
                publishedObservation.get().copy(
                    elements = after.elementObservation,
                    coordinateSpace = after.coordinateSpace,
                    screenWidth = afterContent?.optJSONObject("screen")?.optInt("width")
                        ?.takeIf { it > 0 } ?: publishedObservation.get().screenWidth,
                    screenHeight = afterContent?.optJSONObject("screen")?.optInt("height")
                        ?.takeIf { it > 0 } ?: publishedObservation.get().screenHeight,
                    displayId = currentActiveDisplayId(),
                )
            },
        )
        result.put("after", AgentAfterActionSummary.build(before, after))
        return AgentModelClient.ToolResult(result.toString())
    }

    private fun observeUntilStable(displayId: Int): RootShellDeviceController.Observation {
        fun observeOnce(): RootShellDeviceController.Observation =
            screenObservationProvider?.invoke(AFTER_ACTION_OPTIONS)
                ?: deviceController.observe(
                    includeScreenshot = false,
                    includeUiTree = true,
                    maxNodes = AFTER_ACTION_OPTIONS.maxNodes,
                    displayId = displayId,
                )
        var latest = observeOnce()
        if (latest.elementObservation == null) return latest
        val deadline = SystemClock.elapsedRealtime() + AFTER_ACTION_STABLE_BUDGET_MS
        var previousSignature = treeSignature(latest)
        while (SystemClock.elapsedRealtime() < deadline) {
            checkCancellation()
            try {
                Thread.sleep(AFTER_ACTION_POLL_INTERVAL_MS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            }
            checkCancellation()
            val next = observeOnce()
            if (next.elementObservation == null) return next
            val signature = treeSignature(next)
            latest = next
            if (signature == previousSignature) break
            previousSignature = signature
        }
        return latest
    }

    private fun treeSignature(observation: RootShellDeviceController.Observation): String {
        val elements = observation.elementObservation ?: return ""
        return elements.packageName + "|" + elements.nodes.joinToString(separator = "\u001f") { node ->
            "${node.className}|${node.viewId}|${node.text}|${node.desc}|${node.bounds.toShortString()}"
        }
    }

    fun tap(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val requested = convertPoint(
            x = args.getInt("x"),
            y = args.getInt("y"),
            coordinateSpace = args.optString("coordinate_space"),
            displayId = displayId,
        )
        val snapped = snapPoint(requested, args, longPress = false)
        val point = snapped?.let { ScreenPoint(it.point.x, it.point.y) } ?: requested
        val result = clearOverlay(displayId, point) {
            if (!CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
                AgentHapticFeedback.perform(context, AgentHapticFeedback.Type.TAP)
            }
            showTap(point.x, point.y, displayId)
            deviceController.tap(point.x, point.y, displayId)
        }
        return annotatePointResult(result, displayId, requested, point, snapped)
    }

    fun tapArea(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val x1 = args.getInt("x1")
        val y1 = args.getInt("y1")
        val x2 = args.getInt("x2")
        val y2 = args.getInt("y2")
        val coordinateSpace = args.optString("coordinate_space")
        val first = convertPoint(x1, y1, coordinateSpace, displayId)
        val second = convertPoint(x2, y2, coordinateSpace, displayId)
        val requested = ScreenPoint(
            x = ((first.x.toLong() + second.x.toLong()) / 2L).toInt(),
            y = ((first.y.toLong() + second.y.toLong()) / 2L).toInt(),
        )
        val snapped = snapPoint(requested, args, longPress = false)
        val point = snapped?.let { ScreenPoint(it.point.x, it.point.y) } ?: requested
        val result = clearOverlay(displayId, point) {
            if (!CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
                AgentHapticFeedback.perform(context, AgentHapticFeedback.Type.TAP)
            }
            showTap(point.x, point.y, displayId)
            deviceController.tap(point.x, point.y, displayId)
        }
        return annotatePointResult(result, displayId, requested, point, snapped)
    }

    fun tapElement(args: JSONObject): String =
        elementAction(args, longPress = false)

    fun longPressElement(args: JSONObject): String =
        elementAction(args, longPress = true)

    /**
     * 节点点击/长按（点击组合第2级，失败自动降级不报可自愈的红色失败）：
     * 文本未找到时先扩大节点上限自动重观察再找一次（树截断常见）；
     * 窗口已变化（STALE_*）/动作未派发时自动重新观察，按旧节点
     * 文本/描述/viewId 唯一重匹配后重试一次（重试内部仍走第2级节点动作，
     * 未派发时控制器再降第3级 root 坐标注入）；
     * 重匹配不到（目标消失/歧义/已切到其他应用）才如实返回，并附新观察 id
     * 与下一级（第5级截图兜底）提示。结果未知绝不重放。
     */
    private fun elementAction(args: JSONObject, longPress: Boolean): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val observation = requireElementObservation(args) ?: return observationError(args)
        val durationMs = args.optInt("duration_ms", 800)
        fun execute(
            obs: RootShellDeviceController.ElementObservation,
            node: RootShellDeviceController.UiNode,
        ): Pair<String, RootShellDeviceController.ScreenPoint> {
            val center = node.visibleCenter(obs.screenWidth, obs.screenHeight)
            val result = clearOverlay(displayId, ScreenPoint(center.x, center.y)) {
                if (longPress) {
                    deviceController.longPressElement(obs, node.index, durationMs)
                } else {
                    deviceController.tapElement(obs, node.index)
                }
            }
            if (result.isOkJson()) {
                if (!CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
                    AgentHapticFeedback.perform(
                        context,
                        if (longPress) {
                            AgentHapticFeedback.Type.LONG_PRESS
                        } else {
                            AgentHapticFeedback.Type.TAP
                        },
                    )
                }
                if (longPress) {
                    showLongPress(center.x, center.y, durationMs, displayId)
                } else {
                    showTap(center.x, center.y, displayId)
                }
            }
            return result to center
        }
        val target = when (val resolved = resolveElementTarget(args, observation, longPress)) {
            is ElementTarget.Resolved -> resolved
            is ElementTarget.Failed -> {
                // 文本不在快照里多半是节点树截断：扩大到上限自动重观察再找，
                // 找到直接执行，不把 TEXT_NOT_FOUND 红色失败抛给任务线。
                if (resolved.errorJson.resultCode() != "TEXT_NOT_FOUND") {
                    return resolved.errorJson
                }
                val fresh = reobserveForSelfHeal(displayId, EXPANDED_OBSERVE_OPTIONS)
                    ?: return resolved.errorJson
                if (observation.packageName.isNotBlank() &&
                    fresh.packageName != observation.packageName
                ) {
                    return resolved.errorJson
                }
                when (val retry = resolveElementTarget(args, fresh, longPress)) {
                    is ElementTarget.Resolved -> {
                        val (retryResult, retryCenter) = execute(fresh, retry.node)
                        return annotateElementResult(
                            retryResult, displayId, retry.node, retryCenter,
                            ElementTarget.Resolved(retry.node, matchedBy = "self_heal_expanded_observe"),
                            selfHealedFromCode = "TEXT_NOT_FOUND",
                        )
                    }
                    is ElementTarget.Failed -> return runCatching {
                        JSONObject(retry.errorJson)
                            .put("auto_observed", true)
                            .put("self_healed", false)
                            .put("observation_id", fresh.id)
                            .put(
                                "next_click_level",
                                ClickLadderPolicy.Level.SCREENSHOT_FALLBACK.rank,
                            )
                            .apply {
                                if (optString("code") == "TEXT_NOT_FOUND") {
                                    put(
                                        "message",
                                        "已自动扩大节点上限重新观察，仍未找到目标文本，未执行；" +
                                            "目标可能在自绘界面/WebView 内部，请带截图观察后用 tap 视觉坐标（第5级截图兜底）",
                                    )
                                }
                                annotateRouted(this)
                                put("self_healed", false)
                            }
                            .toString()
                    }.getOrDefault(retry.errorJson)
                }
            }
        }
        val (result, center) = execute(observation, target.node)
        val code = result.resultCode()
        if (result.isOkJson() || !ClickLadderPolicy.mayAutoDegrade(code)) {
            return annotateElementResult(result, displayId, target.node, center, target)
        }
        // 自愈：重新观察并按身份重匹配，只重试一次，绝不盲点旧编号。
        val fresh = reobserveForSelfHeal(displayId)
            ?: return staleHealFailed(code, target.node, null, "自动重新观察失败")
        if (observation.packageName.isNotBlank() &&
            fresh.packageName != observation.packageName
        ) {
            return staleHealFailed(
                code, target.node, fresh,
                "窗口已切换到其他应用（${fresh.packageName}），未重试",
            )
        }
        val rematched = ToolSelfHealPolicy.rematchNode(
            old = target.node.identity(),
            candidates = fresh.nodes.map { it.identity() },
            longPress = longPress,
        )?.let { identity -> fresh.nodes.firstOrNull { it.index == identity.index } }
            ?: return staleHealFailed(
                code, target.node, fresh,
                "重新观察后未唯一匹配到目标元素「${target.node.label}」，未执行",
            )
        if (rematched.bounds.isEmpty) {
            return staleHealFailed(
                code, target.node, fresh,
                "目标元素「${target.node.label}」仍无可点击区域，未执行；请带截图走第5级视觉坐标",
            )
        }
        val retryTarget = ElementTarget.Resolved(
            node = rematched,
            matchedBy = "self_heal_rematch",
        )
        val (retryResult, retryCenter) = execute(fresh, rematched)
        return annotateElementResult(
            retryResult, displayId, rematched, retryCenter, retryTarget,
            selfHealedFromCode = code,
            rematchedFromIndex = target.node.index,
        )
    }

    /** 自动降级仍失败的如实返回：带新观察 id 与下一级提示，模型可按新快照重选。 */
    private fun staleHealFailed(
        code: String,
        oldNode: RootShellDeviceController.UiNode,
        fresh: RootShellDeviceController.ElementObservation?,
        reason: String,
    ): String = JSONObject()
        .put("ok", false)
        .put("code", code)
        .put("message", "已自动重新观察并尝试降级重试；$reason。" +
            "请按新的 observation_id 重新选择元素，或带截图走第5级视觉坐标")
        .put("auto_observed", true)
        .put("next_click_level", ClickLadderPolicy.Level.SCREENSHOT_FALLBACK.rank)
        .put("self_healed", false)
        .put("target_label", oldNode.label)
        .apply {
            fresh?.let { put("observation_id", it.id) }
            annotateRouted(this)
            // 路由可能已自愈，但本次动作未执行成功，不标 self_healed。
            put("self_healed", false)
        }
        .toString()

    /**
     * 自愈用轻量重观察：只读 UI 树并发布为当前快照（保留操作权 generation），
     * 使重试与后续动作都使用新 observation_id。观察失败返回 null。
     */
    private fun reobserveForSelfHeal(
        displayId: Int,
        options: AgentScreenObservationContract.Options = AFTER_ACTION_OPTIONS,
    ): RootShellDeviceController.ElementObservation? {
        checkCancellation()
        val observation = runCatching {
            screenObservationProvider?.invoke(options)
                ?: deviceController.observe(
                    includeScreenshot = false,
                    includeUiTree = true,
                    maxNodes = options.maxNodes,
                    displayId = displayId,
                )
        }.getOrElse { throwable ->
            checkCancellation()
            if (throwable is AgentRunCancelledException) throw throwable
            logger.debug {
                "Agent local tool self-heal re-observe failed: " +
                    "type=${throwable.javaClass.simpleName}"
            }
            return null
        }
        val elements = observation.elementObservation ?: return null
        val contentJson = runCatching { JSONObject(observation.content) }.getOrNull()
        publishObservation(
            publishedObservation.get().copy(
                elements = elements,
                coordinateSpace = observation.coordinateSpace,
                screenWidth = contentJson?.optJSONObject("screen")?.optInt("width")
                    ?.takeIf { it > 0 } ?: elements.screenWidth,
                screenHeight = contentJson?.optJSONObject("screen")?.optInt("height")
                    ?.takeIf { it > 0 } ?: elements.screenHeight,
                displayId = displayId,
            ),
        )
        return elements
    }

    private fun RootShellDeviceController.UiNode.identity() =
        ToolSelfHealPolicy.NodeIdentity(
            index = index,
            text = text,
            desc = desc,
            hint = hint,
            viewId = viewId,
            className = className,
            bounds = boundsI(),
            clickable = clickable,
            longClickable = longClickable,
            enabled = enabled,
        )

    private fun String.resultCode(): String =
        runCatching { JSONObject(this).optString("code") }.getOrDefault("")

    fun longPress(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val requested = convertPoint(
            x = args.getInt("x"),
            y = args.getInt("y"),
            coordinateSpace = args.optString("coordinate_space"),
            displayId = displayId,
        )
        val snapped = snapPoint(requested, args, longPress = true)
        val point = snapped?.let { ScreenPoint(it.point.x, it.point.y) } ?: requested
        val durationMs = args.optInt("duration_ms", 800)
        val result = clearOverlay(displayId, point) {
            if (!CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
                AgentHapticFeedback.perform(context, AgentHapticFeedback.Type.LONG_PRESS)
            }
            showLongPress(point.x, point.y, durationMs, displayId)
            deviceController.longPress(point.x, point.y, durationMs, displayId)
        }
        return annotatePointResult(result, displayId, requested, point, snapped)
    }

    fun swipe(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val start = convertPoint(
            x = args.getInt("x1"),
            y = args.getInt("y1"),
            coordinateSpace = args.optString("coordinate_space"),
            displayId = displayId,
        )
        val end = convertPoint(
            x = args.getInt("x2"),
            y = args.getInt("y2"),
            coordinateSpace = args.optString("coordinate_space"),
            displayId = displayId,
        )
        val durationMs = args.optInt("duration_ms", 500)
        val result = clearOverlay(displayId, start, end) {
            if (!CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
                AgentHapticFeedback.perform(context, AgentHapticFeedback.Type.SWIPE)
            }
            showSwipe(start.x, start.y, end.x, end.y, durationMs, displayId)
            deviceController.swipe(
                start.x,
                start.y,
                end.x,
                end.y,
                durationMs,
                displayId,
            )
        }
        return runCatching {
            JSONObject(result)
                .put("display_id", displayId)
                .apply { annotateRouted(this) }
                .put("injected_start", JSONObject().put("x", start.x).put("y", start.y))
                .put("injected_end", JSONObject().put("x", end.x).put("y", end.y))
                .toString()
        }.getOrDefault(result)
    }

    /**
     * 节点目标解析：index 优先，其次 text 文本匹配（精确>前缀>包含）。
     * 文本歧义时返回候选清单让模型改用 index，不擅自猜；找不到时提示回退视觉坐标。
     */
    private sealed interface ElementTarget {
        data class Resolved(
            val node: RootShellDeviceController.UiNode,
            val matchedBy: String,
            val matchKind: String? = null,
        ) : ElementTarget

        data class Failed(val errorJson: String) : ElementTarget
    }

    private fun resolveElementTarget(
        args: JSONObject,
        observation: RootShellDeviceController.ElementObservation,
        longPress: Boolean,
    ): ElementTarget {
        val index = args.optNullableInt("index")
        if (index != null) {
            val node = observation.nodes.firstOrNull { it.index == index }
                ?: return ElementTarget.Failed(
                    errorResult("INVALID_NODE_INDEX", "观察快照中不存在节点 index=$index"),
                )
            return ElementTarget.Resolved(node, matchedBy = "index")
        }
        val text = args.optString("text").trim()
        if (text.isEmpty()) {
            return ElementTarget.Failed(
                errorResult(
                    "INVALID_ARGUMENT",
                    "必须传 index（节点编号，优先）或 text（按文本/描述匹配）之一，并携带同一次观察的 observation_id",
                ),
            )
        }
        return when (
            val match = GuiCoordinatePolicy.matchByText(
                candidates = observation.nodes.map { it.candidate() },
                query = text,
                longPress = longPress,
            )
        ) {
            is GuiCoordinatePolicy.TextMatch.Found -> {
                val node = observation.nodes.first { it.index == match.candidate.index }
                ElementTarget.Resolved(node, matchedBy = "text", matchKind = match.matchKind)
            }
            is GuiCoordinatePolicy.TextMatch.Ambiguous -> ElementTarget.Failed(
                JSONObject()
                    .put("ok", false)
                    .put("code", "AMBIGUOUS_TEXT_MATCH")
                    .put(
                        "message",
                        "文本「$text」匹配到多个位置相距较远的节点，未执行；请从 candidates 中选 index 再调用",
                    )
                    .put(
                        "candidates",
                        org.json.JSONArray().also { array ->
                            match.candidates.forEach { candidate ->
                                val center = observation.nodes
                                    .firstOrNull { it.index == candidate.index }
                                    ?.visibleCenter(observation.screenWidth, observation.screenHeight)
                                array.put(
                                    JSONObject()
                                        .put("index", candidate.index)
                                        .put("label", candidate.label)
                                        .put(
                                            "center",
                                            JSONObject()
                                                .put("x", center?.x ?: candidate.bounds.center.x)
                                                .put("y", center?.y ?: candidate.bounds.center.y),
                                        )
                                        .put("clickable", candidate.clickable),
                                )
                            }
                        },
                    )
                    .toString(),
            )
            GuiCoordinatePolicy.TextMatch.NotFound -> ElementTarget.Failed(
                errorResult(
                    "TEXT_NOT_FOUND",
                    "观察快照的 ui_nodes 中没有文本/描述匹配「$text」的节点，未执行；" +
                        "可能目标不在节点树里（自绘界面/WebView 内部）或树被截断：" +
                        "先提高 max_nodes 重新观察，或带截图后用 tap 视觉坐标",
                ),
            )
        }
    }

    /**
     * 坐标吸附：落点在最近观察的某个可点击节点内时改点其可见中心。
     * snap_to_element=false 可关闭（如滑块、地图等位置本身即意图的场景）。
     */
    private fun snapPoint(
        point: ScreenPoint,
        args: JSONObject,
        longPress: Boolean,
    ): GuiCoordinatePolicy.SnapResult? {
        if (!args.optBoolean("snap_to_element", true)) return null
        val published = publishedObservation.get()
        val nodes = published.elements?.nodes.orEmpty()
        if (nodes.isEmpty()) return null
        val width = published.screenWidth.takeIf { it > 0 }
            ?: published.coordinateSpace?.screenWidth ?: return null
        val height = published.screenHeight.takeIf { it > 0 }
            ?: published.coordinateSpace?.screenHeight ?: return null
        return GuiCoordinatePolicy.snapTarget(
            point = GuiCoordinatePolicy.PointI(point.x, point.y),
            candidates = nodes.map { it.candidate() },
            screenWidth = width,
            screenHeight = height,
            longPress = longPress,
        )
    }

    /** 回显实际注入点（整屏像素），让模型核对换算/吸附结果，而不是猜软件点了哪里。 */
    private fun annotatePointResult(
        result: String,
        displayId: Int,
        requested: ScreenPoint,
        injected: ScreenPoint,
        snapped: GuiCoordinatePolicy.SnapResult?,
    ): String = runCatching {
        JSONObject(result)
            .put("display_id", displayId)
            .apply { annotateRouted(this) }
            .put(
                "injected_point",
                JSONObject()
                    .put("x", injected.x)
                    .put("y", injected.y)
                    .put("coordinate_space", "screen"),
            )
            .apply {
                if (snapped != null && (requested.x != injected.x || requested.y != injected.y)) {
                    put(
                        "snapped_to_element",
                        JSONObject()
                            .put("index", snapped.candidate.index)
                            .put("label", snapped.candidate.label)
                            .put(
                                "requested_point",
                                JSONObject().put("x", requested.x).put("y", requested.y),
                            ),
                    )
                }
            }
            .toString()
    }.getOrDefault(result)

    private fun annotateElementResult(
        result: String,
        displayId: Int,
        node: RootShellDeviceController.UiNode,
        center: RootShellDeviceController.ScreenPoint,
        target: ElementTarget.Resolved,
        selfHealedFromCode: String? = null,
        rematchedFromIndex: Int? = null,
    ): String = runCatching {
        JSONObject(result)
            .put("display_id", displayId)
            .put("matched_by", target.matchedBy)
            .apply {
                target.matchKind?.let { put("match_kind", it) }
                annotateRouted(this)
                if (selfHealedFromCode != null) {
                    put("self_healed", optBoolean("ok"))
                    put("auto_observed", true)
                    put("healed_from_code", selfHealedFromCode)
                    rematchedFromIndex?.let { put("rematched_from_index", it) }
                }
            }
            .put(
                "target_element",
                JSONObject()
                    .put("index", node.index)
                    .put("label", node.label)
                    .put("bounds", node.bounds.toShortString())
                    .put(
                        "center",
                        JSONObject()
                            .put("x", center.x)
                            .put("y", center.y)
                            .put("coordinate_space", "screen"),
                    ),
            )
            .toString()
    }.getOrDefault(result)

    fun scroll(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val direction = args.optString("direction")
        val amount = args.optString("amount")
        val result = deviceController.scroll(direction, amount, displayId)
        if (result.isOkJson() || result.resultCode() != "NOT_SCROLLABLE") {
            return annotateRoutedResult(result, displayId)
        }
        // 无可滚动容器时不报错：按屏幕内容区坐标滑动手势回退。
        return scrollGestureFallback(
            tool = "scroll",
            direction = direction,
            amount = amount,
            nodeBounds = null,
            displayId = displayId,
            originalResult = result,
        )
    }

    fun scrollElement(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val observation = requireElementObservation(args) ?: return observationError(args)
        val direction = args.optString("direction")
        val amount = args.optString("amount")
        val index = args.optInt("index", -1)
        val node = observation.nodes.firstOrNull { it.index == index }
        val result = deviceController.scrollElement(
            observation = observation,
            index = index,
            direction = direction,
            amount = amount,
        )
        if (result.isOkJson() || node == null) {
            return annotateRoutedResult(result, displayId)
        }
        return when (val code = result.resultCode()) {
            // 节点不可滚动：自动回退坐标滑动（节点 bounds 内，太小则屏幕中心区）。
            "NOT_SCROLLABLE" -> scrollGestureFallback(
                tool = "scroll_element",
                direction = direction,
                amount = amount,
                nodeBounds = node.boundsI(),
                displayId = displayId,
                originalResult = result,
            )
            else -> if (ToolSelfHealPolicy.isStaleContentCode(code)) {
                scrollElementStaleHeal(
                    observation, node, direction, amount, displayId, code,
                )
            } else {
                annotateRoutedResult(result, displayId)
            }
        }
    }

    /** scroll_element 内容变化自愈：重观察、按身份重匹配、重试一次；仍不可滚动则手势回退。 */
    private fun scrollElementStaleHeal(
        observation: RootShellDeviceController.ElementObservation,
        node: RootShellDeviceController.UiNode,
        direction: String,
        amount: String,
        displayId: Int,
        code: String,
    ): String {
        val fresh = reobserveForSelfHeal(displayId)
            ?: return staleHealFailed(code, node, null, "自动重新观察失败")
        if (observation.packageName.isNotBlank() &&
            fresh.packageName != observation.packageName
        ) {
            return staleHealFailed(
                code, node, fresh,
                "窗口已切换到其他应用（${fresh.packageName}），未重试",
            )
        }
        val rematched = ToolSelfHealPolicy.rematchNode(
            old = node.identity(),
            candidates = fresh.nodes.map { it.identity() },
        )?.let { identity -> fresh.nodes.firstOrNull { it.index == identity.index } }
            ?: return staleHealFailed(
                code, node, fresh,
                "重新观察后未唯一匹配到目标元素「${node.label}」，未执行",
            )
        val retry = deviceController.scrollElement(
            observation = fresh,
            index = rematched.index,
            direction = direction,
            amount = amount,
        )
        if (!retry.isOkJson() && retry.resultCode() == "NOT_SCROLLABLE") {
            return scrollGestureFallback(
                tool = "scroll_element",
                direction = direction,
                amount = amount,
                nodeBounds = rematched.boundsI(),
                displayId = displayId,
                originalResult = retry,
                healedFromCode = code,
            )
        }
        return runCatching {
            JSONObject(retry)
                .put("display_id", displayId)
                .put("self_healed", retry.isOkJson())
                .put("auto_observed", true)
                .put("healed_from_code", code)
                .put("rematched_from_index", node.index)
                .apply { annotateRouted(this) }
                .toString()
        }.getOrDefault(retry)
    }

    /**
     * 不可滚动的坐标滑动回退。手势已发出即 ok（与 swipe 工具口径一致），
     * moved 未单独验证，置 null 并提示以 after 观察为准，不伪造位移结论。
     */
    private fun scrollGestureFallback(
        tool: String,
        direction: String,
        amount: String,
        nodeBounds: GuiCoordinatePolicy.BoundsI?,
        displayId: Int,
        originalResult: String,
        healedFromCode: String? = null,
    ): String {
        val parsedDirection = ScrollDirection.parse(direction)
            ?: return annotateRoutedResult(originalResult, displayId)
        val parsedAmount = ScrollAmount.parse(amount) ?: ScrollAmount.PAGE
        val published = publishedObservation.get()
        val width = published.screenWidth.takeIf { it > 0 }
            ?: runCatching { deviceController.screenDimensions(displayId).first }
                .getOrDefault(0)
        val height = published.screenHeight.takeIf { it > 0 }
            ?: runCatching { deviceController.screenDimensions(displayId).second }
                .getOrDefault(0)
        val gesture = ToolSelfHealPolicy.scrollFallbackGesture(
            nodeBounds = nodeBounds,
            screenWidth = width,
            screenHeight = height,
            direction = parsedDirection,
            amount = parsedAmount,
        ) ?: return annotateRoutedResult(originalResult, displayId)
        val start = ScreenPoint(gesture.start.x, gesture.start.y)
        val end = ScreenPoint(gesture.end.x, gesture.end.y)
        val swipeResult = clearOverlay(displayId, start, end) {
            if (!CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
                AgentHapticFeedback.perform(context, AgentHapticFeedback.Type.SWIPE)
            }
            showSwipe(start.x, start.y, end.x, end.y, SCROLL_FALLBACK_DURATION_MS, displayId)
            deviceController.swipe(
                start.x, start.y, end.x, end.y,
                SCROLL_FALLBACK_DURATION_MS, displayId,
            )
        }
        val swipeJson = runCatching { JSONObject(swipeResult) }.getOrNull()
        val ok = swipeJson?.optBoolean("ok") == true
        return JSONObject()
            .put("ok", ok)
            .put("tool", tool)
            .put("direction", parsedDirection.name.lowercase(Locale.ROOT))
            .put("moved", JSONObject.NULL)
            .put("at_boundary", JSONObject.NULL)
            .put("method", "GESTURE_SWIPE_FALLBACK")
            .put("display_id", displayId)
            .put("self_healed", ok)
            .put("fallback_reason", "NOT_SCROLLABLE")
            .put("gesture_region", gesture.regionSource)
            .put(
                "gesture",
                JSONObject()
                    .put("start", JSONObject().put("x", start.x).put("y", start.y))
                    .put("end", JSONObject().put("x", end.x).put("y", end.y)),
            )
            .apply {
                annotateRouted(this)
                put("self_healed", ok)
                healedFromCode?.let {
                    put("auto_observed", true)
                    put("healed_from_code", it)
                }
                swipeJson?.optString("executor")?.takeIf { it.isNotBlank() }
                    ?.let { put("executor", it) }
                if (ok) {
                    put(
                        "note",
                        "节点不可滚动，已自动改为坐标滑动手势；是否移动以 after 观察为准",
                    )
                } else {
                    put("code", swipeJson?.optString("code")?.ifBlank { null }
                        ?: "GESTURE_FAILED")
                    put(
                        "message",
                        swipeJson?.optString("message")?.ifBlank { null }
                            ?: "坐标滑动回退手势未执行",
                    )
                }
            }
            .toString()
    }

    /** 路由自愈标记写入结果并清除，避免串到下一个动作。 */
    private fun annotateRouted(json: JSONObject) {
        if (routedToVirtualDisplay.getAndSet(false)) {
            json.put("self_healed", true)
            json.put("routed_to_virtual_display", true)
        }
    }

    private fun annotateRoutedResult(result: String, displayId: Int): String =
        if (!routedToVirtualDisplay.get()) {
            result
        } else {
            runCatching {
                JSONObject(result)
                    .put("display_id", displayId)
                    .apply { annotateRouted(this) }
                    .toString()
            }.getOrDefault(result)
        }

    /**
     * 统一的文本输入：replace（默认）整体替换为 text，text 为空即清空；append 在光标处插入。
     * 指定 index 时先确认节点来自最近一次观察；不指定时作用于当前输入焦点。
     * submit=true 在写入成功后按输入法回车，用于搜索、发送等提交动作。
     */
    fun typeText(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val text = args.requiredText("text")
        val mode = args.optString("mode", "replace").trim().lowercase(Locale.ROOT).ifBlank { "replace" }
        val written = when (mode) {
            "replace" -> replaceText(args)
            "append" -> {
                if (text.isEmpty()) return errorResult("INVALID_ARGUMENT", "append 模式的 text 不能为空")
                if (args.optNullableInt("index") != null) {
                    return errorResult("INVALID_ARGUMENT", "append 只作用于当前输入焦点；要写入指定输入框请用 mode=replace")
                }
                // 长文本走选区插入加粘贴回退，比逐字键入更稳定。
                if (text.length > TYPE_TEXT_INCREMENTAL_CHARS) pasteText(args) else deviceController.inputText(text, displayId)
            }
            else -> return errorResult("INVALID_ARGUMENT", "mode 只能是 replace 或 append")
        }
        val json = runCatching { JSONObject(written) }.getOrNull() ?: return written
        json.put("tool", "type_text").put("mode", mode)
        annotateRouted(json)
        if (!json.optBoolean("ok") || !args.optBoolean("submit")) return json.toString()
        val submitted = runCatching { JSONObject(deviceController.pressKey("ENTER", displayId)) }.getOrNull()
        json.put("submitted", submitted?.optBoolean("ok") == true)
        if (submitted?.optBoolean("ok") != true) {
            // 文本已写入但提交失败：整体仍算成功，避免模型重复输入；由 submitted=false 提示单独补按回车或点按钮。
            json.put("submit_error", submitted?.optString("code").orEmpty().ifBlank { "SUBMIT_FAILED" })
        }
        return json.toString()
    }

    fun inputText(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val text = args.requiredText("text")
        if (text.length > 1_000) {
            return errorResult("TEXT_TOO_LONG", "input_text 最多支持 1000 个字符")
        }
        return annotateRoutedResult(
            when (args.optString("mode", "append").lowercase(Locale.ROOT)) {
                "replace" -> replaceText(args)
                "paste" -> pasteText(args)
                else -> deviceController.inputText(text, displayId)
            },
            displayId,
        )
    }

    fun replaceText(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val index = args.optNullableInt("index")
        val observation = if (index != null) {
            requireElementObservation(args) ?: return observationError(args)
        } else {
            null
        }
        return annotateRoutedResult(
            deviceController.replaceText(
                text = args.requiredText("text"),
                index = index,
                observation = observation,
                displayId = displayId,
            ),
            displayId,
        )
    }

    fun clearText(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val index = args.optNullableInt("index")
        val observation = if (index != null) {
            requireElementObservation(args) ?: return observationError(args)
        } else {
            null
        }
        return annotateRoutedResult(
            deviceController.clearText(
                index = index, observation = observation, displayId = displayId,
            ),
            displayId,
        )
    }

    fun setClipboard(args: JSONObject): String =
        deviceController.clipboardSet(requireContext(), args.requiredText("text"))

    fun getClipboard(): String =
        deviceController.clipboardGet(requireContext())

    fun restoreClipboard(): String =
        deviceController.clipboardRestore(requireContext())

    fun pasteText(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        return annotateRoutedResult(deviceController.pasteText(args.requiredText("text"), displayId), displayId)
    }

    fun pressKey(args: JSONObject): String {
        val displayId = currentActiveDisplayId(forMutation = true)
        mainDisplayMutationBlocked(displayId)?.let { return it }
        val result = deviceController.pressKey(args.optString("button"), displayId)
        if (args.optString("button").uppercase() == "PASTE") {
            // 粘贴输入完成恢复原剪贴板，不留输入残留（1.7.6）。
            runCatching { restoreClipboard() }
        }
        return annotateRoutedResult(result, displayId)
    }

    fun waitMs(args: JSONObject): String =
        deviceController.waitMs(args.optInt("duration_ms", 1_000))

    fun waitForText(args: JSONObject): String =
        deviceController.waitForText(
            text = args.requiredText("text"),
            timeoutMs = args.optInt("timeout_ms", 10_000),
            includeDesc = args.optBoolean("include_desc", true),
            matchMode = args.optString("match", "contains"),
            displayId = currentActiveDisplayId(),
        )

    fun waitForPackage(args: JSONObject): String =
        deviceController.waitForPackage(
            packageName = args.optString("package_name"),
            timeoutMs = args.optInt("timeout_ms", 10_000),
            displayId = currentActiveDisplayId(),
        )


    /**
     * 批量 GUI 动作（提速）：把一串可预见的连续动作在本地顺序执行，
     * 省每步一次模型往返与每步 after 观察；只在整批结束后由调用方附一次
     * after 新界面。任一步失败默认停批（已执行步数与失败步如实返回），
     * continue_on_error=true 才继续。元素步（tap_element 等）用 text 时
     * 软件在步前自动重观察并注入新 observation_id；用 index 时必须携带
     * 当前 observation_id 且只能是界面未变时的步，旧 index 绝不盲点新树。
     */
    fun guiBatch(args: JSONObject): String {
        val steps = args.optJSONArray("actions")
            ?: return errorResult("INVALID_ARGUMENT", "gui_batch 需要 actions 数组")
        if (steps.length() == 0 || steps.length() > GUI_BATCH_MAX_STEPS) {
            return errorResult(
                "INVALID_ARGUMENT",
                "gui_batch actions 需为 1–$GUI_BATCH_MAX_STEPS 步",
            )
        }
        val continueOnError = args.optBoolean("continue_on_error", false)
        // 先全量校验步工具名，避免执行到一半才发现拼写错误造成半批副作用。
        val parsed = ArrayList<Pair<String, JSONObject>>(steps.length())
        for (i in 0 until steps.length()) {
            val step = steps.optJSONObject(i)
                ?: return errorResult("INVALID_ARGUMENT", "gui_batch 第 ${i + 1} 步不是对象")
            val tool = step.optString("tool").trim()
            if (tool !in GUI_BATCH_TOOLS) {
                return errorResult(
                    "INVALID_ARGUMENT",
                    "gui_batch 第 ${i + 1} 步工具不支持：$tool；仅支持 ${GUI_BATCH_TOOLS.joinToString("/")}",
                )
            }
            val stepArgs = JSONObject(step.toString())
            step.optJSONObject("args")?.let { nested ->
                nested.keys().forEach { key -> stepArgs.put(key, nested.opt(key)) }
            }
            stepArgs.remove("tool")
            stepArgs.remove("args")
            parsed += tool to stepArgs
        }
        val stepResults = org.json.JSONArray()
        var executed = 0
        var failedStep = -1
        for ((index, pair) in parsed.withIndex()) {
            checkCancellation()
            val (tool, stepArgs) = pair
            // 首步后界面可能已变，旧快照节点吸附会吸错元素：后续坐标步默认关吸附。
            if (index > 0 && tool in setOf("tap", "tap_area", "long_press") &&
                !stepArgs.has("snap_to_element")
            ) {
                stepArgs.put("snap_to_element", false)
            }
            val raw = runCatching { executeBatchStep(tool, stepArgs) }
                .getOrElse { throwable ->
                    checkCancellation()
                    if (throwable is AgentRunCancelledException) throw throwable
                    errorResult(
                        "BATCH_STEP_FAILED",
                        "第 ${index + 1} 步 $tool 执行异常：${throwable.javaClass.simpleName}",
                    )
                }
            executed++
            val stepJson = runCatching { JSONObject(raw) }.getOrNull()
            val ok = stepJson?.optBoolean("ok") == true
            stepResults.put(
                JSONObject()
                    .put("step", index + 1)
                    .put("tool", tool)
                    .put("ok", ok)
                    .apply {
                        if (ok) {
                            stepJson?.optString("method")?.takeIf { it.isNotBlank() }
                                ?.let { put("method", it) }
                            if (stepJson?.optBoolean("self_healed") == true) {
                                put("self_healed", true)
                            }
                        } else {
                            // 失败步保留完整结果（含 code/candidates/自愈提示）供模型改道。
                            put("result", stepJson ?: raw)
                        }
                    },
            )
            if (!ok) {
                failedStep = index + 1
                if (!continueOnError) break
            }
        }
        val allOk = failedStep == -1
        return JSONObject()
            .put("ok", allOk)
            .put("tool", "gui_batch")
            .put("executed_steps", executed)
            .put("total_steps", parsed.size)
            .put("steps", stepResults)
            .apply {
                if (!allOk) {
                    put("code", "BATCH_STEP_FAILED")
                    put("failed_step", failedStep)
                    put(
                        "message",
                        "gui_batch 第 $failedStep 步失败" +
                            (if (continueOnError) "（已继续执行其余步）" else "，已停批，未执行后续步") +
                            "；界面可能已变化，按 after 的新 observation_id 继续，不要整批重放",
                    )
                }
            }
            .toString()
    }

    private fun executeBatchStep(tool: String, stepArgs: JSONObject): String {
        // 等待步封顶，避免整批被单步长等拖死；需要长等用独立 wait_for_* 工具。
        when (tool) {
            "wait" -> stepArgs.put(
                "duration_ms",
                stepArgs.optInt("duration_ms", 1_000).coerceIn(100, 5_000),
            )
            "wait_for_text", "wait_for_package" -> stepArgs.put(
                "timeout_ms",
                stepArgs.optInt("timeout_ms", 10_000).coerceIn(500, 15_000),
            )
        }
        prepareBatchElementStep(tool, stepArgs)?.let { return it }
        return when (tool) {
            "tap" -> tap(stepArgs)
            "tap_area" -> tapArea(stepArgs)
            "tap_element" -> tapElement(stepArgs)
            "long_press" -> longPress(stepArgs)
            "long_press_element" -> longPressElement(stepArgs)
            "swipe" -> swipe(stepArgs)
            "scroll" -> scroll(stepArgs)
            "scroll_element" -> scrollElement(stepArgs)
            "type_text" -> typeText(stepArgs)
            "press_key" -> pressKey(stepArgs)
            "wait" -> waitMs(stepArgs)
            "wait_for_text" -> waitForText(stepArgs)
            "wait_for_package" -> waitForPackage(stepArgs)
            else -> errorResult("INVALID_ARGUMENT", "gui_batch 不支持工具：$tool")
        }
    }

    /**
     * 元素步步前准备：index 步校验 observation_id 仍为当前快照；
     * text 步（或无 index 的 type_text）界面已变时自动重观察注入新 id。
     * 返回非 null 表示该步应直接以此错误结束（未执行）。
     */
    private fun prepareBatchElementStep(tool: String, stepArgs: JSONObject): String? {
        val needsElement = tool in setOf(
            "tap_element", "long_press_element", "scroll_element",
        ) || (tool == "type_text" && stepArgs.optNullableInt("index") != null)
        if (!needsElement) return null
        val currentId = publishedObservation.get().elements?.id
        val requestedId = stepArgs.optString("observation_id").trim()
        if (currentId != null && requestedId == currentId) return null
        if (stepArgs.optNullableInt("index") != null) {
            return errorResult(
                "BATCH_INDEX_STALE",
                "gui_batch 中 index 步的 observation_id 不是当前快照，未执行；" +
                    "界面变化后的元素步请改用 text 匹配（软件自动重观察），或拆成单步先 observe_screen",
            )
        }
        val fresh = reobserveForSelfHeal(currentActiveDisplayId())
            ?: return errorResult(
                "OBSERVATION_FAILED",
                "gui_batch 元素步前自动重观察失败，未执行该步；请先 observe_screen",
            )
        stepArgs.put("observation_id", fresh.id)
        return null
    }

    fun openSystemPanel(args: JSONObject): String {
        // 系统面板只能在物理主屏展开；死命令开启时不为它切主屏。
        if (forceVirtualDisplayLaunch()) {
            return errorResult(
                "VIRTUAL_DISPLAY_REQUIRED",
                "「打开应用强制走虚拟屏」开启中：通知/快捷设置面板只能在主屏展开，本次未执行、未切换主屏；" +
                    "请改用 launch_app 在虚拟屏打开目标应用，或提示用户手动下拉面板",
            )
        }
        clearObservation()
        setActiveDisplayId(Display.DEFAULT_DISPLAY)
        return deviceController.openSystemPanel(args.optString("panel"))
    }

    /**
     * 变更类动作统一拦截点（全部点击/滑动/滚动/输入/按键入口共用）：
     * ① 用户接管虚拟屏期间，作用于该虚拟屏的变更一律拦截，不与用户
     * 抢屏（接管入口已暂停 Agent，本闸覆盖暂停检查点未拦住的在途/
     * 子代理调用）；用户交还后 Agent 先重新观察再操作。
     * ② 死命令：主屏只读。点击/滑动/输入/按键若作用于主屏，可能点桌面图标、通知或应用内链接
     * 把其他应用打开到主屏，一律拦截；先 launch_app/open_uri 在虚拟屏打开再操作。
     * 唯一例外：主屏前台正是 Next 自身（自检/设置类任务，自身单实例投不进虚拟屏），
     * 允许操作自身界面；前台是其他应用仍拦截。observe_screen/wait/clipboard 不受影响。
     */
    private fun mainDisplayMutationBlocked(displayId: Int): String? {
        val vd = VirtualDisplayController.snapshots.value
        if (VirtualDisplayTakeoverPolicy.agentMutationBlocked(
                userControlling = vd.userControlling,
                controllingDisplayId = vd.displayId,
                targetDisplayId = displayId,
            )
        ) {
            return errorResult(
                "USER_TAKEOVER",
                "用户正在手动接管虚拟屏，本次操作未执行，也未切换主屏。" +
                    "请等待用户交还（再长按舞台或点「继续」）后，先重新观察屏幕再继续操作",
            )
        }
        return if (CanvasRoutingPolicy.canMutateDisplay(
                forceVirtualDisplayLaunch(), displayId,
                foregroundPackageOnMainDisplay = mainForegroundPackage(),
            )
        ) {
            null
        } else {
            errorResult(
                "VIRTUAL_DISPLAY_REQUIRED",
                "「打开应用强制走虚拟屏」开启中：Agent 不得在物理主屏点击/滑动/输入/按键（包括点桌面图标打开应用），本次未执行。" +
                    "请先用 launch_app 或 open_uri 在虚拟屏打开目标应用再操作；操作 Next 自身设置页时先 launch_app 打开 Next 并 observe_screen 确认前台为 Next；" +
                    "需要用户接管时先向用户说明，确认后 present_to_user 移交",
            )
        }
    }

    /** 主屏当前前台包名（无障碍活动窗口）；查不到返回 null，守卫按拦截处理不放行。 */
    private fun mainForegroundPackage(): String? {
        // 最近一次主屏观察本身就是前台证据：观察到 Next 自身界面时直接放行自身操作。
        val published = publishedObservation.get()
        val observedPackage = published.elements?.packageName
        if (published.displayId == Display.DEFAULT_DISPLAY &&
            CanvasRoutingPolicy.isOwnPackage(observedPackage)
        ) {
            return observedPackage
        }
        return runCatching {
            AgentAccessibilityService.current()?.mainForegroundPackageName()
                ?: AgentAccessibilityService.current()?.currentPackageName(Display.DEFAULT_DISPLAY)
        }.getOrNull()
    }

    /**
     * 当前画布。自愈：虚拟屏任务中本会话记录丢失（新运行/子代理/重启后为 0，
     * 或记录的是已失效的旧虚拟屏 id）而虚拟屏仍活跃时，变更动作自动接管
     * 当前虚拟屏执行，不报 VIRTUAL_DISPLAY_REQUIRED，也绝不落到物理主屏。
     * 只读观察不因死命令被改路由（仍可观察主屏的 Next 自身界面）。
     */
    private fun currentActiveDisplayId(forMutation: Boolean = false): Int {
        val id = activeDisplayId()
        // 自检/设置合法路径：会话画布在主屏、最近一次观察也在主屏且主屏前台正是 Next 自身时，
        // 变更动作就地操作自身界面，不被自愈路由抢去仍活跃的旧虚拟屏。
        // 无主屏观察证据时不豁免：虚拟屏任务记录丢失仍按原自愈接管虚拟屏，绝不误点主屏。
        if (forMutation && id == Display.DEFAULT_DISPLAY) {
            val published = publishedObservation.get()
            if (published.elements != null &&
                published.displayId == Display.DEFAULT_DISPLAY &&
                CanvasRoutingPolicy.isOwnPackage(mainForegroundPackage())
            ) {
                return Display.DEFAULT_DISPLAY
            }
        }
        val vd = VirtualDisplayController.snapshots.value
        val routed = ToolSelfHealPolicy.routeMutationDisplay(
            forceVirtualDisplay = forceVirtualDisplayLaunch(),
            mutation = forMutation,
            activeDisplayId = id,
            virtualActive = vd.active,
            virtualDisplayId = vd.displayId,
            materializingToMain = vd.materializingToMain,
        )
        if (routed.selfHealed) {
            setActiveDisplayId(routed.displayId)
            routedToVirtualDisplay.set(true)
            // 旧快照若来自其他画布，节点编号对虚拟屏无意义，清掉防误点；
            // 坐标动作不依赖快照，仍可直接在虚拟屏执行。
            val published = publishedObservation.get()
            if (published.elements != null && published.displayId != routed.displayId) {
                clearObservation()
            }
            logger.debug {
                "Agent local tool self-heal routed mutation to virtual display " +
                    "from=$id to=${routed.displayId}"
            }
            return routed.displayId
        }
        if (!CanvasRoutingPolicy.isVirtualDisplay(id)) return Display.DEFAULT_DISPLAY
        return if (vd.active && vd.displayId == id) {
            id
        } else {
            clearObservation()
            throw ActiveDisplayUnavailableException()
        }
    }

    private fun publishObservation(observation: PublishedObservation) {
        checkCancellation()
        publishedObservation.set(observation)
        if (isClosed() || Thread.currentThread().isInterrupted) {
            publishedObservation.compareAndSet(observation, PublishedObservation())
            throw AgentRunCancelledException()
        }
    }

    /**
     * 坐标系必须显式声明。旧版按"上一次观察是否带截图"隐式切换默认值，模型无从得知，
     * 经常把截图像素当成屏幕像素；缺省时直接报参数错误，让模型在下一步改正。
     */
    private fun convertPoint(
        x: Int,
        y: Int,
        coordinateSpace: String,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): ScreenPoint {
        val published = publishedObservation.get()
        val space = published.coordinateSpace
        val requestedSpace = coordinateSpace.trim().lowercase(Locale.ROOT)
        if (requestedSpace.isBlank()) {
            throw InvalidToolArgumentException(
                "缺少 coordinate_space：能用节点时优先 tap_element（index 或 text）；" +
                    "看截图定位用 normalized（0–999），坐标来自 ui_nodes 用 screen，放大图用 zoom",
            )
        }
        fun screenDimensions(): Pair<Int, Int> =
            space?.let { it.screenWidth to it.screenHeight }
                ?: published.screenWidth.takeIf { it > 0 }?.let { width ->
                    width to published.screenHeight
                }
                ?: deviceController.screenDimensions(displayId)
        return when (requestedSpace) {
            "normalized" -> {
                // 坐标范围校验必须在取屏幕尺寸之前：参数错误优先于设备能力缺失。
                if (x !in 0..GuiCoordinatePolicy.NORMALIZED_MAX || y !in 0..GuiCoordinatePolicy.NORMALIZED_MAX) {
                    throw InvalidToolArgumentException(
                        "normalized 坐标必须在 0–${GuiCoordinatePolicy.NORMALIZED_MAX} 之间：($x,$y)"
                    )
                }
                val (width, height) = screenDimensions()
                val point = runCatching {
                    GuiCoordinatePolicy.normalizedToScreen(x, y, width, height)
                }.getOrElse { throwable ->
                    throw InvalidToolArgumentException(throwable.message ?: "normalized 坐标不合法")
                }
                ScreenPoint(point.x, point.y)
            }
            "screen" -> {
                val (width, height) = screenDimensions()
                if (x !in 0 until width || y !in 0 until height) {
                    throw InvalidToolArgumentException(
                        "屏幕坐标超出范围：($x,$y) not in ${width}x$height",
                    )
                }
                ScreenPoint(x, y)
            }
            "screenshot", "zoom" -> {
                if (space == null) {
                    throw InvalidToolArgumentException(
                        "最近一次观察没有附图，没有 $requestedSpace 坐标系；看截图定位请用 normalized，或先带截图重新观察",
                    )
                }
                if (requestedSpace == "zoom" && space.zoomRegion == null) {
                    throw InvalidToolArgumentException(
                        "最近一次观察不是区域放大图，没有 zoom 坐标系；先用 observe_screen 的 zoom_region 放大，或改用 normalized",
                    )
                }
                val point = runCatching {
                    if (requestedSpace == "zoom") space.fromZoom(x, y) else space.fromScreenshot(x, y)
                }.getOrElse { throwable ->
                    throw InvalidToolArgumentException(
                        throwable.message ?: "截图坐标超出范围",
                    )
                }
                ScreenPoint(point.x, point.y)
            }
            else -> throw InvalidToolArgumentException(
                "coordinate_space 只能是 normalized、screen、screenshot 或 zoom",
            )
        }
    }

    private fun requireElementObservation(
        args: JSONObject,
    ): RootShellDeviceController.ElementObservation? {
        val current = publishedObservation.get().elements ?: return null
        val requestedId = args.optString("observation_id").trim()
        return current.takeIf {
            ObservationReferencePolicy.validate(current.id, requestedId) ==
                ObservationReferencePolicy.Status.MATCH
        }
    }

    private fun observationError(args: JSONObject): String {
        val current = publishedObservation.get().elements
        val requestedId = args.optString("observation_id").trim()
        return when (ObservationReferencePolicy.validate(current?.id, requestedId)) {
            ObservationReferencePolicy.Status.NO_OBSERVATION ->
                errorResult("NO_OBSERVATION", "请先调用 observe_screen 获取 UI 节点")
            ObservationReferencePolicy.Status.ID_REQUIRED -> errorResult(
                "OBSERVATION_ID_REQUIRED",
                "节点动作必须携带同一次 observe_screen 返回的 observation_id",
            )
            ObservationReferencePolicy.Status.STALE -> errorResult(
                "STALE_OBSERVATION",
                "observation_id=$requestedId 已过期；当前为 ${current?.id}，请重新观察屏幕",
            )
            ObservationReferencePolicy.Status.MATCH -> errorResult(
                "OBSERVATION_ERROR",
                "观察快照状态异常，请重新观察屏幕",
            )
        }
    }

    /** 手势经过状态胶囊时让它暂时穿透并淡出；在虚拟屏内操作时不干扰物理屏胶囊。 */
    private fun <T> clearOverlay(displayId: Int, vararg points: ScreenPoint, gesture: () -> T): T {
        if (CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
            return gesture()
        }
        val area = Rect(
            points.minOf { it.x },
            points.minOf { it.y },
            points.maxOf { it.x } + 1,
            points.maxOf { it.y } + 1,
        )
        return AgentOverlayClearance.around(area, gesture)
    }

    private fun showTap(x: Int, y: Int, displayId: Int = Display.DEFAULT_DISPLAY) {
        if (CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
            VirtualDisplayController.emitTapEffect(x, y, longPress = false)
        } else {
            GestureIndicator.showTap(context, x, y)
        }
    }

    private fun showLongPress(
        x: Int,
        y: Int,
        durationMs: Int,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ) {
        if (CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
            VirtualDisplayController.emitTapEffect(x, y, longPress = true)
        } else {
            GestureIndicator.showLongPress(context, x, y, durationMs)
        }
    }

    private fun showSwipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ) {
        if (CanvasRoutingPolicy.isVirtualDisplay(displayId)) {
            VirtualDisplayController.emitSwipeEffect(x1, y1, x2, y2, durationMs)
        } else {
            GestureIndicator.showSwipe(context, x1, y1, x2, y2, durationMs)
        }
    }

    private fun String.isOkJson(): Boolean =
        runCatching { JSONObject(this).optBoolean("ok", false) }.getOrDefault(false)

    private fun JSONObject.optNullableInt(name: String): Int? =
        if (has(name) && !isNull(name)) optInt(name) else null

    private fun errorResult(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()

    private data class ScreenPoint(val x: Int, val y: Int)

    private data class PublishedObservation(
        val elements: RootShellDeviceController.ElementObservation? = null,
        val coordinateSpace: RootShellDeviceController.CoordinateSpace? = null,
        val generation: Long? = null,
        val screenWidth: Int = 0,
        val screenHeight: Int = 0,
        /** 快照所属画布；路由自愈接管虚拟屏时据此判断旧节点是否仍可用。 */
        val displayId: Int = Display.DEFAULT_DISPLAY,
    )
}

private val AFTER_ACTION_OPTIONS = AgentScreenObservationContract.Options(
    includeScreenshot = false,
    includeUiTree = true,
    // 与 observe_screen 默认一致：动作后直接续操作时不因节点被截断而多一轮观察。
    maxNodes = AgentScreenObservationContract.DEFAULT_MAX_NODES,
)

/** TEXT_NOT_FOUND 自愈：节点上限拉满重观察，排除树截断导致的找不到。 */
private val EXPANDED_OBSERVE_OPTIONS = AgentScreenObservationContract.Options(
    includeScreenshot = false,
    includeUiTree = true,
    maxNodes = AgentScreenObservationContract.MAX_MAX_NODES,
)

/**
 * 动作后等界面稳定的轮询预算：覆盖常见转场动画，永不稳定的界面到点即返回最新态。
 * 间隔 80ms：动作前已有 UiSettleGate 静默期等待，这里只确认节点树连续两次一致，
 * 密轮询让已稳定的界面更快返回（每次仅本地节点遍历，无模型往返）。
 */
/** gui_batch 单批步数上限与可批量工具集（不含 launch/observe/释放等阶段级工具）。 */
private const val GUI_BATCH_MAX_STEPS = 8
private val GUI_BATCH_TOOLS = setOf(
    "tap", "tap_area", "tap_element", "long_press", "long_press_element",
    "swipe", "scroll", "scroll_element", "type_text", "press_key",
    "wait", "wait_for_text", "wait_for_package",
)

private const val AFTER_ACTION_STABLE_BUDGET_MS = 900L
private const val AFTER_ACTION_POLL_INTERVAL_MS = 80L

/** 不可滚动回退手势时长，与无障碍滚动手势一致。 */
private const val SCROLL_FALLBACK_DURATION_MS = 300

/** append 超过该长度改走粘贴路径；逐字键入的增量重建对长文本既慢又容易被输入法打断。 */
private const val TYPE_TEXT_INCREMENTAL_CHARS = 200

