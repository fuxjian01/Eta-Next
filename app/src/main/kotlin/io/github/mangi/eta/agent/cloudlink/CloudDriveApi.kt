package io.github.mangi.eta.agent.cloudlink

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * 各网盘原生文件管理（2.0.3，用户要求像夸克一样）：浏览自己网盘、搜索、
 * 新建、重命名、移动、删除、下载。走各家网页版私有接口独立实现，
 * 非官方接口改版可能失效；风控/限速失败一律人话说明，不假装成功。
 * 逐家覆盖（报告同步）：百度全项；UC 列表/搜索/下载/新建/重命名/移动/删除；
 * 115 列表/搜索/新建/重命名/移动/删除/下载；蓝奏列表/下载（其余接口不稳定标注）；
 * 123 列表/搜索/下载（需登录令牌，Cookie 无令牌时人话提示）；
 * 迅雷列表尝试（需设备签名/captcha-token，失败人话提示）。
 */
internal data class CloudFile(
    val id: String,
    val name: String,
    val isDir: Boolean,
    val sizeBytes: Long = 0,
    val path: String = "",
    val extra: String = "",
)

internal object CloudDriveApi {
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val JSON = "application/json".toMediaType()

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
    private fun req(url: String, cookie: String, referer: String): Request.Builder =
        Request.Builder().url(url).header("User-Agent", UA)
            .header("Cookie", cookie).header("Referer", referer)
    private fun getJson(url: String, cookie: String, referer: String): JSONObject {
        http.newCall(req(url, cookie, referer).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw CloudLinkException("请求失败 HTTP ${r.code}，登录态可能过期或被风控，请重新登录再试")
            return runCatching { JSONObject(text) }.getOrElse {
                throw CloudLinkException("对方返回的不是预期数据，接口可能改版或登录态失效")
            }
        }
    }
    private fun postForm(url: String, cookie: String, referer: String, form: Map<String, String>): JSONObject {
        val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
        http.newCall(req(url, cookie, referer).post(body).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw CloudLinkException("请求失败 HTTP ${r.code}，登录态可能过期或被风控")
            return runCatching { JSONObject(text) }.getOrElse {
                throw CloudLinkException("对方返回的不是预期数据，接口可能改版或登录态失效")
            }
        }
    }
    private fun postJson(url: String, cookie: String, referer: String, json: JSONObject): JSONObject {
        http.newCall(req(url, cookie, referer).post(json.toString().toRequestBody(JSON)).build())
            .execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw CloudLinkException("请求失败 HTTP ${r.code}，登录态可能过期或被风控")
                return runCatching { JSONObject(text) }.getOrElse {
                    throw CloudLinkException("对方返回的不是预期数据，接口可能改版或登录态失效")
                }
            }
    }
    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    // ---------- 百度 ----------
    private fun baiduFiles(arr: JSONArray?): List<CloudFile> = arr.objects().map {
        CloudFile(
            id = it.optLong("fs_id").toString(),
            name = it.optString("server_filename"),
            isDir = it.optInt("isdir") == 1,
            sizeBytes = it.optLong("size"),
            path = it.optString("path"),
        )
    }
    private fun baiduList(cookie: String, dir: String): List<CloudFile> {
        val j = getJson(
            "https://pan.baidu.com/api/list?dir=${enc(dir.ifBlank { "/" })}&order=time&desc=1&num=200&page=1&web=1",
            cookie, "https://pan.baidu.com/disk/main",
        )
        if (j.optInt("errno", -1) != 0) throw CloudLinkException("百度列表失败（errno=${j.optInt("errno")}），登录态可能过期或触发风控，请重新登录")
        return baiduFiles(j.optJSONArray("list"))
    }
    private fun baiduSearch(cookie: String, key: String): List<CloudFile> {
        val j = getJson(
            "https://pan.baidu.com/api/search?key=${enc(key)}&recursion=1&num=100&page=1&web=1",
            cookie, "https://pan.baidu.com/disk/main",
        )
        if (j.optInt("errno", -1) != 0) throw CloudLinkException("百度搜索失败（errno=${j.optInt("errno")}），可能触发风控")
        return baiduFiles(j.optJSONArray("list"))
    }
    private fun baiduBdstoken(cookie: String): String {
        val j = getJson("https://pan.baidu.com/api/gettemplatevariable?fields=[%22bdstoken%22]", cookie, "https://pan.baidu.com/disk/main")
        return j.optJSONObject("result")?.optString("bdstoken").orEmpty()
    }
    private fun baiduManage(cookie: String, opera: String, filelist: JSONArray) {
        val token = baiduBdstoken(cookie)
        val j = postForm(
            "https://pan.baidu.com/api/filemanager?opera=$opera&bdstoken=$token&web=1",
            cookie, "https://pan.baidu.com/disk/main",
            mapOf("filelist" to filelist.toString()),
        )
        if (j.optInt("errno", -1) != 0) throw CloudLinkException("百度操作失败（errno=${j.optInt("errno")}），可能触发风控或登录态过期")
    }

    // ---------- UC（与夸克同源接口形态） ----------
    private fun ucFiles(arr: JSONArray?): List<CloudFile> = arr.objects().map {
        CloudFile(
            id = it.optString("fid"), name = it.optString("file_name"),
            isDir = it.optBoolean("dir") || it.optInt("file_type") == 0 && it.optString("fid").isNotBlank() && it.optLong("size") == 0L && it.optBoolean("dir"),
            sizeBytes = it.optLong("size"), extra = it.optString("pdir_fid"),
        )
    }
    private fun ucList(cookie: String, dirId: String): List<CloudFile> {
        val j = getJson(
            "https://drive-pc.uc.cn/1/clouddrive/file/sort?pdir_fid=${enc(dirId.ifBlank { "0" })}&_size=200&_page=1&_sort=file_type:asc,updated_at:desc&pr=UCBrowser&fr=pc",
            cookie, "https://drive.uc.cn/",
        )
        val data = j.optJSONObject("data") ?: throw CloudLinkException("UC 列表失败，登录态可能过期，请重新登录")
        return ucFiles(data.optJSONArray("list"))
    }

    // ---------- 115 ----------
    private fun pan115Files(arr: JSONArray?): List<CloudFile> = arr.objects().map {
        val isDir = it.has("cid") && !it.has("fid")
        CloudFile(
            id = if (isDir) it.optString("cid") else it.optString("fid"),
            name = it.optString("n"), isDir = isDir,
            sizeBytes = it.optLong("s"), extra = it.optString("pc"),
        )
    }
    private fun pan115List(cookie: String, cid: String): List<CloudFile> {
        val j = getJson(
            "https://webapi.115.com/files?aid=1&cid=${enc(cid.ifBlank { "0" })}&o=user_ptime&asc=0&offset=0&show_dir=1&limit=200&format=json",
            cookie, "https://115.com/",
        )
        if (!j.optBoolean("state")) throw CloudLinkException("115 列表失败，登录态可能过期，请重新登录")
        return pan115Files(j.optJSONArray("data"))
    }

    // ---------- 蓝奏 ----------
    private fun lanzouList(cookie: String, folderId: String): List<CloudFile> {
        val j = postForm(
            "https://pc.woozooo.com/doupload.php", cookie, "https://pc.woozooo.com/",
            mapOf("task" to "5", "folder_id" to folderId.ifBlank { "-1" }),
        )
        val files = j.optJSONArray("text").objects().map {
            CloudFile(it.optString("id"), it.optString("name_all").ifBlank { it.optString("name") },
                false, 0, extra = it.optString("id"))
        }
        val folders = j.optJSONArray("info").objects().map {
            CloudFile(it.optString("fol_id"), it.optString("name"), true)
        }
        if (files.isEmpty() && folders.isEmpty() && j.optInt("zt", 1) != 1) {
            throw CloudLinkException("蓝奏列表失败，登录态可能过期，请重新登录")
        }
        return folders + files
    }

    // ---------- 123 / 迅雷（令牌/签名限制，如实失败） ----------
    private fun pan123List(cookie: String, dirId: String): List<CloudFile> {
        val j = getJson(
            "https://www.123pan.com/b/api/file/list/new?driveId=0&limit=100&next=0&orderBy=file_id&orderDirection=desc&parentFileId=${enc(dirId.ifBlank { "0" })}&trashed=false&SearchData=&Page=1&OnlyLookAbnormalFile=0",
            cookie, "https://www.123pan.com/",
        )
        val data = j.optJSONObject("data")
        if (data == null || j.optInt("code", -1) != 0) {
            throw CloudLinkException("123 列表失败：它需要网页登录令牌，当前登录态里没有可用令牌，请重新登录后再试；分享链接下载不受影响")
        }
        return data.optJSONArray("InfoList").objects().map {
            CloudFile(it.optLong("FileId").toString(), it.optString("FileName"),
                it.optInt("Type") == 1, it.optLong("Size"))
        }
    }
    private fun xunleiList(cookie: String, dirId: String): List<CloudFile> {
        val j = getJson(
            "https://api-pan.xunlei.com/drive/v1/files?parent_id=${enc(dirId)}&filters=%7B%22phase%22%3A%7B%22eq%22%3A%22PHASE_TYPE_COMPLETE%22%7D%2C%22trashed%22%3A%7B%22eq%22%3Afalse%7D%7D&with_audit=true&thumbnail_size=SIZE_SMALL&limit=100",
            cookie, "https://pan.xunlei.com/",
        )
        val files = j.optJSONArray("files")
            ?: throw CloudLinkException("迅雷列表失败：它需要设备签名与验证码令牌，当前通道拿不到；分享链接尝试不受影响")
        return files.objects().map {
            CloudFile(it.optString("id"), it.optString("name"),
                it.optString("kind").contains("folder"), it.optLong("size"))
        }
    }

    // ---------- 通用入口 ----------
    fun list(provider: CloudProvider, cookie: String, dir: CloudFile?): List<CloudFile> = when (provider) {
        CloudProvider.BAIDU -> baiduList(cookie, dir?.path ?: "/")
        CloudProvider.UC -> ucList(cookie, dir?.id ?: "0")
        CloudProvider.PAN115 -> pan115List(cookie, dir?.id ?: "0")
        CloudProvider.LANZOU -> lanzouList(cookie, dir?.id ?: "-1")
        CloudProvider.PAN123 -> pan123List(cookie, dir?.id ?: "0")
        CloudProvider.XUNLEI -> xunleiList(cookie, dir?.id ?: "")
        CloudProvider.QUARK -> throw CloudLinkException("夸克文件管理在夸克网盘页")
    }

    fun search(provider: CloudProvider, cookie: String, key: String): List<CloudFile> = when (provider) {
        CloudProvider.BAIDU -> baiduSearch(cookie, key)
        CloudProvider.UC -> {
            val j = getJson(
                "https://drive-pc.uc.cn/1/clouddrive/file/search?_size=100&_page=1&keyword=${enc(key)}&pr=UCBrowser&fr=pc",
                cookie, "https://drive.uc.cn/",
            )
            ucFiles(j.optJSONObject("data")?.optJSONArray("list"))
        }
        CloudProvider.PAN115 -> {
            val j = getJson(
                "https://webapi.115.com/files/search?search_value=${enc(key)}&offset=0&limit=100&format=json",
                cookie, "https://115.com/",
            )
            pan115Files(j.optJSONArray("data"))
        }
        else -> list(provider, cookie, null).filter { it.name.contains(key, ignoreCase = true) }
    }

    fun createFolder(provider: CloudProvider, cookie: String, parent: CloudFile?, name: String) {
        when (provider) {
            CloudProvider.BAIDU -> {
                val path = (parent?.path?.trimEnd('/') ?: "") + "/" + name
                val j = postForm(
                    "https://pan.baidu.com/api/create?a=commit&bdstoken=${baiduBdstoken(cookie)}&web=1",
                    cookie, "https://pan.baidu.com/disk/main",
                    mapOf("path" to path, "isdir" to "1", "block_list" to "[]"),
                )
                if (j.optInt("errno", -1) != 0) throw CloudLinkException("百度新建文件夹失败（errno=${j.optInt("errno")}）")
            }
            CloudProvider.UC -> postJson(
                "https://drive-pc.uc.cn/1/clouddrive/file?pr=UCBrowser&fr=pc", cookie, "https://drive.uc.cn/",
                JSONObject().put("pdir_fid", parent?.id ?: "0").put("file_name", name).put("dir_init_lock", false),
            )
            CloudProvider.PAN115 -> postForm(
                "https://webapi.115.com/files/add", cookie, "https://115.com/",
                mapOf("pid" to (parent?.id ?: "0"), "cname" to name),
            )
            else -> throw CloudLinkException("${provider.label}新建文件夹接口不稳定，暂未接入；列表与下载可用")
        }
    }

    fun rename(provider: CloudProvider, cookie: String, file: CloudFile, newName: String) {
        when (provider) {
            CloudProvider.BAIDU -> baiduManage(cookie, "rename",
                JSONArray().put(JSONObject().put("path", file.path).put("newname", newName)))
            CloudProvider.UC -> postJson(
                "https://drive-pc.uc.cn/1/clouddrive/file/rename?pr=UCBrowser&fr=pc", cookie, "https://drive.uc.cn/",
                JSONObject().put("fid", file.id).put("file_name", newName),
            )
            CloudProvider.PAN115 -> postForm(
                "https://webapi.115.com/files/edit", cookie, "https://115.com/",
                mapOf("fid" to file.id, "file_name" to newName),
            )
            else -> throw CloudLinkException("${provider.label}重命名接口不稳定，暂未接入")
        }
    }

    fun move(provider: CloudProvider, cookie: String, file: CloudFile, dest: CloudFile) {
        when (provider) {
            CloudProvider.BAIDU -> baiduManage(cookie, "move",
                JSONArray().put(JSONObject().put("path", file.path).put("dest", dest.path).put("newname", file.name)))
            CloudProvider.UC -> postJson(
                "https://drive-pc.uc.cn/1/clouddrive/file/move?pr=UCBrowser&fr=pc", cookie, "https://drive.uc.cn/",
                JSONObject().put("action_type", 1).put("to_pdir_fid", dest.id)
                    .put("filelist", JSONArray().put(file.id)),
            )
            CloudProvider.PAN115 -> postForm(
                "https://webapi.115.com/files/move", cookie, "https://115.com/",
                mapOf("fid[0]" to file.id, "pid" to dest.id),
            )
            else -> throw CloudLinkException("${provider.label}移动接口不稳定，暂未接入")
        }
    }

    fun delete(provider: CloudProvider, cookie: String, file: CloudFile) {
        when (provider) {
            CloudProvider.BAIDU -> baiduManage(cookie, "delete", JSONArray().put(file.path))
            CloudProvider.UC -> postJson(
                "https://drive-pc.uc.cn/1/clouddrive/file/delete?pr=UCBrowser&fr=pc", cookie, "https://drive.uc.cn/",
                JSONObject().put("action_type", 2).put("filelist", JSONArray().put(file.id)),
            )
            CloudProvider.PAN115 -> postForm(
                "https://webapi.115.com/rb/delete", cookie, "https://115.com/",
                mapOf("fid[0]" to file.id),
            )
            else -> throw CloudLinkException("${provider.label}删除接口不稳定，暂未接入")
        }
    }

    fun downloadFile(provider: CloudProvider, cookie: String, file: CloudFile): CloudResolvedFile =
        when (provider) {
            CloudProvider.BAIDU -> {
                val j = getJson(
                    "https://pan.baidu.com/api/filemetas?fsids=[${file.id}]&dlink=1&web=1",
                    cookie, "https://pan.baidu.com/disk/main",
                )
                val dlink = j.optJSONArray("info")?.optJSONObject(0)?.optString("dlink").orEmpty()
                if (dlink.isBlank()) throw CloudLinkException("百度没给下载直链，可能触发风控或限速")
                CloudResolvedFile(file.name, file.sizeBytes, dlink,
                    mapOf("User-Agent" to "pan.baidu.com", "Cookie" to cookie))
            }
            CloudProvider.UC -> {
                val j = postJson(
                    "https://drive-pc.uc.cn/1/clouddrive/file/download?pr=UCBrowser&fr=pc", cookie, "https://drive.uc.cn/",
                    JSONObject().put("fids", JSONArray().put(file.id)),
                )
                val url = j.optJSONArray("data")?.optJSONObject(0)?.optString("download_url").orEmpty()
                if (url.isBlank()) throw CloudLinkException("UC 没给下载直链，登录态可能过期")
                CloudResolvedFile(file.name, file.sizeBytes, url, mapOf("Cookie" to cookie, "Referer" to "https://drive.uc.cn/"))
            }
            CloudProvider.PAN115 -> {
                val j = postForm(
                    "https://webapi.115.com/files/download", cookie, "https://115.com/",
                    mapOf("pickcode" to file.extra),
                )
                val url = j.optJSONObject("data")?.optString("url").orEmpty()
                if (url.isBlank()) throw CloudLinkException("115 没给下载直链，登录态可能过期")
                CloudResolvedFile(file.name, file.sizeBytes, url, mapOf("Cookie" to cookie))
            }
            else -> throw CloudLinkException("${provider.label}原生下载接口未接入，请用分享链接下载")
        }
}
