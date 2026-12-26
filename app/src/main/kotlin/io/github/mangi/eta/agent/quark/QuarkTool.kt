package io.github.mangi.eta.agent.quark

import android.content.Context
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * 对话工具 quark_drive：一个工具收全部夸克动作（action 枚举），
 * 暴露面小、闲聊不带（ToolLoadPolicy 关键词触发全量时才出现）。
 * 下载只入队本地引擎立即返回，下载过程不耗 token。
 */
internal object QuarkToolCatalog {
    const val TOOL_NAME = "quark_drive"
    val names: Set<String> = setOf(TOOL_NAME)

    /** 只读动作：子代理只读锁放行；其余动作只读模式拦截。 */
    val READONLY_ACTIONS: Set<String> = setOf("status", "list", "search", "download_status")

    fun appendTo(target: JSONArray) {
        val properties = JSONObject()
            .put(
                "action",
                JSONObject()
                    .put("type", "string")
                    .put(
                        "enum",
                        JSONArray(
                            listOf(
                                "status", "list", "search", "create_folder", "rename",
                                "move", "delete", "share_save", "download", "download_status",
                            ),
                        ),
                    )
                    .put(
                        "description",
                        "status 查登录与容量；list 列目录（parent_fid 省略=根目录）；search 按关键词搜；" +
                            "create_folder 新建文件夹；rename 重命名；move 移动到文件夹；delete 删除（进回收站）；" +
                            "share_save 把夸克分享链接转存到自己网盘；download 下载文件到手机（入队即返回，不等下完）；" +
                            "download_status 查下载进度。",
                    ),
            )
            .put("parent_fid", JSONObject().put("type", "string").put("description", "目录 fid，省略或 0 为根目录（list/create_folder/share_save 用）。"))
            .put("fid", JSONObject().put("type", "string").put("description", "目标文件/文件夹 fid（rename/move/delete/download 用，先 list/search 拿到）。"))
            .put("name", JSONObject().put("type", "string").put("description", "新名称（create_folder/rename 用）。"))
            .put("keyword", JSONObject().put("type", "string").put("description", "搜索关键词（search 用）；也可作 download 的文件名模糊匹配（未给 fid 时先搜再下第一个匹配文件）。"))
            .put("to_parent_fid", JSONObject().put("type", "string").put("description", "移动/转存的目标文件夹 fid，0 为根目录。"))
            .put("share_link", JSONObject().put("type", "string").put("description", "夸克分享链接全文，可带提取码（share_save 用）。"))
            .put("download_after_save", JSONObject().put("type", "boolean").put("description", "share_save 后是否顺带下载转存的文件，默认 false。"))
            .put("confirmed", JSONObject().put("type", "boolean").put("description", "危险操作（delete/move/rename/share_save）必须先用 ask_user_question 向用户确认，确认后才传 true 执行；未确认会被拦截并返回 needs_confirmation。"))
            .put("task_id", JSONObject().put("type", "string").put("description", "下载任务 id（download_status 用，省略则列全部任务）。"))
        target.put(
            AgentToolSchema.function(
                name = TOOL_NAME,
                description = "夸克网盘原生管理：浏览/搜索/新建文件夹/重命名/移动/删除/分享链接转存/下载到手机。" +
                    "用户提到夸克、网盘文件、把分享链接存到夸克或下载网盘文件时使用；下载由本地引擎分片并发执行，" +
                    "入队后立即返回任务 id，用 download_status 查进度，不要轮询等待下完。" +
                    "未登录或登录过期时如实转告用户去「连接器与插件 → 夸克网盘」手动登录，不要让用户贴 Cookie。" +
                    "整理/重命名/移动/删除/转存都能做；delete/move/rename/share_save 是危险操作，" +
                    "必须先 ask_user_question 确认、用户同意后带 confirmed=true 再调用。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", properties)
                    .put("required", JSONArray(listOf("action"))),
            ),
        )
    }
}

internal object QuarkToolExecutor {
    private val DANGEROUS_ACTIONS = setOf("delete", "move", "rename", "share_save")

