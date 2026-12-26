package io.github.mangi.eta.ui.screens.patrol

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import io.github.mangi.eta.agent.patrol.PatrolLogStore
import io.github.mangi.eta.agent.patrol.PatrolRunner
import io.github.mangi.eta.agent.patrol.PatrolScheduler
import io.github.mangi.eta.data.balance.formatCny
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.PatrolSettings
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.CouiRowDivider
import io.github.mangi.eta.ui.components.coui.CouiRowValue
import io.github.mangi.eta.ui.components.coui.GlassDropdownPreference
import io.github.mangi.eta.ui.components.coui.SmallTitle
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.screens.settings.SettingsDimens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 主动巡检详情页（1.5.0 功能块3，COUI 风格）。
 *
 * 默认关闭，用户手动开启后才按间隔巡检余额/定时任务/异常，
 * 有事发一条汇总通知，无事静默。开关/间隔变更即落盘并重排闹钟
 * （PatrolScheduler.sync），运行时真读同一份 PatrolSettings。
 *
 * 入口接线（协调者）：AppRoute 加 PatrolSettings、AgentAppRoot 加 entry、
 * 设置主页母分组加一行跳转到本页。
 */
@Composable
internal fun PatrolSettingsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by SettingsDataStore.patrolSettingsFlow()
        .collectAsStateWithLifecycle(initialValue = PatrolSettings())
    var running by remember { mutableStateOf(false) }
    var manualResult by remember { mutableStateOf<String?>(null) }

    fun update(transform: (PatrolSettings) -> PatrolSettings) {
        scope.launch {
            SettingsDataStore.updatePatrolSettings(transform)
            PatrolScheduler.sync(context)
        }
    }

    val intervalLabels = PatrolSettings.INTERVAL_OPTIONS_HOURS.map { hours ->
        if (hours == 24) "每天一次" else "每 $hours 小时"
    }
    val intervalIndex = PatrolSettings.INTERVAL_OPTIONS_HOURS
        .indexOf(settings.intervalHours).takeIf { it >= 0 } ?: 2
    val thresholdLabels = PatrolSettings.THRESHOLD_OPTIONS_CNY.map { formatCny(it) }
    val thresholdIndex = PatrolSettings.THRESHOLD_OPTIONS_CNY
        .indexOfFirst { it == settings.lowBalanceThresholdCny }.takeIf { it >= 0 } ?: 1

    ScaffoldPage(
        title = "主动巡检",
        onBack = onBack,
    ) {
        item(key = "patrol_main") {
            SmallTitle("巡检")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                SwitchPreference(
                    title = "主动巡检",
                    summary = "定时检查余额、任务和异常，有事才提醒，没事不打扰",
                    startAction = { CouiIconTile(Icons.Rounded.Notifications) },
                    checked = settings.enabled,
                    onCheckedChange = { enabled -> update { it.copy(enabled = enabled) } },
                )
                CouiRowDivider()
                GlassDropdownPreference(
                    title = "巡检间隔",
                    items = intervalLabels,
                    selectedIndex = intervalIndex,
                    backdrop = currentGlassOverlayBackdrop(),
                    enabled = settings.enabled,
                    onSelectedIndexChange = { index ->
                        val hours = PatrolSettings.INTERVAL_OPTIONS_HOURS
                            .getOrNull(index) ?: return@GlassDropdownPreference
                        update { it.copy(intervalHours = hours) }
                    },
                )
                CouiRowDivider()
                GlassDropdownPreference(
                    title = "低余额提醒线",
                    summary = "供应商余额低于此金额时提醒（人民币）",
                    items = thresholdLabels,
                    selectedIndex = thresholdIndex,
                    backdrop = currentGlassOverlayBackdrop(),
                    enabled = settings.enabled,
                    onSelectedIndexChange = { index ->
                        val threshold = PatrolSettings.THRESHOLD_OPTIONS_CNY
                            .getOrNull(index) ?: return@GlassDropdownPreference
                        update { it.copy(lowBalanceThresholdCny = threshold) }
                    },
                )
            }
        }
        item(key = "patrol_run") {
            SmallTitle("手动巡检")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                BasicComponent(
                    title = "立即巡检一次",
                    summary = if (settings.enabled) {
                        "马上检查一遍，结果显示在下方"
                    } else {
                        "巡检未开启也可手动检查一次，不发通知"
                    },
                    endActions = {
                        if (running) CouiRowValue("巡检中…")
                    },
                    enabled = !running,
                    onClick = {
                        running = true
                        manualResult = null
                        scope.launch {
                            val report = PatrolRunner.runPatrol(context, manual = true)
                            manualResult = report?.summaryText()
                                ?: "巡检没能完成，稍后再试"
                            running = false
                        }
                    },
                )
                manualResult?.let { result ->
                    CouiRowDivider()
                    // 1.5.7：巡检结果按 Markdown 格式显示，不再纯文本堆字。
                    StaticMarkdown(
                        content = result,
                        tone = MarkdownTone.Answer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
        item(key = "patrol_log") {
            SmallTitle("巡检日志")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                BasicComponent(
                    title = "一键复制巡检日志",
                    summary = "复制全部巡检记录，可直接粘贴发给 Muse 排查",
                    onClick = {
                        val text = PatrolLogStore.read(context)
                        if (text.isBlank()) {
                            Toast.makeText(context, "暂无巡检日志，先巡检一次", Toast.LENGTH_SHORT).show()
                        } else {
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Next 巡检日志", text))
                            Toast.makeText(context, "巡检日志已复制", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "分享巡检日志",
                    summary = "通过系统分享发送巡检记录",
                    onClick = {
                        val text = PatrolLogStore.read(context)
                        if (text.isBlank()) {
                            Toast.makeText(context, "暂无巡检日志，先巡检一次", Toast.LENGTH_SHORT).show()
                        } else {
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Next 主动巡检日志")
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            context.startActivity(Intent.createChooser(intent, "分享巡检日志"))
                        }
                    },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "下载巡检日志（md）",
                    summary = "保存为 Markdown 文件到 Download/Next",
                    onClick = {
                        scope.launch {
                            val path = kotlinx.coroutines.withContext(
                                kotlinx.coroutines.Dispatchers.IO,
                            ) { PatrolLogStore.exportMarkdown(context) }
                            Toast.makeText(
                                context,
                                if (path != null) "已保存到 $path" else "暂无巡检日志，先巡检一次",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                )
            }
        }
        item(key = "patrol_last") {
            SmallTitle("最近巡检")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                if (settings.lastPatrolAtMs <= 0L) {
                    BasicComponent(
                        title = "尚未巡检",
                        summary = if (settings.enabled) {
                            "已开启，将按间隔自动巡检"
                        } else {
                            "开启后按间隔自动巡检，或先手动巡检一次"
                        },
                    )
                } else {
                    BasicComponent(
                        title = formatPatrolTime(settings.lastPatrolAtMs),
                        summary = if (settings.lastIssueCount > 0) {
                            "发现 ${settings.lastIssueCount} 项需要留意"
                        } else {
                            "一切正常"
                        },
                    )
                    if (settings.lastSummary.isNotBlank() && settings.lastIssueCount > 0) {
                        CouiRowDivider()
                        StaticMarkdown(
                            content = settings.lastSummary,
                            tone = MarkdownTone.Answer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun formatPatrolTime(epochMs: Long): String =
    SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(epochMs))
