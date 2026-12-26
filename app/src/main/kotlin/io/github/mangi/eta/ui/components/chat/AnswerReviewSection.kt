package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.agent.review.AnswerReviewReport
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 回答审查结果区（1.3.2）：放在任务回答下方，只标问题不拦截。
 * 报告无问题/未审查时不渲染（零噪音）。运行时当前以 Markdown 尾注展示同一份报告
 * （见 AnswerReviewReport.toMarkdownFooter）；消息渲染接原生 UI 时直接用本组件，
 * 数据经 AnswerReviewStore 按 runId/会话读取。
 */
@Composable
internal fun AnswerReviewSection(
    report: AnswerReviewReport?,
    modifier: Modifier = Modifier,
) {
    if (report == null || !report.reviewed || report.issues.isEmpty()) return
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = colors.surfaceContainer, cornerRadius = 14.dp)
            .squircleBorder(
                width = 0.5.dp,
                color = colors.outline.copy(alpha = 0.35f),
                cornerRadius = 14.dp,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = colors.primary,
            )
            Text(
                text = "回答审查",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
            )
            Text(
                text = "对照工具记录核查，未拦截发送",
                fontSize = 11.5.sp,
                color = colors.onSurfaceVariantSummary,
            )
        }
        report.issues.forEach { issue ->
            Text(
                text = "· " + issue.message +
                    if (issue.evidence.isNotBlank()) "（${issue.evidence}）" else "",
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
            )
        }
    }
}