    fun execute(context: Context, args: JSONObject): AgentModelClient.ToolResult {
        val action = args.optString("action").trim().lowercase()
        val result = try {
            when (action) {
                "download_status" -> downloadStatus(context, args)
                else -> {
                    if (action in DANGEROUS_ACTIONS && !args.optBoolean("confirmed", false)) {
                        return JSONObject()
                            .put("ok", false)
                            .put("code", "needs_confirmation")
                            .put(
                                "message",
                                "这是夸克网盘的危险操作（$action），先用 ask_user_question 向用户确认" +
                                    "要操作的文件与后果，用户同意后带 confirmed=true 重新调用；不同意就停下。",
                            )
                            .toString()
                            .let { AgentModelClient.ToolResult(content = it) }
                    }
                    val api = QuarkApiClient.fromStoredSession(context)
                    when (action) {
                        "status" -> status(context, api)
                        "list" -> fileList(api.list(args.optString("parent_fid").ifBlank { "0" }))
                        "search" -> {
                            val keyword = args.optString("keyword").trim()
                            require(keyword.isNotEmpty()) { "search 需要 keyword" }
                            fileList(api.search(keyword))
                        }
                        "create_folder" -> {
                            val name = args.optString("name").trim()
                            require(name.isNotEmpty()) { "create_folder 需要 name" }
                            val created = api.createFolder(
                                args.optString("parent_fid").ifBlank { "0" }, name,
                            )
                            ok("已新建文件夹「$name」").put("fid", created.fid)
                        }
                        "rename" -> {
                            val fid = requireFid(args)
                            val name = args.optString("name").trim()
                            require(name.isNotEmpty()) { "rename 需要 name" }
                            api.rename(fid, name)
                            ok("已重命名为「$name」")
                        }
                        "move" -> {
                            api.move(
                                listOf(requireFid(args)),
                                args.optString("to_parent_fid").ifBlank { "0" },
                            )
                            ok("已移动")
                        }
                        "delete" -> {
                            api.delete(listOf(requireFid(args)))
                            ok("已删除（进夸克回收站）")
                        }
                        "share_save" -> shareSave(context, api, args)
                        "download" -> download(context, api, args)
                        else -> errorJson("INVALID_ARGUMENT", "未知 action：$action")
                    }
                }
            }
        } catch (error: QuarkLoginExpiredException) {
            errorJson("QUARK_LOGIN_REQUIRED", error.message ?: "夸克登录已过期，请重新登录")
        } catch (error: QuarkException) {
            errorJson("QUARK_FAILED", error.message ?: "夸克操作失败，稍后再试")
        } catch (error: IllegalArgumentException) {
            errorJson("INVALID_ARGUMENT", error.message ?: "参数不完整")
        }
        return AgentModelClient.ToolResult(content = result.toString())
    }

    private fun status(context: Context, api: QuarkApiClient): JSONObject {
        val account = api.account()
        QuarkSettings.saveAccountLabel(context, account.nickname)
        return ok("已登录夸克")
            .put("account", account.nickname)
            .apply {
                if (account.totalBytes > 0) {
                    put("used_bytes", account.usedBytes)
                    put("total_bytes", account.totalBytes)
                }
            }
    }

    private fun shareSave(context: Context, api: QuarkApiClient, args: JSONObject): JSONObject {
        val linkText = args.optString("share_link").trim()
        val share = QuarkShareLinks.parse(linkText)
            ?: return errorJson("INVALID_ARGUMENT", "没认出夸克分享链接，请发完整的 pan.quark.cn/s/ 链接")
        val toParent = args.optString("to_parent_fid").ifBlank { "0" }
        val savedFids = try {
            api.saveShare(share, toParent)
        } catch (error: QuarkException) {
            if (error.message?.contains("禁止转存") != true &&
                error.message?.contains("自己的分享") != true
            ) throw error
            // 自分享禁止转存：文件本就在自己网盘；要下载就免转存直下。
            if (!args.optBoolean("download_after_save", false)) {
                return ok("这是你自己的分享，夸克不让转存，文件本就在你的网盘里，无需转存")
            }
            val (_, items) = api.shareSession(share)
            val target = items.firstOrNull { !it.isDir }
                ?: return errorJson("QUARK_FAILED", "分享里是文件夹，请指定文件下载")
            val task = QuarkDownloadEngine.enqueueShare(context, target, share)
            return ok("这是你自己的分享，已绕过转存直接下载「${target.name}」")
                .put("download_task_id", task.id)
        }
        val result = ok("已转存到你的夸克网盘")
            .put("saved_fids", JSONArray(savedFids))
        if (args.optBoolean("download_after_save", false) && savedFids.isNotEmpty()) {
            val target = api.list(toParent).firstOrNull { it.fid in savedFids && !it.isDir }
            if (target != null) {
                val task = QuarkDownloadEngine.enqueue(context, target)
                result.put("download_task_id", task.id)
                    .put("message", "已转存并开始下载「${target.name}」，进度可在夸克页或用 download_status 查看")
            } else {
                result.put("message", "已转存；转存的是文件夹或未定位到文件，未自动下载")
            }
        }
        return result
    }

