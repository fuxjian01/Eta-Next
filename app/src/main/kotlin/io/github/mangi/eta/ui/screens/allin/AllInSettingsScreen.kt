package io.github.mangi.eta.ui.screens.allin

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.allin.EmbeddedGateway
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.CouiRowDivider
import io.github.mangi.eta.ui.components.coui.CouiRowValue
import io.github.mangi.eta.ui.components.coui.SmallTitle
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import io.github.mangi.eta.ui.screens.settings.SettingsDimens

/**
 * All-in 网关设置页（1.5.2 内嵌）。
 * 网关默认打开、随 Next 自启；面板内含一键查积分（额度总览）、
 * 一键做任务领积分（每日签到/WorkBuddy 成长任务）、添加各供应商账号。
 */
@Composable
internal fun AllInSettingsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(EmbeddedGateway.isEnabled(context)) }
    var running by remember { mutableStateOf(EmbeddedGateway.isRunning()) }
    var notification by remember { mutableStateOf(EmbeddedGateway.isNotificationEnabled(context)) }
    var port by remember { mutableStateOf(EmbeddedGateway.port(context)) }
    var showPortDialog by remember { mutableStateOf(false) }
    var portInput by remember { mutableStateOf("") }
    var portError by remember { mutableStateOf<String?>(null) }

    // 1.5.3：运行状态随开关联动——开关变化后网关异步启停，轮询刷新到真实状态，
    // 不用再点状态行才更新；关开关立即显示未运行。
    // 1.5.6：持续联动（此前只轮询 10 秒，网关晚启动/被恢复后状态一直停在未运行）。
    LaunchedEffect(enabled, notification) {
        if (!enabled) {
            running = false
        } else {
            while (true) {
                running = EmbeddedGateway.isRunning()
                kotlinx.coroutines.delay(if (running) 2000 else 500)
            }
        }
    }

    ScaffoldPage(
        title = "All-in 网关",
        onBack = onBack,
    ) {
        item(key = "allin_main") {
            SmallTitle("本地 AI 网关")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                SwitchPreference(
                    title = "All-in 网关",
                    summary = "随 Next 自启",
                    startAction = { CouiIconTile(Icons.Rounded.Hub) },
                    checked = enabled,
                    onCheckedChange = { value ->
                        enabled = value
                        EmbeddedGateway.setEnabled(context, value)
                        running = EmbeddedGateway.isRunning()
                    },
                )
                CouiRowDivider()
                SwitchPreference(
                    title = "运行通知",
                    summary = "隐藏常驻通知",
                    checked = notification,
                    onCheckedChange = { value ->
                        notification = value
                        EmbeddedGateway.setNotificationEnabled(context, value)
                        running = EmbeddedGateway.isRunning()
                    },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "运行状态",
                    summary = "接口地址 http://127.0.0.1:$port/v1",
                    endActions = {
                        CouiRowValue(if (running) "运行中" else if (enabled) "启动中" else "未运行")
                    },
                    onClick = { running = EmbeddedGateway.isRunning() },
                )
            }
        }
        item(key = "allin_port") {
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                BasicComponent(
                    title = "监听端口",
                    summary = "点按修改",
                    endActions = { CouiRowValue(":$port") },
                    onClick = {
                        portInput = port.toString()
                        portError = null
                        showPortDialog = true
                    },
                )
            }
        }
        item(key = "allin_panel") {
            SmallTitle("面板")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                // 网关面板只保留一个入口（1.7.4 用户定版）：功能最全的面板含
                // 添加账号/查积分/一键签到（含 WorkBuddy 国际版/小浣熊），删重复行。
                BasicComponent(
                    title = "打开 All-in 面板",
                    summary = "积分、签到与供应商",
                    onClick = { EmbeddedGateway.openPanel(context) },
                )
            }
        }
    }
    GlassDialog(
        show = showPortDialog,
        backdrop = currentGlassOverlayBackdrop(),
        title = "修改监听端口",
        summary = portError ?: "应用后自动重启网关",
        onDismissRequest = { showPortDialog = false },
    ) {
        Column {
            TextField(
                state = rememberDraftTextFieldState(portInput) {
                    portInput = it.filter { c -> c.isDigit() }.take(5)
                    portError = null
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "端口（1024–65535）",
                modifier = Modifier.fillMaxWidth(),
            )
            DialogActions(
                confirmText = "应用并重启",
                onCancel = { showPortDialog = false },
                onConfirm = {
                    val target = portInput.toIntOrNull()
                    if (target == null) {
                        portError = "请输入 1024–65535 之间的整数端口"
                    } else {
                        val err = EmbeddedGateway.setPort(context, target)
                        if (err == null) {
                            port = target
                            showPortDialog = false
                        } else {
                            portError = err
                        }
                    }
                },
            )
        }
    }
}
