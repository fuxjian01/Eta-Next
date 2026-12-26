package io.github.mangi.eta.ui.screens.mcp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.insight.McpHealth
import io.github.mangi.eta.agent.insight.McpHealthReport
import io.github.mangi.eta.agent.insight.McpHealthResult
import io.github.mangi.eta.agent.insight.McpHealthState
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.StatusWarning
import io.github.mangi.eta.ui.components.maple.SettingsGroupCard
import kotlinx.coroutines.launch
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.screens.settings.McpHealthSettingsRows
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * MCP 健康诊断区块：一键对每个已启用服务器真实做工具发现，
 * 逐个报告通断、工具数、协议、耗时与最近错误。
 * 健康诊断开关（InsightSettings.mcpHealthEnabled，存储不变）合并在本区顶部，
 * 设置主页不再下拉；关掉时只隐藏诊断行、开关行常驻，否则关了就没处再开。
 */
@Composable
internal fun McpHealthSection(modifier: Modifier = Modifier) {
    val settings by remember { SettingsDataStore.insightSettingsFlow() }
        .collectAsStateWithLifecycle(initialValue = null)
    val healthEnabled = settings?.mcpHealthEnabled == true

    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<McpHealthReport?>(null) }

    Column(modifier = modifier.fillMaxWidth()) {
        SmallTitle("健康诊断")
        SettingsGroupCard {
            McpHealthSettingsRows()
            if (healthEnabled) BasicComponent(
                title = "一键诊断全部 MCP 服务",
                summary = when {
                    running -> "正在逐个连接并发现工具…"
                    report != null -> report!!.summary
                    else -> "真实连接每个已启用服务，报告通断、工具数与最近错误"
                },
                endActions = {
                    TextButton(
                        text = if (running) "诊断中" else "诊断",
                        onClick = {
                            if (running) return@TextButton
                            running = true
                            scope.launch {
                                report = runCatching { McpHealth.diagnoseAll() }.getOrNull()
                                running = false
                            }
                        },
                    )
                },
                onClick = {
                    if (!running) {
                        running = true
                        scope.launch {
                            report = runCatching { McpHealth.diagnoseAll() }.getOrNull()
                            running = false
                        }
                    }
                },
            )
            if (healthEnabled) report?.results?.forEach { result ->
                McpHealthRow(result)
            }
        }
    }
}

@Composable
private fun McpHealthRow(result: McpHealthResult) {
    val (stateText, stateColor) = when (result.state) {
        McpHealthState.OK -> "正常" to StatusSuccess
        McpHealthState.BUILTIN -> "内置" to StatusSuccess
        McpHealthState.FAILED -> "异常" to StatusError
        McpHealthState.DISABLED -> "已禁用" to StatusWarning
    }
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = result.serverName,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stateText,
                style = MiuixTheme.textStyles.footnote1,
                color = stateColor,
            )
        }
        Text(
            text = buildString {
                append(if (result.transport == "stdio") "本地进程" else "远程 HTTP")
                append(" · 工具 ${result.toolCount} 个（已启用 ${result.enabledToolCount}）")
                result.protocolVersion?.let { append(" · 协议 $it") }
                result.latencyMs?.let { append(" · ${it}ms") }
            },
            style = MiuixTheme.textStyles.footnote1,
            color = muted,
        )
        result.error?.let { error ->
            Text(
                text = error,
                style = MiuixTheme.textStyles.footnote1,
                color = if (result.state == McpHealthState.FAILED) StatusError else muted,
            )
        }
        if (result.stderrTail.isNotEmpty()) {
            Text(
                text = result.stderrTail.takeLast(3).joinToString("\n"),
                style = MiuixTheme.textStyles.footnote1,
                color = muted,
                maxLines = 3,
            )
        }
    }
}
