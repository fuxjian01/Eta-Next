package io.github.mangi.eta.agent.cloudlink

import java.util.concurrent.TimeUnit
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 网盘分享链接直下通道（1.7.3，独立实现）。
 *
 * 思路借鉴云取 YunGet 一类工具「发分享链接直接解析下载、不用装网盘插件」
 * 的产品形态，未复制其 AGPL 代码；各通道按公开可观察的网页版接口形态
 * 独立编写，接口非官方、改版可能失效，失败一律人话说明。
 *
 * 支持与登录态（如实标注）：
 * - 蓝奏云：免登录解析直链（有提取码时带码）。
 * - 123云盘：免登录解析分享列表并取直链（部分文件服务端可能要求登录）。
 * - 夸克：走 Next 已登录夸克会话转存后下载（见 CloudLinkTool），未登录需先登录。
 * - UC：可尝试解析分享信息，下载需 UC 登录态转存，Next 未接入 UC 登录。
 * - 115：可尝试解析分享列表，下载需 115 登录态，Next 未接入。
 * - 迅雷：需迅雷登录态与设备签名，Next 未接入，只识别链接。
 * - 百度：风控强（BDUSS 登录态、验证码、限速），本版只识别不直下，避免账号风险。
 */
internal enum class CloudProvider(
    val label: String,
    val loginNote: String,
    val support: String,
) {
    QUARK("夸克网盘", "需 Next 内已登录夸克（连接器与插件→夸克网盘）", "转存后下载"),
    UC("UC网盘", "需登录 UC（网盘页有登录入口），登录后转存下载", "登录后转存下载"),
    PAN123("123云盘", "免登录解析（个别文件服务端可能要求登录）", "直链下载"),
    LANZOU("蓝奏云", "免登录", "直链下载"),
    PAN115("115网盘", "需登录 115（网盘页有登录入口）", "登录后尝试直链"),
    XUNLEI("迅雷云盘", "可保存迅雷登录态，下载还需设备签名", "登录后尝试直下"),
    BAIDU(
        "百度网盘",
        "百度风控强：需 BDUSS 登录态，易触发验证码与限速，有账号风险",
        "登录后尝试直下（风控提示）",
    ),
}

internal data class CloudShareLink(
    val provider: CloudProvider,
    val shareId: String,
    val passcode: String,
    val url: String,
)

internal data class CloudResolvedFile(
    val name: String,
    val sizeBytes: Long,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
)

internal class CloudLinkException(
    message: String,
    val code: String = "CLOUD_LINK_FAILED",
) : Exception(message)

internal object CloudLinkParser {
    private val PATTERNS: List<Pair<CloudProvider, Regex>> = listOf(
        CloudProvider.QUARK to Regex("""pan\.quark\.cn/s/([A-Za-z0-9]+)"""),
        CloudProvider.UC to Regex("""(?:drive\.)?uc\.cn/s/([A-Za-z0-9]+)"""),
        CloudProvider.PAN123 to Regex(
            """(?:123pan|123684|123865|123952|123912|123pan\.cn)[a-z0-9.-]*/s/([A-Za-z0-9-]+)""",
        ),
        CloudProvider.LANZOU to Regex(
            """(?:[a-z0-9-]+\.)?(?:lanzou[a-z]?|lanzn|lanzoux)\.(?:com|net|org)/([A-Za-z0-9]+)""",
        ),
        CloudProvider.PAN115 to Regex("""115\.com/s/([A-Za-z0-9]+)"""),
        CloudProvider.XUNLEI to Regex("""pan\.xunlei\.com/s/([A-Za-z0-9_-]+)"""),
        CloudProvider.BAIDU to Regex("""pan\.baidu\.com/s/([A-Za-z0-9_-]+)"""),
    )
    private val URL_REGEX = Regex("""https?://[^\s"'<>）)]+""")
    private val PWD_QUERY = Regex("""[?&](?:pwd|password|passcode)=([A-Za-z0-9]{4,8})""")
    private val PWD_TEXT = Regex("""(?:提取码|密码|访问码|pwd)[:：\s]*([A-Za-z0-9]{4,8})""")

