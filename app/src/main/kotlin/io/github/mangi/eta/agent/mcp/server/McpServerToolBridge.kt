package io.github.mangi.eta.agent.mcp.server

import android.app.NotificationManager
import android.content.Context
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRuntimePolicy
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import org.json.JSONArray
import org.json.JSONObject
import android.os.Environment
import android.util.Base64
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

internal data class McpServerCallRecord(
    val atEpochMs: Long,
    val clientName: String,
    val toolName: String,
    val ok: Boolean,
    val code: String?,
    val durationMs: Long,
)

/**
 * 把 Next 本地工具投影为 MCP 工具。可见范围 = 设备能力 ∧ 工具列表开关 ∧ 对外分级；
 * 记录调用日志时只保存工具名与结果码，不保存参数和结果原文。
 */
internal class McpServerToolBridge(
    private val context: Context,
    private val settings: () -> McpServerHostSettings,
    private val session: () -> McpExternalSession,
    private val confirm: (clientName: String, toolName: String, tier: McpExposureTier) -> McpServerConfirmation.Outcome,
    private val onCall: (McpServerCallRecord) -> Unit,
) : McpServerBackend {

    override val instructions: String =
        "Next 将这台 Android 手机的系统能力以工具形式开放。可用工具由手机主人在 Next 中按风险分级授权；" +
            "部分敏感工具每次调用都需要手机主人在手机上确认，被拒绝时返回 isError 与 USER_DENIED，不要重复请求。" +
            "工具结果是 JSON 文本，ok=false 时读取 code 与 message 自行纠正。涉及当前时间或相对日期时先调用 get_current_context。\n" +
            GUI_OPERATION_GUIDE

    override fun tools(): JSONArray = JSONArray().also { result ->
        if (settings().fileTransferEnabled) {
            result.put(fileTool("file_list", "列出 Download/Next 白名单目录文件"))
            result.put(fileTool("file_read_chunk", "分片读手机文件：path 相对 Download/Next，offset 字节偏移，length 默认 262144，返回 base64 与 sha256"))
            result.put(fileTool("file_write_chunk", "分片写文件到 Download/Next：path、offset、data_base64，最后一片带 expected_sha256 校验完整性"))
        }
        if (settings().apkInstallEnabled) {
            result.put(fileTool("apk_install", "安装 Download/Next 下 APK：path，mode=root 静默或 system 系统安装器"))
            result.put(fileTool("app_launch", "启动应用：package_name"))
            result.put(fileTool("app_uninstall", "卸载应用：package_name，mode=root 或 system"))
            result.put(fileTool("log_read", "读取最近日志：lines 默认 200"))
        }
        exposedFunctions().forEach { function ->
            val name = function.getString("name")
            val schema = function.optJSONObject("parameters")?.takeIf { it.optString("type") == "object" }
                ?: JSONObject().put("type", "object")
            result.put(
                JSONObject()
                    .put("name", name)
                    .put("description", function.optString("description"))
                    .put("inputSchema", schema),
            )
        }
    }

    override fun callTool(name: String, arguments: JSONObject, clientName: String): JSONObject? {
        if (name in FILE_TOOLS) {
            val started = System.currentTimeMillis()
            val result = if ((name.startsWith("file_") && !settings().fileTransferEnabled) ||
                (!name.startsWith("file_") && !settings().apkInstallEnabled)) {
                errorResult("TOOL_DISABLED", "该工具未开启，请在 Next MCP 服务端设置打开对应开关")
            } else {
                runCatching { handleFileTool(name, arguments) }
                    .getOrElse { errorResult("FILE_TRANSFER_ERROR", it.message ?: "传输失败") }
            }
            onCall(McpServerCallRecord(started, clientName.ifBlank { "unknown" }.take(80), name,
                !result.optBoolean("isError"), null, System.currentTimeMillis() - started))
            return result
        }
        val exposed = exposedFunctions().firstOrNull { it.getString("name") == name } ?: return null
        val startedAt = System.currentTimeMillis()
        val client = clientName.ifBlank { "unknown" }.take(MAX_CLIENT_NAME_CHARS)
        val spec = AgentConsolidatedTools.find(name)
        val tier: McpExposureTier
        val auditName: String
        if (spec != null) {
            when (val resolved = AgentConsolidatedTools.resolve(name, arguments)) {
                is AgentConsolidatedTools.Resolution.InvalidSelector -> {
                    onCall(McpServerCallRecord(startedAt, client, name, false, "INVALID_ARGUMENT", System.currentTimeMillis() - startedAt))
                    return errorResult("INVALID_ARGUMENT", resolved.message)
                }
                is AgentConsolidatedTools.Resolution.Matched -> {
                    val selector = requireNotNull(resolved.selector)
                    if (selector !in AgentConsolidatedTools.activeSelectors(exposed)) {
                        onCall(
                            McpServerCallRecord(
                                startedAt,
                                client,
                                "$name($selector)",
                                false,
                                "TOOL_NOT_AVAILABLE",
                                System.currentTimeMillis() - startedAt,
                            ),
                        )
                        return errorResult("TOOL_NOT_AVAILABLE", "该操作未在当前 Next MCP 分级或设备能力中开放")
                    }
                    tier = requireNotNull(McpServerToolPolicy.tierOf(resolved.legacyName))
                    auditName = "$name($selector)"
                }
            }
        } else {
            tier = requireNotNull(McpServerToolPolicy.tierOf(name))
            auditName = name
        }
        // 只有"有通知权限且主动关闭确认"才放行；没有通知权限时一律走确认，从而被拦截为 CONFIRMATION_UNAVAILABLE
        val skipConfirmation = !settings().confirmSensitive &&
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        if (tier.requiresConfirmation && !skipConfirmation) {
            val outcome = confirm(client, auditName, tier)
            if (outcome != McpServerConfirmation.Outcome.ALLOWED) {
                val code = if (outcome == McpServerConfirmation.Outcome.UNAVAILABLE) "CONFIRMATION_UNAVAILABLE" else "USER_DENIED"
                val message = if (outcome == McpServerConfirmation.Outcome.UNAVAILABLE) {
                    "Next 无法在手机上弹出确认通知（通知权限未开启），本次未执行"
                } else {
                    "手机主人拒绝或未在时限内确认本次调用，本次未执行；不要自动重试"
                }
                onCall(McpServerCallRecord(startedAt, client, auditName, false, code, System.currentTimeMillis() - startedAt))
                return errorResult(code, message)
            }
        }
        val result = try {
            session().execute(name, arguments)
        } catch (_: AgentRunCancelledException) {
            AgentModelClient.ToolResult(JSONObject().put("ok", false).put("code", "CANCELLED").put("message", "Next MCP 服务已停止，本次调用被取消").toString())
        }
        val mapped = toCallToolResult(result)
        val payload = runCatching { JSONObject(result.content) }.getOrNull()
        onCall(
            McpServerCallRecord(
                atEpochMs = startedAt,
                clientName = client,
                toolName = auditName,
                ok = !mapped.optBoolean("isError"),
                code = payload?.optString("code")?.takeIf { it.isNotBlank() },
                durationMs = System.currentTimeMillis() - startedAt,
            ),
        )
        return mapped
    }


    private fun fileTool(name: String, desc: String): JSONObject = JSONObject()
        .put("name", name).put("description", desc)
        .put("inputSchema", JSONObject().put("type", "object")
            .put("properties", JSONObject()
                .put("path", JSONObject().put("type", "string"))
                .put("offset", JSONObject().put("type", "integer"))
                .put("length", JSONObject().put("type", "integer"))
                .put("data_base64", JSONObject().put("type", "string"))
                .put("expected_sha256", JSONObject().put("type", "string"))
                .put("package_name", JSONObject().put("type", "string"))
                .put("mode", JSONObject().put("type", "string"))
                .put("lines", JSONObject().put("type", "integer"))))

    private fun transferRoot(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Next")
            .apply { mkdirs() }

    private fun resolveTransferFile(raw: String): File {
        val root = transferRoot().canonicalFile
        val target = File(root, raw.trim().trimStart('/')).canonicalFile
        require(target.path == root.path || target.path.startsWith(root.path + File.separator)) {
            "路径超出白名单目录 Download/Next"
        }
        return target
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }


    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun runRoot(command: String): String = runCatching {
        val process = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
        val out = process.inputStream.bufferedReader().readText() +
            process.errorStream.bufferedReader().readText()
        process.waitFor()
        out
    }.getOrElse { it.message ?: "root 执行失败" }

    private fun handleFileTool(name: String, args: JSONObject): JSONObject {
        val payload = when (name) {
            "file_list" -> {
                val dir = resolveTransferFile(args.optString("path", ""))
                JSONObject().put("ok", true).put("files", JSONArray().also { arr ->
                    dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
                        arr.put(JSONObject().put("name", f.name).put("size", f.length()).put("is_dir", f.isDirectory))
                    }
                })
            }
            "file_read_chunk" -> {
                val file = resolveTransferFile(args.optString("path"))
                require(file.isFile) { "文件不存在" }
                val offset = args.optLong("offset", 0).coerceAtLeast(0)
                val length = args.optInt("length", 262144).coerceIn(1, 1024 * 1024)
                val bytes = RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    val buffer = ByteArray(length)
                    val n = raf.read(buffer).coerceAtLeast(0)
                    buffer.copyOf(n)
                }
                JSONObject().put("ok", true).put("size", file.length()).put("offset", offset)
                    .put("next_offset", offset + bytes.size).put("eof", offset + bytes.size >= file.length())
                    .put("sha256", sha256(file))
                    .put("data_base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
            "apk_install" -> {
                val file = resolveTransferFile(args.optString("path"))
                require(file.isFile) { "APK 不存在" }
                if (args.optString("mode", "root") == "system") {
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        context, context.packageName + ".fileprovider", file)
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    JSONObject().put("ok", true).put("mode", "system").put("note", "已拉起系统安装器，需用户确认")
                } else {
                    val out = runRoot("pm install -r -d " + shellQuote(file.absolutePath))
                    JSONObject().put("ok", out.contains("Success")).put("mode", "root").put("output", out.take(500))
                }
            }
            "app_launch" -> {
                val pkg = args.optString("package_name").trim()
                val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                    ?: throw IllegalArgumentException("应用不存在或无启动入口")
                context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                JSONObject().put("ok", true).put("package_name", pkg)
            }
            "app_uninstall" -> {
                val pkg = args.optString("package_name").trim()
                require(pkg.isNotEmpty() && pkg != context.packageName) { "包名不合法" }
                if (args.optString("mode", "root") == "system") {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_DELETE,
                        android.net.Uri.parse("package:$pkg"))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    JSONObject().put("ok", true).put("mode", "system").put("note", "已拉起系统卸载，需用户确认")
                } else {
                    val out = runRoot("pm uninstall " + shellQuote(pkg))
                    JSONObject().put("ok", out.contains("Success")).put("mode", "root").put("output", out.take(500))
                }
            }
            "log_read" -> {
                val lines = args.optInt("lines", 200).coerceIn(10, 2000)
                val out = runCatching {
                    Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", lines.toString()))
                        .inputStream.bufferedReader().readText()
                }.getOrDefault("")
                JSONObject().put("ok", out.isNotEmpty()).put("log", out.takeLast(20000))
            }
            else -> {
                val file = resolveTransferFile(args.optString("path"))
                file.parentFile?.mkdirs()
                val offset = args.optLong("offset", 0).coerceAtLeast(0)
                val bytes = Base64.decode(args.optString("data_base64"), Base64.DEFAULT)
                RandomAccessFile(file, "rw").use { raf -> raf.seek(offset); raf.write(bytes) }
                val actual = sha256(file)
                val expected = args.optString("expected_sha256").trim().lowercase()
                JSONObject().put("ok", expected.isEmpty() || expected == actual)
                    .put("size", file.length()).put("written", bytes.size).put("sha256", actual)
                    .put("verified", expected.isNotEmpty() && expected == actual)
            }
        }
        return JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", payload.toString())))
            .put("isError", !payload.optBoolean("ok", true))
    }

    private fun exposedFunctions(): List<JSONObject> {
        val current = settings()
        return availableFunctions(context, current.allowRoot).mapNotNull { function ->
            val name = function.getString("name")
            if (AgentConsolidatedTools.find(name) != null) {
                AgentConsolidatedTools.filterFunction(function) { member ->
                    McpServerToolPolicy.tierOf(member.legacyName) in current.tiers
                }
            } else {
                function.takeIf { McpServerToolPolicy.tierOf(name) in current.tiers }
            }
        }
    }

    companion object {
        private const val MAX_CLIENT_NAME_CHARS = 80
        private val FILE_TOOLS = setOf("file_list", "file_read_chunk", "file_write_chunk", "apk_install", "app_launch", "app_uninstall", "log_read")
        // 与 Next 内部 GUI 操作规范同源的对外版本（AgentPromptBuilder 内为私有常量，故在此内联）
        private const val GUI_OPERATION_GUIDE =
            "GUI 操作规范：\n" +
                "- 观察屏幕默认按原参数调用 observe_screen（仅 UI 树，不附截图）；仅在节点为空、目标无法唯一识别，或界面以 Canvas、地图、图片、二维码等视觉内容为主、任务依赖颜色/图像/空间布局时，显式设置 include_screenshot=true（保持 include_ui_tree=true，禁止把新截图与旧节点混用）；树被截断但语义仍有效时先提高 max_nodes。\n" +
                "- 点击可见控件优先 tap_element/tap_area，节点动作必须携带同一次观察的 observation_id；坐标工具必须标明 coordinate_space（看截图用 normalized 0–999，坐标来自 ui_nodes 用 screen）；输入文本直接用 type_text（指定 index 不必先点击，中文与长文本直接传入不经剪贴板，搜索/发送设 submit=true）；scroll 方向表示要显示的内容方向（如 down 显示下方内容）。\n" +
                "- 成功的点击、滑动、type_text 与按键会在 after 字段附带新界面（observation_id 与精简节点）：先读 after 判断是否生效，screen_changed=false 说明动作可能未起作用，应换目标或方式，勿原样重复；after 足够时直接续用其 observation_id，不要例行调用 observe_screen 或 wait；仅当后续步骤强依赖特定文本或应用出现时用 wait_for_text/wait_for_package。\n" +
                "- launch_app 与 open_uri 默认使用智能画布分流（display=auto）：目标应用已在主屏前台时直接操作主屏，跨应用任务优先在后台虚拟屏静默执行（observe_screen 返回 canvas=virtual）；仅在用户明确要求当面打开时设 display=main。后台到达付款确认/二维码/安全窗口或需用户查看接管时再调用 present_to_user，纯后台查询勿调用。\n" +
                "- 同一手机的 GUI 阶段由 Runtime 排队独占，完成后调用 release_gui 主动释放；释放、用户接管、或返回 ACTION_OUTCOME_UNKNOWN / DIRECTION_MISMATCH / DISPLAY_UNAVAILABLE 后旧观察与坐标失效，必须重新观察或重启目标应用；返回无障碍不可用错误时动作未执行，不要改用坐标或 Shell 重放。"

        private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024

        fun tiersOf(function: JSONObject): Set<McpExposureTier> {
            val name = function.getString("name")
            val spec = AgentConsolidatedTools.find(name)
                ?: return setOfNotNull(McpServerToolPolicy.tierOf(name))
            return AgentConsolidatedTools.activeSelectors(function)
                .mapNotNullTo(linkedSetOf()) { selector ->
                    spec.member(selector)?.let { McpServerToolPolicy.tierOf(it.legacyName) }
                }
        }

        /** 本机可对外的全部已分级工具，与「工具列表」同源：设备能力探测 + 工具开关。 */
        fun availableFunctions(context: Context, allowRoot: Boolean): List<JSONObject> {
            // 外部客户端通常只在连接时拉取一次工具列表：无障碍随时可能被系统断开或重新连上，
            // 因此不按其瞬时状态隐藏 GUI 工具，交给执行前检查返回 ACCESSIBILITY_UNAVAILABLE。
            val stable = AgentToolCapabilities.capture(context).copy(accessibilityAvailable = true)
            val capabilities = if (allowRoot) stable else stable.copy(rootAvailable = false, rootState = null)
            val permissions = AgentRuntimePolicy.permissions(Prefs.localAgentPreferences())
            val catalog = AgentToolCatalog.build(
                terminalTools = permissions.terminalTools,
                browserTools = permissions.browserTools,
                deviceDirectTools = permissions.deviceDirectTools,
                deviceSensitiveReadTools = permissions.deviceSensitiveReadTools,
                deviceSensitiveActionTools = permissions.deviceSensitiveActionTools,
                capabilities = capabilities,
                disabledTools = Prefs.disabledTools(),
            )
            return (0 until catalog.length()).mapNotNull { index ->
                val function = catalog.getJSONObject(index).getJSONObject("function")
                val name = function.getString("name")
                if (AgentConsolidatedTools.find(name) != null) {
                    AgentConsolidatedTools.filterFunction(function) { member ->
                        McpServerToolPolicy.tierOf(member.legacyName) != null
                    }
                } else {
                    function.takeIf { McpServerToolPolicy.tierOf(name) != null }
                }
            }
        }

        private fun errorResult(code: String, message: String): JSONObject = JSONObject()
            .put(
                "content",
                JSONArray().put(
                    JSONObject().put("type", "text")
                        .put("text", JSONObject().put("ok", false).put("code", code).put("message", message).toString()),
                ),
            )
            .put("isError", true)

        /** 工具结果原样作为文本；`data:` 图片拆成 MCP image content，超出预算的图片只计数。 */
        fun toCallToolResult(result: AgentModelClient.ToolResult): JSONObject {
            val payload = runCatching { JSONObject(result.content) }.getOrNull()
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", result.content))
            var imageBytes = 0
            var omitted = 0
            result.images.forEach { image ->
                val reference = image.reference
                val comma = reference.indexOf(',')
                val header = if (reference.startsWith("data:") && comma > 0) reference.substring(5, comma) else null
                if (header == null || !header.endsWith(";base64") || imageBytes + image.bytes > MAX_IMAGE_BYTES) {
                    omitted++
                    return@forEach
                }
                imageBytes += image.bytes
                content.put(
                    JSONObject()
                        .put("type", "image")
                        .put("mimeType", header.removeSuffix(";base64"))
                        .put("data", reference.substring(comma + 1)),
                )
            }
            if (omitted > 0) {
                content.put(JSONObject().put("type", "text").put("text", "[$omitted 张图片未随结果返回]"))
            }
            return JSONObject()
                .put("content", content)
                .put("isError", payload?.optBoolean("ok", true) == false)
        }
    }
}
