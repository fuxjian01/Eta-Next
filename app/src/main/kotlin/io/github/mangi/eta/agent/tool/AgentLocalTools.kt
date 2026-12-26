package io.github.mangi.eta.agent.tool

import android.content.Context
import android.view.Display
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.agent.appfunctions.AppFunctionsTool
import io.github.mangi.eta.agent.browser.AgentBrowserSession
import io.github.mangi.eta.agent.context.PersonalSearchTools
import io.github.mangi.eta.agent.deliverable.DeliverableToolCatalog
import io.github.mangi.eta.agent.deliverable.DeliverableToolExecutor
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.device.DeviceControlUnavailableException
import io.github.mangi.eta.agent.device.LocalNetworkPermission
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.device.RootShellDeviceController
import io.github.mangi.eta.agent.media.ModelImageBudget
import io.github.mangi.eta.agent.model.AgentScreenObservationContract
import io.github.mangi.eta.agent.model.AgentSensitiveToolPolicy
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentPhoneToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentAppContext
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.GuiControlCoordinator
import io.github.mangi.eta.agent.skill.PublicGitHubSkillSource
import io.github.mangi.eta.agent.skill.SkillIndexService
import io.github.mangi.eta.agent.skill.SkillLoader
import io.github.mangi.eta.agent.skill.SkillPackageInstaller
import io.github.mangi.eta.agent.skill.SkillResourceReader
import io.github.mangi.eta.agent.question.AgentUserQuestionToolCatalog
import io.github.mangi.eta.agent.cloudlink.CloudLinkToolCatalog
import io.github.mangi.eta.agent.cloudlink.CloudLinkToolExecutor
import io.github.mangi.eta.agent.quark.QuarkToolCatalog
import io.github.mangi.eta.agent.quark.QuarkToolExecutor
import io.github.mangi.eta.agent.question.UserQuestionToolExecutor
import io.github.mangi.eta.agent.tasklist.AgentTaskListToolCatalog
import io.github.mangi.eta.agent.tasklist.TaskListToolExecutor
import io.github.mangi.eta.agent.terminal.DetachedTaskSupervisor
import io.github.mangi.eta.agent.terminal.RootShellTerminalController
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.linux.CustomLinuxTools
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.agent.tool.chat.AgentImageTools
import io.github.mangi.eta.agent.tool.device.ActiveDisplayUnavailableException
import io.github.mangi.eta.agent.tool.device.AgentStructuredDeviceTools
import io.github.mangi.eta.agent.tool.device.AppLaunchTools
import io.github.mangi.eta.agent.tool.device.DeviceContextTool
import io.github.mangi.eta.agent.inspect.AppInspectTool
import io.github.mangi.eta.agent.inspect.AppInspectSettings
import io.github.mangi.eta.agent.artseek.ArtseekRuntime
import io.github.mangi.eta.agent.tool.device.GuiInteractionTools
import io.github.mangi.eta.agent.tool.device.InvalidToolArgumentException
import io.github.mangi.eta.agent.web.AgentWebTools
import io.github.mangi.eta.agent.web.WebHttpTransport
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.core.humanFailureReason
import io.github.mangi.eta.data.repository.AgentMemoryException
import io.github.mangi.eta.data.repository.AgentMemoryMutation
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.AgentMemoryWriteResult
import io.github.mangi.eta.data.repository.WebToolsSettingsRepository
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.json.JSONObject

