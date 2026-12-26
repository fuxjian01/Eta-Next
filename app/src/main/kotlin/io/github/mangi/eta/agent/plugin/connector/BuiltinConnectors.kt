package io.github.mangi.eta.agent.plugin.connector

import androidx.compose.runtime.Immutable
import io.github.mangi.eta.agent.plugin.model.PluginAuthType

@Immutable
internal data class BuiltinConnectorTemplate(
    val id: String,
    val name: String,
    val description: String,
    val authType: PluginAuthType,
    val badgeText: String,
    val toolNames: List<String>,
    val files: Map<String, String>,
    val version: String = "1.0.0",
)

/**
 * 内置一键启用连接器模板：安装时复用标准插件校验与注册链路，支持受控网页登录态与加密 Token 凭据。
 */
internal object BuiltinConnectors {
    val all: List<BuiltinConnectorTemplate> by lazy {
        listOf(
            pixivConnector(),
            githubConnector(),
            xiaohongshuConnector(),
            bilibiliConnector(),
            kugouConnector(),
            freeConnector("weather","天气","城市天气与未来预报（Open-Meteo 免费源）","weather_query",WEATHER_JS),
            freeConnector("translate","翻译词典","中英翻译与英文词典（MyMemory/Dictionary 免费源）","translate_text",TRANSLATE_JS),
            freeConnector("map","地图地点","地点搜索与坐标（OpenStreetMap 免费源）","place_search",MAP_JS),
            freeConnector("news","新闻热点","热点榜单（免费聚合源，源站波动时如实报错）","hot_news",NEWS_JS),
            freeConnector("exchange","汇率","实时汇率换算（Frankfurter 免费源）","exchange_rate",EXCHANGE_JS),
            freeConnector("wallpaper","图片搜索壁纸","搜图取壁纸直链（Wallhaven 免费源）","wallpaper_search",WALLPAPER_JS),
            freeConnector("sun","日出日落黄历","日出日落与黄历（免费源）","sun_calendar",SUN_JS),
            freeConnector("docconv","文档转换","PDF/Word/图片互转走本地终端工具","doc_convert_guide",DOC_JS),
            freeConnector("meme","表情包搜索","随机/分类表情包图（免费源）","meme_search",MEME_JS),
            freeConnector("poster","歌词海报","生成歌词海报 HTML","lyric_poster",POSTER_JS),
            freeConnector("ledger","记账本","本地记账增查统计","ledger",LEDGER_JS),
            freeConnector("pomodoro","番茄专注","本地番茄计时","pomodoro",POMO_JS),
            freeConnector("rss","RSS 订阅","抓取 RSS/Atom 最新条目","rss_fetch",RSS_JS),
            freeConnector("comic","漫画阅读","本地导入图片清单","comic_local",COMIC_JS),
            freeConnector("quote","台词搜索","一言台词（免费源）","quote_search",QUOTE_JS),
            freeConnector("stock","股票基金行情","A股指数个股行情（新浪免费源）","stock_quote",STOCK_JS),
            freeConnector("gold","黄金油价","国际金价（免费源），油价无可靠免费源标注","gold_price",GOLD_JS),
            freeConnector("lottery","彩票开奖","开奖信息（免费聚合源）","lottery_result",LOTTERY_JS),
            freeConnector("ossrank","开源项目排行","GitHub 热门开源项目","oss_ranking",OSS_JS),
            freeConnector("updateradar","软件更新雷达","查软件最新版本（GitHub Releases）","update_radar",UPDATE_JS),
            freeConnector("security","漏洞安全资讯","最新 CVE 漏洞（NVD 免费源）","security_news",SEC_JS),
            freeConnector("ipinfo","IP 归属查询","IP 归属地与运营商","ip_lookup",IP_JS),
            freeConnector("secondhand","二手比价","二手行情参考（闲鱼搜索直达+比价提示）","secondhand_price",SECOND_JS),
            freeConnector("mortgage","房贷计算","等额本息/本金月供计算","mortgage_calc",MORT_JS),
            freeConnector("tax","个税计算","工资个税计算（现行税率表）","tax_calc",TAX_JS),
            freeConnector("modelprice","模型比价","各模型公开价格一处看（OpenRouter 公开接口）","model_prices",MODELPRICE_JS),
        )
    }

    fun findById(id: String): BuiltinConnectorTemplate? = all.firstOrNull { it.id == id }

    private fun pixivConnector(): BuiltinConnectorTemplate {
        val manifest = """
            {
              "schema_version": 1,
              "id": "com.eta.connector.pixiv",
              "name": "Pixiv 插画",
              "description": "使用已登录的 Pixiv 会话检索热门插画、读取画师作品并下载高清原图。",
              "version": "1.0.0",
              "author": "Next",
              "category": "connector",
              "builtin": true,
              "entry": "main.js",
              "permissions": ["network", "fs", "tools.register", "auth"],
              "auth": {
                "type": "web_login",
                "login_url": "https://accounts.pixiv.net/login",
                "cookie_domains": ["pixiv.net", "www.pixiv.net", "pximg.net", "i.pximg.net"],
                "check_cookie": "PHPSESSID",
                "hint": "请在内置浏览器登录 Pixiv 账号，登录态仅在本机用于插画检索与原图下载。"
              }
            }
        """.trimIndent()

        val mainJs = """
            function stripHtml(text) {
              return String(text || "").replace(/<[^>]+>/g, " ").replace(/\s+/g, " ").trim();
            }

            Eta.tools.register({
              name: "pixiv_search",
              description: "在已登录的 Pixiv 中检索插画作品，返回标题、画师、直链、缩略图、防盗链 Referer 与作品链接。可配合 eta-gallery（layout: stack）展示。",
              parameters: {
                type: "object",
                properties: {
                  query: { type: "string", description: "搜索关键词，如 初音ミク、Suzuran" },
                  limit: { type: "integer", description: "返回数量，1..12，默认 8" },
                  page: { type: "integer", description: "页码，默认 1" }
                },
                required: ["query"]
              }
            }, function (args) {
              var query = String((args && args.query) || "").trim();
              if (!query) return { ok: false, error: "缺少搜索关键词 query" };
              var limit = Math.max(1, Math.min(12, Number((args && args.limit) || 8) || 8));
              var page = Math.max(1, Number((args && args.page) || 1) || 1);
              var url = "https://www.pixiv.net/ajax/search/artworks/" +
                encodeURIComponent(query) +
                "?word=" + encodeURIComponent(query) +
                "&order=date_d&mode=all&p=" + page + "&s_mode=s_tag&type=all";
              var resp = Eta.http.request({
                method: "GET",
                url: url,
                useAuth: true,
                headers: {
                  "Referer": "https://www.pixiv.net/",
                  "Accept": "application/json"
                }
              });
              if (!resp || !resp.ok) {
                return {
                  ok: false,
                  connected: Eta.auth.isConnected(),
                  status: resp ? resp.status : 0,
                  error: "Pixiv 接口请求失败，请确认已在连接器中完成登录"
                };
              }
              var parsed = JSON.parse(resp.body);
              var list = (parsed && parsed.body && parsed.body.illustManga && parsed.body.illustManga.data) || [];
              var items = [];
              for (var i = 0; i < list.length && items.length < limit; i += 1) {
                var item = list[i];
                if (!item || !item.id) continue;
                var thumb = String(item.url || "").replace("http://", "https://");
                var regular = thumb
                  .replace("/c/250x250_80_a2/img-master/", "/img-master/")
                  .replace("/c/240x240/img-master/", "/img-master/");
                items.push({
                  id: String(item.id),
                  title: stripHtml(item.title || ("Pixiv #" + item.id)),
                  author: String(item.userName || ""),
                  url: regular || thumb,
                  fallback_url: thumb,
                  referer: "https://www.pixiv.net/",
                  source_url: "https://www.pixiv.net/artworks/" + item.id,
                  meta: item.bookmarkData ? "已收藏" : (item.width && item.height ? (item.width + "x" + item.height) : "Pixiv")
                });
              }
              return {
                ok: true,
                connected: Eta.auth.isConnected(),
                count: items.length,
                items: items
              };
            });

            Eta.tools.register({
              name: "pixiv_download",
              description: "下载 Pixiv 插画到插件私有目录（携带防盗链 Referer 与登录态）。支持传 illust_id 或直链 url。",
              parameters: {
                type: "object",
                properties: {
                  illust_id: { type: "string", description: "Pixiv 作品 ID（与 url 二选一）" },
                  url: { type: "string", description: "i.pximg.net 图片直链（与 illust_id 二选一）" },
                  page: { type: "integer", description: "多图作品页索引，从 0 开始，默认 0" }
                }
              }
            }, function (args) {
              var directUrl = String((args && args.url) || "").trim();
              var illustId = String((args && args.illust_id) || "").trim();
              var pageIdx = Math.max(0, Number((args && args.page) || 0) || 0);
              if (!directUrl && !illustId) {
                return { ok: false, error: "请提供 illust_id 或 url" };
              }
              if (!directUrl && illustId) {
                var pagesResp = Eta.http.request({
                  method: "GET",
                  url: "https://www.pixiv.net/ajax/illust/" + encodeURIComponent(illustId) + "/pages",
                  useAuth: true,
                  headers: {
                    "Referer": "https://www.pixiv.net/artworks/" + illustId,
                    "Accept": "application/json"
                  }
                });
                if (!pagesResp || !pagesResp.ok) {
                  return { ok: false, status: pagesResp ? pagesResp.status : 0, error: "读取作品原图地址失败，请检查登录态" };
                }
                var pagesJson = JSON.parse(pagesResp.body);
                var pages = (pagesJson && pagesJson.body) || [];
                var target = pages[pageIdx] || pages[0];
                if (!target || !target.urls) {
                  return { ok: false, error: "未找到对应页的图片链接" };
                }
                directUrl = String(target.urls.original || target.urls.regular || target.urls.small || "");
              }
              if (!directUrl) return { ok: false, error: "未能解析有效图片地址" };
              var extMatch = directUrl.match(/\.(png|jpg|jpeg|webp)(?:[?#]|$)/i);
              var ext = extMatch ? extMatch[1].toLowerCase() : "jpg";
              var safeId = (illustId || "img").replace(/[^A-Za-z0-9_-]/g, "_");
              var relPath = "downloads/pixiv_" + safeId + "_p" + pageIdx + "." + ext;
              return Eta.http.download({
                url: directUrl,
                path: relPath,
                useAuth: true,
                headers: { "Referer": "https://www.pixiv.net/" }
              });
            });
        """.trimIndent()

        return BuiltinConnectorTemplate(
            id = "com.eta.connector.pixiv",
            name = "Pixiv 插画",
            description = "使用内置浏览器登录后按热度检索插画、读取画师与保存原图",
            authType = PluginAuthType.WEB_LOGIN,
            badgeText = "网页登录态",
            toolNames = listOf("pixiv_search", "pixiv_download"),
            files = mapOf("manifest.json" to manifest, "main.js" to mainJs),
        )
    }

