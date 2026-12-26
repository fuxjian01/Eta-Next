package io.github.mangi.eta.agent.quark

import android.content.Context
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** 夸克文件条目（原生页与对话工具共用）。 */
internal data class QuarkFile(
    val fid: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val updatedAtMs: Long,
    val parentFid: String = "",
    val shareFidToken: String = "",
)

internal data class QuarkAccount(
    val nickname: String,
    val usedBytes: Long = -1L,
    val totalBytes: Long = -1L,
)

internal enum class QuarkSort(val wire: String, val label: String) {
    UPDATED_DESC("file_type:asc,updated_at:desc", "最近修改"),
    NAME_ASC("file_type:asc,file_name:asc", "名称"),
    SIZE_DESC("file_type:asc,size:desc", "大小"),
}

/** 人话报错：message 可直接展示给用户，不含代号与秘密。 */
internal open class QuarkException(message: String, val httpCode: Int? = null) : Exception(message)

/** 登录过期/未登录：页面与工具据此提示重新登录。 */
internal class QuarkLoginExpiredException(
    message: String = "夸克登录已过期，请到「连接器与插件 → 夸克网盘」重新登录",
) : QuarkException(message)

/**
 * 夸克网盘网页版私有接口客户端（独立实现，只借鉴公开思路，不含第三方代码）。
 *
 * 夸克没有面向普通开发者的公开开放 API，这里走 pan.quark.cn / drive-pc.quark.cn
 * 网页版接口 + 用户手动登录的 Cookie。接口非官方、改版可能失效：所有失败都转成
 * 人话报错，请求之间强制最小间隔限速，避免高频操作触发账号风控。
 *
 * 全部方法为阻塞调用，调用方放 IO 线程。Cookie 只进请求头，永不写日志/结果。
 */
