package io.github.mangi.eta.agent.quark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuarkFileNamesTest {

    @Test
    fun sanitizeKeepsOriginalNameAndExtension() {
        assertEquals("人民日报 2026-12-18.pdf", QuarkFileNames.sanitize("人民日报 2026-12-18.pdf"))
        assertEquals("archive.tar.gz", QuarkFileNames.sanitize("archive.tar.gz"))
        assertEquals("movie.mkv", QuarkFileNames.sanitize("/sdcard/Download/movie.mkv"))
        assertEquals("a_b.mp4", QuarkFileNames.sanitize("a:b.mp4".replace(":", "_")))
    }

    @Test
    fun placeholderResolvedFromServerOrProbeName() {
        assertTrue(QuarkFileNames.isPlaceholder("夸克文件"))
        assertEquals(
            "原文件.apk",
            QuarkFileNames.resolveName("夸克文件", "原文件.apk", null),
        )
        assertEquals(
            "探活名.zip",
            QuarkFileNames.resolveName("夸克文件", null, "探活名.zip"),
        )
        // 真原名不被服务端名覆盖。
        assertEquals(
            "我的文件.docx",
            QuarkFileNames.resolveName("我的文件.docx", "server.docx", null),
        )
        // 都没有不编造后缀。
        assertEquals("夸克文件", QuarkFileNames.resolveName("夸克文件", null, null))
    }

    @Test
    fun contentDispositionParsesOriginalName() {
        assertEquals(
            "报告.pdf",
            QuarkFileNames.contentDispositionName(
                "attachment; filename*=UTF-8''%E6%8A%A5%E5%91%8A.pdf",
            ),
        )
        assertEquals(
            "video.mp4",
            QuarkFileNames.contentDispositionName("attachment; filename=\"video.mp4\""),
        )
        assertNull(QuarkFileNames.contentDispositionName(null))
        assertNull(QuarkFileNames.contentDispositionName("attachment"))
    }
}