    private fun githubConnector(): BuiltinConnectorTemplate {
        val manifest = """
            {
              "schema_version": 1,
              "id": "com.eta.connector.github",
              "name": "GitHub",
              "description": "搜索仓库、查看 Issue 详情与读取代码仓库文件（支持 Personal Access Token 私有库与高配额）。",
              "version": "1.0.0",
              "author": "Next",
              "category": "connector",
              "builtin": true,
              "entry": "main.js",
              "permissions": ["network", "tools.register", "auth"],
              "auth": {
                "type": "token",
                "hint": "在连接器详情填写 GitHub Personal Access Token（可访问私有仓库并提升 API 限额）。未填写时也可访问公开仓库。",
                "fields": [
                  {
                    "key": "token",
                    "label": "Personal Access Token",
                    "placeholder": "ghp_... 或 github_pat_...",
                    "secret": true,
                    "required": true
                  }
                ]
              }
            }
        """.trimIndent()

        val mainJs = """
            function githubHeaders(accept) {
              var headers = {
                "Accept": accept || "application/vnd.github+json",
                "X-GitHub-Api-Version": "2022-11-28",
                "User-Agent": "EtaFlat-GitHub-Connector/1.0"
              };
              var token = Eta.auth.getField("token");
              if (token) {
                headers["Authorization"] = "Bearer " + token;
              }
              return headers;
            }

            Eta.tools.register({
              name: "github_search_repos",
              description: "搜索 GitHub 仓库，返回仓库全名、Star 数、语言、简介与链接。",
              parameters: {
                type: "object",
                properties: {
                  query: { type: "string", description: "检索表达式，如 compose android topic:ai" },
                  limit: { type: "integer", description: "返回条数 1..10，默认 6" }
                },
                required: ["query"]
              }
            }, function (args) {
              var q = String((args && args.query) || "").trim();
              if (!q) return { ok: false, error: "缺少 query" };
              var limit = Math.max(1, Math.min(10, Number((args && args.limit) || 6) || 6));
              var resp = Eta.http.request({
                method: "GET",
                url: "https://api.github.com/search/repositories?q=" + encodeURIComponent(q) + "&per_page=" + limit,
                headers: githubHeaders()
              });
              if (!resp || !resp.ok) {
                return { ok: false, status: resp ? resp.status : 0, body: resp ? String(resp.body || "").slice(0, 400) : "" };
              }
              var data = JSON.parse(resp.body);
              var items = (data && data.items) || [];
              var out = [];
              for (var i = 0; i < items.length; i += 1) {
                var r = items[i];
                out.push({
                  full_name: r.full_name,
                  description: r.description || "",
                  stars: r.stargazers_count || 0,
                  language: r.language || "",
                  url: r.html_url
                });
              }
              return { ok: true, connected: Eta.auth.isConnected(), total_count: data.total_count || out.length, items: out };
            });

            Eta.tools.register({
              name: "github_get_issue",
              description: "获取指定 GitHub 仓库的 Issue 标题、状态、作者、标签与正文。",
              parameters: {
                type: "object",
                properties: {
                  owner: { type: "string", description: "仓库所有者或组织" },
                  repo: { type: "string", description: "仓库名称" },
                  issue_number: { type: "integer", description: "Issue 编号" }
                },
                required: ["owner", "repo", "issue_number"]
              }
            }, function (args) {
              var owner = encodeURIComponent(String((args && args.owner) || "").trim());
              var repo = encodeURIComponent(String((args && args.repo) || "").trim());
              var num = Number((args && args.issue_number) || 0);
              if (!owner || !repo || !num) return { ok: false, error: "参数 owner/repo/issue_number 不完整" };
              var resp = Eta.http.request({
                method: "GET",
                url: "https://api.github.com/repos/" + owner + "/" + repo + "/issues/" + num,
                headers: githubHeaders()
              });
              if (!resp || !resp.ok) {
                return { ok: false, status: resp ? resp.status : 0, error: "读取 Issue 失败" };
              }
              var d = JSON.parse(resp.body);
              return {
                ok: true,
                number: d.number,
                title: d.title,
                state: d.state,
                author: d.user ? d.user.login : "",
                url: d.html_url,
                body: String(d.body || "").slice(0, 12000)
              };
            });

            Eta.tools.register({
              name: "github_read_file",
              description: "读取指定 GitHub 仓库中的文本文件内容（截断至 20000 字符）。",
              parameters: {
                type: "object",
                properties: {
                  owner: { type: "string", description: "仓库所有者" },
                  repo: { type: "string", description: "仓库名称" },
                  path: { type: "string", description: "仓库内文件路径，如 README.md" },
                  ref: { type: "string", description: "可选分支或提交 SHA" }
                },
                required: ["owner", "repo", "path"]
              }
            }, function (args) {
              var owner = encodeURIComponent(String((args && args.owner) || "").trim());
              var repo = encodeURIComponent(String((args && args.repo) || "").trim());
              var rawPath = String((args && args.path) || "").replace(/^\/+/, "");
              if (!owner || !repo || !rawPath) return { ok: false, error: "缺少 owner/repo/path" };
              var parts = rawPath.split("/");
              var encodedParts = [];
              for (var i = 0; i < parts.length; i += 1) {
                if (parts[i]) encodedParts.push(encodeURIComponent(parts[i]));
              }
              var path = encodedParts.join("/");
              var ref = String((args && args.ref) || "").trim();
              var url = "https://api.github.com/repos/" + owner + "/" + repo + "/contents/" + path;
              if (ref) url += "?ref=" + encodeURIComponent(ref);
              var resp = Eta.http.request({
                method: "GET",
                url: url,
                headers: githubHeaders("application/vnd.github.raw+json")
              });
              if (!resp || !resp.ok) {
                return { ok: false, status: resp ? resp.status : 0, error: "读取文件失败" };
              }
              return { ok: true, path: path, content: String(resp.body || "").slice(0, 20000) };
            });
        """.trimIndent()

        return BuiltinConnectorTemplate(
            id = "com.eta.connector.github",
            name = "GitHub",
            description = "检索仓库、查看 Issue 与读取代码文件，支持加密保存访问 Token",
            authType = PluginAuthType.TOKEN,
            badgeText = "API Token",
            toolNames = listOf("github_search_repos", "github_get_issue", "github_read_file"),
            files = mapOf("manifest.json" to manifest, "main.js" to mainJs),
        )
    }

