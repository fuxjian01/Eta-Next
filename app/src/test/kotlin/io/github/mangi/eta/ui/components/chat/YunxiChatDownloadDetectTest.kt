package io.github.mangi.eta.ui.components.chat

import com.yunx.app.data.network.SharePlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 云析对话直达识别（2.1.8）：纯分享链接直达，带问题/长说明按普通消息。 */
class YunxiChatDownloadDetectTest {

    @Test
    fun `pure quark link detected`() {
        val parsed = YunxiChatDownload.detect("https://pan.quark.cn/s/abc123XYZ")
        assertNotNull(parsed)
        assertEquals(SharePlatform.QUARK, parsed?.platform)
    }

    @Test
    fun `share text with pwd detected`() {
        val parsed = YunxiChatDownload.detect(
            "通过网盘分享的文件：电影.mp4 链接: https://pan.baidu.com/s/1abcDEF 提取码: ab12",
        )
        assertNotNull(parsed)
        assertEquals(SharePlatform.BAIDU, parsed?.platform)
        assertEquals("ab12", parsed?.pwd)
    }

    @Test
    fun `question about link is ordinary message`() {
        assertNull(
            YunxiChatDownload.detect(
                "这个夸克链接 https://pan.quark.cn/s/abc123XYZ 里面是什么内容，帮我分析一下",
            ),
        )
    }

    @Test
    fun `non share link is ordinary message`() {
        assertNull(YunxiChatDownload.detect("https://example.com/s/abc123"))
        assertNull(YunxiChatDownload.detect("帮我下载一下昨天的报表"))
    }
}