    /** 从一段文本（链接+提取码混排）里认出网盘分享链接；认不出返回 null。 */
    fun parse(text: String): CloudShareLink? {
        for ((provider, regex) in PATTERNS) {
            val match = regex.find(text) ?: continue
            val url = URL_REGEX.findAll(text)
                .map { it.value }
                .firstOrNull { regex.containsMatchIn(it) }
                ?: "https://${match.value}"
            val passcode = PWD_QUERY.find(text)?.groupValues?.get(1)
                ?: PWD_TEXT.find(text)?.groupValues?.get(1)
                ?: ""
            return CloudShareLink(provider, match.groupValues[1], passcode, url)
        }
        return null
    }
}

internal object CloudLinkResolver {
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val JSON_MEDIA = "application/json".toMediaType()

    fun resolve(link: CloudShareLink, cookie: String? = null): CloudResolvedFile = when (link.provider) {
        CloudProvider.LANZOU -> resolveLanzou(link)
        CloudProvider.PAN123 -> resolve123(link)
        CloudProvider.PAN115 -> resolve115(link, cookie)
        CloudProvider.UC -> resolveUc(link, cookie)
        CloudProvider.XUNLEI -> resolveXunlei(link, cookie)
        CloudProvider.BAIDU -> resolveBaidu(link, cookie)
        CloudProvider.QUARK -> throw CloudLinkException(
            "夸克链接走已登录会话转存下载通道，不走直链解析。",
            code = "USE_QUARK_CHANNEL",
        )
    }

    // ---- 蓝奏云：分享页取 sign 后 ajaxm 换直链（免登录） ----

    internal fun lanzouSign(html: String): String? =
        Regex("""var\s+sign\s*=\s*'([^']+)'""").find(html)?.groupValues?.get(1)
            ?: Regex("""'sign'\s*:\s*'([^']+)'""").find(html)?.groupValues?.get(1)

    internal fun lanzouAjaxFile(html: String): String? =
        Regex("""ajaxm\.php\?file=(\d+)""").find(html)?.groupValues?.get(1)