    private fun xiaohongshuConnector(): BuiltinConnectorTemplate {
        val manifest = """
            {
              "schema_version": 1,
              "id": "com.eta.connector.xiaohongshu",
              "name": "小红书",
              "description": "使用已登录的小红书 PC 网页会话提取笔记正文、无水印图片直链与下载配图。",
              "version": "1.1.0",
              "author": "Next",
              "category": "connector",
              "builtin": true,
              "entry": "main.js",
              "permissions": ["network", "fs", "tools.register", "auth"],
              "auth": {
                "type": "web_login",
                "login_url": "https://www.xiaohongshu.com/explore",
                "cookie_domains": [
                  "xiaohongshu.com",
                  "www.xiaohongshu.com",
                  "edith.xiaohongshu.com",
                  "xhscdn.com",
                  "sns-webpic-qc.xhscdn.com"
                ],
                "check_cookie": "web_session",
                "desktop_mode": true,
                "hint": "小红书网页版需桌面端视图才显示登录入口，点击下方按钮会以 PC 网页版打开，请完成账号登录后返回。若按关键词搜笔记，配合 browser_use（开启 desktop_mode）或 image_search 效果更好。"
              }
            }
        """.trimIndent()

        val mainJs = """
            function matchMeta(html, prop) {
              var re = new RegExp("<meta[^>]+(?:property|name)=[\"']" + prop + "[\"'][^>]+content=[\"']([^\"']+)[\"']", "i");
              var m = re.exec(html);
              return m ? m[1] : "";
            }

            Eta.tools.register({
              name: "xhs_fetch_note",
              description: "携带已登录会话读取已知的小红书笔记链接（xiaohongshu.com），提取标题、正文简介与配图链接列表。注意：按关键词搜索小红书笔记时请使用 image_search 或 browser_use（配合 desktop_mode: true），本工具仅解析已知笔记 URL。",
              parameters: {
                type: "object",
                properties: {
                  note_url: { type: "string", description: "小红书笔记完整 URL" }
                },
                required: ["note_url"]
              }
            }, function (args) {
              var url = String((args && args.note_url) || "").trim();
              if (!/^https:\/\/([a-z0-9.-]+\.)?xiaohongshu\.com\//i.test(url)) {
                return { ok: false, error: "仅支持 xiaohongshu.com 笔记链接" };
              }
              var resp = Eta.http.request({
                method: "GET",
                url: url,
                useAuth: true,
                headers: {
                  "Referer": "https://www.xiaohongshu.com/",
                  "Accept": "text/html,application/xhtml+xml"
                }
              });
              if (!resp || !resp.ok) {
                return { ok: false, connected: Eta.auth.isConnected(), status: resp ? resp.status : 0, error: "读取笔记页面失败" };
              }
              var html = String(resp.body || "");
              var title = matchMeta(html, "og:title") || "";
              if (!title) {
                var tm = /<title[^>]*>([^<]+)<\/title>/i.exec(html);
                title = tm ? tm[1].trim() : "";
              }
              var desc = matchMeta(html, "og:description") || matchMeta(html, "description") || "";
              var images = [];
              var seen = Object.create(null);
              var imgRe = /https?:\/\/[a-z0-9.-]*xhscdn\.com\/[^"'\\\s<>]+/gi;
              var match;
              while ((match = imgRe.exec(html)) !== null && images.length < 9) {
                var imgUrl = match[0].replace(/^http:\/\//i, "https://");
                if (!seen[imgUrl] && !/avatar|icon|logo/i.test(imgUrl)) {
                  seen[imgUrl] = true;
                  images.push({
                    url: imgUrl,
                    referer: "https://www.xiaohongshu.com/"
                  });
                }
              }
              return {
                ok: true,
                connected: Eta.auth.isConnected(),
                title: title,
                description: desc,
                count: images.length,
                images: images,
                source_url: url
              };
            });

            Eta.tools.register({
              name: "xhs_download_image",
              description: "下载小红书配图到插件私有目录（附带 Referer 与登录态）。",
              parameters: {
                type: "object",
                properties: {
                  url: { type: "string", description: "xhscdn 图片直链" },
                  filename: { type: "string", description: "可选保存文件名，默认自动生成" }
                },
                required: ["url"]
              }
            }, function (args) {
              var url = String((args && args.url) || "").trim();
              if (!url) return { ok: false, error: "缺少 url" };
              var name = String((args && args.filename) || "").replace(/[^A-Za-z0-9._-]/g, "_");
              var relPath = name ? ("downloads/" + name) : "";
              return Eta.http.download({
                url: url,
                path: relPath,
                useAuth: true,
                headers: { "Referer": "https://www.xiaohongshu.com/" }
              });
            });
        """.trimIndent()

        return BuiltinConnectorTemplate(
            id = "com.eta.connector.xiaohongshu",
            name = "小红书",
            description = "PC 模式登录后提取小红书笔记文案与高清配图链接并保存到本地",
            authType = PluginAuthType.WEB_LOGIN,
            badgeText = "PC 网页登录",
            toolNames = listOf("xhs_fetch_note", "xhs_download_image"),
            files = mapOf("manifest.json" to manifest, "main.js" to mainJs),
            version = "1.1.0",
        )
    }

