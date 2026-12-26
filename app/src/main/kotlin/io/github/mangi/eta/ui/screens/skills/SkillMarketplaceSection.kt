package io.github.mangi.eta.ui.screens.skills

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.skill.SkillHealthReport
import io.github.mangi.eta.ui.components.coui.CouiSearchCapsule
import io.github.mangi.eta.agent.skill.SkillHealthStatus
import io.github.mangi.eta.agent.skill.SkillMarketEntry
import io.github.mangi.eta.agent.skill.SkillMarketPreview
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 技能市场 + 体检 UI（Next 1.3.2 P2），状态由协调者持有、IO 在协调者侧执行。
 *
 * 接线方式（协调者）：在技能页（母选项「技能与工具 → 技能」详情内）放置本组件，
 * 用 SkillMarketplaceService.create(context) 在 IO 线程执行 search/preview/install/healthCheck，
 * 结果回填 [SkillMarketplaceUiState]；search 的 OfflineFallback.message 填 offlineMessage；
 * install 必须传用户已确认的 preview（alreadyInstalled 时 replaceExisting=true）。
 */
internal data class SkillMarketplaceUiState(
    val query: String = "",
    val repositoryInput: String = "",
    val entries: List<SkillMarketEntry> = emptyList(),
    val loading: Boolean = false,
    val offlineMessage: String? = null,
    val preview: SkillMarketPreview? = null,
    val previewingPath: String? = null,
    val installing: Boolean = false,
    val healthReports: List<SkillHealthReport> = emptyList(),
    val notice: String? = null,
)

