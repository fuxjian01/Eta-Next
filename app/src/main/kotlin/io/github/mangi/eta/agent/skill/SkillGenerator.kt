package io.github.mangi.eta.agent.skill

import java.security.MessageDigest
import java.util.Locale

/**
 * 技能自动生成（纯 JVM 逻辑，可单测）：把一次示范/重复任务提炼成标准 SKILL.md。
 *
 * 借鉴 Mika「示范一次生成技能」思路独立实现：步骤 + 节点路径 + 截图引用写进
 * 技能目录 skills/<id>/SKILL.md，之后由既有技能索引发现（列表可见、可开关、
 * 可删除、可编辑文件回放），不另建一套技能系统。
 */
internal data class GeneratedSkillRequest(
    val title: String,
    val description: String = "",
    val trigger: String = "",
    /** 有序步骤：每步一句话，含工具/节点文本/参数占位。 */
    val steps: List<String>,
    /** 节点路径（如 抖音 > 搜索 > 输入:{query} > 用户），可空。 */
    val nodePath: List<String> = emptyList(),
    /** 截图引用（相对技能目录或手机本地路径），只引用不复制二进制。 */
    val screenshotRefs: List<String> = emptyList(),
    val appPackage: String = "",
    val deeplinkTemplate: String = "",
    val verifyTexts: List<String> = emptyList(),
    val notes: String = "",
)

internal data class GeneratedSkill(
    val id: String,
    val markdown: String,
)

internal object SkillGenerator {
    const val MAX_STEPS = 50
    const val GENERATED_SOURCE = "generated"

    /**
     * 生成技能 id + SKILL.md。id 由标题 slug 化：纯中文标题无 ASCII 时用
     * `generated-<sha1 前 8 位>` 保证稳定可复现（同标题重复生成指向同一技能，
     * 配合 replaceExisting 即可编辑更新而不是堆副本）。
     */
    fun generate(request: GeneratedSkillRequest): GeneratedSkill {
        val title = request.title.trim()
        require(title.isNotBlank()) { "技能标题不能为空" }
        val steps = request.steps.map { it.trim() }.filter { it.isNotBlank() }
        require(steps.isNotEmpty()) { "至少需要一个步骤" }
        require(steps.size <= MAX_STEPS) { "步骤过多（上限 $MAX_STEPS）" }
        val id = slugify(title)
        val description = request.description.trim().ifBlank {
            buildString {
                append("自动生成的技能：$title。")
                if (request.trigger.isNotBlank()) append("触发：${request.trigger.trim()}。")
                append("用户提出同类任务时先读本技能并按步骤回放。")
            }
        }
        val markdown = buildString {
            appendLine("---")
            appendLine("name: $id")
            appendLine("description: ${singleLine(description)}")
            appendLine("metadata:")
            appendLine("  source: $GENERATED_SOURCE")
            appendLine("  title: ${singleLine(title)}")
            if (request.appPackage.isNotBlank()) {
                appendLine("  app_package: ${singleLine(request.appPackage)}")
            }
            appendLine("---")
            appendLine()
            appendLine("# $title")
            appendLine()
            appendLine("由 Next 从一次示范/重复任务自动生成，可直接编辑本文件调整步骤；删除在技能列表或用 skills_delete。")
            if (request.trigger.isNotBlank()) {
                appendLine()
                appendLine("## 触发条件")
                appendLine()
                appendLine(request.trigger.trim())
            }
            if (request.deeplinkTemplate.isNotBlank() || request.nodePath.isNotEmpty()) {
                appendLine()
                appendLine("## 直达方式（深链优先，路径复跑兜底，虚拟屏内执行不切主屏）")
                appendLine()
                if (request.appPackage.isNotBlank()) {
                    appendLine("- 应用包名：`${request.appPackage.trim()}`")
                }
                if (request.deeplinkTemplate.isNotBlank()) {
                    appendLine("- 深链模板：`${request.deeplinkTemplate.trim()}`（占位符用实际参数填充后 open_uri 并传 package_name）")
                }
                if (request.nodePath.isNotEmpty()) {
                    appendLine("- 节点路径：${request.nodePath.joinToString(" > ") { it.trim() }}（launch_app 虚拟屏打开后按节点文本 tap_element 复跑；`输入:<文本>` 用 type_text 并 submit）")
                }
            }
            appendLine()
            appendLine("## 步骤")
            appendLine()
            steps.forEachIndexed { index, step ->
                appendLine("${index + 1}. $step")
            }
            if (request.verifyTexts.isNotEmpty()) {
                appendLine()
                appendLine("## 完成判定")
                appendLine()
                appendLine("界面出现以下文本之一即视为到达目标：${request.verifyTexts.joinToString("、") { it.trim() }}。未出现时先 observe_screen 重新观察，不要原样重放点击。")
            }
            val screenshots = request.screenshotRefs.map { it.trim() }.filter { it.isNotBlank() }
            if (screenshots.isNotEmpty()) {
                appendLine()
                appendLine("## 截图引用")
                appendLine()
                screenshots.forEach { ref ->
                    appendLine("- ![示范截图]($ref)")
                }
                appendLine()
                appendLine("截图仅作位置参照，回放以节点文本为准，坐标可能随版本变化。")
            }
            if (request.notes.isNotBlank()) {
                appendLine()
                appendLine("## 备注")
                appendLine()
                appendLine(request.notes.trim())
            }
        }
        return GeneratedSkill(id = id, markdown = markdown)
    }

    fun slugify(title: String): String {
        val ascii = title.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(48)
            .trim('-')
        if (ascii.isNotBlank()) return ascii
        val digest = MessageDigest.getInstance("SHA-1")
            .digest(title.trim().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(8)
        return "generated-$digest"
    }

    /** frontmatter 单行值：压掉换行与冒号后的歧义，保持 SkillParser 可解析。 */
    private fun singleLine(raw: String): String =
        raw.replace(Regex("\\s+"), " ").trim().take(300)
}