    private fun bilibiliConnector(): BuiltinConnectorTemplate {
        val manifest = """
            {
              "schema_version": 1,
              "id": "com.eta.connector.bilibili",
              "name": "哔哩哔哩",
              "description": "使用已登录的 B 站会话按时间/热度检索视频、直查 UP 主与官方号最新投稿、读取视频详情与统计。",
              "version": "1.1.0",
              "author": "Next",
              "category": "connector",
              "builtin": true,
              "entry": "main.js",
              "permissions": ["storage", "network", "tools.register", "auth"],
              "auth": {
                "type": "web_login",
                "login_url": "https://passport.bilibili.com/login",
                "cookie_domains": [
                  "bilibili.com",
                  "www.bilibili.com",
                  "api.bilibili.com",
                  "passport.bilibili.com",
                  "hdslb.com",
                  "i0.hdslb.com"
                ],
                "check_cookie": "SESSDATA",
                "hint": "在内置浏览器登录 B 站账号后，检索视频、查询 UP 主最新投稿（内置 WBI 签名）与获取详情将自动携带登录态。"
              }
            }
        """.trimIndent()

        val mainJs = """
            function stripEm(text) {
              return String(text || "").replace(/<\/?em[^>]*>/gi, "").trim();
            }

            function pad2(n) {
              return n < 10 ? ("0" + n) : String(n);
            }

            function formatTimestamp(sec) {
              var n = Number(sec || 0);
              if (!n || isNaN(n)) return "";
              var d = new Date((n + 8 * 3600) * 1000);
              return d.getUTCFullYear() + "-" + pad2(d.getUTCMonth() + 1) + "-" + pad2(d.getUTCDate()) +
                " " + pad2(d.getUTCHours()) + ":" + pad2(d.getUTCMinutes());
            }

            function normalizeHttps(url) {
              var s = String(url || "").trim();
              if (!s) return "";
              if (s.indexOf("//") === 0) s = "https:" + s;
              return s.replace(/^http:\/\//i, "https://");
            }

            function utf8Bytes(str) {
              var bytes = [];
              var text = String(str || "");
              for (var i = 0; i < text.length; i += 1) {
                var c = text.charCodeAt(i);
                if (c < 0x80) {
                  bytes.push(c);
                } else if (c < 0x800) {
                  bytes.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f));
                } else if (c >= 0xd800 && c <= 0xdbff && i + 1 < text.length) {
                  var c2 = text.charCodeAt(i + 1);
                  if (c2 >= 0xdc00 && c2 <= 0xdfff) {
                    var cp = 0x10000 + ((c - 0xd800) << 10) + (c2 - 0xdc00);
                    bytes.push(0xf0 | (cp >> 18), 0x80 | ((cp >> 12) & 0x3f), 0x80 | ((cp >> 6) & 0x3f), 0x80 | (cp & 0x3f));
                    i += 1;
                  } else {
                    bytes.push(0xef, 0xbf, 0xbd);
                  }
                } else {
                  bytes.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
                }
              }
              return bytes;
            }

            function md5Hex(input) {
              function addU(x, y) {
                var lsw = (x & 0xffff) + (y & 0xffff);
                var msw = (x >> 16) + (y >> 16) + (lsw >> 16);
                return (msw << 16) | (lsw & 0xffff);
              }
              function rol(num, cnt) {
                return (num << cnt) | (num >>> (32 - cnt));
              }
              function cmn(q, a, b, x, s, t) {
                return addU(rol(addU(addU(a, q), addU(x, t)), s), b);
              }
              function ff(a, b, c, d, x, s, t) { return cmn((b & c) | ((~b) & d), a, b, x, s, t); }
              function gg(a, b, c, d, x, s, t) { return cmn((b & d) | (c & (~d)), a, b, x, s, t); }
              function hh(a, b, c, d, x, s, t) { return cmn(b ^ c ^ d, a, b, x, s, t); }
              function ii(a, b, c, d, x, s, t) { return cmn(c ^ (b | (~d)), a, b, x, s, t); }

              var bytes = utf8Bytes(input);
              var bitLen = bytes.length * 8;
              bytes.push(0x80);
              while ((bytes.length % 64) !== 56) bytes.push(0);
              for (var b = 0; b < 8; b += 1) {
                bytes.push((b < 4) ? ((bitLen >>> (b * 8)) & 0xff) : 0);
              }

              var words = [];
              for (var i = 0; i < bytes.length; i += 4) {
                words.push(bytes[i] | (bytes[i + 1] << 8) | (bytes[i + 2] << 16) | (bytes[i + 3] << 24));
              }

              var a = 1732584193, b0 = -271733879, c = -1732584194, d = 271733878;
              for (var k = 0; k < words.length; k += 16) {
                var oa = a, ob = b0, oc = c, od = d;
                a = ff(a, b0, c, d, words[k + 0], 7, -680876936);
                d = ff(d, a, b0, c, words[k + 1], 12, -389564586);
                c = ff(c, d, a, b0, words[k + 2], 17, 606105819);
                b0 = ff(b0, c, d, a, words[k + 3], 22, -1044525330);
                a = ff(a, b0, c, d, words[k + 4], 7, -176418897);
                d = ff(d, a, b0, c, words[k + 5], 12, 1200080426);
                c = ff(c, d, a, b0, words[k + 6], 17, -1473231341);
                b0 = ff(b0, c, d, a, words[k + 7], 22, -45705983);
                a = ff(a, b0, c, d, words[k + 8], 7, 1770035416);
                d = ff(d, a, b0, c, words[k + 9], 12, -1958414417);
                c = ff(c, d, a, b0, words[k + 10], 17, -42063);
                b0 = ff(b0, c, d, a, words[k + 11], 22, -1990404162);
                a = ff(a, b0, c, d, words[k + 12], 7, 1804603682);
                d = ff(d, a, b0, c, words[k + 13], 12, -40341101);
                c = ff(c, d, a, b0, words[k + 14], 17, -1502002290);
                b0 = ff(b0, c, d, a, words[k + 15], 22, 1236535329);

                a = gg(a, b0, c, d, words[k + 1], 5, -165796510);
                d = gg(d, a, b0, c, words[k + 6], 9, -1069501632);
                c = gg(c, d, a, b0, words[k + 11], 14, 643717713);
                b0 = gg(b0, c, d, a, words[k + 0], 20, -373897302);
                a = gg(a, b0, c, d, words[k + 5], 5, -701558691);
                d = gg(d, a, b0, c, words[k + 10], 9, 38016083);
                c = gg(c, d, a, b0, words[k + 15], 14, -660478335);
                b0 = gg(b0, c, d, a, words[k + 4], 20, -405537848);
                a = gg(a, b0, c, d, words[k + 9], 5, 568446438);
                d = gg(d, a, b0, c, words[k + 14], 9, -1019803690);
                c = gg(c, d, a, b0, words[k + 3], 14, -187363961);
                b0 = gg(b0, c, d, a, words[k + 8], 20, 1163531501);
                a = gg(a, b0, c, d, words[k + 13], 5, -1444681467);
                d = gg(d, a, b0, c, words[k + 2], 9, -51403784);
                c = gg(c, d, a, b0, words[k + 7], 14, 1735328473);
                b0 = gg(b0, c, d, a, words[k + 12], 20, -1926607734);

                a = hh(a, b0, c, d, words[k + 5], 4, -378558);
                d = hh(d, a, b0, c, words[k + 8], 11, -2022574463);
                c = hh(c, d, a, b0, words[k + 11], 16, 1839030562);
                b0 = hh(b0, c, d, a, words[k + 14], 23, -35309556);
                a = hh(a, b0, c, d, words[k + 1], 4, -1530992060);
                d = hh(d, a, b0, c, words[k + 4], 11, 1272893353);
                c = hh(c, d, a, b0, words[k + 7], 16, -155497632);
                b0 = hh(b0, c, d, a, words[k + 10], 23, -1094730640);
                a = hh(a, b0, c, d, words[k + 13], 4, 681279174);
                d = hh(d, a, b0, c, words[k + 0], 11, -358537222);
                c = hh(c, d, a, b0, words[k + 3], 16, -722521979);
                b0 = hh(b0, c, d, a, words[k + 6], 23, 76029189);
                a = hh(a, b0, c, d, words[k + 9], 4, -640364487);
                d = hh(d, a, b0, c, words[k + 12], 11, -421815835);
                c = hh(c, d, a, b0, words[k + 15], 16, 530742520);
                b0 = hh(b0, c, d, a, words[k + 2], 23, -995338651);

                a = ii(a, b0, c, d, words[k + 0], 6, -198630844);
                d = ii(d, a, b0, c, words[k + 7], 10, 1126891415);
                c = ii(c, d, a, b0, words[k + 14], 15, -1416354905);
                b0 = ii(b0, c, d, a, words[k + 5], 21, -57434055);
                a = ii(a, b0, c, d, words[k + 12], 6, 1700485571);
                d = ii(d, a, b0, c, words[k + 3], 10, -1894986606);
                c = ii(c, d, a, b0, words[k + 10], 15, -1051523);
                b0 = ii(b0, c, d, a, words[k + 1], 21, -2054922799);
                a = ii(a, b0, c, d, words[k + 8], 6, 1873313359);
                d = ii(d, a, b0, c, words[k + 15], 10, -30611744);
                c = ii(c, d, a, b0, words[k + 6], 15, -1560198380);
                b0 = ii(b0, c, d, a, words[k + 13], 21, 1309151649);
                a = ii(a, b0, c, d, words[k + 4], 6, -145523070);
                d = ii(d, a, b0, c, words[k + 11], 10, -1120210379);
                c = ii(c, d, a, b0, words[k + 2], 15, 718787259);
                b0 = ii(b0, c, d, a, words[k + 9], 21, -343485551);

                a = addU(a, oa); b0 = addU(b0, ob); c = addU(c, oc); d = addU(d, od);
              }

              function wordHex(w) {
                var hex = "0123456789abcdef";
                var out = "";
                for (var j = 0; j < 4; j += 1) {
                  var byteVal = (w >>> (j * 8)) & 0xff;
                  out += hex.charAt((byteVal >> 4) & 0x0f) + hex.charAt(byteVal & 0x0f);
                }
                return out;
              }
              return wordHex(a) + wordHex(b0) + wordHex(c) + wordHex(d);
            }

            var MIXIN_KEY_ENC_TAB = [
              46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
              27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
              37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
              22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52
            ];

            function extractWbiPart(url) {
              var s = String(url || "");
              var slash = s.lastIndexOf("/");
              var file = slash >= 0 ? s.slice(slash + 1) : s;
              var dot = file.indexOf(".");
              return dot >= 0 ? file.slice(0, dot) : file;
            }

            function getWbiMixinKey(forceRefresh) {
              if (!forceRefresh) {
                var cached = Eta.storage.get("wbi_cache");
                if (cached && cached.mixinKey && cached.ts && (Date.now() - cached.ts < 600000)) {
                  return cached.mixinKey;
                }
              }
              var navResp = Eta.http.request({
                method: "GET",
                url: "https://api.bilibili.com/x/web-interface/nav",
                useAuth: true,
                headers: {
                  "Referer": "https://www.bilibili.com/",
                  "Accept": "application/json"
                }
              });
              if (!navResp || !navResp.ok) return "";
              var navJson = JSON.parse(navResp.body);
              var wbi = navJson && navJson.data && navJson.data.wbi_img;
              if (!wbi || !wbi.img_url || !wbi.sub_url) return "";
              var rawKey = extractWbiPart(wbi.img_url) + extractWbiPart(wbi.sub_url);
              var mixin = "";
              for (var i = 0; i < 32; i += 1) {
                var idx = MIXIN_KEY_ENC_TAB[i];
                if (idx < rawKey.length) mixin += rawKey.charAt(idx);
              }
              if (mixin) {
                Eta.storage.set("wbi_cache", { mixinKey: mixin, ts: Date.now() });
              }
              return mixin;
            }

            function signWbiQuery(params, forceRefresh) {
              var mixinKey = getWbiMixinKey(forceRefresh);
              if (!mixinKey) return "";
              var merged = Object.create(null);
              var keys = Object.keys(params || {});
              for (var i = 0; i < keys.length; i += 1) {
                merged[keys[i]] = params[keys[i]];
              }
              merged.wts = Math.floor(Date.now() / 1000);
              var sortedKeys = Object.keys(merged).sort();
              var pairs = [];
              for (var j = 0; j < sortedKeys.length; j += 1) {
                var k = sortedKeys[j];
                var v = String(merged[k] === undefined || merged[k] === null ? "" : merged[k]).replace(/[!'()*]/g, "");
                pairs.push(encodeURIComponent(k) + "=" + encodeURIComponent(v));
              }
              var query = pairs.join("&");
              return query + "&w_rid=" + md5Hex(query + mixinKey);
            }

            function searchBiliUsers(keyword, limit, page) {
              var url = "https://api.bilibili.com/x/web-interface/search/type?search_type=bili_user&keyword=" +
                encodeURIComponent(keyword) + "&page=" + (page || 1);
              var resp = Eta.http.request({
                method: "GET",
                url: url,
                useAuth: true,
                headers: {
                  "Referer": "https://www.bilibili.com/",
                  "Accept": "application/json"
                }
              });
              if (!resp || !resp.ok) {
                return { ok: false, connected: Eta.auth.isConnected(), status: resp ? resp.status : 0, error: "B站用户搜索请求失败" };
              }
              var json = JSON.parse(resp.body);
              var list = (json && json.data && json.data.result) || [];
              var items = [];
              for (var i = 0; i < list.length && items.length < limit; i += 1) {
                var u = list[i];
                var ov = u.official_verify || {};
                var isOfficial = (ov.type !== undefined && ov.type !== null && ov.type >= 0);
                items.push({
                  mid: String(u.mid || ""),
                  uname: stripEm(u.uname || ""),
                  usign: String(u.usign || ""),
                  fans: u.fans || 0,
                  videos: u.videos || 0,
                  is_official: isOfficial,
                  official_title: String(ov.desc || ""),
                  face: normalizeHttps(u.upic || ""),
                  space_url: u.mid ? ("https://space.bilibili.com/" + u.mid) : ""
                });
              }
              return { ok: true, connected: Eta.auth.isConnected(), search_type: "bili_user", count: items.length, items: items };
            }

            Eta.tools.register({
              name: "bili_search",
              description: "在哔哩哔哩搜索视频或 UP 主，支持 order=pubdate 按最新发布排序或 order=click 按最多播放排序。查官方号/UP主最新投稿推荐直接用 bili_user_videos。",
              parameters: {
                type: "object",
                properties: {
                  keyword: { type: "string", description: "搜索关键词" },
                  search_type: { type: "string", description: "搜索类型：video（视频，默认）或 bili_user（UP主/官方号）" },
                  order: { type: "string", description: "视频排序：totalrank（综合，默认）、pubdate（最新发布）、click（最多播放）、stow（最多收藏）" },
                  limit: { type: "integer", description: "返回条数 1..12，默认 8" },
                  page: { type: "integer", description: "页码，默认 1" }
                },
                required: ["keyword"]
              }
            }, function (args) {
              var kw = String((args && args.keyword) || "").trim();
              if (!kw) return { ok: false, error: "缺少 keyword" };
              var limit = Math.max(1, Math.min(12, Number((args && args.limit) || 8) || 8));
              var page = Math.max(1, Number((args && args.page) || 1) || 1);
              var searchType = String((args && args.search_type) || "video").trim();
              if (searchType === "bili_user") {
                return searchBiliUsers(kw, limit, page);
              }
              var order = String((args && args.order) || "totalrank").trim() || "totalrank";
              var url = "https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=" +
                encodeURIComponent(kw) + "&order=" + encodeURIComponent(order) + "&page=" + page;
              var resp = Eta.http.request({
                method: "GET",
                url: url,
                useAuth: true,
                headers: {
                  "Referer": "https://www.bilibili.com/",
                  "Accept": "application/json"
                }
              });
              if (!resp || !resp.ok) {
                return { ok: false, connected: Eta.auth.isConnected(), status: resp ? resp.status : 0, error: "B站搜索接口请求失败" };
              }
              var json = JSON.parse(resp.body);
              var list = (json && json.data && json.data.result) || [];
              var items = [];
              for (var i = 0; i < list.length && items.length < limit; i += 1) {
                var v = list[i];
                items.push({
                  bvid: v.bvid || "",
                  aid: v.aid || 0,
                  title: stripEm(v.title),
                  author: v.author || "",
                  mid: v.mid ? String(v.mid) : "",
                  pubdate: v.pubdate || 0,
                  pubdate_text: formatTimestamp(v.pubdate),
                  play: v.play || 0,
                  danmaku: v.video_review || 0,
                  duration: v.duration || "",
                  pic: normalizeHttps(v.pic || ""),
                  referer: "https://www.bilibili.com/",
                  url: v.bvid ? ("https://www.bilibili.com/video/" + v.bvid) : (v.arcurl || "")
                });
              }
              return { ok: true, connected: Eta.auth.isConnected(), search_type: "video", order: order, count: items.length, items: items };
            });

            Eta.tools.register({
              name: "bili_user_videos",
              description: "查询指定 B 站 UP 主或官方账号的投稿视频列表（默认按最新发布 order=pubdate，内置 WBI 签名一次直达，无需打开网页）。可直接传 mid，或传 up_name 自动匹配对应官方号/UP主。",
              parameters: {
                type: "object",
                properties: {
                  mid: { type: "string", description: "UP 主 UID（与 up_name 二选一）" },
                  up_name: { type: "string", description: "UP 主名称或官方号名称（如 异环），未传 mid 时自动搜索优先匹配官方认证号" },
                  keyword: { type: "string", description: "可选：在投稿标题内筛选的关键词" },
                  order: { type: "string", description: "排序：pubdate（最新发布，默认）、click（最多播放）、stow（最多收藏）" },
                  limit: { type: "integer", description: "返回条数 1..15，默认 10" },
                  page: { type: "integer", description: "页码，默认 1" }
                }
              }
            }, function (args) {
              var mid = String((args && args.mid) || "").replace(/[^0-9]/g, "");
              var upName = String((args && args.up_name) || "").trim();
              var matchedUp = null;
              if (!mid) {
                if (!upName) return { ok: false, error: "请至少提供 mid 或 up_name" };
                var userRes = searchBiliUsers(upName, 8, 1);
                if (!userRes.ok || !userRes.items || userRes.items.length === 0) {
                  return { ok: false, connected: Eta.auth.isConnected(), error: "未找到匹配的 UP 主：" + upName };
                }
                var lowerTarget = upName.toLowerCase();
                for (var i = 0; i < userRes.items.length; i += 1) {
                  var cand = userRes.items[i];
                  if (cand.is_official && cand.uname.toLowerCase().indexOf(lowerTarget) >= 0) {
                    matchedUp = cand;
                    break;
                  }
                }
                if (!matchedUp) {
                  for (var j = 0; j < userRes.items.length; j += 1) {
                    if (userRes.items[j].is_official) {
                      matchedUp = userRes.items[j];
                      break;
                    }
                  }
                }
                if (!matchedUp) matchedUp = userRes.items[0];
                mid = matchedUp.mid;
              }

              var limit = Math.max(1, Math.min(15, Number((args && args.limit) || 10) || 10));
              var page = Math.max(1, Number((args && args.page) || 1) || 1);
              var order = String((args && args.order) || "pubdate").trim() || "pubdate";
              var keyword = String((args && args.keyword) || "").trim();
              var reqParams = {
                mid: mid,
                ps: limit,
                pn: page,
                order: order,
                tid: 0,
                keyword: keyword
              };

              var signed = signWbiQuery(reqParams, false);
              if (!signed) {
                return { ok: false, connected: Eta.auth.isConnected(), error: "获取 B 站 WBI 签名密钥失败，请检查网络与登录态" };
              }
              var referer = "https://space.bilibili.com/" + mid + "/video";
              var resp = Eta.http.request({
                method: "GET",
                url: "https://api.bilibili.com/x/space/wbi/arc/search?" + signed,
                useAuth: true,
                headers: {
                  "Referer": referer,
                  "Accept": "application/json"
                }
              });
              var parsed = (resp && resp.body) ? JSON.parse(resp.body) : null;
              if (parsed && (parsed.code === -403 || parsed.code === -352)) {
                signed = signWbiQuery(reqParams, true);
                if (signed) {
                  resp = Eta.http.request({
                    method: "GET",
                    url: "https://api.bilibili.com/x/space/wbi/arc/search?" + signed,
                    useAuth: true,
                    headers: { "Referer": referer, "Accept": "application/json" }
                  });
                  parsed = (resp && resp.body) ? JSON.parse(resp.body) : null;
                }
              }
              if (!resp || !resp.ok || !parsed || parsed.code !== 0) {
                return {
                  ok: false,
                  connected: Eta.auth.isConnected(),
                  mid: mid,
                  status: resp ? resp.status : 0,
                  api_code: parsed ? parsed.code : null,
                  error: (parsed && parsed.message) || "读取 UP 主投稿列表失败"
                };
              }
              var vlist = (parsed.data && parsed.data.list && parsed.data.list.vlist) || [];
              var items = [];
              for (var k = 0; k < vlist.length; k += 1) {
                var item = vlist[k];
                items.push({
                  bvid: item.bvid || "",
                  title: String(item.title || ""),
                  author: String(item.author || (matchedUp ? matchedUp.uname : "")),
                  mid: mid,
                  created: item.created || 0,
                  pubdate_text: formatTimestamp(item.created),
                  play: item.play || 0,
                  comment: item.comment || 0,
                  length: item.length || "",
                  pic: normalizeHttps(item.pic || ""),
                  description: String(item.description || "").slice(0, 400),
                  referer: "https://www.bilibili.com/",
                  url: item.bvid ? ("https://www.bilibili.com/video/" + item.bvid) : ""
                });
              }
              return {
                ok: true,
                connected: Eta.auth.isConnected(),
                mid: mid,
                up_name: matchedUp ? matchedUp.uname : (items[0] ? items[0].author : ""),
                official_title: matchedUp ? matchedUp.official_title : "",
                order: order,
                count: items.length,
                items: items
              };
            });

            Eta.tools.register({
              name: "bili_video_info",
              description: "获取指定 BV 号或 B 站视频链接的详细信息、简介、UP 主、发布时间与统计数据。",
              parameters: {
                type: "object",
                properties: {
                  bvid: { type: "string", description: "BV 号（如 BV1xx411c7mD）或 B 站视频链接" }
                },
                required: ["bvid"]
              }
            }, function (args) {
              var raw = String((args && args.bvid) || "").trim();
              var m = /(BV[0-9A-Za-z]+)/.exec(raw);
              if (!m) return { ok: false, error: "无法识别合法 BV 号" };
              var bvid = m[1];
              var resp = Eta.http.request({
                method: "GET",
                url: "https://api.bilibili.com/x/web-interface/view?bvid=" + encodeURIComponent(bvid),
                useAuth: true,
                headers: {
                  "Referer": "https://www.bilibili.com/video/" + bvid,
                  "Accept": "application/json"
                }
              });
              if (!resp || !resp.ok) {
                return { ok: false, status: resp ? resp.status : 0, error: "读取视频详情失败" };
              }
              var json = JSON.parse(resp.body);
              var d = json && json.data;
              if (!d) return { ok: false, error: (json && json.message) || "视频数据为空" };
              return {
                ok: true,
                bvid: d.bvid,
                title: d.title,
                desc: String(d.desc || "").slice(0, 4000),
                author: d.owner ? d.owner.name : "",
                mid: d.owner && d.owner.mid ? String(d.owner.mid) : "",
                pubdate: d.pubdate || 0,
                pubdate_text: formatTimestamp(d.pubdate),
                pic: normalizeHttps(d.pic || ""),
                referer: "https://www.bilibili.com/",
                view: d.stat ? d.stat.view : 0,
                like: d.stat ? d.stat.like : 0,
                coin: d.stat ? d.stat.coin : 0,
                favorite: d.stat ? d.stat.favorite : 0,
                url: "https://www.bilibili.com/video/" + d.bvid
              };
            });
        """.trimIndent()

        return BuiltinConnectorTemplate(
            id = "com.eta.connector.bilibili",
            name = "哔哩哔哩",
            description = "登录后支持按时间搜视频、直查 UP 主与官方号最新投稿及视频详情",
            authType = PluginAuthType.WEB_LOGIN,
            badgeText = "网页登录态",
            toolNames = listOf("bili_search", "bili_user_videos", "bili_video_info"),
            files = mapOf("manifest.json" to manifest, "main.js" to mainJs),
            version = "1.1.0",
        )
    }

