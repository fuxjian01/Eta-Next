package io.github.mangi.eta.agent.cloudlink

import android.content.Context
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.quark.QuarkApiClient
import io.github.mangi.eta.agent.quark.QuarkDownloadEngine
import io.github.mangi.eta.agent.quark.QuarkException
import io.github.mangi.eta.agent.quark.QuarkLoginExpiredException
import io.github.mangi.eta.agent.quark.QuarkShareLinks
import org.json.JSONArray
import org.json.JSONObject

/**
 * 对话工具 cloud_link：用户直接发网盘分享链接即可下载，不用装网盘插件。
 * 夸克走已登录会话转存+分片下载；123/蓝奏免登录直链；UC/115 用网盘页
 * 保存的登录态；迅雷/百度如实说明限制与风控。入队即返回，不耗 token。
 */
internal object CloudLinkToolCatalog {
    const val TOOL_NAME = "cloud_link"
    val names: Set<String> = setOf(TOOL_NAME)
    val READONLY_ACTIONS: Set<String> = setOf("parse", "status")

    fun appendTo(target: JSONArray) {
        val properties = JSONObject()
            .put(
                "action",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("parse", "download", "status")))
                    .put(
                        "description",
                        "parse 只识别链接属于哪家网盘与登录要求；download 解析并入队下载；" +
                            "status 查直链下载进度（夸克任务用 quark_drive download_status）。",
                    ),
            )
            .put(
                "link",
                JSONObject().put("type", "string").put(
                    "description",
                    "分享链接全文，可带提取码（parse/download 必填）。" +
                        "支持夸克/UC/123/蓝奏/115/迅雷/百度分享链接。",
                ),
            )
            .put(
                "task_id",
                JSONObject().put("type", "string")
                    .put("description", "下载任务 id（status 用，省略列全部）。"),
            )
        target.put(
            AgentToolSchema.function(
                name = TOOL_NAME,
                description = "网盘分享链接直下：用户发来夸克/UC/123云盘/蓝奏云/115/迅雷/百度网盘" +
                    "分享链接（含提取码）要求下载时使用，不用装网盘插件。" +
                    "先做 UC/百度/迅雷/123/蓝奏（夸克已接，115 后排）。" +
                    "123与蓝奏免登录直链下载；夸克需 Next 内已登录（转存后分片下载）；" +
                    "UC/百度/迅雷需先在「连接器与插件→网盘→分享链接直下」登录对应网盘再尝试直下；" +
                    "百度风控强（验证码/限速/账号风险）须提醒用户谨慎；迅雷还需设备签名不能保证成功。" +
                    "download 入队后立即返回任务 id，用 status 查进度，不要轮询等待下完；" +
                    "未登录或受限时把返回的人话原因与登录入口如实转告用户，不要让用户贴 Cookie。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", properties)
                    .put("required", JSONArray(listOf("action"))),
            ),
        )
    }
}

internal object CloudLinkToolExecutor {
    fun execute(context: Context, args: JSONObject): AgentModelClient.ToolResult {
        val action = args.optString("action").trim().lowercase()
        val result = try {
            when (action) {
                "parse" -> parse(args)
                "download" -> download(context, args)
                "status" -> status(args)
                else -> errorJson("INVALID_ARGUMENT", "未知 action：$action")
            }
        } catch (error: CloudLinkException) {
            errorJson(error.code, error.message ?: "分享链接下载失败")
        } catch (error: QuarkLoginExpiredException) {
            errorJson("QUARK_LOGIN_REQUIRED", error.message ?: "夸克登录已过期，请重新登录")
        } catch (error: QuarkException) {
            errorJson("QUARK_FAILED", error.message ?: "夸克转存下载失败，稍后再试")
        } catch (error: IllegalArgumentException) {
            errorJson("INVALID_ARGUMENT", error.message ?: "参数不完整")
        }
        return AgentModelClient.ToolResult(content = result.toString())
    }

    private fun parse(args: JSONObject): JSONObject {
        val link = requireLink(args)
        val entry = CLOUD_PROVIDER_ENTRIES.first { it.provider == link.provider }
        return ok("已识别${link.provider.label}分享链接")
            .put("provider", link.provider.name.lowercase())
            .put("provider_label", link.provider.label)
            .put("support", link.provider.support)
            .put("needs_login", entry.needsLogin)
            .put("login_note", link.provider.loginNote)
            .put("has_passcode", link.passcode.isNotEmpty())
    }

