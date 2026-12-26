package io.github.mangi.eta.agent.review

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回答审查契约：只做一半报完成要标出缺项；纯聊天不误报；如实说明失败不重复标。
 */
class AnswerReviewTest {

    private fun kinds(report: AnswerReviewReport): Set<AnswerReviewIssueKind> =
        report.issues.map { it.kind }.toSet()

    @Test
    fun pureChatIsNotReviewed() {
        val report = AnswerReviewer.review(
            prompt = "你觉得今天天气怎么样，适合出门吗？",
            answer = "挺适合的，记得带伞。",
        )
        assertFalse(report.reviewed)
        assertTrue(report.issues.isEmpty())
        assertEquals("", report.toMarkdownFooter())
    }

    @Test
    fun claimDoneWithoutAnyToolIsFlagged() {
        val report = AnswerReviewer.review(
            prompt = "帮我把报告导出成文件",
            answer = "已完成，文件已生成。",
        )
        assertTrue(report.reviewed)
        assertTrue(AnswerReviewIssueKind.CLAIM_WITHOUT_EVIDENCE in kinds(report))
        assertTrue(report.toMarkdownFooter().contains("回答审查"))
    }

    @Test
    fun halfDoneEnumeratedRequirementsAreFlagged() {
        val report = AnswerReviewer.review(
            prompt = "帮我做两件事：\n1. 导出销售报告文件\n2. 删除旧的备份文件",
            answer = "已完成，销售报告已导出。",
            tools = listOf(
                AnswerReviewToolEvidence(
                    name = "create_deliverable",
                    ok = true,
                    path = "/storage/emulated/0/Download/Next/销售报告.md",
                ),
            ),
        )
        assertTrue(report.reviewed)
        assertTrue(
            report.issues.toString(),
            AnswerReviewIssueKind.REQUIREMENT_NOT_COVERED in kinds(report),
        )
        assertTrue(report.issues.any { it.message.contains("备份") })
    }

    @Test
    fun unresolvedToolFailureHiddenByAnswerIsFlagged() {
        val report = AnswerReviewer.review(
            prompt = "帮我安装这个应用",
            answer = "已安装完成，可以打开了。",
            tools = listOf(
                AnswerReviewToolEvidence(name = "install_app", ok = false, code = "INSTALL_FAILED"),
            ),
        )
        assertTrue(AnswerReviewIssueKind.TOOL_FAILURE_UNRESOLVED in kinds(report))
    }

    @Test
    fun honestFailureReportIsNotFlagged() {
        val report = AnswerReviewer.review(
            prompt = "帮我安装这个应用",
            answer = "安装失败了，报错 INSTALL_FAILED，还没完成，需要你确认安装来源。",
            tools = listOf(
                AnswerReviewToolEvidence(name = "install_app", ok = false, code = "INSTALL_FAILED"),
            ),
        )
        assertTrue(report.reviewed)
        assertTrue(report.issues.toString(), report.issues.isEmpty())
        assertTrue(report.passed)
    }

    @Test
    fun failureThenSuccessSameToolIsResolved() {
        val report = AnswerReviewer.review(
            prompt = "帮我修改配置文件",
            answer = "已修改完成。",
            tools = listOf(
                AnswerReviewToolEvidence(name = "edit_file", ok = false, code = "MATCH_NOT_FOUND"),
                AnswerReviewToolEvidence(name = "edit_file", ok = true, path = "/data/x/config.txt"),
            ),
        )
        assertTrue(report.issues.toString(), report.issues.isEmpty())
    }

    @Test
    fun claimedPathThatDoesNotExistIsFlagged() {
        val report = AnswerReviewer.review(
            prompt = "帮我生成报告文件",
            answer = "已完成，文件在 /storage/emulated/0/Download/Next/报告.md",
            tools = listOf(AnswerReviewToolEvidence(name = "terminal", ok = true)),
            fileExists = { false },
        )
        assertTrue(AnswerReviewIssueKind.CLAIMED_PATH_NOT_FOUND in kinds(report))
    }

    @Test
    fun deliverableWithEvidencePasses() {
        val path = "/storage/emulated/0/Download/Next/报告.md"
        val report = AnswerReviewer.review(
            prompt = "帮我生成报告文件",
            answer = "已完成，文件在 $path",
            tools = listOf(
                AnswerReviewToolEvidence(name = "create_deliverable", ok = true, path = path),
            ),
            fileExists = { true },
        )
        assertTrue(report.passed)
        assertEquals("", report.toMarkdownFooter())
    }