    private fun kugouConnector(): BuiltinConnectorTemplate {
        val manifest = """
            {
              "schema_version": 1,
              "id": "com.eta.connector.kugou",
              "name": "酷狗音乐",
              "description": "搜歌、取播放直链与歌词；登录态用于会员曲目。歌单/收藏与 App 内播放控制无公开接口，如实标注。",
              "version": "1.0.0",
              "author": "Next",
              "category": "connector",
              "builtin": true,
              "entry": "main.js",
              "permissions": ["network", "fs", "tools.register", "auth"],
              "auth": {
                "type": "web_login",
                "login_url": "https://www.kugou.com/",
                "cookie_domains": ["kugou.com", "www.kugou.com"],
                "desktop_mode": true,
                "hint": "请在内置浏览器登录酷狗账号，登录态仅在本机用于取会员曲目播放地址。"
              }
            }
        """.trimIndent()
        val mainJs = """
            function getJson(url) {
              var resp = Eta.http.request({ method: "GET", url: url, useAuth: true,
                headers: { "Referer": "https://www.kugou.com/", "User-Agent": "Mozilla/5.0" } });
              if (!resp || !resp.ok) return null;
              try { return JSON.parse(String(resp.body || "")); } catch (e) { return null; }
            }
            Eta.tools.register({
              name: "kugou_search",
              description: "按关键词搜索酷狗歌曲，返回歌名、歌手、时长与 hash（取播放地址/歌词用）。",
              parameters: { type: "object", properties: {
                keyword: { type: "string", description: "歌名或歌手" },
                limit: { type: "integer", description: "条数 1..20，默认 10" } },
                required: ["keyword"] }
            }, function (args) {
              var kw = String((args && args.keyword) || "").trim();
              var limit = Math.max(1, Math.min(20, Number((args && args.limit) || 10) || 10));
              var data = getJson("https://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=" +
                encodeURIComponent(kw) + "&page=1&pagesize=" + limit);
              var list = data && data.data && data.data.info ? data.data.info : [];
              return { ok: list.length > 0, connected: Eta.auth.isConnected(),
                songs: list.map(function (it) { return {
                  song: it.songname, singer: it.singername, album: it.album_name,
                  duration_sec: it.duration, hash: it.hash, album_id: it.album_id }; }),
                error: list.length ? null : "没搜到或接口暂时不可用" };
            });
            Eta.tools.register({
              name: "kugou_play_url",
              description: "按 hash 取播放直链与歌词。无 App 内播放/暂停/切歌控制接口，拿到直链后用播放器播放；会员曲目需先登录。",
              parameters: { type: "object", properties: {
                hash: { type: "string", description: "kugou_search 返回的 hash" },
                album_id: { type: "string", description: "可选 album_id" } },
                required: ["hash"] }
            }, function (args) {
              var hash = String((args && args.hash) || "").trim();
              var albumId = String((args && args.album_id) || "");
              var data = getJson("https://wwwapi.kugou.com/yy/index.php?r=play/getdata&hash=" +
                encodeURIComponent(hash) + (albumId ? "&album_id=" + encodeURIComponent(albumId) : ""));
              var d = data && data.data ? data.data : {};
              var playUrl = d.play_url || d.play_backup_url || "";
              return { ok: !!playUrl, connected: Eta.auth.isConnected(),
                song: d.song_name || d.audio_name, singer: d.author_name,
                play_url: playUrl, lyrics: d.lyrics || "",
                note: playUrl ? "直链可直接播放；App 内播放控制无公开接口" :
                  "取不到播放地址：多为会员/版权曲目，请先登录酷狗再试",
                playlist_note: "歌单与收藏无公开接口，未提供假功能" };
            });
        """.trimIndent()
        return BuiltinConnectorTemplate(
            id = "com.eta.connector.kugou",
            name = "酷狗音乐",
            description = "搜歌、播放直链与歌词（登录态取会员曲目）",
            authType = PluginAuthType.WEB_LOGIN,
            badgeText = "网页登录态",
            toolNames = listOf("kugou_search", "kugou_play_url"),
            files = mapOf("manifest.json" to manifest, "main.js" to mainJs),
        )
    }

