package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.insight.BudgetAlertLevel
import io.github.mangi.eta.agent.insight.ContextCompositionSnapshot
import io.github.mangi.eta.agent.insight.ContextCompositionStore
import io.github.mangi.eta.agent.insight.UsageBudget
import io.github.mangi.eta.agent.insight.UsageStripData
import io.github.mangi.eta.agent.insight.UsageStripLoader
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.InsightSettings
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusWarning
import io.github.mangi.eta.ui.model.AgentContextUsageUi
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 上下文构成面板：按最近一次真实请求组装的计数展示各段占比；
 * 有服务商实际 contextTokens 时按比例校准合计。无快照时如实说明。
 */
@Composable
internal fun ContextCompositionPanel(
    snapshot: ContextCompositionSnapshot?,
    actualContextTokens: Int?,
    contextWindow: Int?,
    compactionCount: Int,
    modifier: Modifier = Modifier,
) {
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val accent = MiuixTheme.colorScheme.primary
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.04f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "上下文构成",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = buildString {
                    val total = actualContextTokens?.takeIf { it > 0 }?.toLong()
                        ?: snapshot?.estimatedTotalTokens
                    if (total != null) append("${UsageBudget.formatTokenCount(total)} token")
                    val window = contextWindow ?: snapshot?.contextWindow
                    if (window != null && window > 0) {
                        append(" / ${UsageBudget.formatTokenCount(window.toLong())}")
                    }
                    if (actualContextTokens == null && snapshot != null) append("（估算）")
                },
                style = MiuixTheme.textStyles.footnote1,
                color = muted,
            )
        }
        if (snapshot == null) {
            Text(
                text = "暂无本轮请求数据，发一轮对话后这里会显示系统提示、记忆、工具与历史各占多少。",
                style = MiuixTheme.textStyles.footnote1,
                color = muted,
            )
            return@Column
        }
        val segments = snapshot.calibratedSegments(actualContextTokens)
        val total = segments.sumOf { it.estimatedTokens }.coerceAtLeast(1L)
        segments.forEach { segment ->
            val ratio = segment.estimatedTokens.toFloat() / total
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = segment.kind.label,
                    style = MiuixTheme.textStyles.footnote1,
                    color = muted,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                ) {
                    if (ratio > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(ratio.coerceIn(0.01f, 1f))
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(accent.copy(alpha = 0.75f)),
                        )
                    }
                }
                Text(
                    text = buildString {
                        append(UsageBudget.formatTokenCount(segment.estimatedTokens))
                        append(" · ${(ratio * 100).toInt()}%")
                        if (segment.imageCount > 0) append(" · 图×${segment.imageCount}")
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    color = muted,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        Text(
            text = buildString {
                append("工具 ${snapshot.toolCount} 个")
                val summaries = maxOf(compactionCount, snapshot.compactionSummaryCount)
                append(" · 已压缩 $summaries 次")
                if (actualContextTokens != null) append(" · 合计已按服务商实际用量校准")
            },
            style = MiuixTheme.textStyles.footnote1,
            color = muted,
        )
    }
}