    private fun download(context: Context, api: QuarkApiClient, args: JSONObject): JSONObject {
        val fid = args.optString("fid").trim()
        val file = if (fid.isNotEmpty()) {
            // 只有 fid 时先在根目录与搜索结果里找元数据；找不到也可用 fid 直接入队。
            val keyword = args.optString("keyword").trim()
            // 原文件名找回：搜索命中→根目录列表命中→关键词本身像带后缀文件名才用；
            // 都没有才占位「夸克文件」，引擎取链时用服务端原名回填，落盘不改名。
            val found = (if (keyword.isNotEmpty()) {
                runCatching { api.search(keyword) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }).firstOrNull { it.fid == fid }
                ?: runCatching { api.list("0") }.getOrDefault(emptyList())
                    .firstOrNull { it.fid == fid }
            found ?: QuarkFile(
                fid = fid,
                name = keyword.takeIf { '.' in it } ?: "夸克文件",
                isDir = false, size = -1, updatedAtMs = 0,
            )
        } else {
            val keyword = args.optString("keyword").trim()
            require(keyword.isNotEmpty()) { "download 需要 fid 或 keyword" }
            api.search(keyword).firstOrNull { !it.isDir }
                ?: return errorJson("QUARK_NOT_FOUND", "夸克里没搜到「$keyword」这个文件")
        }
        if (file.isDir) {
            return errorJson("INVALID_ARGUMENT", "「${file.name}」是文件夹，请先 list 进去选具体文件下载")
        }
        val task = QuarkDownloadEngine.enqueue(context, file)
        return ok("已开始下载「${file.name}」到 ${QuarkSettings.downloadDir(context)}，本地引擎分片并发下载，不耗 token")
            .put("task_id", task.id)
            .put("file_name", file.name)
    }

    private fun downloadStatus(context: Context, args: JSONObject): JSONObject {
        QuarkDownloadEngine.restore(context)
        val taskId = args.optString("task_id").trim()
        val tasks = if (taskId.isEmpty()) {
            QuarkDownloadEngine.tasks.value
        } else {
            listOfNotNull(QuarkDownloadEngine.task(taskId))
        }
        if (tasks.isEmpty()) return ok("当前没有下载任务")
        return ok("下载任务状态").put(
            "tasks",
            JSONArray().apply {
                tasks.forEach { task ->
                    put(
                        JSONObject()
                            .put("task_id", task.id)
                            .put("file_name", task.name)
                            .put("status", task.status.name.lowercase())
                            .put("downloaded_bytes", task.downloadedBytes)
                            .put("total_bytes", task.totalBytes)
                            .put("speed_bytes_per_sec", task.speedBytesPerSec)
                            .put("message", task.message)
                            .apply {
                                if (task.displayPath.isNotEmpty()) put("path", task.displayPath)
                            },
                    )
                }
            },
        )
    }

    private fun fileList(files: List<QuarkFile>): JSONObject = ok("共 ${files.size} 项").put(
        "files",
        JSONArray().apply {
            files.forEach { file ->
                put(
                    JSONObject()
                        .put("fid", file.fid)
                        .put("name", file.name)
                        .put("is_dir", file.isDir)
                        .put("size_bytes", file.size)
                        .put("updated_at_ms", file.updatedAtMs),
                )
            }
        },
    )

    private fun requireFid(args: JSONObject): String {
        val fid = args.optString("fid").trim()
        require(fid.isNotEmpty()) { "需要 fid，先 list/search 拿到目标 fid" }
        return fid
    }

    private fun ok(message: String): JSONObject =
        JSONObject().put("ok", true).put("tool", QuarkToolCatalog.TOOL_NAME).put("message", message)

    private fun errorJson(code: String, message: String): JSONObject =
        JSONObject()
            .put("ok", false)
            .put("tool", QuarkToolCatalog.TOOL_NAME)
            .put("code", code)
            .put("message", message)
}