    private fun freeConnector(slug: String, name: String, desc: String, tool: String, js: String): BuiltinConnectorTemplate {
        val id = "com.eta.connector.$slug"
        val manifest = """
            {"schema_version":1,"id":"$id","name":"$name","description":"$desc","version":"1.0.0",
             "author":"Next","category":"connector","builtin":true,"entry":"main.js",
             "permissions":["network","tools.register","storage","fs"]}
        """.trimIndent()
        return BuiltinConnectorTemplate(id, name, desc, PluginAuthType.NONE, "免费免登录",
            listOf(tool), mapOf("manifest.json" to manifest, "main.js" to js))
    }

    private val WEATHER_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"weather_query",description:"查询城市当前天气与未来几天预报",parameters:{type:"object",properties:{city:{type:"string",description:"城市名，如北京"}},required:["city"]}},function(a){
var g=gj("https://geocoding-api.open-meteo.com/v1/search?count=1&language=zh&name="+encodeURIComponent(String(a.city||"")));
if(!g||!g.results||!g.results.length)return{ok:false,error:"找不到这个城市"};
var c=g.results[0];
var w=gj("https://api.open-meteo.com/v1/forecast?latitude="+c.latitude+"&longitude="+c.longitude+"&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min,weather_code&timezone=auto&forecast_days=5");
if(!w)return{ok:false,error:"天气接口暂时不可用"};
return{ok:true,city:c.name,country:c.country,current:w.current,daily:w.daily,source:"Open-Meteo"};});

    """.trimIndent()

    private val TRANSLATE_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"translate_text",description:"翻译文本（默认中英互译）并可查英文单词释义",parameters:{type:"object",properties:{text:{type:"string"},from:{type:"string",description:"源语言 zh/en，留空自动"},to:{type:"string",description:"目标语言 zh/en，留空自动"}},required:["text"]}},function(a){
var t=String(a.text||"");var isZh=/[\u4e00-\u9fff]/.test(t);
var from=a.from||(isZh?"zh-CN":"en");var to=a.to||(isZh?"en":"zh-CN");
var d=gj("https://api.mymemory.translated.net/get?q="+encodeURIComponent(t)+"&langpair="+from+"|"+to);
var out={ok:!!(d&&d.responseData),from:from,to:to,translation:d&&d.responseData?d.responseData.translatedText:null,source:"MyMemory"};
if(!isZh&&t.trim().indexOf(" ")<0){var dict=gj("https://api.dictionaryapi.dev/api/v2/entries/en/"+encodeURIComponent(t.trim()));
if(dict&&dict.length)out.dictionary=dict[0].meanings;}
return out;});

    """.trimIndent()

    private val MAP_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"place_search",description:"搜索地点，返回地址与经纬度",parameters:{type:"object",properties:{query:{type:"string",description:"地点或地址"}},required:["query"]}},function(a){
var d=gj("https://nominatim.openstreetmap.org/search?format=json&limit=8&accept-language=zh-CN&q="+encodeURIComponent(String(a.query||"")),{"User-Agent":"Next-Android/2.0"});
if(!d||!d.length)return{ok:false,error:"没找到地点或接口限流"};
return{ok:true,places:d.map(function(x){return{name:x.display_name,lat:x.lat,lon:x.lon,type:x.type};}),source:"OpenStreetMap"};});

    """.trimIndent()

    private val NEWS_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"hot_news",description:"读取热点榜单",parameters:{type:"object",properties:{}}},function(a){
var d=gj("https://api.vvhan.com/api/hotlist/wbHot");
if(!d||!d.data)return{ok:false,error:"热点源暂时不可用，如实报错不编造"};
return{ok:true,items:d.data.slice(0,20).map(function(x){return{title:x.title,url:x.url,hot:x.hot};}),source:"vvhan"};});

    """.trimIndent()

    private val EXCHANGE_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"exchange_rate",description:"汇率换算，如 USD 到 CNY",parameters:{type:"object",properties:{from:{type:"string",description:"源货币代码 USD"},to:{type:"string",description:"目标货币 CNY"},amount:{type:"number",description:"金额默认1"}},required:["from","to"]}},function(a){
var from=String(a.from||"USD").toUpperCase(),to=String(a.to||"CNY").toUpperCase(),amt=Number(a.amount||1);
var d=gj("https://api.frankfurter.app/latest?from="+from+"&to="+to);
if(!d||!d.rates||!d.rates[to])return{ok:false,error:"汇率接口不可用或货币代码不支持"};
return{ok:true,from:from,to:to,amount:amt,rate:d.rates[to],converted:amt*d.rates[to],date:d.date,source:"Frankfurter"};});

    """.trimIndent()

    private val WALLPAPER_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"wallpaper_search",description:"按关键词搜壁纸图片，返回直链（可下载后设壁纸）",parameters:{type:"object",properties:{query:{type:"string"},limit:{type:"integer",description:"1..12默认8"}},required:["query"]}},function(a){
var limit=Math.max(1,Math.min(12,Number(a.limit||8)||8));
var d=gj("https://wallhaven.cc/api/v1/search?purity=100&sorting=relevance&q="+encodeURIComponent(String(a.query||"")));
if(!d||!d.data||!d.data.length)return{ok:false,error:"没搜到壁纸或接口限流"};
return{ok:true,images:d.data.slice(0,limit).map(function(x){return{url:x.path,thumb:x.thumbs&&x.thumbs.large,resolution:x.resolution,page:x.url};}),source:"Wallhaven"};});

    """.trimIndent()

    private val MODELPRICE_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"model_prices",description:"查看各模型公开价格（每百万 token，美元），可按关键词过滤",parameters:{type:"object",properties:{query:{type:"string",description:"模型名关键词，留空看热门前20"}}}},function(a){
var d=gj("https://openrouter.ai/api/v1/models");
if(!d||!d.data)return{ok:false,error:"价格接口暂时不可用"};
var q=String((a&&a.query)||"").toLowerCase();
var list=d.data.filter(function(m){return !q||m.id.toLowerCase().indexOf(q)>=0;}).slice(0,20);
return{ok:true,models:list.map(function(m){return{id:m.id,name:m.name,
input_usd_per_1m:m.pricing?Number(m.pricing.prompt)*1000000:null,
output_usd_per_1m:m.pricing?Number(m.pricing.completion)*1000000:null,context:m.context_length};}),
note:"OpenRouter 公开挂牌价，各供应商直连价与余额以供应商页为准",source:"OpenRouter"};});

    """.trimIndent()

    private val SUN_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"sun_calendar",description:"城市日出日落与黄历",parameters:{type:"object",properties:{city:{type:"string"}}}},function(a){var g=gj("https://geocoding-api.open-meteo.com/v1/search?count=1&language=zh&name="+encodeURIComponent(String(a.city||"北京")));if(!g||!g.results||!g.results.length)return{ok:false,error:"找不到城市"};var c=g.results[0];var w=gj("https://api.open-meteo.com/v1/forecast?latitude="+c.latitude+"&longitude="+c.longitude+"&daily=sunrise,sunset&timezone=auto&forecast_days=3");var cal=gj("https://api.vvhan.com/api/calendar");return{ok:!!w,city:c.name,sunrise:w&&w.daily?w.daily.sunrise:null,sunset:w&&w.daily?w.daily.sunset:null,calendar:cal&&cal.data?cal.data:null,calendar_note:cal?"":"黄历源暂不可用"};});
    """.trimIndent()

    private val DOC_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"doc_convert_guide",description:"本地文档转换指引与命令",parameters:{type:"object",properties:{from:{type:"string"},to:{type:"string"},path:{type:"string"}}}},function(a){return{ok:true,note:"本地转换走 Linux 终端：Word/PDF 用 libreoffice --headless --convert-to，图片用 convert，Markdown 用 pandoc。未装时在 Linux 工具环境安装。",command:"libreoffice --headless --convert-to "+String(a.to||"pdf")+" "+String(a.path||"文件路径")};});
    """.trimIndent()

    private val MEME_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"meme_search",description:"表情包图片",parameters:{type:"object",properties:{keyword:{type:"string"}}}},function(a){var d=gj("https://meme-api.com/gimme/10");if(!d||!d.memes)return{ok:false,error:"表情包源暂不可用"};return{ok:true,images:d.memes.map(function(m){return{url:m.url,title:m.title};}),note:"免费源为随机热门，关键词精确搜索无免费源"};});
    """.trimIndent()

    private val POSTER_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"lyric_poster",description:"生成歌词海报HTML",parameters:{type:"object",properties:{lyric:{type:"string"},song:{type:"string"}}}},function(a){var html="<div style=\"background:linear-gradient(160deg,#1a2a6c,#b21f1f);color:#fff;padding:48px;border-radius:24px;font-family:sans-serif\"><div style=\"font-size:28px;line-height:1.6\">"+String(a.lyric||"")+"</div><div style=\"opacity:.7;margin-top:24px\">"+String(a.song||"")+"</div></div>";return{ok:true,html:html,note:"把 html 交给 show_widget 渲染成海报卡片"};});
    """.trimIndent()

    private val LEDGER_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"ledger",description:"记账：action=add/list/stats",parameters:{type:"object",properties:{action:{type:"string"},amount:{type:"number"},category:{type:"string"},note:{type:"string"}}}},function(a){
var list=Eta.storage.get("ledger",[]);var act=String(a.action||"list");
if(act==="add"){list.push({amount:Number(a.amount||0),category:String(a.category||"其他"),note:String(a.note||""),time:Date.now()});Eta.storage.set("ledger",list);return{ok:true,count:list.length};}
var total=0;list.forEach(function(x){total+=Number(x.amount||0);});
return{ok:true,count:list.length,total:total,items:list.slice(-50)};});

    """.trimIndent()

    private val POMO_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}