    @Test
    fun reportStoreRoundTripsAndPrunes() {
        val root = Files.createTempDirectory("answer-review-test").toFile()
        try {
            val report = AnswerReviewer.review(
                prompt = "帮我导出文件",
                answer = "已完成。",
                runId = "run-1",
                conversationId = "conv-1",
                checkedAt = 1_000L,
            )
            assertTrue(AnswerReviewStore.save(root, report))
            val loaded = AnswerReviewStore.load(root, "run-1")
            assertNotNull(loaded)
            assertEquals(report.issues, loaded!!.issues)
            assertEquals(
                "run-1",
                AnswerReviewStore.loadLatestForConversation(root, "conv-1")?.runId,
            )
            // 纯聊天报告不落盘。
            assertFalse(
                AnswerReviewStore.save(
                    root,
                    AnswerReviewReport(runId = "run-chat", reviewed = false),
                ),
            )
            assertEquals(1, AnswerReviewStore.clear(root))
            assertTrue(AnswerReviewStore.list(root).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun settingsNormalizationRanges() {
        // 上限归一化在 FileCheckpointSettings，审查侧只验报告编解码不丢字段。
        val report = AnswerReviewReport(
            runId = "r",
            reviewed = true,
            issues = listOf(
                AnswerReviewIssue(AnswerReviewIssueKind.DELIVERABLE_MISSING, "缺文件"),
            ),
            toolCount = 2,
            checkedAt = 42L,
        )
        assertEquals(report, AnswerReviewReport.decode(report.encode()))
        assertEquals(null, AnswerReviewReport.decode("not json"))
    }

    @Test
    fun cleanedUpTestFilesAreNotFlaggedAsMissing() {
        val path = "/storage/emulated/0/Download/Next/next_selftest_20261218.txt"
        // 工具记录有成功删除证据：不误报。
        val withEvidence = AnswerReviewer.review(
            prompt = "全面自检并清理测试文件",
            answer = "已完成。已删除测试文件 $path（CLEAN_OK）。",
            tools = listOf(
                AnswerReviewToolEvidence(
                    name = "terminal", ok = true, deletedPaths = listOf(path),
                ),
            ),
            fileExists = { false },
        )
        assertFalse(
            AnswerReviewIssueKind.CLAIMED_PATH_NOT_FOUND in kinds(withEvidence),
        )
        // 无删除证据但回答明确写已清理：同样不误报。
        val mentionOnly = AnswerReviewer.review(
            prompt = "全面自检并清理测试文件",
            answer = "已完成，清理状态：已删除 $path。",
            tools = listOf(AnswerReviewToolEvidence(name = "terminal", ok = true)),
            fileExists = { false },
        )
        assertFalse(
            AnswerReviewIssueKind.CLAIMED_PATH_NOT_FOUND in kinds(mentionOnly),
        )
    }

    @Test
    fun quotingOldReviewPathsAndReportingImageFailureIsNotFlagged() {
        // 1.6.2 自检原文形态：引用旧记录路径 + 汇报生图失败，不得误报。
        val report = AnswerReviewer.review(
            prompt = "自检：生图、生视频各生成一次，汇报结果",
            answer = "旧记录（12:27，1.6.1）仍有两条 CLAIMED_PATH_NOT_FOUND：" +
                "/storage/emulated/0/Download/Next/next_selftest_20261218.txt、" +
                "/storage/emulated/0/Download/Next/自检测试-临时.md。" +
                "generate_image 返回 HTTP_404_ModelNotOpen，生图失败，无 saved_path。已完成自检汇报。",
            tools = listOf(
                AnswerReviewToolEvidence(name = "generate_image", ok = false, code = "HTTP_404_ModelNotOpen"),
                AnswerReviewToolEvidence(name = "observe_screen", ok = true),
            ),
            fileExists = { false },
        )
        assertTrue(report.issues.toString(), report.issues.isEmpty())
    }

    @Test
    fun claimedMissingDeliverablePathStillFlagged() {
        val report = AnswerReviewer.review(
            prompt = "帮我导出报告文件",
            answer = "已完成，文件在 /storage/emulated/0/Download/Next/report.md，请查收。",
            tools = listOf(AnswerReviewToolEvidence(name = "observe_screen", ok = true)),
            fileExists = { false },
        )
        assertTrue(
            report.issues.toString(),
            AnswerReviewIssueKind.CLAIMED_PATH_NOT_FOUND in kinds(report),
        )
    }
}
