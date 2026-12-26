package io.github.mangi.eta.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryEntriesTest {
    @Test
    fun upsertCreatesCategorizedPointAndDedupes() {
        val first = MemoryEntries.upsert("", "偏好", "称呼", "称呼用户为老余", "2026-12-16")
        assertTrue(first.changed)
        assertTrue(first.content.contains("## 偏好"))
        assertTrue(first.content.contains("- [偏好|称呼] 称呼用户为老余"))

        val again = MemoryEntries.upsert(first.content, "偏好", "称呼", "称呼用户为老余", "2026-12-16")
        assertFalse(again.changed)
        assertEquals(first.content, again.content)
    }

    @Test
    fun correctionSupersedesSameKeyAndKeepsTrace() {
        val first = MemoryEntries.upsert("", "偏好", "称呼", "称呼用户为老余", "2026-12-16").content
        val corrected = MemoryEntries.upsert(first, "偏好", "称呼", "称呼用户为余哥", "2026-12-17")
        assertTrue(corrected.superseded)
        val entries = MemoryEntries.parse(corrected.content)
        assertEquals(1, entries.size)
        assertEquals("称呼用户为余哥", entries.single().text)
        assertTrue(corrected.content.contains("## 变更记录"))
        assertTrue(corrected.content.contains("称呼用户为老余 → 称呼用户为余哥"))
    }

    @Test
    fun removeByKeyAndByQuery() {
        var content = MemoryEntries.upsert("", "事实", "姓名", "用户姓名是余新", "2026-12-16").content
        content = MemoryEntries.upsert(content, "习惯", "", "以后回复简短", "2026-12-16").content

        val byKey = MemoryEntries.remove(content, "事实", "姓名", null)
        assertEquals(1, byKey.removed)
        assertFalse(byKey.content.contains("余新"))

        val byQuery = MemoryEntries.remove(byKey.content, null, null, "简短")
        assertEquals(1, byQuery.removed)
        assertTrue(MemoryEntries.parse(byQuery.content).isEmpty())

        assertEquals(0, MemoryEntries.remove(byQuery.content, null, "不存在", null).removed)
    }

    @Test
    fun retrieveOnlyRelevantWithinBudget() {
        var content = ""
        content = MemoryEntries.upsert(content, "项目", "Next", "Next 是安卓智能体应用，包名 com.Next", "2026-12-16").content
        content = MemoryEntries.upsert(content, "事实", "宠物", "用户养了一只猫叫团团", "2026-12-16").content
        content = MemoryEntries.upsert(content, "习惯", "", "以后交付前先自查", "2026-12-16").content

        val picked = MemoryEntries.retrieve(content, "Next 应用怎么交付", budgetChars = 900)
        assertTrue(picked.any { it.key == "Next" })
        assertFalse(picked.any { it.key == "宠物" })

        val tiny = MemoryEntries.retrieve(content, "Next 应用怎么交付", budgetChars = 40)
        assertTrue(tiny.sumOf { it.render().length + 1 } <= 40)
    }

    @Test
    fun legacyMarkdownStillRetrievableBySection() {
        val content = "# 核心记忆\n- 用户住在上海\n# 项目\n- 正在开发 Next\n"
        val picked = MemoryEntries.retrieve(content, "Next 项目进度", budgetChars = 900)
        assertTrue(picked.any { it.text.contains("Next") })
        assertTrue(picked.any { it.category == "核心记忆" })
    }

    @Test
    fun sedimentExtractsPointsNotTranscriptAndSkipsSecrets() {
        val points = MemorySediment.extract("记住我喜欢简短回复，以后都这样。称呼我为余哥")
        assertTrue(points.any { it.category == "偏好" && it.key == "称呼" })
        assertTrue(points.any { it.category == "习惯" })
        assertTrue(points.all { it.text.length <= 120 })

        assertTrue(MemorySediment.extract("记住我的密码是 abc123").isEmpty())

        val correction = MemorySediment.extract("不对，应该是先查虚拟屏再操作")
        assertTrue(correction.any { it.category == "习惯" && it.text.contains("虚拟屏") })
    }

    @Test
    fun failurePointAccumulatesCountUnderSameKey() {
        val first = MemorySediment.failurePoint("安装应用", "桥接心跳停滞", null)
        assertEquals("错误日志", first.category)
        assertTrue(first.text.contains("×1"))
        val second = MemorySediment.failurePoint("安装应用", "桥接心跳停滞", first.text)
        assertTrue(second.text.contains("×2"))
        assertEquals(first.key, second.key)
    }

    @Test
    fun toolFailurePointAccumulatesWithoutRawMessage() {
        val (first, firstCount) = MemorySediment.toolFailurePoint(
            toolName = "terminal",
            code = "TIMEOUT",
            kindLabel = "超时",
            alternativePath = "缩小单步规模、改后台任务",
            previousText = null,
        )
        assertEquals("错误日志", first.category)
        assertEquals("terminal:TIMEOUT", first.key)
        assertEquals(1, firstCount)
        assertTrue(first.text.contains("×1"))
        assertTrue(first.text.contains("下次先"))

        val (second, secondCount) = MemorySediment.toolFailurePoint(
            toolName = "terminal",
            code = "TIMEOUT",
            kindLabel = "超时",
            alternativePath = "缩小单步规模、改后台任务",
            previousText = first.text,
        )
        assertEquals(2, secondCount)
        assertTrue(second.text.contains("×2"))
        assertEquals(first.key, second.key)
    }

    @Test
    fun retrieveAlwaysInjectsRecentErrorLogToBypassOldPath() {
        var content = ""
        repeat(5) { i ->
            content = MemoryEntries.upsert(
                content, "错误日志", "tool$i:TIMEOUT",
                "工具 tool$i 曾失败（TIMEOUT/超时，×1）；下次先换路径", "2026-12-16",
            ).content
        }
        content = MemoryEntries.upsert(
            content, "习惯", "", "以后回复简短", "2026-12-16",
        ).content
        // 查询与错误日志无关时，最近 3 条错误日志仍常驻注入，旧的被截断。
        val picked = MemoryEntries.retrieve(content, "今天天气怎么样", budgetChars = 2_400)
        val errors = picked.filter { it.category == "错误日志" }
        assertEquals(MemoryEntries.MAX_STANDING_ERROR_ENTRIES, errors.size)
        assertTrue(errors.any { it.key == "tool4:TIMEOUT" })
        assertFalse(errors.any { it.key == "tool0:TIMEOUT" })
        assertTrue(picked.any { it.category == "习惯" })
    }
}