    internal fun lanzouIframe(html: String): String? =
        Regex("""<iframe[^>]+src="([^"]+)"""").find(html)?.groupValues?.get(1)

    internal fun lanzouName(html: String): String? {
        val patterns = listOf(
            Regex("""<div class="n_box_3fn"[^>]*>([^<]+)</div>"""),
            Regex("""id="filenajax"[^>]*>([^<]+)<"""),
            Regex("""<title>([^<]+)</title>"""),
        )
        for (regex in patterns) {
            val raw = regex.find(html)?.groupValues?.get(1)?.trim() ?: continue
            val name = raw.substringBefore(" - 蓝奏云").substringBefore("-蓝奏云").trim()
            if (name.isNotEmpty() && name != "蓝奏云") return name
        }
        return null
    }

    internal fun parseLanzouAjax(jsonText: String): String? {
        val json = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        if (json.optInt("zt") != 1) return null
        val dom = json.optString("dom")
        val url = json.optString("url")
        if (dom.isBlank() || url.isBlank()) return null
        return "$dom/file/$url"
    }

    private fun resolveLanzou(link: CloudShareLink): CloudResolvedFile {
        var html = getText(link.url, referer = null)
        val name = lanzouName(html)
        if (lanzouSign(html) == null) {
            lanzouIframe(html)?.let { iframe ->
                val iframeUrl = if (iframe.startsWith("http")) {
                    iframe
                } else {
                    val base = link.url.substringBefore("/s/").substringBeforeLast('/')
                    "$base/${iframe.trimStart('/')}"
                }
                html = getText(iframeUrl, referer = link.url)
            }
        }
        val sign = lanzouSign(html)
            ?: throw CloudLinkException(
                "蓝奏链接解析失败：分享页没拿到下载签名（链接可能失效或需提取码，" +
                    "请确认链接与提取码完整后重发）。",
            )
        val fileId = lanzouAjaxFile(html)
            ?: throw CloudLinkException("蓝奏链接解析失败：分享页缺少文件编号，链接可能已失效。")
        val host = Regex("""https?://[^/]+""").find(link.url)?.value
            ?: "https://www.lanzou.com"
        val form = FormBody.Builder()
            .add("action", "downprocess")
            .add("sign", sign)
            .add("p", link.passcode)
            .build()
        val request = Request.Builder()
            .url("$host/ajaxm.php?file=$fileId")
            .header("User-Agent", UA)
            .header("Referer", link.url)
            .post(form)
            .build()
        val body = executeText(request)
        val direct = parseLanzouAjax(body)
            ?: throw CloudLinkException(
                if (link.passcode.isEmpty()) {
                    "蓝奏直链获取失败：这个分享可能需要提取码，请把提取码一起发我。"
                } else {
                    "蓝奏直链获取失败：提取码可能不对或链接已失效，请核对后重发。"
                },
            )
        return CloudResolvedFile(
            name = name ?: "蓝奏文件",
            sizeBytes = -1L,
            url = direct,
            headers = mapOf("User-Agent" to UA, "Referer" to link.url),
        )
    }

    // ---- 123云盘：分享列表 + 下载信息（免登录尝试） ----

    internal data class Pan123Entry(
        val fileId: Long,
        val name: String,
        val size: Long,
        val isDir: Boolean,
        val etag: String,
        val s3KeyFlag: String,
    )

    internal fun parse123List(jsonText: String): List<Pan123Entry> {
        val data = runCatching { JSONObject(jsonText).optJSONObject("data") }
            .getOrNull() ?: return emptyList()
        val list = data.optJSONArray("InfoList") ?: return emptyList()
        return buildList {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                add(
                    Pan123Entry(
                        fileId = item.optLong("FileId"),
                        name = item.optString("FileName"),
                        size = item.optLong("Size", -1L),
                        isDir = item.optInt("Type") == 1,
                        etag = item.optString("Etag"),
                        s3KeyFlag = item.optString("S3KeyFlag"),
                    ),
                )
            }
        }
    }

    internal fun parse123Download(jsonText: String): String? {
        val data = runCatching { JSONObject(jsonText).optJSONObject("data") }
            .getOrNull() ?: return null
        return data.optString("DownloadUrl").takeIf(String::isNotBlank)
    }

    private fun resolve123(link: CloudShareLink): CloudResolvedFile {
        fun list(parentId: Long): List<Pan123Entry> {
            val url = "https://www.123pan.com/b/api/share/get" +
                "?shareKey=${link.shareId}&SharePwd=${link.passcode}" +
                "&ParentFileId=$parentId&limit=100&next=1" +
                "&orderBy=share_id&orderDirection=desc"
            val request = Request.Builder().url(url)
                .header("User-Agent", UA)
                .header("platform", "web")
                .header("app-version", "3")
                .header("Referer", link.url)
                .build()
            return parse123List(executeText(request))
        }
        var entries = list(0)
        if (entries.isEmpty()) {
            throw CloudLinkException(
                "123云盘分享解析为空：链接可能失效，或需要提取码（请把提取码一起发我）。",
            )
        }
        if (entries.all { it.isDir }) {
            entries = list(entries.first().fileId)
        }
        val file = entries.firstOrNull { !it.isDir }
            ?: throw CloudLinkException("123云盘分享里只有文件夹，本版先下第一个文件未找到，请发具体文件链接。")
        val body = JSONObject()
            .put("ShareKey", link.shareId)
            .put("FileID", file.fileId)
            .put("S3KeyFlag", file.s3KeyFlag)
            .put("Size", file.size)
            .put("Etag", file.etag)
            .toString()
        val request = Request.Builder()
            .url("https://www.123pan.com/b/api/share/download/info")
            .header("User-Agent", UA)
            .header("platform", "web")
            .header("app-version", "3")
            .header("Referer", link.url)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val direct = parse123Download(executeText(request))
            ?: throw CloudLinkException(
                "123云盘取直链失败：服务端可能要求登录或链接已失效。" +
                    "已解析到文件「${file.name}」，可在 123云盘 App/网页登录后下载。",
                code = "LOGIN_REQUIRED",
            )
        return CloudResolvedFile(
            name = file.name.ifBlank { "123文件" },
            sizeBytes = file.size,
            url = direct,
            headers = mapOf("User-Agent" to UA, "Referer" to link.url),
        )
    }