internal class AgentLocalTools(
    private val context: Context,
    private val logger: AgentLogger,
    private val browserRunId: String = "",
    private val browserToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS)
    },
    private val terminalToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS)
    },
    private val deviceDirectToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS)
    },
    private val deviceSensitiveReadToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS)
    },
    private val deviceSensitiveActionToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS)
    },
    private val memoryToolsEnabled: () -> Boolean = {
        runBlocking { AgentMemoryRepository.isEnabled() }
    },
    private val memoryWritable: Boolean = true,
    private val screenshotExcludedPackages: () -> Set<String> = { emptySet() },
    private val screenObservationProvider: (
        (AgentScreenObservationContract.Options) -> RootShellDeviceController.Observation
    )? = null,
    private val beforeToolExecution: (String) -> ToolExecutionDecision = {
        ToolExecutionDecision.Allow
    },
    skillIndexService: SkillIndexService? = null,
    skillLoader: SkillLoader? = null,
    skillResourceReader: SkillResourceReader? = null,
    githubSkillSource: PublicGitHubSkillSource? = null,
    skillPackageInstaller: SkillPackageInstaller? = null,
    runAvailableSkillIds: Set<String> = emptySet(),
    pendingSkillConflict: PendingSkillConflictCapability? = null,
    private val rootAvailable: () -> Boolean = { RootAccess.isGranted },
    private val virtualDisplayEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED)
    },
    private val forceVirtualDisplayLaunch: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_FORCE_VIRTUAL_DISPLAY_LAUNCH)
    },
    private val isToolEnabled: (String) -> Boolean = {
        Prefs.isToolEnabled(it)
    },
    private val lsposedAvailable: () -> Boolean = { EtaApp.serviceInstance != null },
    private val guiControl: GuiControlCoordinator.RunControl? = null,
    private val imageBudgetProvider: () -> ModelImageBudget = { ModelImageBudget.DEFAULT },
    browserSession: AgentBrowserSession? = null,
    terminalExecutionContextOverride: TerminalExecutionContext? = null,
    contextWindow: Int? = null,
) : AgentModelClient.ToolExecutor, AutoCloseable {

    private val closed = AtomicBoolean(false)

    @Volatile
    private var activeDisplayId: Int = Display.DEFAULT_DISPLAY

    private val browserSessionRef = lazy { browserSession ?: AgentBrowserSession() }
    private val deviceController = RootShellDeviceController(logger, screenshotExcludedPackages, rootAvailable, isClosed = closed::get)
    private val rootCommandExecutor = BoundedRootCommandExecutor(logger, rootAvailable = rootAvailable)
    private val appFunctionsTool = AppFunctionsTool(
        context = context,
        root = rootCommandExecutor,
        rootAvailable = rootAvailable,
    )
    private val structuredDeviceTools = AgentStructuredDeviceTools(
        context = context,
        logger = logger,
        root = rootCommandExecutor,
        rootAvailable = rootAvailable,
        foregroundAction = ::executeForegroundIntent,
        forceVirtualDisplayLaunch = forceVirtualDisplayLaunch,
        setActiveDisplayId = { activeDisplayId = it },
    )
    private val imageTools = AgentImageTools(context, rootCommandExecutor, rootAvailable, imageBudgetProvider)
    private val appInspectTool = AppInspectTool(context, logger, rootCommandExecutor, rootAvailable)
    private val webTools = AgentWebTools(
        transport = WebHttpTransport(AgentHttpClient.client),
        localNetworkAccess = { LocalNetworkPermission.accessState(context).name.lowercase(Locale.ROOT) },
        runtimeConfig = { runBlocking { WebToolsSettingsRepository.resolveRuntimeConfig(context) } },
    )
    val terminalExecutionContext = terminalExecutionContextOverride ?: TerminalExecutionContext.capture(context)
    private val terminalController = RootShellTerminalController(
        logger = logger,
        rootAvailable = rootAvailable,
        executionContext = terminalExecutionContext,
        backgroundJobs = TerminalRuntime.backgroundJobs(context),
        detachedSupervisor = DetachedTaskSupervisor(
            logger = logger,
            recordsFile = DetachedTaskSupervisor.defaultRecordsFile(context),
            linuxRootfsPath = terminalExecutionContext.linuxRootfsPath,
            linuxSharedMountsProvider = { SharedFolderMounts.current() },
            rootAvailable = rootAvailable,
        ),
        linuxSharedMountsProvider = { SharedFolderMounts.current() },
        forceVirtualDisplayLaunch = forceVirtualDisplayLaunch,
        contextWindow = contextWindow,
        fileCheckpointRoot = io.github.mangi.eta.agent.checkpoint.FileCheckpointStore
            .rootDir(context.filesDir),
        fileCheckpointRunId = browserRunId,
    )
    private val guiTools = GuiInteractionTools(
        context = context,
        logger = logger,
        deviceController = deviceController,
        screenObservationProvider = screenObservationProvider,
        requireContext = ::requireContext,
        activeDisplayId = { activeDisplayId },
        setActiveDisplayId = { activeDisplayId = it },
        isClosed = closed::get,
        checkCancellation = ::checkCancellation,
        forceVirtualDisplayLaunch = forceVirtualDisplayLaunch,
        nativeInspectProvider = { pkg, displayId ->
            appInspectTool.execute(
                JSONObject()
                    .put("action", "view_tree")
                    .apply { if (pkg.isNotBlank()) put("package_name", pkg) }
                    .put("display_id", displayId),
                // 不传 max_nodes：透视分批自动取全（2.2.1）。
            )
        },
    )
    private val appLaunchTools = AppLaunchTools(
        logger = logger,
        requireContext = ::requireContext,
        rootAvailable = rootAvailable,
        virtualDisplayEnabled = virtualDisplayEnabled,
        forceVirtualDisplayLaunch = forceVirtualDisplayLaunch,
        lsposedAvailable = lsposedAvailable,
        activeDisplayId = { activeDisplayId },
        setActiveDisplayId = { activeDisplayId = it },
        checkCancellation = ::checkCancellation,
    )
    private val skillTools = AgentSkillTools(
        skillIndexService = skillIndexService,
        skillLoader = skillLoader,
        skillResourceReader = skillResourceReader,
        githubSkillSource = githubSkillSource,
        skillPackageInstaller = skillPackageInstaller,
        runAvailableSkillIds = runAvailableSkillIds,
        pendingSkillConflict = pendingSkillConflict,
        isClosed = closed::get,
    )

    /** Artseek runtime_inspect 执行：同 app_inspect 准入（默认关/黑名单/自身拦截），
     * selfcheck 允许对自身校准；高级动作需高级档。 */
    private fun executeRuntimeInspect(args: org.json.JSONObject): org.json.JSONObject {
        fun fail(code: String, msg: String) = org.json.JSONObject()
            .put("ok", false).put("tool", "runtime_inspect")
            .put("error", org.json.JSONObject().put("code", code).put("message", msg))
        val state = AppInspectSettings.read()
        if (!state.enabled) return fail("APP_INSPECT_DISABLED", "应用运行时透视未开启，请在设置里打开")
        val action = args.optString("action")
        val advancedActions = setOf("instances", "dumpobj", "whorefs", "strsearch", "query", "batch")
        if (action in advancedActions && !state.advanced) {
            return fail("APP_INSPECT_ADVANCED_REQUIRED", "该动作需在透视设置开启高级档")
        }
        // 目标缺失/应用名/误传自身时自动落虚拟屏前台，绝不默认自身被拦后盲重试。
        val pkg = if (action == "selfcheck") args.optString("package_name").trim()
            else io.github.mangi.eta.agent.inspect.InspectTargetResolver.resolve(context, args)
        if (action != "selfcheck" && action != "ping" && action != "calibrate" &&
            pkg.isBlank() && args.optInt("pid", 0) <= 0
        ) {
            return fail(
                "APP_NOT_IN_FOREGROUND",
                "没找到可透视的目标应用：请先在虚拟屏打开目标应用（如 QQ）再透视，" +
                    "或显式传 package_name=目标包名；不要传 io.github.mangi.eta，不要用终端找 pid，不要重复同一调用",
            )
        }
        if (pkg.isNotBlank()) args.put("package_name", pkg)
        if (action != "selfcheck" && pkg.isNotBlank()) {
            AppInspectSettings.denialReason(state, pkg, context.packageName)?.let {
                return fail("APP_INSPECT_BLOCKED", it)
            }
        }
        return runCatching { ArtseekRuntime.execute(context, rootCommandExecutor, args) }
            .getOrElse { fail("RUNTIME_INSPECT_FAILED", (it.message ?: "运行时透视失败") + "；下一步：确认目标应用在虚拟屏前台、透视已开启且 Root 可用后只重试一次，不要盲重试") }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        guiTools.clearObservation()
        if (browserSessionRef.isInitialized()) browserSessionRef.value.interruptAgentAction(browserRunId)
        webTools.close()
        terminalController.interruptAll()
        deviceController.close()
        appFunctionsTool.close()
        rootCommandExecutor.close()
        skillTools.close()
        guiControl?.close()
    }

    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        if (closed.get()) throw AgentRunCancelledException()
        val control = guiControl
        return if (control != null && AgentToolRequirements.requiresGuiControl(toolCall.name)) {
            control.withAction { generation -> executeLocal(toolCall, generation) }
        } else {
            executeLocal(toolCall, null)
        }
    }

    private fun executeLocal(
        toolCall: AgentModelClient.ToolCall,
        guiGeneration: Long?,
    ): AgentModelClient.ToolResult =
        runCatching {
            if (closed.get()) throw AgentRunCancelledException()
            val rawArgs = JSONObject(toolCall.argumentsJson.ifBlank { "{}" })
            val resolved = when (val resolution = AgentConsolidatedTools.resolve(toolCall.name, rawArgs)) {
                is AgentConsolidatedTools.Resolution.Matched -> resolution
                is AgentConsolidatedTools.Resolution.InvalidSelector -> {
                    if (!isToolEnabled(toolCall.name)) {
                        return@runCatching AgentModelClient.ToolResult(
                            content = errorResult("TOOL_DISABLED", "工具 ${toolCall.name} 已在工具列表中关闭，本次未执行"),
                            sensitive = AgentSensitiveToolPolicy.isSensitive(toolCall.name, toolCall.argumentsJson),
                        )
                    }
                    return@runCatching textResult(errorResult("INVALID_ARGUMENT", resolution.message))
                }
            }
            val effectiveName = resolved.legacyName
            val args = resolved.legacyArgs
            if (AgentToolRequirements.find(effectiveName) != null &&
                AgentToolRequirements.rootDenied(effectiveName, args, rootAvailable())
            ) {
                return@runCatching textResult(errorResult("ROOT_REQUIRED", "此操作需要 Root 授权，本次未执行"))
            }
            if (!isToolEnabled(toolCall.name) || (effectiveName != toolCall.name && !isToolEnabled(effectiveName))) {
                return@runCatching AgentModelClient.ToolResult(
                    content = errorResult("TOOL_DISABLED", "工具 ${toolCall.name} 已在工具列表中关闭，本次未执行"),
                    sensitive = AgentSensitiveToolPolicy.isSensitive(toolCall.name, toolCall.argumentsJson),
                )
            }
            deviceToolPermissionError(effectiveName)?.let { return@runCatching it }
            memoryToolPermissionError(effectiveName)?.let { return@runCatching it }
            if (guiGeneration != null && !guiTools.matchesGeneration(guiGeneration)) {
                guiTools.clearObservation()
                if (AgentToolRequirements.requiresFreshObservation(effectiveName)) {
                    // 操作权变化（任务重启/插话转向/用户接管后恢复）使旧观察失效。
                    // 不再把 NO_OBSERVATION 抛给模型让它踩坑重试：工具层先自动补一次
                    // 轻量观察（只读 UI 树）刷新快照，再继续执行原动作，用户无感。
                    val observed = guiTools.observeScreen(JSONObject(), guiGeneration)
                    val observedJson = runCatching { JSONObject(observed.content) }.getOrNull()
                    if (observedJson?.optBoolean("ok") != true) {
                        // 自动观察本身失败（如虚拟屏已关闭/无障碍不可用）才如实返回。
                        return@runCatching observed
                    }
                    val usesElementIndex = effectiveName in setOf(
                        "tap_element", "long_press_element", "scroll_element",
                    ) && (args.has("index") || args.has("observation_id"))
                    if (usesElementIndex) {
                        // 旧元素编号在新快照里可能指向别的元素，绝不盲点：
                        // 返回新观察让模型按新 observation_id 重新选元素，本次不执行旧编号。
                        observedJson
                            .put("auto_observed", true)
                            .put(
                                "note",
                                "手机操作权已变化，已自动重新观察当前页面；旧元素编号失效，" +
                                    "请按本次 observation_id 重新选择元素再操作",
                            )
                        return@runCatching AgentModelClient.ToolResult(
                            content = observedJson.toString(),
                            images = observed.images,
                        )
                    }
                    // 坐标/通用动作（swipe/scroll/tap/press_key/type_text 等）：
                    // 快照已刷新，落到下方正常执行原动作。
                }
            }
            val preparation = if (AgentToolRequirements.hasForegroundIntentFallback(effectiveName)) {
                ToolExecutionDecision.Allow
            } else {
                beforeToolExecution(effectiveName)
            }
            when (val decision = preparation) {
                ToolExecutionDecision.Allow -> Unit
                is ToolExecutionDecision.Reject -> {
                    if (decision.code.startsWith("ACCESSIBILITY_")) guiTools.clearObservation()
                    return@runCatching textResult(
                        errorResult(
                            code = decision.code,
                            message = decision.message,
                        ),
                    )
                }
            }
            when (effectiveName) {
                "get_current_context" -> textResult(DeviceContextTool.current(context))
                "search_apps" -> textResult(appLaunchTools.searchApps(args))
                "launch_app" -> {
                    guiTools.clearObservation()
                    textResult(appLaunchTools.launchApp(args))
                }
                "present_to_user" -> {
                    guiTools.clearObservation()
                    textResult(appLaunchTools.presentToUser(args))
                }
                "open_uri" -> {
                    guiTools.clearObservation()
                    textResult(appLaunchTools.openUri(args))
                }
                AppFunctionsTool.TOOL_NAME -> {
                    val action = args.optString("action").trim().lowercase(Locale.ROOT)
                    when {
                        action == "list" && !deviceDirectToolsEnabled() ->
                            textResult(errorResult("DEVICE_DIRECT_TOOLS_DISABLED", "请先启用设备直达工具"))
                        action == "execute" && !deviceSensitiveActionToolsEnabled() ->
                            textResult(errorResult("DEVICE_SENSITIVE_ACTION_TOOLS_DISABLED", "请先允许敏感设备操作"))
                        !deviceDirectToolsEnabled() && !deviceSensitiveActionToolsEnabled() ->
                            textResult(errorResult("DEVICE_DIRECT_TOOLS_DISABLED", "请先启用设备工具权限"))
                        else -> textResult(appFunctionsTool.executeTool(args))
                    }
                }
                "browser_use" -> browserUse(args, toolCall.id)
                "web_search", "image_search", "fetch_url" -> {
                    if (!browserToolsEnabled()) textResult(errorResult("BROWSER_TOOLS_DISABLED", "请先启用网页搜索、读取与浏览器工具"))
                    else textResult(webTools.execute(effectiveName, args))
                }
                "observe_screen" -> guiTools.observeScreen(args, guiGeneration)
                "release_gui" -> {
                    guiTools.clearObservation()
                    guiControl?.release()
                    textResult(JSONObject().put("ok", true).put("tool", "release_gui").toString())
                }
                "tap" -> guiTools.afterAction(guiTools.tap(args))
                "tap_area" -> guiTools.afterAction(guiTools.tapArea(args))
                "tap_element" -> guiTools.afterAction(guiTools.tapElement(args))
                "long_press" -> guiTools.afterAction(guiTools.longPress(args))
                "long_press_element" -> guiTools.afterAction(guiTools.longPressElement(args))
                "swipe" -> guiTools.afterAction(guiTools.swipe(args))
                "scroll" -> guiTools.afterAction(guiTools.scroll(args))
                "scroll_element" -> guiTools.afterAction(guiTools.scrollElement(args))
                "type_text" -> guiTools.afterAction(guiTools.typeText(args))
                // 旧会话或旧入口仍可能请求这些工具名；保留执行路径，但不再出现在模型目录里。
                "input_text" -> guiTools.afterAction(guiTools.inputText(args))
                "replace_text" -> guiTools.afterAction(guiTools.replaceText(args))
                "clear_text" -> guiTools.afterAction(guiTools.clearText(args))
                "set_clipboard" -> textResult(guiTools.setClipboard(args))
                "get_clipboard" -> textResult(guiTools.getClipboard())
                "paste_text" -> guiTools.afterAction(guiTools.pasteText(args))
                "press_key" -> guiTools.afterAction(guiTools.pressKey(args))
                "gui_batch" -> guiTools.afterAction(guiTools.guiBatch(args), observeEvenIfFailed = true)
                "wait" -> textResult(guiTools.waitMs(args))
                "wait_for_text" -> textResult(guiTools.waitForText(args))
                "wait_for_package" -> textResult(guiTools.waitForPackage(args))
                "open_system_panel" -> textResult(guiTools.openSystemPanel(args))
                "app_inspect" -> AgentModelClient.ToolResult(
                    content = appInspectTool.execute(args).toString(),
                    sensitive = true,
                )
                "runtime_inspect" -> AgentModelClient.ToolResult(
                    content = executeRuntimeInspect(args).toString(),
                    sensitive = true,
                )
                in DEVICE_TOOL_NAMES ->
                    structuredDeviceTools.execute(effectiveName, args)
                        ?: textResult(errorResult("UNKNOWN_TOOL", "未知设备工具"))
                "read_image" -> fileVisionTool { imageTools.readImage(args) }
                in AgentTerminalToolCatalog.names -> textResult(
                    terminalTool {
                        if (effectiveName == "terminal" && args.optString("action").equals("check_root", ignoreCase = true)) {
                            checkRoot()
                        } else if (effectiveName == "terminal" &&
                            args.optString("action").lowercase() in setOf("build", "build_status")
                        ) {
                            buildOrchestrated(args)
                        } else {
                            terminalController.executeTool(effectiveName, args)
                        }
                    },
                )
                in AgentFileToolCatalog.names -> terminalToolResult { terminalController.fileToolResult(effectiveName, args) }
                "memory_get" -> textResult(memoryGet(args))
                "memory_write" -> textResult(memoryWrite(args))
                "app_knowledge" -> textResult(appKnowledgeTools(guiGeneration).knowledge(args))
                "app_direct" -> textResult(appKnowledgeTools(guiGeneration).direct(args))
                "app_knowledge_record" -> textResult(appKnowledgeTools(guiGeneration).record(args))
                "skills_generate" -> textResult(skillTools.generate(args))
                "skills_delete" -> textResult(skillTools.delete(args))
                "skills_list" -> textResult(skillTools.list(args))
                "skills_read" -> textResult(skillTools.read(args))
                "skills_read_resource" -> textResult(skillTools.readResource(args))
                "skills_list_curated" -> textResult(skillTools.listCurated())
                "skills_inspect_github" -> textResult(skillTools.inspectGitHub(args))
                "skills_install_from_github" -> textResult(skillTools.installFromGitHub(args))
                AgentTaskListToolCatalog.TOOL_NAME -> TaskListToolExecutor.execute(args)
                DeliverableToolCatalog.TOOL_NAME -> DeliverableToolExecutor.execute(context, args)
                QuarkToolCatalog.TOOL_NAME -> QuarkToolExecutor.execute(context, args)
                CloudLinkToolCatalog.TOOL_NAME -> CloudLinkToolExecutor.execute(context, args)
                AgentUserQuestionToolCatalog.TOOL_NAME -> UserQuestionToolExecutor.execute(args)
                else -> CustomLinuxTools.find(effectiveName)?.let { tool ->
                    // 自定义 Linux 工具：参数引用后代入模板，交给 terminal 在 Linux 环境执行，
                    // 输出上限、超时与虚拟屏启动拦截同 terminal；terminal 被禁用时不执行。
                    if (!isToolEnabled("terminal")) {
                        textResult(errorResult("TOOL_DISABLED", "工具 terminal 已在工具列表中关闭，本次未执行"))
                    } else {
                        when (val rendered = CustomLinuxTools.render(tool, args)) {
                            is CustomLinuxTools.Rendered.Invalid ->
                                textResult(errorResult("INVALID_ARGUMENT", rendered.message))
                            is CustomLinuxTools.Rendered.Command -> textResult(
                                terminalTool {
                                    terminalController.executeTool(
                                        "terminal",
                                        CustomLinuxTools.terminalArguments(tool, rendered.command),
                                    )
                                },
                            )
                        }
                    }
                } ?: textResult(
                    errorResult(
                        code = "UNKNOWN_TOOL",
                        message = "未知工具：${toolCall.name}",
                    ),
                )
            }
        }.getOrElse { throwable ->
            if (throwable is AgentRunCancelledException) throw throwable
            // 通用兜底也带 tool/method/人话原因，绝不裸 TOOL_ERROR（E-006）：
            // app_direct 等工具在分发前（权限/入口窗/代次观察）抛异常时同样适用。
            val appKnowledgeMethod = when (toolCall.name) {
                "app_direct" -> "none"
                "app_knowledge_record" -> "record"
                "app_knowledge" -> "query"
                else -> null
            }
            textResult(
                JSONObject()
                    .put("ok", false)
                    .put("tool", toolCall.name)
                    .apply {
                        appKnowledgeMethod?.let { put("method", it) }
                        if (toolCall.name == "app_direct") {
                            put("canvas", "virtual")
                            put("do_not_retry_same_path", true)
                            put(
                                "self_heal_alternative",
                                "不要重试 app_direct；改走虚拟屏手动路径：" +
                                    "launch_app（display=virtual）打开应用后 observe_screen，" +
                                    "点搜索、输入对象名、点用户标签与目标卡片，绝不切主屏",
                            )
                        }
                    }
                    .put(
                        "code",
                        when {
                            throwable is InvalidToolArgumentException ||
                                throwable is JSONException -> "INVALID_ARGUMENT"
                            throwable is DeviceControlUnavailableException ->
                                "ACCESSIBILITY_UNAVAILABLE"
                            throwable is ActiveDisplayUnavailableException ->
                                "DISPLAY_UNAVAILABLE"
                            toolCall.name == "app_direct" -> "APP_DIRECT_FAILED"
                            toolCall.name == "app_knowledge_record" -> "RECORD_FAILED"
                            toolCall.name == "app_knowledge" -> "APP_KNOWLEDGE_FAILED"
                            else -> "TOOL_ERROR"
                        },
                    )
                    .put(
                        "message",
                        // 混淆构建下异常 message 可能是不透明代号（如 ph0），禁止直接外露。
                        when (toolCall.name) {
                            "app_direct" ->
                                "直达未执行（${throwable.humanFailureReason()}），未切主屏；" +
                                    "不要重试 app_direct，改走虚拟屏手动路径：" +
                                    "launch_app（display=virtual）打开应用后 observe_screen，" +
                                    "点搜索、输入对象名、点用户标签与目标卡片"
                            "app_knowledge_record" ->
                                "成功路径未落盘（${throwable.humanFailureReason()}）；" +
                                    "可稍后重试 app_knowledge_record"
                            else -> throwable.message?.takeIf {
                                it.length >= 8 && it.any { ch -> ch == ' ' || ch.code > 127 }
                            } ?: "工具 ${toolCall.name} 执行失败，请换一种方式重试或先观察当前状态"
                        },
                    )
                    .toString(),
            )
        }.let { result ->
            if (result.sensitive || !runCatching {
                AgentSensitiveToolPolicy.isSensitive(toolCall.name, toolCall.argumentsJson)
            }.getOrDefault(false)) {
                result
            } else {
                result.copy(sensitive = true)
            }
        }

    /** 应用知识/直达执行器：按本次 guiGeneration 构造，复用既有虚拟屏启动与节点工具。 */
    private fun appKnowledgeTools(guiGeneration: Long?): AppKnowledgeTools =
        AppKnowledgeTools(
            // 用运行时传入的 applicationContext，不走反射 currentApplication：
            // 反射拿到的 Context 可能属其他进程，assets/filesDir 会对不上导致直达/记录失败。
            context = context.applicationContext ?: context,
            device = object : AppDirectDevice {
                override fun launchApp(args: JSONObject): String = appLaunchTools.launchApp(args)
                override fun openUri(args: JSONObject): String = appLaunchTools.openUri(args)
                override fun observeScreen(
                    args: JSONObject,
                    generation: Long?,
                ): AgentModelClient.ToolResult = guiTools.observeScreen(args, generation)
                override fun afterAction(raw: String): AgentModelClient.ToolResult =
                    guiTools.afterAction(raw)
                override fun tapElement(args: JSONObject): String = guiTools.tapElement(args)
                override fun tap(args: JSONObject): String = guiTools.tap(args)
                override fun longPress(args: JSONObject): String = guiTools.longPress(args)
                override fun typeText(args: JSONObject): String = guiTools.typeText(args)
                override fun setClipboard(args: JSONObject): String = guiTools.setClipboard(args)
                override fun restoreClipboard(): String = guiTools.restoreClipboard()
                override fun pressKey(args: JSONObject): String = guiTools.pressKey(args)
                override fun waitForText(args: JSONObject): String = guiTools.waitForText(args)
                // 1.6.3：app_direct 选卡真接入 app_inspect view_tree（同一执行器与护栏）。
                override fun inspectViewTree(args: JSONObject): String =
                    appInspectTool.execute(args).toString()
            },
            guiGeneration = { guiGeneration },
            clearObservation = { guiTools.clearObservation() },
            // 名字→uid/sec_uid 联网解析（iesdouyin 接口尝试，失败诊断回退搜索深链）。
            uidResolver = AppKnowledgeTools::resolveDouyinUidViaIesdouyin,
        )

    private fun executeForegroundIntent(toolName: String, action: () -> JSONObject): JSONObject {
        fun execute(): JSONObject {
            if (closed.get()) throw AgentRunCancelledException()
            if (!isToolEnabled(toolName)) {
                return JSONObject(errorResult("TOOL_DISABLED", "工具 $toolName 已在工具列表中关闭，本次未执行"))
            }
            deviceToolPermissionError(toolName)?.let { return JSONObject(it.content) }
            return when (val decision = beforeToolExecution(toolName)) {
                ToolExecutionDecision.Allow -> {
                    guiTools.clearObservation()
                    action()
                }
                is ToolExecutionDecision.Reject -> JSONObject(errorResult(decision.code, decision.message))
            }
        }
        return guiControl?.withAction { execute() } ?: execute()
    }

    private fun deviceToolPermissionError(
        toolName: String,
    ): AgentModelClient.ToolResult? {
        val error = when {
            toolName in DEVICE_DIRECT_TOOL_NAMES && !deviceDirectToolsEnabled() ->
                "DEVICE_DIRECT_TOOLS_DISABLED" to "请先启用设备直达工具"
            toolName in DEVICE_SENSITIVE_READ_TOOL_NAMES && !deviceSensitiveReadToolsEnabled() ->
                "DEVICE_SENSITIVE_READ_TOOLS_DISABLED" to "请先允许读取敏感设备信息"
            toolName in DEVICE_SENSITIVE_ACTION_TOOL_NAMES && !deviceSensitiveActionToolsEnabled() ->
                "DEVICE_SENSITIVE_ACTION_TOOLS_DISABLED" to "请先允许敏感设备操作"
            else -> null
        } ?: return null
        return AgentModelClient.ToolResult(
            content = errorResult(error.first, error.second),
            sensitive = toolName in DEVICE_SENSITIVE_READ_TOOL_NAMES ||
                toolName in DEVICE_SENSITIVE_ACTION_TOOL_NAMES,
        )
    }

    private fun terminalTool(block: () -> String): String {
        if (!terminalToolsEnabled()) {
            return errorResult("TERMINAL_TOOLS_DISABLED", "请先启用终端/文件工具")
        }
        return block()
    }

    private fun terminalToolResult(block: () -> AgentModelClient.ToolResult): AgentModelClient.ToolResult {
        if (!terminalToolsEnabled()) {
            return textResult(errorResult("TERMINAL_TOOLS_DISABLED", "请先启用终端/文件工具"))
        }
        return block()
    }

    private fun fileVisionTool(block: () -> AgentModelClient.ToolResult): AgentModelClient.ToolResult {
        if (!terminalToolsEnabled()) {
            return textResult(errorResult("TERMINAL_TOOLS_DISABLED", "请先启用终端/文件工具"))
        }
        return block()
    }

    private fun memoryToolPermissionError(toolName: String): AgentModelClient.ToolResult? {
        if (toolName == "memory_write" && !memoryWritable) {
            return AgentModelClient.ToolResult(
                content = errorResult("REAL_MEMORY_READ_ONLY", "角色会话的现实记忆只读；剧情请使用角色记忆工具"),
                sensitive = true,
            )
        }
        if (toolName !in MEMORY_TOOL_NAMES || memoryToolsEnabled()) return null
        return AgentModelClient.ToolResult(
            content = errorResult("MEMORY_DISABLED", "记忆已在设置中关闭"),
            sensitive = true,
        )
    }

    private fun memoryGet(args: JSONObject): String = try {
        val result = AgentMemoryRepository.read(
            query = args.optString("query").takeIf(String::isNotBlank),
            startLine = args.optInt("start_line", 1),
            maxChars = args.optInt("max_chars", 12_000),
        )
        JSONObject()
            .put("ok", true)
            .put("revision", result.snapshot.revision)
            .put("bytes", result.snapshot.byteSize)
            .put("line_count", result.snapshot.lineCount)
            .put("start_line", result.startLine ?: JSONObject.NULL)
            .put("end_line", result.endLine ?: JSONObject.NULL)
            .put("matched_lines", result.matchedLines)
            .put("has_more", result.hasMore)
            .put("content", result.content)
            .toString()
    } catch (failure: AgentMemoryException) {
        errorResult(failure.code, failure.message ?: "记忆读取失败")
    }

    private fun memoryWrite(args: JSONObject): String = try {
        val mode = args.getString("mode")
        if (mode == "remember" || mode == "forget") {
            val category = args.optString("category").takeIf(String::isNotBlank)
            val key = args.optString("key").takeIf(String::isNotBlank)
            val extra = if (mode == "remember") {
                val result = AgentMemoryRepository.upsertEntry(
                    category = category ?: "事实",
                    key = key.orEmpty(),
                    text = args.requiredText("content"),
                )
                JSONObject().put("superseded", result.superseded).put("changed", result.changed)
            } else {
                val result = AgentMemoryRepository.removeEntry(
                    category = category,
                    key = key,
                    query = args.optString("content").takeIf(String::isNotBlank),
                )
                JSONObject().put("removed", result.removed)
            }
            val after = AgentMemoryRepository.snapshot()
            return JSONObject()
                .put("ok", true)
                .put("revision", after.revision)
                .put("bytes", after.byteSize)
                .put("line_count", after.lineCount)
                .also { json -> extra.keys().forEach { json.put(it, extra.get(it)) } }
                .toString()
        }
        val revision = args.getString("revision")
        val mutation = when (args.getString("mode")) {
            "replace_range" -> AgentMemoryMutation.ReplaceRange(
                revision = revision,
                startLine = args.getInt("start_line"),
                endLine = args.getInt("end_line"),
                content = args.requiredText("content"),
            )
            "append" -> AgentMemoryMutation.Append(
                revision = revision,
                content = args.requiredText("content"),
            )
            "clear" -> AgentMemoryMutation.Clear(revision)
            else -> error("不支持的记忆写入模式")
        }
        when (val result = AgentMemoryRepository.mutate(mutation)) {
            is AgentMemoryWriteResult.Success -> JSONObject()
                .put("ok", true)
                .put("revision", result.snapshot.revision)
                .put("bytes", result.snapshot.byteSize)
                .put("line_count", result.snapshot.lineCount)
                .toString()
            is AgentMemoryWriteResult.Conflict -> JSONObject()
                .put("ok", false)
                .put("code", "MEMORY_CONFLICT")
                .put("message", "记忆已发生变化，请先调用 memory_get 获取最新内容")
                .put("revision", result.snapshot.revision)
                .put("bytes", result.snapshot.byteSize)
                .put("line_count", result.snapshot.lineCount)
                .toString()
        }
    } catch (failure: AgentMemoryException) {
        errorResult(failure.code, failure.message ?: "记忆写入失败")
    }

    private fun browserUse(args: JSONObject, toolCallId: String): AgentModelClient.ToolResult {
        if (!browserToolsEnabled()) {
            return textResult(errorResult("BROWSER_TOOLS_DISABLED", "请先启用网页浏览工具"))
        }
        val result = browserSessionRef.value.execute(
            context = context,
            args = args,
            runId = browserRunId,
            toolCallId = toolCallId,
            checkCancellation = { if (closed.get()) throw AgentRunCancelledException() },
        )
        return AgentModelClient.ToolResult(
            content = result.content,
            images = result.images.map { image ->
                AgentModelClient.ModelImage(
                    reference = image.dataUrl,
                    mimeType = image.mimeType,
                    bytes = image.bytes,
                    width = image.width,
                    height = image.height,
                    source = "agent_browser",
                    preserveOriginal = true,
                )
            },
        )
    }


    /** 确定性构建编排（2.0.6）：模型下发任务，软件层以 terminal_job 自动跑完全链路，只回 job_id/结果表。 */
    private fun buildOrchestrated(args: JSONObject): String {
        if (args.optString("action").equals("build_status", ignoreCase = true)) {
            val jobArgs = JSONObject()
                .put("action", "read")
                .put("job_id", args.optString("job_id"))
                .put("max_bytes", 4096)
            return terminalController.executeTool("terminal_job", jobArgs)
        }
        val projectPath = args.optString("project_path").trim()
        if (projectPath.isEmpty()) return errorResult("INVALID_ARGUMENT", "action=build 需要 project_path")
        val task = io.github.mangi.eta.agent.terminal.linux.BuildOrchestrator.Task(
            projectPath = projectPath,
            gradleTask = args.optString("gradle_task").trim().ifEmpty { ":app:assembleRelease" },
        )
        val jobArgs = JSONObject()
            .put("action", "start")
            .put("environment", "linux")
            .put("command", io.github.mangi.eta.agent.terminal.linux.BuildOrchestrator.script(task))
            .put("description", "自动构建 $projectPath")
            .put("timeout_ms", 0)
        return terminalController.executeTool("terminal_job", jobArgs)
    }

    private fun checkRoot(): String {
        val probe = RootAccess.request(requireContext())
        runBlocking {
            while (probe.isActive && !closed.get()) delay(100)
        }
        if (closed.get()) return errorResult("CANCELLED", "已取消等待 Root 检测")
        val state = RootAccess.state.value
        return JSONObject().put("ok", true).put("tool", "terminal").put("action", "check_root")
            .put("root_available", state.isGranted).put("status", state.status.name.lowercase(Locale.ROOT))
            .put("checking", state.isChecking).put("su_present", state.suPresent)
            .put("uid", if (state.isGranted) 0 else JSONObject.NULL)
            .put(
                "message",
                if (state.isGranted) {
                    "已确认 Root 授权；后续新命令默认使用 Root"
                } else {
                    "尚未确认 Root 授权；请根据 status 检查授权或检测结果，默认 user 不表示终端不支持 Root"
                },
            )
            .toString()
    }

    private fun checkCancellation() {
        if (closed.get() || Thread.currentThread().isInterrupted) throw AgentRunCancelledException()
    }

    private fun requireContext(): Context =
        AgentAppContext.resolve()
            ?: error("无法获取 Android 进程 Context")

    private fun errorResult(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()

    private fun textResult(content: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(content)

    private companion object {
        val DEVICE_DIRECT_TOOL_NAMES = AgentPhoneToolCatalog.direct + setOf(
            "set_alarm",
            "set_timer",
            "device_status",
            "inspect_app",
            "network_info",
            "top_memory_apps",
            "top_storage_apps",
            "media_control",
            "set_volume",
        )
        val DEVICE_SENSITIVE_READ_TOOL_NAMES = PersonalSearchTools.names + AgentPhoneToolCatalog.reads + setOf(
            "search_notes", "search_system_memories",
            "get_setting",
            "wifi_credentials",
            "recent_notifications",
            "search_notification_history",
            "recent_app_activity",
            "app_usage_summary",
            "get_current_location",
            "get_device_environment",
            "list_alarms",
            "list_active_timers",
            "search_clipboard_history",
            "get_health_summary",
            "read_sms_code",
            "get_logcat",
            "app_inspect",
            "search_media",
            "search_audio",
            "search_recordings",
            "search_files",
            "search_calendar_events",
            "search_contacts",
            "search_call_history",
            "search_messages",
            "search_downloads",
            "search_coloros_notes",
            "search_coloros_recordings",
            "search_recording_summaries",
            "search_coloros_memories",
            "search_saved_places",
            "search_personal_orders",
            "search_qq_chat_images",
            "search_wechat_chat_images",
        )
        val DEVICE_SENSITIVE_ACTION_TOOL_NAMES = AgentPhoneToolCatalog.writes + setOf(
            "set_setting",
            "set_device_state",
            "app_state_control",
        )
        val DEVICE_TOOL_NAMES =
            DEVICE_DIRECT_TOOL_NAMES + DEVICE_SENSITIVE_READ_TOOL_NAMES +
                DEVICE_SENSITIVE_ACTION_TOOL_NAMES
        val MEMORY_TOOL_NAMES = setOf("memory_get", "memory_write")
    }
}
