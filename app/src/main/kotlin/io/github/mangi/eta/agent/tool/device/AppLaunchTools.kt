package io.github.mangi.eta.agent.tool.device

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.view.Display
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.device.RootForegroundKeepAlive
import io.github.mangi.eta.agent.virtualdisplay.CanvasRoutingPolicy
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTakeoverPolicy
import io.github.mangi.eta.core.AgentLogger
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 负责应用检索、应用启动（含虚拟屏/主屏路由与窗口确认）、URI 跳转以及将虚拟屏应用移交主屏展示。
 */
internal class AppLaunchTools(
    private val logger: AgentLogger,
    private val requireContext: () -> Context,
    private val rootAvailable: () -> Boolean,
    private val virtualDisplayEnabled: () -> Boolean,
    private val forceVirtualDisplayLaunch: () -> Boolean = { true },
    private val lsposedAvailable: () -> Boolean,
    private val activeDisplayId: () -> Int,
    private val setActiveDisplayId: (Int) -> Unit,
    private val checkCancellation: () -> Unit,
) {

    fun searchApps(args: JSONObject): String {
        val query = args.optString("query").trim()
        if (query.isBlank()) {
            return errorResult("INVALID_ARGUMENT", "query 不能为空")
        }
        val includeSystem = args.optBoolean("include_system", false)
        val limit = args.optInt("limit", 10).coerceIn(1, 20)
        val apps = findAppsByName(query, includeSystem).take(limit)
        return JSONObject()
            .put("ok", true)
            .put("tool", "search_apps")
            .put("query", query)
            .put("apps", apps.toJsonArray())
            .toString()
    }

    fun launchApp(args: JSONObject): String {
        takeoverBlocked()?.let { return it }
        val packageName = args.optString("package_name").trim().ifBlank { null }
        val appName = args.optString("app_name").trim().ifBlank { null }
        val requestedDisplay = CanvasRoutingPolicy.RequestedDisplay.parse(
            args.optString("display", "auto"),
        ) ?: return errorResult("INVALID_ARGUMENT", "display 仅支持 auto、virtual 或 main")

        val app = if (packageName != null) {
            findAppByPackage(packageName) ?: AppInfo(packageName = packageName, appName = appName ?: packageName)
        } else {
            if (appName == null) {
                return errorResult("INVALID_ARGUMENT", "package_name 和 app_name 至少提供一个")
            }
            val matches = findAppsByName(appName, includeSystem = false)
            val exactMatches = matches.filter { it.appName.equals(appName, ignoreCase = true) }
            when {
                exactMatches.size == 1 -> exactMatches.single()
                matches.size == 1 -> matches.single()
                matches.isEmpty() -> return errorResult(
                    code = "APP_NOT_FOUND",
                    message = "未找到应用：$appName",
                )
                else -> return JSONObject()
                    .put("ok", false)
                    .put("code", "AMBIGUOUS_APP")
                    .put("message", "匹配到多个应用，请指定 package_name")
                    .put("candidates", matches.take(10).toJsonArray())
                    .toString()
            }
        }

        val context = requireContext()
        val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: return errorResult(
                code = "APP_NOT_LAUNCHABLE",
                message = "应用不可启动或未安装：${app.packageName}",
            )
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

        val forceVirtual = forceVirtualDisplayLaunch()
        if ((forceVirtual ||
                (virtualDisplayEnabled() && requestedDisplay != CanvasRoutingPolicy.RequestedDisplay.MAIN)) &&
            !rootAvailable()
        ) {
            RootAccess.awaitOrRetryIfPreviouslyGranted(context)
        }
        val mainForegroundPkg = AgentAccessibilityService.current()?.currentPackageName(Display.DEFAULT_DISPLAY)
        val launchPlan = CanvasRoutingPolicy.decideLaunchPlan(
            virtualDisplayEnabled = virtualDisplayEnabled(),
            backendAvailable = VirtualDisplayController.isBackendAvailable(rootAvailable(), lsposedAvailable()),
            requested = requestedDisplay,
            targetPackage = app.packageName,
            foregroundPackageOnMainDisplay = mainForegroundPkg,
            ownPackage = context.packageName,
            forceVirtualDisplay = forceVirtual,
        )
        if (launchPlan.blocked) {
            return blockedLaunchResult("launch_app", launchPlan.reason)
        }

        val launchedVirtualId = if (launchPlan.target == CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY) {
            VirtualDisplayController.launchAppOnVirtualDisplay(
                context = context,
                packageName = app.packageName,
                appName = app.appName,
                launchIntent = launchIntent,
                rootAvailable = rootAvailable,
                checkCancellation = checkCancellation,
            )
        } else {
            null
        }

        // 死命令：虚拟屏未创建/启动失败时 resolveLaunchOutcome 返回 Blocked，绝不回退主屏。
        val finalDisplayId = when (val outcome = CanvasRoutingPolicy.resolveLaunchOutcome(launchPlan, launchedVirtualId)) {
            is CanvasRoutingPolicy.LaunchOutcome.Virtual -> {
                setActiveDisplayId(outcome.displayId)
                outcome.displayId
            }
            is CanvasRoutingPolicy.LaunchOutcome.Blocked -> return blockedLaunchResult("launch_app", outcome.reason)
            CanvasRoutingPolicy.LaunchOutcome.Main -> {
                checkCancellation()
                setActiveDisplayId(Display.DEFAULT_DISPLAY)
                context.startActivity(launchIntent)
                Display.DEFAULT_DISPLAY
            }
        }
        val finalCanvas = if (CanvasRoutingPolicy.isVirtualDisplay(finalDisplayId)) {
            CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY.wireName
        } else {
            CanvasRoutingPolicy.CanvasTarget.MAIN_DISPLAY.wireName
        }
        val canvasReason = if (finalCanvas == CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY.wireName) {
            launchPlan.reason
        } else if (launchPlan.target == CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY) {
            "virtual_create_failed"
        } else {
            launchPlan.reason
        }

        val verification = AppLaunchVerification.awaitWindow(
            packageName = app.packageName,
            displayId = finalDisplayId,
            query = { remainingMillis ->
                AgentAccessibilityService.current()?.observeNodeSnapshot(
                    maxNodes = 1,
                    displayId = finalDisplayId,
                    includeNodes = false,
                    timeoutMillis = remainingMillis,
                ) ?: AgentAccessibilityService.NodeSnapshotObservation(
                    status = AgentAccessibilityService.NodeSnapshotStatus.SERVICE_UNAVAILABLE,
                    snapshot = null,
                    window = null,
                )
            },
            checkCancellation = checkCancellation,
        )
        // 点击组合第4级保活：虚拟屏前台应用任务期间防误杀/速冻（root 只保活）。
        if (CanvasRoutingPolicy.isVirtualDisplay(finalDisplayId)) {
            RootForegroundKeepAlive.ensure(context, app.packageName, rootAvailable)
        }
        logger.info(
            "Agent local tool action=launch_app outcome=${verification.launchStatus} " +
                "canvas=$finalCanvas reason=$canvasReason display=$finalDisplayId " +
                "root=${RootAccess.state.value.status.name.lowercase()} " +
                "lsposed=${lsposedAvailable()}",
        )
        return JSONObject()
            .put("ok", true)
            .put("tool", "launch_app")
            .put("app_name", app.appName)
            .put("package_name", app.packageName)
            .put("canvas", finalCanvas)
            .put("canvas_reason", canvasReason)
            .apply {
                if (canvasReason == "virtual_create_failed") {
                    put(
                        "virtual_failure",
                        VirtualDisplayController.lastCreationFailureCode ?: "UNKNOWN",
                    )
                }
            }
            .put("display_id", finalDisplayId)
            .put("launch_status", verification.launchStatus)
            .put("window_observation", verification.toJson())
            .apply {
                if (!verification.confirmed) {
                    put("note", "启动请求已提交，但尚未确认目标窗口；请先观察当前画布，不要直接重放启动或点击")
                }
            }
            .toString()
    }

    fun presentToUser(args: JSONObject): String {
        takeoverBlocked()?.let { return it }
        val context = requireContext()
        val reason = args.optString("reason").trim()
        val vdSnapshot = VirtualDisplayController.snapshots.value
        val wasVirtual = vdSnapshot.active || CanvasRoutingPolicy.isVirtualDisplay(activeDisplayId())
        // 死命令例外只有用户明确要求/提示后确认的移交：未确认时不静默切主屏，先让 Agent 向用户说明并等待确认。
        if (wasVirtual && !CanvasRoutingPolicy.canPresentToMain(
                forceVirtualDisplay = forceVirtualDisplayLaunch(),
                confirmedByUser = args.optBoolean("confirmed_by_user", false),
            )
        ) {
            return JSONObject()
                .put("ok", false)
                .put("tool", "present_to_user")
                .put("code", "PRESENT_CONFIRMATION_REQUIRED")
                .put(
                    "message",
                    "尚未移交主屏：请先向用户说明要呈现的页面（如付款/验证码需用户操作）并等待用户明确确认，" +
                        "确认后再带 confirmed_by_user=true 调用 present_to_user；不要自行或静默切主屏",
                )
                .put("canvas", CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY.wireName)
                .put("display_id", vdSnapshot.displayId)
                .put("presented", false)
                .toString()
        }
        val presented = if (wasVirtual) {
            VirtualDisplayController.handoffToMainDisplay(context, rootAvailable)
        } else {
            true
        }
        // 移交失败时虚拟屏会话保留，路由也保持在虚拟屏，避免后续观察/操作误打主屏。
        if (!wasVirtual || presented) {
            setActiveDisplayId(Display.DEFAULT_DISPLAY)
        } else if (vdSnapshot.active) {
            setActiveDisplayId(vdSnapshot.displayId)
        }
        val ok = !wasVirtual || presented
        return JSONObject()
            .put("ok", ok)
            .put("tool", "present_to_user")
            .put(
                "canvas",
                if (ok) {
                    CanvasRoutingPolicy.CanvasTarget.MAIN_DISPLAY.wireName
                } else {
                    CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY.wireName
                },
            )
            .put("display_id", if (ok) Display.DEFAULT_DISPLAY else vdSnapshot.displayId)
            .put("presented", presented)
            .apply {
                if (!ok) {
                    put("code", "PRESENT_FAILED")
                    put("message", "未能将后台虚拟屏中的应用移交到物理主屏，应用仍保留在虚拟屏，可重试 present_to_user")
                }
                if (vdSnapshot.appName.isNotBlank()) put("app_name", vdSnapshot.appName)
                if (vdSnapshot.packageName.isNotBlank()) put("package_name", vdSnapshot.packageName)
                if (reason.isNotBlank()) put("reason", reason)
            }
            .toString()
    }

    /**
     * 点击组合第1级深链直达：能用 Intent/深链打开目标页面就直达，少点步。
     * 可选 package_name 把深链钉到目标应用，避免被其他应用截走；
     * 深链无人处理但已知目标包名时自动降级为打开该应用（仍走虚拟屏路由），
     * 不把 NO_ACTIVITY 红色失败抛给任务线，后续再用节点动作继续。
     */
    fun openUri(args: JSONObject): String {
        takeoverBlocked()?.let { return it }
        val uriText = args.optString("uri").trim()
        if (uriText.isBlank()) {
            return errorResult("INVALID_ARGUMENT", "uri 不能为空")
        }
        val uri = Uri.parse(uriText)
        if (uri.scheme.isNullOrBlank()) {
            return errorResult("INVALID_ARGUMENT", "uri 缺少 scheme")
        }
        val pinnedPackage = args.optString("package_name").trim().ifBlank { null }
        // app_direct 等调用方要求虚拟屏内直达时传 display=virtual，与 launch_app 同一路由策略；
        // 缺省 auto 保持既有行为（强制虚拟屏开启时本就一律虚拟屏）。
        val requestedDisplay = CanvasRoutingPolicy.RequestedDisplay.parse(
            args.optString("display", "auto"),
        ) ?: return errorResult("INVALID_ARGUMENT", "display 仅支持 auto、virtual 或 main")
        val context = requireContext()
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { pinnedPackage?.let { setPackage(it) } }
        val resolvedActivity = context.packageManager.resolveActivity(intent, 0)
        if (resolvedActivity == null) {
            if (pinnedPackage == null) {
                return errorResult("NO_ACTIVITY", "没有应用可以处理该 URI")
            }
            val degraded = launchApp(
                JSONObject()
                    .put("package_name", pinnedPackage)
                    .put("display", requestedDisplay.name.lowercase(Locale.ROOT)),
            )
            return runCatching {
                JSONObject(degraded)
                    .put("tool", "open_uri")
                    .put("click_level", 1)
                    .put("degraded_from_code", "NO_ACTIVITY")
                    .apply {
                        if (optBoolean("ok")) {
                            put("self_healed", true)
                            put(
                                "note",
                                "深链无人处理，已自动改为在虚拟屏打开目标应用；请观察屏幕后用节点动作继续",
                            )
                        }
                    }
                    .toString()
            }.getOrDefault(degraded)
        }
        val forceVirtual = forceVirtualDisplayLaunch()
        if ((forceVirtual || virtualDisplayEnabled()) && !rootAvailable()) {
            RootAccess.awaitOrRetryIfPreviouslyGranted(context)
        }
        val resolvedPkg = resolvedActivity.activityInfo?.packageName
        val mainForegroundPkg = AgentAccessibilityService.current()?.currentPackageName(Display.DEFAULT_DISPLAY)
        val launchPlan = CanvasRoutingPolicy.decideLaunchPlan(
            virtualDisplayEnabled = virtualDisplayEnabled(),
            backendAvailable = VirtualDisplayController.isBackendAvailable(rootAvailable(), lsposedAvailable()),
            requested = requestedDisplay,
            targetPackage = resolvedPkg,
            foregroundPackageOnMainDisplay = mainForegroundPkg,
            ownPackage = context.packageName,
            forceVirtualDisplay = forceVirtual,
        )
        if (launchPlan.blocked) {
            return blockedLaunchResult("open_uri", launchPlan.reason)
        }
        val virtualId = if (launchPlan.target == CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY) {
            VirtualDisplayController.openUriOnVirtualDisplay(
                context = context,
                intent = intent,
                targetLabel = uri.host ?: uri.scheme.orEmpty(),
                packageName = resolvedPkg.orEmpty(),
                rootAvailable = rootAvailable,
                checkCancellation = checkCancellation,
            )
        } else {
            null
        }
        val finalDisplayId = when (val outcome = CanvasRoutingPolicy.resolveLaunchOutcome(launchPlan, virtualId)) {
            is CanvasRoutingPolicy.LaunchOutcome.Virtual -> {
                setActiveDisplayId(outcome.displayId)
                outcome.displayId
            }
            is CanvasRoutingPolicy.LaunchOutcome.Blocked -> return blockedLaunchResult("open_uri", outcome.reason)
            CanvasRoutingPolicy.LaunchOutcome.Main -> {
                checkCancellation()
                setActiveDisplayId(Display.DEFAULT_DISPLAY)
                context.startActivity(intent)
                Display.DEFAULT_DISPLAY
            }
        }
        val finalCanvas = if (CanvasRoutingPolicy.isVirtualDisplay(finalDisplayId)) {
            CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY.wireName
        } else {
            CanvasRoutingPolicy.CanvasTarget.MAIN_DISPLAY.wireName
        }
        val canvasReason = if (finalCanvas == CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY.wireName) {
            launchPlan.reason
        } else if (launchPlan.target == CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY) {
            "virtual_create_failed"
        } else {
            launchPlan.reason
        }
        if (CanvasRoutingPolicy.isVirtualDisplay(finalDisplayId)) {
            resolvedPkg?.let { RootForegroundKeepAlive.ensure(context, it, rootAvailable) }
        }
        val verification = resolvedPkg?.takeIf { it.isNotBlank() }?.let { pkg ->
            AppLaunchVerification.awaitWindow(
                packageName = pkg,
                displayId = finalDisplayId,
                query = { remainingMillis ->
                    AgentAccessibilityService.current()?.observeNodeSnapshot(
                        maxNodes = 1,
                        displayId = finalDisplayId,
                        includeNodes = false,
                        timeoutMillis = remainingMillis,
                    ) ?: AgentAccessibilityService.NodeSnapshotObservation(
                        status = AgentAccessibilityService.NodeSnapshotStatus.SERVICE_UNAVAILABLE,
                        snapshot = null,
                        window = null,
                    )
                },
                checkCancellation = checkCancellation,
            )
        }
        logger.info(
            "Agent local tool action=open_uri outcome=${verification?.launchStatus ?: "started"} " +
                "canvas=$finalCanvas reason=$canvasReason",
        )
        return JSONObject()
            .put("ok", true)
            .put("tool", "open_uri")
            .put("click_level", 1)
            .put("scheme", uri.scheme?.lowercase(Locale.ROOT))
            .apply { resolvedPkg?.let { put("package_name", it) } }
            .put("canvas", finalCanvas)
            .put("canvas_reason", canvasReason)
            .apply {
                verification?.let {
                    put("launch_status", it.launchStatus)
                    put("window_observation", it.toJson())
                    if (!it.confirmed) {
                        put("note", "深链请求已提交，但尚未确认目标窗口；请先观察当前画布，不要直接重放深链或点击")
                    }
                }
            }
            .apply {
                if (canvasReason == "virtual_create_failed") {
                    put(
                        "virtual_failure",
                        VirtualDisplayController.lastCreationFailureCode ?: "UNKNOWN",
                    )
                }
            }
            .put("display_id", finalDisplayId)
            .also { result ->
                if (uri.scheme.equals("https", true)) {
                    result.put("display_uri", uriText)
                }
            }
            .toString()
    }

    /** 死命令阻断结果：未在任何画布启动，尤其没有回退/切换物理主屏。 */
    private fun blockedLaunchResult(tool: String, reason: String): String {
        val (code, message) = when (reason) {
            "forced_virtual_disabled" -> "VIRTUAL_DISPLAY_DISABLED" to
                "后台虚拟屏已关闭，而「打开应用强制走虚拟屏」开启中：本次未打开应用、未切换主屏。" +
                    "请提示用户开启后台虚拟屏，或在设置中关闭强制虚拟屏开关后再试"
            "forced_backend_unavailable" -> "VIRTUAL_DISPLAY_UNAVAILABLE" to
                "虚拟屏后端不可用（需要 Root 或 LSPosed），而「打开应用强制走虚拟屏」开启中：" +
                    "本次未打开应用、未回退主屏，请停下向用户说明"
            "forced_main_only_package" -> "VIRTUAL_DISPLAY_REQUIRED" to
                "目标是桌面/SystemUI 等主屏专属界面，不能在虚拟屏打开；强制虚拟屏开启中，不为它切换主屏，本次未执行"
            else -> "VIRTUAL_DISPLAY_CREATE_FAILED" to
                "虚拟屏创建或虚拟屏启动失败，而「打开应用强制走虚拟屏」开启中：" +
                    "本次未打开应用、绝不回退主屏，请停下向用户说明失败原因，不要改用主屏或终端 am start 重试"
        }
        logger.info("Agent local tool action=$tool outcome=blocked reason=$reason")
        return JSONObject()
            .put("ok", false)
            .put("tool", tool)
            .put("code", code)
            .put("message", message)
            .put("canvas", CanvasRoutingPolicy.CanvasTarget.VIRTUAL_DISPLAY.wireName)
            .put("canvas_reason", reason)
            .put("forced_virtual_display", true)
            .apply {
                if (reason == "virtual_create_failed") {
                    put("virtual_failure", VirtualDisplayController.lastCreationFailureCode ?: "UNKNOWN")
                }
            }
            .toString()
    }

    private fun findAppByPackage(packageName: String): AppInfo? =
        installedLauncherApps().firstOrNull { it.packageName == packageName }

    private fun findAppsByName(query: String, includeSystem: Boolean): List<AppInfo> {
        val normalizedQuery = query.normalized()
        return installedLauncherApps()
            .asSequence()
            .filter { includeSystem || !it.isSystemApp }
            .mapNotNull { app ->
                val score = app.matchScore(query, normalizedQuery)
                if (score == Int.MAX_VALUE) null else score to app
            }
            .sortedWith(compareBy<Pair<Int, AppInfo>> { it.first }.thenBy { it.second.appName })
            .map { it.second }
            .toList()
    }

    private fun AppInfo.matchScore(rawQuery: String, normalizedQuery: String): Int {
        val normalizedName = appName.normalized()
        val normalizedPackage = packageName.normalized()
        return when {
            packageName.equals(rawQuery, ignoreCase = true) -> 0
            appName.equals(rawQuery, ignoreCase = true) -> 1
            normalizedName == normalizedQuery -> 2
            normalizedPackage.contains(normalizedQuery) -> 3
            normalizedName.contains(normalizedQuery) -> 4
            else -> Int.MAX_VALUE
        }
    }

    private fun installedLauncherApps(): List<AppInfo> {
        val context = requireContext()
        val packageManager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = packageManager.queryIntentActivities(
            intent,
            PackageManager.ResolveInfoFlags.of(0L),
        )
        val apps = linkedMapOf<String, AppInfo>()
        resolveInfos.forEach { resolveInfo ->
            val activityInfo = resolveInfo.activityInfo ?: return@forEach
            val applicationInfo = activityInfo.applicationInfo ?: return@forEach
            val packageName = applicationInfo.packageName ?: return@forEach
            val appName = resolveInfo.loadLabel(packageManager).toString().trim()
                .takeIf { it.isNotBlank() }
                ?: packageName
            apps.putIfAbsent(
                packageName,
                AppInfo(
                    packageName = packageName,
                    appName = appName,
                    isSystemApp = applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                ),
            )
        }
        return apps.values.toList()
    }

    private fun List<AppInfo>.toJsonArray(): JSONArray =
        JSONArray().also { array ->
            forEach { app ->
                array.put(
                    JSONObject()
                        .put("app_name", app.appName)
                        .put("package_name", app.packageName)
                        .put("is_system_app", app.isSystemApp),
                )
            }
        }

    /**
     * 用户接管虚拟屏期间，启动/跳转/移交都会抢走用户正在操作的画面，
     * 一律拦截（接管入口已暂停 Agent，本闸覆盖在途/子代理调用）。
     */
    private fun takeoverBlocked(): String? {
        val vd = VirtualDisplayController.snapshots.value
        return if (VirtualDisplayTakeoverPolicy.agentMutationBlocked(
                userControlling = vd.userControlling,
                controllingDisplayId = vd.displayId,
                targetDisplayId = vd.displayId,
            )
        ) {
            errorResult(
                "USER_TAKEOVER",
                "用户正在手动接管虚拟屏，本次启动/跳转/移交未执行。" +
                    "请等待用户交还（再长按舞台或点「继续」）后，先重新观察屏幕再继续操作",
            )
        } else {
            null
        }
    }

    private fun String.normalized(): String = trim().lowercase(Locale.ROOT)

    private fun errorResult(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()

    private data class AppInfo(
        val packageName: String,
        val appName: String,
        val isSystemApp: Boolean = false,
    )
}