Eta.tools.register({name:"pomodoro",description:"番茄专注：action=start/status，minutes默认25",parameters:{type:"object",properties:{action:{type:"string"},minutes:{type:"integer"}}}},function(a){
if(String(a.action||"start")==="start"){var end=Date.now()+Math.max(1,Number(a.minutes||25))*60000;Eta.storage.set("pomo_end",end);return{ok:true,ends_at:new Date(end).toISOString()};}
var end2=Number(Eta.storage.get("pomo_end",0));var left=Math.max(0,Math.round((end2-Date.now())/1000));
return{ok:true,remaining_sec:left,done:left===0};});

    """.trimIndent()

    private val RSS_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"rss_fetch",description:"抓取RSS最新条目",parameters:{type:"object",properties:{url:{type:"string"}}}},function(a){var r=Eta.http.request({method:"GET",url:String(a.url||"")});if(!r||!r.ok)return{ok:false,error:"RSS抓取失败"};var xml=String(r.body||"");var items=[];var re=/<item[\s\S]*?<title>(?:<!\[CDATA\[)?([\s\S]*?)(?:\]\]>)?<\/title>[\s\S]*?<link>([\s\S]*?)<\/link>/g;var m;while((m=re.exec(xml))!==null&&items.length<20)items.push({title:m[1].trim(),link:m[2].trim()});return{ok:items.length>0,items:items};});
    """.trimIndent()

    private val COMIC_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"comic_local",description:"本地漫画图片清单",parameters:{type:"object",properties:{path:{type:"string"}}}},function(a){var files=Eta.fs.list(String(a.path||""));return{ok:true,files:files,note:"把漫画图片放进插件私有目录后按文件名顺序阅读；在线漫画源无合法免费接口不提供"};});
    """.trimIndent()

    private val QUOTE_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"quote_search",description:"一言台词",parameters:{type:"object",properties:{keyword:{type:"string"}}}},function(a){var d=gj("https://v1.hitokoto.cn/?c=d&c=i&c=k");if(!d)return{ok:false,error:"台词源暂不可用"};return{ok:true,quote:d.hitokoto,from:d.from,author:d.from_who,note:"免费源随机台词，关键词精确搜索无免费源"};});
    """.trimIndent()

    private val STOCK_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"stock_quote",description:"A股行情，代码如 sh000001/sz399001",parameters:{type:"object",properties:{code:{type:"string"}}}},function(a){var code=String(a.code||"sh000001");var r=Eta.http.request({method:"GET",url:"https://hq.sinajs.cn/list="+code,headers:{"Referer":"https://finance.sina.com.cn/"}});if(!r||!r.ok||String(r.body).indexOf("hq_str")<0)return{ok:false,error:"行情源暂不可用"};var parts=String(r.body).split("\"")[1].split(",");return{ok:true,code:code,name:parts[0],open:parts[1],prev_close:parts[2],current:parts[3],high:parts[4],low:parts[5],time:parts[31]||parts[30]};});
    """.trimIndent()

    private val GOLD_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"gold_price",description:"国际金价",parameters:{type:"object",properties:{}}},function(a){var d=gj("https://api.gold-api.com/price/XAU");if(!d||!d.price)return{ok:false,error:"金价源暂不可用"};return{ok:true,gold_usd_per_oz:d.price,updated:d.updatedAt,oil_note:"国内油价无可靠免费免Key源，未提供假数据"};});
    """.trimIndent()

    private val LOTTERY_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"lottery_result",description:"彩票开奖",parameters:{type:"object",properties:{type:{type:"string",description:"如 ssq/dlt"}}}},function(a){var d=gj("https://api.vvhan.com/api/lottery?type="+encodeURIComponent(String(a.type||"ssq")));if(!d||!d.data)return{ok:false,error:"开奖源暂不可用，如实报错"};return{ok:true,data:d.data};});
    """.trimIndent()

    private val OSS_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"oss_ranking",description:"GitHub 热门开源项目排行",parameters:{type:"object",properties:{language:{type:"string"}}}},function(a){
var q="stars:>50000"+(a&&a.language?" language:"+a.language:"");
var d=gj("https://api.github.com/search/repositories?q="+encodeURIComponent(q)+"&sort=stars&order=desc&per_page=15",{"User-Agent":"Next"});
if(!d||!d.items)return{ok:false,error:"GitHub 接口限流或不可用"};
return{ok:true,repos:d.items.map(function(r){return{name:r.full_name,stars:r.stargazers_count,desc:r.description,url:r.html_url};})};});
    """.trimIndent()

    private val UPDATE_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"update_radar",description:"查 GitHub 软件最新发布版本，repo 如 owner/name",parameters:{type:"object",properties:{repo:{type:"string"}},required:["repo"]}},function(a){
var d=gj("https://api.github.com/repos/"+String(a.repo||"")+"/releases/latest",{"User-Agent":"Next"});
if(!d||!d.tag_name)return{ok:false,error:"查不到发布信息，确认仓库名 owner/name"};
return{ok:true,repo:a.repo,latest:d.tag_name,published:d.published_at,url:d.html_url,notes:String(d.body||"").slice(0,1000)};});
    """.trimIndent()

    private val SEC_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"security_news",description:"最新 CVE 漏洞资讯",parameters:{type:"object",properties:{keyword:{type:"string"}}}},function(a){
var url="https://services.nvd.nist.gov/rest/json/cves/2.0?resultsPerPage=10"+(a&&a.keyword?"&keywordSearch="+encodeURIComponent(a.keyword):"");
var d=gj(url);if(!d||!d.vulnerabilities)return{ok:false,error:"NVD 接口限流或不可用"};
return{ok:true,cves:d.vulnerabilities.map(function(v){var c=v.cve;return{id:c.id,published:c.published,desc:c.descriptions&&c.descriptions[0]?c.descriptions[0].value:""};})};});
    """.trimIndent()

    private val IP_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"ip_lookup",description:"查询 IP 归属，留空查本机出口",parameters:{type:"object",properties:{ip:{type:"string"}}}},function(a){
var d=gj("https://ipapi.co/"+encodeURIComponent(String((a&&a.ip)||""))+"/json/");
if(!d||d.error)return{ok:false,error:"IP 查询失败"};
return{ok:true,ip:d.ip,country:d.country_name,region:d.region,city:d.city,org:d.org};});
    """.trimIndent()

    private val SECOND_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"secondhand_price",description:"二手比价参考",parameters:{type:"object",properties:{keyword:{type:"string"}},required:["keyword"]}},function(a){
var kw=String(a.keyword||"");
return{ok:true,keyword:kw,links:[{platform:"闲鱼",url:"https://www.goofish.com/search?q="+encodeURIComponent(kw)},
{platform:"转转",url:"https://www.zhuanzhuan.com/search?key="+encodeURIComponent(kw)}],
note:"二手平台无公开比价接口，给搜索直达链接在内置浏览器看真实挂牌价，不编造价格"};});
    """.trimIndent()

    private val MORT_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"mortgage_calc",description:"房贷计算：principal本金 rate年利率% years年限 method=annuity等额本息/equal等额本金",parameters:{type:"object",properties:{principal:{type:"number"},rate:{type:"number"},years:{type:"integer"},method:{type:"string"}},required:["principal","rate","years"]}},function(a){
var P=Number(a.principal),r=Number(a.rate)/100/12,n=Number(a.years)*12;
if(String(a.method||"annuity")==="equal"){var first=P/n+P*r;var total=P+P*r*(n+1)/2;
return{ok:true,method:"等额本金",first_month:Math.round(first),total_interest:Math.round(total-P),total:Math.round(total)};}
var m=P*r*Math.pow(1+r,n)/(Math.pow(1+r,n)-1);
return{ok:true,method:"等额本息",monthly:Math.round(m),total_interest:Math.round(m*n-P),total:Math.round(m*n)};});
    """.trimIndent()

    private val TAX_JS = """
function gj(u,h){var r=Eta.http.request({method:"GET",url:u,headers:h||{}});if(!r||!r.ok)return null;try{return JSON.parse(String(r.body||""));}catch(e){return null;}}Eta.tools.register({name:"tax_calc",description:"工资个税：monthly_salary月薪 social五险一金专项扣除合计/月",parameters:{type:"object",properties:{monthly_salary:{type:"number"},social:{type:"number"}},required:["monthly_salary"]}},function(a){
var annual=Math.max(0,(Number(a.monthly_salary)-5000-Number(a.social||0))*12);
var brackets=[[36000,.03,0],[144000,.10,2520],[300000,.20,16920],[420000,.25,31920],[660000,.30,52920],[960000,.35,85920],[1e18,.45,181920]];
var tax=0,rate=0;for(var i=0;i<brackets.length;i++){if(annual<=brackets[i][0]){rate=brackets[i][1];tax=annual*rate-brackets[i][2];break;}}
return{ok:true,taxable_annual:annual,rate:rate,tax_annual:Math.round(Math.max(0,tax)),tax_monthly_avg:Math.round(Math.max(0,tax)/12),note:"按现行综合所得税率表，未含专项附加扣除时请填入 social"};});
    """.trimIndent()
}
