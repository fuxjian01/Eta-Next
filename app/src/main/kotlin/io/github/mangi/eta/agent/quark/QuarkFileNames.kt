package io.github.mangi.eta.agent.quark

import android.webkit.MimeTypeMap
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * 夸克下载文件名保留规则（1.7.3）：原文件名原格式后缀不改名。
 *
 * 此前只有 fid 入队时名字退化成「夸克文件」无后缀；落盘时 MediaStore/SAF
 * 不带与后缀匹配的 MIME，系统还可能自行补/改后缀。现统一：入队占位名在
 * 取链/探活时用服务端 file_name 或 Content-Disposition 原名回填；落盘只
 * 清洗路径分隔符与控制字符（不动主名与后缀），MIME 按后缀给，落盘后回读
 * 实际 DISPLAY_NAME 核对并回报（重名被系统加序号时如实显示实际名）。
 */
internal object QuarkFileNames {

    /** 占位名：不是真原名，取链后必须回填。 */
    fun isPlaceholder(name: String): Boolean {
        val cleaned = name.trim()
        return cleaned.isEmpty() || cleaned == "夸克文件" || cleaned == "未命名"
    }

    /** 只去路径与非法字符，保留原主名和原后缀（含多重后缀如 .tar.gz）。 */
    fun sanitize(name: String): String {
        val base = name.trim().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.filter { it.code >= 0x20 && it !in ":*?\"<>|" }.trim()
        return cleaned.ifBlank { "夸克文件" }
    }

    /** 按后缀给 MIME，避免 MediaStore/SAF 因类型不符改名补后缀。 */
    fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty() || ext.length > 10) return "application/octet-stream"
        return runCatching {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        }.getOrNull() ?: "application/octet-stream"
    }

    /** 解析 Content-Disposition 里的原文件名（filename*=UTF-8'' 优先）。 */
    fun contentDispositionName(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val star = Regex("""filename\*\s*=\s*UTF-8''([^;]+)""", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.get(1)?.trim()?.trim('"')
        if (!star.isNullOrEmpty()) {
            return runCatching {
                URLDecoder.decode(star, StandardCharsets.UTF_8.name())
            }.getOrNull()?.let(::sanitize)
        }
        val plain = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.get(1)?.trim()
        return plain?.takeIf(String::isNotEmpty)?.let(::sanitize)
    }

    /**
     * 选最终落盘名：真原名优先；占位名时依次用服务端名、探活名回填；
     * 都没有才保留占位（不编造后缀）。
     */
    fun resolveName(current: String, serverName: String?, probeName: String?): String {
        if (!isPlaceholder(current)) return sanitize(current)
        val candidate = listOf(serverName, probeName)
            .firstOrNull { !it.isNullOrBlank() && !isPlaceholder(it) }
        return candidate?.let(::sanitize) ?: sanitize(current)
    }
}
