package io.github.mangi.eta.agent.skill

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 技能自动生成格式单测：frontmatter 可被既有 SkillParser 解析、步骤/路径/截图齐全。 */
class SkillGeneratorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun generateSkillMarkdownWithStepsPathAndScreenshots() {
        val generated = SkillGenerator.generate(
            GeneratedSkillRequest(
                title = "抖音查博主主页",
                trigger = "用户说打开某博主主页",
                steps = listOf(
                    "app_direct goal=打开抖音博主主页 params.query={query}",
                    "observe_screen 确认出现关注/粉丝",
                ),
                nodePath = listOf("搜索", "输入:{query}", "用户", "{query}"),
                screenshotRefs = listOf("assets/demo.png"),
                appPackage = "com.ss.android.ugc.aweme",
                deeplinkTemplate = "snssdk1128://user/profile/{uid}",
                verifyTexts = listOf("关注", "粉丝"),
            ),
        )
        // 纯中文标题生成稳定 id，同标题重复生成指向同一技能（可编辑更新不堆副本）
        assertTrue(generated.id.startsWith("generated-"))
        assertEquals(
            generated.id,
            SkillGenerator.generate(
                GeneratedSkillRequest(title = "抖音查博主主页", steps = listOf("一步")),
            ).id,
        )
        val markdown = generated.markdown
        assertTrue(markdown.contains("name: ${generated.id}"))
        assertTrue(markdown.contains("source: generated"))
        assertTrue(markdown.contains("1. app_direct"))
        assertTrue(markdown.contains("搜索 > 输入:{query} > 用户"))
        assertTrue(markdown.contains("![示范截图](assets/demo.png)"))
        assertTrue(markdown.contains("snssdk1128://user/profile/{uid}"))

        // 既有解析器能读出 name/description/metadata，索引即可发现
        val skillFile = File(temporaryFolder.newFolder(generated.id), "SKILL.md")
        skillFile.writeText(markdown)
        val parsed = SkillParser.parseSkillFile(skillFile)!!
        assertEquals(generated.id, parsed.frontmatter["name"])
        assertTrue(parsed.frontmatter["description"].orEmpty().contains("抖音查博主主页"))
        assertEquals(
            "generated",
            SkillParser.parseIndentedBlock(parsed.frontmatter["metadata"].orEmpty())["source"],
        )
        assertTrue(parsed.body.contains("## 步骤"))
    }

    @Test
    fun asciiTitleSlugifies() {
        assertEquals("douyin-profile", SkillGenerator.slugify("Douyin Profile!"))
        val generated = SkillGenerator.generate(
            GeneratedSkillRequest(title = "Check Orders", steps = listOf("打开订单")),
        )
        assertEquals("check-orders", generated.id)
    }

    @Test
    fun generateRejectsBlankTitleOrSteps() {
        assertThrows(IllegalArgumentException::class.java) {
            SkillGenerator.generate(GeneratedSkillRequest(title = " ", steps = listOf("一步")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SkillGenerator.generate(GeneratedSkillRequest(title = "标题", steps = emptyList()))
        }
    }
}