internal class QuarkApiClient(
    initialCookie: String,
    private val onCookieUpdated: (String) -> Unit = {},
) {
    @Volatile
    var cookie: String = initialCookie
        private set

    /**
     * 刷新会话（借鉴 YunGet/AList 思路独立实现）：__puus 约 3 小时过期，
     * 是下载直链签名校验关键字段，过期时列表正常但下载 412。剥离 __puus
     * 请求 /config，服务端 Set-Cookie 重新下发，合并回写本地登录态。
     */
    fun refreshSession(): Boolean {
        val stripped = cookie.split(';').map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("__puus=") }
            .joinToString("; ")
        return runCatching {
            throttle()
            val request = Request.Builder()
                .url("$DRIVE_BASE/config?pr=ucpro&fr=pc")
                .header("Cookie", stripped)
                .header("User-Agent", CLIENT_UA)
                .header("Referer", "https://pan.quark.cn/")
                .get()
                .build()
            http.newCall(request).execute().use { response ->
                mergeSetCookies(response.headers("Set-Cookie"))
            }
            true
        }.getOrDefault(false)
    }

    /** 响应 Set-Cookie 里的 __puus/__pus 合并回当前 Cookie 并回写存储，保持会话新鲜。 */
    private fun mergeSetCookies(setCookies: List<String>) {
        if (setCookies.isEmpty()) return
        val pairs = linkedMapOf<String, String>()
        cookie.split(';').forEach { part ->
            val kv = part.trim().split('=', limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank()) pairs[kv[0]] = kv[1]
        }
        var changed = false
        setCookies.forEach { header ->
            val first = header.substringBefore(';').trim()
            val kv = first.split('=', limit = 2)
            if (kv.size == 2 && kv[0] in setOf("__puus", "__pus", "__pugs") &&
                kv[1].isNotBlank() && pairs[kv[0]] != kv[1]
            ) {
                pairs[kv[0]] = kv[1]
                changed = true
            }
        }
        if (changed) {
            cookie = pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
            runCatching { onCookieUpdated(cookie) }
        }
    }


    fun account(): QuarkAccount {
        val json = getJson("$PAN_BASE/account/info?fr=pc&platform=pc")
        val data = json.optJSONObject("data") ?: JSONObject()
        val nickname = data.optString("nickname").ifBlank { data.optString("name") }
            .ifBlank { "夸克账号" }
        // 容量接口失败不阻断登录判定，只是不显示容量。
        var used = -1L
        var total = -1L
        runCatching {
            val cap = getJson("$DRIVE_BASE/capacity/growth/info?$COMMON_PARAMS")
                .optJSONObject("data") ?: JSONObject()
            used = cap.optLong("use_capacity", cap.optLong("used_capacity", -1L))
            total = cap.optLong("total_capacity", -1L)
        }
        return QuarkAccount(nickname = nickname, usedBytes = used, totalBytes = total)
    }

    fun list(parentFid: String, sort: QuarkSort = QuarkSort.UPDATED_DESC, page: Int = 1, size: Int = 200): List<QuarkFile> {
        val url = "$DRIVE_BASE/file/sort?$COMMON_PARAMS&pdir_fid=${enc(parentFid)}" +
            "&_page=$page&_size=$size&_fetch_total=1&_fetch_sub_dirs=0&_sort=${enc(sort.wire)}"
        val data = getJson(url).optJSONObject("data") ?: JSONObject()
        return parseFiles(data.optJSONArray("list"))
    }

    fun search(keyword: String, size: Int = 100): List<QuarkFile> {
        val url = "$DRIVE_BASE/file/search?$COMMON_PARAMS&keyword=${enc(keyword)}" +
            "&_page=1&_size=$size&_fetch_total=1&_sort=${enc(QuarkSort.UPDATED_DESC.wire)}"
        val data = getJson(url).optJSONObject("data") ?: JSONObject()
        return parseFiles(data.optJSONArray("list"))
    }

    fun createFolder(parentFid: String, name: String): QuarkFile {
        val body = JSONObject()
            .put("pdir_fid", parentFid)
            .put("file_name", name)
            .put("dir_path", "")
            .put("dir_init_lock", false)
        val data = postJson("$DRIVE_BASE/file?$COMMON_PARAMS", body).optJSONObject("data")
            ?: JSONObject()
        return QuarkFile(
            fid = data.optString("fid"),
            name = name,
            isDir = true,
            size = 0L,
            updatedAtMs = System.currentTimeMillis(),
            parentFid = parentFid,
        )
    }

    fun rename(fid: String, newName: String) {
        postJson(
            "$DRIVE_BASE/file/rename?$COMMON_PARAMS",
            JSONObject().put("fid", fid).put("file_name", newName),
        )
    }

    fun move(fids: List<String>, toParentFid: String) {
        postJson(
            "$DRIVE_BASE/file/move?$COMMON_PARAMS",
            JSONObject()
                .put("action_type", 1)
                .put("to_pdir_fid", toParentFid)
                .put("filelist", JSONArray(fids)),
        )
    }

    /** 删除（夸克口径进回收站）；异步任务时等它完成再返回，便于回读确认。 */
    fun delete(fids: List<String>) {
        val json = postJson(
            "$DRIVE_BASE/file/delete?$COMMON_PARAMS",
            JSONObject()
                .put("action_type", 2)
                .put("filelist", JSONArray(fids))
                .put("exclude_fids", JSONArray()),
        )
        awaitTask(json.optJSONObject("data"))
    }

    /**
     * 取下载直链。412 是夸克对请求头/入口的防盗链拦截：依次换
     * 客户端 UA→网页 UA→备用域名入口重试，不在同一法子上重复撞。
     * 直链下载时仍需带 Cookie、UA 与 Referer（见下载引擎）。
     */
    /** 下载直链 + 服务端原文件名（file_name，取不到为 null，引擎再用探活头回填）。 */
    data class DownloadLink(val url: String, val fileName: String?)

    fun downloadUrl(fid: String): String = downloadLink(fid).url

    fun downloadLink(fid: String): DownloadLink {
        // 取链前先刷新 __puus：直链签名绑定取链时刻的 Cookie，过期必 412。
        refreshSession()
        val body = JSONObject().put("fids", JSONArray().put(fid))
        val attempts = listOf(
            Triple(
                "$DRIVE_BASE/file/download?pr=ucpro&fr=pc&sys=win32&ve=3.23.2",
                body,
                CLIENT_UA,
            ),
            Triple("$DRIVE_BASE/file/download?$COMMON_PARAMS", body, CLIENT_UA),
            Triple("$DRIVE_BASE/file/download?pr=ucpro&fr=pc", body, WEB_UA),
            Triple(
                "https://drive.quark.cn/1/clouddrive/file/download?$COMMON_PARAMS",
                body,
                CLIENT_UA,
            ),
        )
        var lastFailure: QuarkException? = null
        for ((url, attemptBody, ua) in attempts) {
            try {
                val json = execute(
                    Request.Builder().url(url)
                        .post(attemptBody.toString().toRequestBody(JSON_MEDIA)),
                    ua = ua,
                )
                val first = json.optJSONArray("data")?.optJSONObject(0)
                val downloadUrl = first?.optString("download_url").orEmpty()
                if (downloadUrl.isNotBlank()) {
                    val serverName = first?.optString("file_name")
                        ?.ifBlank { first.optString("fileName") }
                        ?.takeIf { it.isNotBlank() }
                    return DownloadLink(downloadUrl, serverName)
                }
                lastFailure = QuarkException("没拿到下载直链，可能是文件过大或账号受限，稍后再试")
            } catch (failure: QuarkLoginExpiredException) {
                throw failure
            } catch (failure: QuarkException) {
                lastFailure = failure
            }
        }
        throw lastFailure ?: QuarkException("没拿到下载直链，稍后再试")
    }

    /**
     * 分享链接转存到自己网盘。返回转存后顶层文件 fid 列表（拿不到时为空，
     * 调用方按目录回读确认）。[toParentFid] 为 "0" 表示根目录。
     */
    /** 分享会话：stoken + 顶层条目（转存与免转存直下共用）。 */
    fun shareSession(share: QuarkShareLink): Pair<String, List<QuarkFile>> {
        val tokenJson = postJson(
            "$DRIVE_BASE/share/sharepage/token?$COMMON_PARAMS",
            JSONObject().put("pwd_id", share.pwdId).put("passcode", share.passcode),
        )
        val stoken = tokenJson.optJSONObject("data")?.optString("stoken").orEmpty()
        if (stoken.isBlank()) {
            throw QuarkException("分享链接打不开，可能是提取码不对或链接已失效")
        }
        val detailUrl = "$DRIVE_BASE/share/sharepage/detail?$COMMON_PARAMS" +
            "&pwd_id=${enc(share.pwdId)}&stoken=${enc(stoken)}&pdir_fid=0&force=0" +
            "&_page=1&_size=200&_fetch_banner=1&_fetch_share=1&_fetch_total=1" +
            "&_sort=${enc(QuarkSort.UPDATED_DESC.wire)}"
        val items = parseFiles(
            getJson(detailUrl).optJSONObject("data")?.optJSONArray("list"),
        )
        if (items.isEmpty()) throw QuarkException("分享里没有可下载的文件")
        return stoken to items
    }

    /**
     * 免转存直下取链（2.2.2）：自己分享给自己时夸克禁止转存
     * （「用户禁止转存自己的分享」），绕过转存、带分享凭证直接换直链。
     * 与云析 getShareDownloadLinkWithoutSave 同形态接口。
     */
    fun shareDownloadLink(share: QuarkShareLink, item: QuarkFile): DownloadLink {
        val (stoken, items) = shareSession(share)
        val target = items.firstOrNull { it.fid == item.fid } ?: item
        refreshSession()
        val body = JSONObject()
            .put("fids", JSONArray().put(target.fid))
            .put("fids_token", JSONArray().put(target.shareFidToken))
            .put("pwd_id", share.pwdId)
            .put("stoken", stoken)
            .put("speedup_session", "")
            .put("token", "")
        val json = execute(
            Request.Builder()
                .url("$DRIVE_BASE/file/download?pr=ucpro&fr=pc&sys=win32&ve=3.23.2")
                .post(body.toString().toRequestBody(JSON_MEDIA)),
        )
        val first = json.optJSONArray("data")?.optJSONObject(0)
        val url = first?.optString("download_url").orEmpty()
        if (url.isBlank()) throw QuarkException("没拿到下载直链，可能是文件过大或账号受限，稍后再试")
        return DownloadLink(url, first?.optString("file_name")?.takeIf { it.isNotBlank() })
    }

    fun saveShare(share: QuarkShareLink, toParentFid: String = "0"): List<String> {
        val (stoken, items) = shareSession(share)
        val saveJson = postJson(
            "$DRIVE_BASE/share/sharepage/save?$COMMON_PARAMS",
            JSONObject()
                .put("fid_list", JSONArray(items.map { it.fid }))
                .put("fid_token_list", JSONArray(items.map { it.shareFidToken }))
                .put("to_pdir_fid", toParentFid)
                .put("pwd_id", share.pwdId)
                .put("stoken", stoken)
                .put("pdir_fid", "0")
                .put("scene", "link"),
        )
        val data = awaitTask(saveJson.optJSONObject("data"))
        val topFids = data?.optJSONObject("save_as")?.optJSONArray("save_as_top_fids")
        return buildList {
            if (topFids != null) {
                for (i in 0 until topFids.length()) {
                    topFids.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
    }

    /** 异步任务轮询（删除/转存）：status==2 完成；超时不报错，交回读确认。 */
    private fun awaitTask(data: JSONObject?): JSONObject? {
        val taskId = data?.optString("task_id").orEmpty()
        if (taskId.isBlank()) return data
        var last = data
        repeat(20) {
            val status = last?.optInt("status", -1) ?: -1
            if (status == 2) return last
            if (status == 3) throw QuarkException("夸克那边处理失败了，稍后再试一次")
            Thread.sleep(600)
            last = runCatching {
                getJson("$DRIVE_BASE/task?$COMMON_PARAMS&task_id=${enc(taskId)}&retry_index=$it")
                    .optJSONObject("data")
            }.getOrNull() ?: return last
        }
        return last
    }

    private fun parseFiles(array: JSONArray?): List<QuarkFile> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val fid = item.optString("fid")
                if (fid.isBlank()) continue
                add(
                    QuarkFile(
                        fid = fid,
                        name = item.optString("file_name").ifBlank { "未命名" },
                        isDir = item.optBoolean("dir", false) || item.optInt("file_type", 1) == 0,
                        size = item.optLong("size", 0L),
                        updatedAtMs = item.optLong("updated_at", 0L),
                        parentFid = item.optString("pdir_fid"),
                        shareFidToken = item.optString("share_fid_token"),
                    ),
                )
            }
        }
    }

    private fun getJson(url: String): JSONObject = execute(Request.Builder().url(url).get())

    private fun postJson(url: String, body: JSONObject): JSONObject = execute(
        Request.Builder().url(url)
            .post(body.toString().toRequestBody(JSON_MEDIA)),
    )

    private fun execute(builder: Request.Builder, ua: String = CLIENT_UA): JSONObject {
        throttle()
        val request = builder
            .header("Cookie", cookie)
            .header("User-Agent", ua)
            .header("Referer", "https://pan.quark.cn/")
            .header("Accept", "application/json, text/plain, */*")
            .build()
        val response = try {
            http.newCall(request).execute()
        } catch (error: IOException) {
            throw QuarkException("连不上夸克，检查网络后重试")
        }
        response.use {
            mergeSetCookies(it.headers("Set-Cookie"))
            val text = it.body?.string().orEmpty()
            if (it.code == 401 || it.code == 403) throw QuarkLoginExpiredException()
            if (it.code == 412) {
                throw QuarkException(
                    "夸克拦截了这次请求（412，多半是请求头被防盗链拦下），已自动换法重试仍没成，稍后再试或重新登录",
                    httpCode = 412,
                )
            }
            val json = runCatching { JSONObject(text) }.getOrNull()
                ?: throw QuarkException(
                    "夸克返回了看不懂的数据（HTTP ${it.code}），可能是接口改版了，稍后再试",
                    httpCode = it.code,
                )
            val code = json.optInt("code", 0)
            val status = json.optInt("status", 200)
            if (code != 0 || status >= 400) {
                val serverMessage = json.optString("message").trim()
                if (code in LOGIN_CODES || serverMessage.contains("登录") ||
                    serverMessage.contains("未登录", ignoreCase = true)
                ) {
                    throw QuarkLoginExpiredException()
                }
                throw QuarkException(humanMessage(code, serverMessage))
            }
            return json
        }
    }

    private fun humanMessage(code: Int, serverMessage: String): String = when {
        code == 23018 -> "这个文件太大，当前账号或登录方式不允许直接下载，换小一点的文件或在夸克 App 里下"
        serverMessage.contains("容量") || serverMessage.contains("空间") ->
            "网盘空间不够了，清理后再试"
        serverMessage.contains("同名") || serverMessage.contains("已存在") ->
            "已经有同名文件了，换个名字再试"
        serverMessage.contains("禁止转存") || serverMessage.contains("自己的分享") ->
            "夸克禁止转存自己的分享"
        serverMessage.contains("频繁") || serverMessage.contains("风控") || code == 429 ->
            "操作太频繁被夸克限流了，等一会儿再试"
        serverMessage.isNotBlank() && serverMessage.length <= 60 &&
            serverMessage.none { it.isDigit() && serverMessage.length < 6 } ->
            "夸克没完成这次操作：$serverMessage"
        else -> "夸克没完成这次操作，稍后再试；一直失败可能是接口改版，需要跟版修复"
    }

    private fun enc(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

    companion object {
        const val PAN_BASE = "https://pan.quark.cn"
        const val DRIVE_BASE = "https://drive-pc.quark.cn/1/clouddrive"
        const val COMMON_PARAMS = "pr=ucpro&fr=pc&uc_param_str="

        /**
         * 夸克 PC 客户端 UA：网页 UA 取大文件直链会被服务端按产品限大小拒绝，
         * API 与 CDN 下载统一用客户端 UA（公开接口行为，独立实现）。
         */
        const val WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Safari/537.36"

        const val CLIENT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.12-a038f7b798 " +
                "Safari/537.36 Channel/pckk_other_ch"

        private val JSON_MEDIA = "application/json;charset=UTF-8".toMediaType()
        private val LOGIN_CODES = setOf(31001, 31002, 40001, 401, 403, 10001)

        private val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        // 全局最小请求间隔：克制频率防风控（下载分片不走这里）。
        private val throttleLock = Any()
        private var lastRequestAtMs = 0L
        private const val MIN_INTERVAL_MS = 350L

        private fun throttle() {
            synchronized(throttleLock) {
                val now = System.currentTimeMillis()
                val wait = lastRequestAtMs + MIN_INTERVAL_MS - now
                if (wait > 0) Thread.sleep(wait)
                lastRequestAtMs = System.currentTimeMillis()
            }
        }

        /** 用本机加密登录态建客户端；未登录直接抛人话异常。 */
        fun fromStoredSession(context: Context): QuarkApiClient {
            val cookie = QuarkSessionStore.cookie(context) ?: throw QuarkLoginExpiredException(
                "还没登录夸克网盘，请到「连接器与插件 → 夸克网盘」手动登录一次",
            )
            return QuarkApiClient(cookie) { updated ->
                runCatching { QuarkSessionStore.saveCookie(context, updated) }
            }
        }
    }
}

internal data class QuarkShareLink(val pwdId: String, val passcode: String)

/** 分享链接解析：支持 pan.quark.cn/s/xxxx、带 ?pwd=、文本里「提取码: xxxx」。 */
internal object QuarkShareLinks {
    private val ID_REGEX = Regex("""quark\.cn/s/([A-Za-z0-9]+)""")
    private val PWD_QUERY_REGEX = Regex("""[?&]pwd=([A-Za-z0-9]{4,8})""")
    private val PWD_TEXT_REGEX = Regex("""(?:提取码|密码|pwd)[:：\s]*([A-Za-z0-9]{4,8})""")

    fun parse(text: String): QuarkShareLink? {
        val pwdId = ID_REGEX.find(text)?.groupValues?.get(1) ?: return null
        val passcode = PWD_QUERY_REGEX.find(text)?.groupValues?.get(1)
            ?: PWD_TEXT_REGEX.find(text)?.groupValues?.get(1)
            ?: ""
        return QuarkShareLink(pwdId = pwdId, passcode = passcode)
    }
}