    // ---- 115：解析列表，下载需登录态 ----

    private fun resolve115(link: CloudShareLink, cookie: String?): CloudResolvedFile {
        val url = "https://webapi.115.com/share/snap" +
            "?share_code=${link.shareId}&receive_code=${link.passcode}&offset=0&limit=32"
        val request = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Referer", link.url)
            .build()
        val json = runCatching { JSONObject(executeText(request)) }.getOrNull()
        val list = json?.optJSONObject("data")?.optJSONArray("list")
        val first = list?.optJSONObject(0)
        val name = first?.optString("n").orEmpty()
        if (!cookie.isNullOrBlank() && first != null) {
            val fileId = first.optString("fid").ifBlank { first.optString("file_id") }
            if (fileId.isNotBlank()) {
                val downloadRequest = Request.Builder()
                    .url(
                        "https://webapi.115.com/share/download" +
                            "?share_code=${link.shareId}&receive_code=${link.passcode}" +
                            "&file_id=$fileId",
                    )
                    .header("User-Agent", UA)
                    .header("Referer", link.url)
                    .header("Cookie", cookie)
                    .build()
                val downloadJson = runCatching {
                    JSONObject(executeText(downloadRequest))
                }.getOrNull()
                val direct = downloadJson?.optJSONObject("data")?.optString("url")
                    ?.takeIf(String::isNotBlank)
                    ?: downloadJson?.optString("url")?.takeIf(String::isNotBlank)
                if (direct != null) {
                    return CloudResolvedFile(
                        name = name.ifBlank { "115文件" },
                        sizeBytes = first.optLong("s", -1L),
                        url = direct,
                        headers = mapOf(
                            "User-Agent" to UA,
                            "Referer" to link.url,
                            "Cookie" to cookie,
                        ),
                    )
                }
            }
        }
        throw CloudLinkException(
            if (name.isNotEmpty()) {
                "已解析 115 分享文件「$name」，但" +
                    (if (cookie.isNullOrBlank()) {
                        "尚未登录 115（入口在「连接器与插件→网盘→分享链接直下」），登录后重试；"
                    } else {
                        "用已保存登录态取直链被服务端拒绝（可能登录过期或文件受限），请重新登录后重试；"
                    }) +
                    "也可在 115 App 里打开链接转存下载。"
            } else {
                "115 分享解析失败或需提取码；115 下载需登录态，" +
                    "请先在「连接器与插件→网盘→分享链接直下」登录 115 后重试。"
            },
            code = "LOGIN_REQUIRED",
        )
    }

    // ---- UC：尝试解析分享信息，下载需 UC 登录态转存 ----