@Composable
internal fun SkillMarketplaceSection(
    state: SkillMarketplaceUiState,
    onQueryChange: (String) -> Unit,
    onRepositoryInputChange: (String) -> Unit,
    onSearch: () -> Unit,
    onPreview: (SkillMarketEntry) -> Unit,
    onInstallEntry: (SkillMarketEntry) -> Unit = {},
    onConfirmInstall: (SkillMarketPreview) -> Unit,
    onDismissPreview: () -> Unit,
    onHealthCheck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val queryState = rememberDraftTextFieldState(state.query, onQueryChange)
    val repositoryState = rememberDraftTextFieldState(state.repositoryInput, onRepositoryInputChange)
    val busy = state.loading || state.installing
    Column(modifier = modifier) {
        SmallTitle("技能市场")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                CouiSearchCapsule(
                    query = state.query,
                    onQueryChange = onQueryChange,
                    hint = "搜索技能（名称/路径）",
                    onSearch = onSearch,
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextField(
                    state = repositoryState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "GitHub 仓库（留空搜精选）",
                    enabled = !state.installing,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                // 搜索中可再点：新搜索自动取消旧搜索，不必等它转完。
                TextButton(
                    text = if (state.loading) "搜索中…点按重新搜索" else "在线搜索",
                    enabled = !state.installing,
                    onClick = onSearch,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.loading && state.notice == null && state.offlineMessage == null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "正在搜索，先到的结果会先显示…",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                state.offlineMessage?.let { message ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                state.notice?.let { notice ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = notice,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                state.entries.forEach { entry ->
                    Spacer(modifier = Modifier.height(12.dp))
                    // 每条技能独立卡片：名称+状态 / 来源 / 路径层级分明，
                    // 长名称与长路径单行截断，按键等宽等高对齐。
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .padding(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = entry.name,
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (entry.installed) {
                                            MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
                                        } else {
                                            MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                                        },
                                    )
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    text = if (entry.installed) "已安装" else "未安装",
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                    color = if (entry.installed) {
                                        MiuixTheme.colorScheme.primary
                                    } else {
                                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                        Text(
                            text = entry.sourceLabel,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Text(
                            text = entry.path,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // 1.5.2：自绘按键，文字单行完整显示不裁切（Miuix TextButton 内边距致预览/重装被裁）
                            SkillMarketButton(
                                text = if (state.previewingPath == entry.path) "预览中…" else "预览",
                                enabled = !state.installing && state.previewingPath != entry.path,
                                primary = false,
                                onClick = { onPreview(entry) },
                                modifier = Modifier.weight(1f),
                            )
                            SkillMarketButton(
                                text = if (entry.installed) "重装" else "一键安装",
                                enabled = !state.installing,
                                primary = true,
                                onClick = { onInstallEntry(entry) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // 预览就地弹出对话框：不用下翻到列表下方找预览卡。
        // 英文说明显示模型翻译中文（标注）；来源/路径蓝色下划线，点击跳浏览器。
        state.preview?.let { preview ->
            val context = LocalContext.current
            val repoUrl = "https://github.com/${preview.entry.repository}"
            val pathUrl = "$repoUrl/tree/${preview.entry.commitSha}/${preview.entry.path}"
            fun openBrowser(url: String) {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
            GlassDialog(
                show = true,
                backdrop = null,
                title = "安装前预览",
                summary = "${preview.entry.name}（${preview.skillId}）",
                onDismissRequest = onDismissPreview,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    when {
                        preview.descriptionZh.isNotBlank() -> {
                            Text(
                                text = "中文说明（模型翻译）：${preview.descriptionZh}",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            if (preview.description.isNotBlank()) {
                                Text(
                                    text = "英文原文：${preview.description}",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                        preview.description.isNotBlank() -> Text(
                            text = preview.description,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "来源：",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = preview.sourceLabel,
                            style = MiuixTheme.textStyles.footnote1.copy(
                                textDecoration = TextDecoration.Underline,
                            ),
                            color = Color(0xFF2E7CF6),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { openBrowser(repoUrl) },
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        Text(
                            text = "路径：",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = preview.entry.path,
                            style = MiuixTheme.textStyles.footnote1.copy(
                                textDecoration = TextDecoration.Underline,
                            ),
                            color = Color(0xFF2E7CF6),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { openBrowser(pathUrl) },
                        )
                    }
                    Text(
                        text = "权限与内容：${preview.permissionSummary}",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (preview.declaredTools.isNotBlank()) {
                        Text(
                            text = "声明工具：${preview.declaredTools}",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (preview.compatibility.isNotBlank()) {
                        Text(
                            text = "兼容性声明：${preview.compatibility}",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (preview.alreadyInstalled) {
                        Text(
                            text = "该技能已安装，确认后将替换现有版本。",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        GlassDialogButton(
                            onClick = onDismissPreview,
                            role = GlassDialogButtonRole.Normal,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "取消",
                                style = MiuixTheme.textStyles.button,
                                maxLines = 1,
                                softWrap = false,
                                textAlign = TextAlign.Center,
                            )
                        }
                        GlassDialogButton(
                            onClick = { if (!state.installing) onConfirmInstall(preview) },
                            role = GlassDialogButtonRole.Primary,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = when {
                                    state.installing -> "安装中…"
                                    preview.alreadyInstalled -> "确认替换安装"
                                    else -> "确认安装"
                                },
                                style = MiuixTheme.textStyles.button,
                                maxLines = 1,
                                softWrap = false,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }

        SmallTitle("技能体检")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                TextButton(
                    text = "体检已安装技能",
                    enabled = !busy,
                    onClick = onHealthCheck,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.healthReports.isNotEmpty()) {
                    HealthReportsSummary(reports = state.healthReports)
                }
            }
        }
    }
}


/**
 * 体检结果汇总：几十上百个技能时先给计数（正常/有提醒/异常），
 * 只展开有问题的，正常的折叠成一行可点开；支持按名称搜索筛选。
 */
@Composable
private fun HealthReportsSummary(reports: List<SkillHealthReport>) {
    val okCount = reports.count { it.status == SkillHealthStatus.OK }
    val warningCount = reports.count { it.status == SkillHealthStatus.WARNING }
    val errorCount = reports.count { it.status == SkillHealthStatus.ERROR }
    var query by remember { mutableStateOf("") }
    var showOk by remember { mutableStateOf(false) }
    val normalized = query.trim().lowercase()
    fun matches(report: SkillHealthReport): Boolean =
        normalized.isBlank() ||
            report.name.lowercase().contains(normalized) ||
            report.skillId.lowercase().contains(normalized)
    val problems = reports.filter { it.status != SkillHealthStatus.OK && matches(it) }
    val oks = reports.filter { it.status == SkillHealthStatus.OK && matches(it) }

    Spacer(modifier = Modifier.height(10.dp))
    Text(
        text = "共 ${reports.size} 个 · 正常 $okCount · 有提醒 $warningCount · 异常 $errorCount",
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onSurface,
    )
    Spacer(modifier = Modifier.height(8.dp))
    CouiSearchCapsule(
        query = query,
        onQueryChange = { query = it },
        hint = "搜索体检结果（名称）",
        onSearch = {},
    )
    if (problems.isEmpty() && normalized.isBlank()) {
        Text(
            text = "没有发现问题，全部正常。",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    problems.forEach { report ->
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "${report.name} · ${healthStatusLabel(report.status)}",
            style = MiuixTheme.textStyles.body2,
            color = if (report.status == SkillHealthStatus.ERROR) {
                MiuixTheme.colorScheme.error
            } else {
                MiuixTheme.colorScheme.onSurface
            },
        )
        report.issues.forEach { issue ->
            Text(
                text = "· $issue",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
    if (oks.isNotEmpty()) {
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = if (showOk) "收起正常的 ${oks.size} 个" else "正常的 ${oks.size} 个（点开查看）",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.primary,
            modifier = Modifier
                .clickable { showOk = !showOk }
                .padding(vertical = 4.dp),
        )
        if (showOk) {
            oks.forEach { report ->
                Text(
                    text = "${report.name} · 正常",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
    if (normalized.isNotBlank() && problems.isEmpty() && oks.isEmpty()) {
        Text(
            text = "没有匹配「$query」的体检结果",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

private fun healthStatusLabel(status: SkillHealthStatus): String = when (status) {
    SkillHealthStatus.OK -> "正常"
    SkillHealthStatus.WARNING -> "有提醒"
    SkillHealthStatus.ERROR -> "有问题"
}


@Composable
private fun SkillMarketButton(
    text: String,
    enabled: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    !enabled -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                    primary -> MiuixTheme.colorScheme.primary
                    else -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = when {
                !enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                primary -> MiuixTheme.colorScheme.onPrimary
                else -> MiuixTheme.colorScheme.onSurface
            },
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )
    }
}