    private fun download(context: Context, args: JSONObject): JSONObject {
        val link = requireLink(args)
        if (link.provider == CloudProvider.QUARK) {
            return downloadQuark(context, args)
        }
        val cookie = CloudSessionStore.cookie(context, link.provider)
        val file = CloudLinkResolver.resolve(link, cookie)
        val task = CloudDirectDownloader.enqueue(context, link.provider.label, file)
        return ok(
            "已开始下载${link.provider.label}文件「${task.name}」，本地引擎下载不耗 token，" +
                "用 cloud_link status 查进度。",
        )
            .put("task_id", task.id)
            .put("file_name", task.name)
            .put("provider", link.provider.name.lowercase())
    }

    private fun downloadQuark(context: Context, args: JSONObject): JSONObject {
        val share = QuarkShareLinks.parse(args.optString("link"))
            ?: throw CloudLinkException("没认出夸克分享链接，请发完整的 pan.quark.cn/s/ 链接")
        val api = QuarkApiClient.fromStoredSession(context)
        val savedFids = try {
            api.saveShare(share, "0")
        } catch (error: QuarkException) {
            // 自分享：夸克禁止转存自己的分享，绕过转存带分享凭证直下。
            if (error.message?.contains("禁止转存") != true &&
                error.message?.contains("自己的分享") != true
            ) throw error
            val (_, items) = api.shareSession(share)
            val target = items.firstOrNull { !it.isDir }
                ?: throw CloudLinkException("分享里是文件夹，请用 quark_drive 打开后指定文件下载")
            val task = QuarkDownloadEngine.enqueueShare(context, target, share)
            return ok(
                "这是你自己的分享，夸克不让转存，已绕过转存直接下载「${target.name}」，" +
                    "用 quark_drive download_status 查进度。",
            )
                .put("task_id", task.id)
                .put("file_name", target.name)
                .put("provider", "quark")
        }
        val target = api.list("0").firstOrNull { it.fid in savedFids && !it.isDir }
            ?: throw CloudLinkException(
                "已转存到夸克网盘，但没定位到可下载文件（可能是文件夹），" +
                    "请用 quark_drive list 查看后指定文件下载。",
            )
        val task = QuarkDownloadEngine.enqueue(context, target)
        return ok(
            "已转存并开始下载夸克文件「${target.name}」，分片并发下载不耗 token，" +
                "用 quark_drive download_status 查进度。",
        )
            .put("task_id", task.id)
            .put("file_name", target.name)
            .put("provider", "quark")
    }

    private fun status(args: JSONObject): JSONObject {
        val taskId = args.optString("task_id").trim()
        val tasks = if (taskId.isEmpty()) {
            CloudDirectDownloader.tasks.value
        } else {
            listOfNotNull(CloudDirectDownloader.task(taskId))
        }
        if (tasks.isEmpty()) return ok("当前没有分享链接直下任务")
        return ok("分享链接直下任务状态").put(
            "tasks",
            JSONArray().apply {
                tasks.forEach { task ->
                    put(
                        JSONObject()
                            .put("task_id", task.id)
                            .put("provider", task.providerLabel)
                            .put("file_name", task.name)
                            .put("status", task.status.name.lowercase())
                            .put("downloaded_bytes", task.downloadedBytes)
                            .put("total_bytes", task.totalBytes)
                            .put("message", task.message)
                            .put("display_path", task.displayPath),
                    )
                }
            },
        )
    }

    private fun requireLink(args: JSONObject): CloudShareLink {
        val text = args.optString("link").trim()
        require(text.isNotEmpty()) { "需要 link（分享链接全文，可带提取码）" }
        return CloudLinkParser.parse(text)
            ?: throw CloudLinkException(
                "没认出这是哪家网盘的分享链接。支持夸克/UC/123/蓝奏/115/迅雷/百度，" +
                    "请发完整的分享链接（含提取码）。",
                code = "UNKNOWN_PROVIDER",
            )
    }

    private fun ok(message: String): JSONObject = JSONObject()
        .put("ok", true)
        .put("message", message)

    private fun errorJson(code: String, message: String): JSONObject = JSONObject()
        .put("ok", false)
        .put("code", code)
        .put("message", message)
}