    private fun resolveUc(link: CloudShareLink, cookie: String?): CloudResolvedFile {
        val tokenBody = JSONObject()
            .put("pwd_id", link.shareId)
            .put("passcode", link.passcode)
            .toString()
        val tokenRequest = Request.Builder()
            .url("https://drive.uc.cn/1/clouddrive/share/sharepage/token?pr=UCBrowser&fr=pc")
            .header("User-Agent", UA)
            .header("Referer", link.url)
            .post(tokenBody.toRequestBody(JSON_MEDIA))
            .build()
        val stoken = runCatching {
            JSONObject(executeText(tokenRequest))
                .optJSONObject("data")?.optString("stoken").orEmpty()
        }.getOrDefault("")
        var name = ""
        var shareFileId = ""
        var shareFidToken = ""
        var shareSize = -1L
        if (stoken.isNotEmpty()) {
            val detailUrl = "https://drive.uc.cn/1/clouddrive/share/sharepage/detail" +
                "?pr=UCBrowser&fr=pc&pwd_id=${link.shareId}&stoken=$stoken" +
                "&pdir_fid=0&_page=1&_size=50"
            val detailRequest = Request.Builder().url(detailUrl)
                .header("User-Agent", UA)
                .header("Referer", link.url)
                .build()
            runCatching {
                val item = JSONObject(executeText(detailRequest))
                    .optJSONObject("data")?.optJSONArray("list")?.optJSONObject(0)
                name = item?.optString("file_name").orEmpty()
                shareFileId = item?.optString("fid").orEmpty()
                shareFidToken = item?.optString("share_fid_token").orEmpty()
                shareSize = item?.optLong("size", -1L) ?: -1L
            }
        }
        if (!cookie.isNullOrBlank() && stoken.isNotEmpty() && shareFileId.isNotBlank()) {
            // 已登录 UC：转存到自己网盘根目录，再取下载直链（与夸克同形态接口）。
            val saveBody = JSONObject()
                .put("fid_list", org.json.JSONArray().put(shareFileId))
                .put("fid_token_list", org.json.JSONArray().put(shareFidToken))
                .put("to_pdir_fid", "0")
                .put("pwd_id", link.shareId)
                .put("stoken", stoken)
                .put("pdir_fid", "0")
                .put("scene", "link")
                .toString()
            val saveRequest = Request.Builder()
                .url("https://drive.uc.cn/1/clouddrive/share/sharepage/save?pr=UCBrowser&fr=pc")
                .header("User-Agent", UA)
                .header("Referer", link.url)
                .header("Cookie", cookie)
                .post(saveBody.toRequestBody(JSON_MEDIA))
                .build()
            val saveData = runCatching {
                JSONObject(executeText(saveRequest)).optJSONObject("data")
            }.getOrNull()
            val savedFid = saveData?.optJSONObject("save_as")
                ?.optJSONArray("save_as_top_fids")?.optString(0).orEmpty()
            if (savedFid.isNotBlank()) {
                val downloadBody = JSONObject()
                    .put("fids", org.json.JSONArray().put(savedFid))
                    .toString()
                val downloadRequest = Request.Builder()
                    .url("https://drive.uc.cn/1/clouddrive/file/download?pr=UCBrowser&fr=pc")
                    .header("User-Agent", UA)
                    .header("Referer", link.url)
                    .header("Cookie", cookie)
                    .post(downloadBody.toRequestBody(JSON_MEDIA))
                    .build()
                val direct = runCatching {
                    JSONObject(executeText(downloadRequest))
                        .optJSONArray("data")?.optJSONObject(0)
                        ?.optString("download_url")?.takeIf(String::isNotBlank)
                }.getOrNull()
                if (direct != null) {
                    return CloudResolvedFile(
                        name = name.ifBlank { "UC文件" },
                        sizeBytes = shareSize,
                        url = direct,
                        headers = mapOf(
                            "User-Agent" to UA,
                            "Referer" to link.url,
                            "Cookie" to cookie,
                        ),
                    )
                }
            }
        }
        throw CloudLinkException(
            if (name.isNotEmpty()) {
                "已解析 UC 分享文件「$name」，但" +
                    (if (cookie.isNullOrBlank()) {
                        "尚未登录 UC（入口在「连接器与插件→网盘→分享链接直下」），登录后重试即可转存下载；"
                    } else {
                        "用已保存登录态转存/取链失败（可能登录过期），请重新登录 UC 后重试；"
                    }) +
                    "也可在 UC 网盘 App 里转存下载。"
            } else {
                "UC 分享解析失败（可能需提取码或链接失效）；UC 下载需登录态转存，" +
                    "请先在「连接器与插件→网盘→分享链接直下」登录 UC 后重试。"
            },
            code = "LOGIN_REQUIRED",
        )
    }


    // ---- 百度：已登录尝试官方分享下载链路；风控提示始终保留 ----
    // 流程（网页版公开形态独立实现）：分享页取 shareid/uk/sign/timestamp →
    // share/verify 验提取码 → share/list 列文件 → api/sharedownload 取 dlink。
    // 百度风控强：验证码/限速/账号异常都可能发生，失败人话说明不重试撞墙。

    internal fun baiduPageField(html: String, field: String): String? =
        Regex(""""$field"\s*:\s*"?([A-Za-z0-9_-]+)"?""").find(html)?.groupValues?.get(1)

    internal fun parseBaiduList(jsonText: String): Triple<String, Long, Long>? {
        val list = runCatching { JSONObject(jsonText).optJSONArray("list") }
            .getOrNull() ?: return null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optInt("isdir") == 1) continue
            val name = item.optString("server_filename")
            val fsId = item.optLong("fs_id")
            if (name.isNotEmpty() && fsId > 0) {
                return Triple(name, fsId, item.optLong("size", -1L))
            }
        }
        return null
    }

    internal fun parseBaiduDlink(jsonText: String): String? {
        val list = runCatching { JSONObject(jsonText).optJSONArray("list") }
            .getOrNull() ?: return null
        return list.optJSONObject(0)?.optString("dlink")?.takeIf(String::isNotBlank)
    }

    private fun resolveBaidu(link: CloudShareLink, cookie: String?): CloudResolvedFile {
        if (cookie.isNullOrBlank() || "BDUSS" !in cookie) {
            throw CloudLinkException(
                "已识别百度网盘分享链接，但尚未登录百度（入口在「连接器与插件→网盘→" +
                    "分享链接直下」）。百度风控强：直下易触发验证码、限速甚至账号异常，" +
                    "登录后也请谨慎使用；不想冒险可在百度网盘 App 里转存下载。",
                code = "LOGIN_REQUIRED",
            )
        }
        fun baiduRequest(url: String, form: FormBody? = null): String {
            val builder = Request.Builder().url(url)
                .header("User-Agent", UA)
                .header("Referer", link.url)
                .header("Cookie", cookie)
            if (form != null) builder.post(form)
            return executeText(builder.build())
        }
        val html = baiduRequest(link.url)
        val shareId = baiduPageField(html, "shareid")
        val uk = baiduPageField(html, "uk")
        val sign = baiduPageField(html, "sign")
        val timestamp = baiduPageField(html, "timestamp")
        if (shareId.isNullOrBlank() || uk.isNullOrBlank()) {
            throw CloudLinkException(
                "百度分享页解析失败（可能触发验证码/风控或链接失效）。" +
                    "为免账号风险已停止尝试，请在百度网盘 App 里打开链接下载。",
                code = "BAIDU_RISK",
            )
        }
        if (link.passcode.isNotEmpty()) {
            baiduRequest(
                "https://pan.baidu.com/share/verify?shareid=$shareId&uk=$uk" +
                    "&t=${System.currentTimeMillis()}&channel=chunlei&web=1&app_id=250528",
                FormBody.Builder().add("pwd", link.passcode).add("vcode", "")
                    .add("vcode_str", "").build(),
            )
        }
        val listJson = baiduRequest(
            "https://pan.baidu.com/share/list?shareid=$shareId&uk=$uk&root=1" +
                "&channel=chunlei&web=1&app_id=250528&page=1&num=100&order=time",
        )
        val (name, fsId, size) = parseBaiduList(listJson)
            ?: throw CloudLinkException(
                "百度分享列表为空或提取码不对（也可能触发风控）。" +
                    "核对提取码后重试，或在百度网盘 App 里下载。",
                code = "BAIDU_RISK",
            )
        if (sign.isNullOrBlank() || timestamp.isNullOrBlank()) {
            throw CloudLinkException(
                "已解析百度文件「$name」，但分享页缺少下载签名（风控拦截）。" +
                    "为免账号风险已停止，请在百度网盘 App 里下载。",
                code = "BAIDU_RISK",
            )
        }
        val downloadJson = baiduRequest(
            "https://pan.baidu.com/api/sharedownload?sign=$sign&timestamp=$timestamp" +
                "&channel=chunlei&web=1&app_id=250528",
            FormBody.Builder()
                .add("encrypt", "0")
                .add("product", "share")
                .add("uk", uk)
                .add("primaryid", shareId)
                .add("fid_list", "[$fsId]")
                .build(),
        )
        val dlink = parseBaiduDlink(downloadJson)
            ?: throw CloudLinkException(
                "百度取直链失败（常见于风控/限速/验证码）。已解析文件「$name」，" +
                    "为免账号风险不反复重试，请在百度网盘 App 里下载。",
                code = "BAIDU_RISK",
            )
        return CloudResolvedFile(
            name = name,
            sizeBytes = size,
            url = dlink,
            headers = mapOf(
                "User-Agent" to "netdisk;7.0.0.0;PC;PC-Windows;10.0.19045;WindowsBaiduYunGuanJia",
                "Referer" to link.url,
                "Cookie" to cookie,
            ),
        )
    }

    // ---- 迅雷：已登录尝试分享接口；设备签名缺失时如实说明 ----

    internal fun parseXunleiShare(jsonText: String): Pair<String, String>? {
        val json = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val files = json.optJSONArray("files") ?: json.optJSONObject("data")
            ?.optJSONArray("files") ?: return null
        for (i in 0 until files.length()) {
            val item = files.optJSONObject(i) ?: continue
            val name = item.optString("name")
            val linkUrl = item.optJSONObject("links")?.optJSONObject("application/octet-stream")
                ?.optString("url").orEmpty()
                .ifBlank { item.optString("url") }
            if (name.isNotEmpty() && linkUrl.isNotBlank()) return name to linkUrl
        }
        return null
    }

    private fun resolveXunlei(link: CloudShareLink, cookie: String?): CloudResolvedFile {
        if (!cookie.isNullOrBlank()) {
            val url = "https://api-pan.xunlei.com/drive/v1/share" +
                "?share_id=${link.shareId}&pass_code=${link.passcode}&limit=100"
            val request = Request.Builder().url(url)
                .header("User-Agent", UA)
                .header("Referer", link.url)
                .header("Cookie", cookie)
                .build()
            val parsed = runCatching {
                parseXunleiShare(executeText(request))
            }.getOrNull()
            if (parsed != null) {
                return CloudResolvedFile(
                    name = parsed.first,
                    sizeBytes = -1L,
                    url = parsed.second,
                    headers = mapOf(
                        "User-Agent" to UA,
                        "Referer" to link.url,
                        "Cookie" to cookie,
                    ),
                )
            }
        }
        throw CloudLinkException(
            "已识别迅雷分享链接。" +
                (if (cookie.isNullOrBlank()) {
                    "尚未登录迅雷（入口在「连接器与插件→网盘→分享链接直下」），登录后重试；"
                } else {
                    "已用保存的登录态尝试分享接口，未拿到直链（迅雷还需设备签名/验证码令牌）；"
                }) +
                "本版仍可能不能直下，可在迅雷 App 里打开链接下载。",
            code = "LOGIN_REQUIRED",
        )
    }

    private fun getText(url: String, referer: String?): String {
        val builder = Request.Builder().url(url).header("User-Agent", UA)
        if (referer != null) builder.header("Referer", referer)
        return executeText(builder.build())
    }

    private fun executeText(request: Request): String {
        try {
            http.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful && body.isBlank()) {
                    throw CloudLinkException(
                        "分享链接解析失败：服务端返回 ${response.code}，链接可能已失效，稍后再试。",
                    )
                }
                return body
            }
        } catch (error: CloudLinkException) {
            throw error
        } catch (error: Exception) {
            throw CloudLinkException("连不上网盘分享服务器，检查网络后重试。")
        }
    }
}
