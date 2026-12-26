package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.inspect.AppInspectSettings
import io.github.mangi.eta.agent.inspect.ObfuscationMappingStore
import io.github.mangi.eta.agent.artseek.ArtseekRuntime
import io.github.mangi.eta.agent.artseek.ArtseekStatus
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.CouiRowDivider
import io.github.mangi.eta.ui.components.coui.CouiRowValue
import io.github.mangi.eta.ui.components.coui.SmallTitle
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 应用运行时透视详情页（1.5.0，COUI 风格）。
 *
 * 母开关默认关；子设置收在本页母选项内：透视尺度（默认档/高级档）、
 * FLAG_SECURE 放行、敏感字段过滤、自定义禁止/豁免包名。
 * 开关贴右带震动（SwitchPreference 统一形态），写入与运行时读取同一份
 * [AppInspectSettings]，改完即时生效。
 *
 * 入口接线（协调者）：AppRoute 加 AppInspectSettings、AgentAppRoot 加 entry、
 * 设置主页母分组加一行「应用运行时透视」跳转到本页（右侧值显示
 * 关/默认档/高级档，读 AppInspectSettings.read()）。
 */
@Composable
internal fun AppInspectSettingsScreen(
    onBack: () -> Unit,
) {
    var state by remember { mutableStateOf(AppInspectSettings.read()) }
    val context = LocalContext.current
    val artseekStatus by ArtseekRuntime.status.collectAsStateWithLifecycle()
    LaunchedEffect(state.enabled) {
        if (state.enabled) ArtseekRuntime.probe(context)
    }
    var showRiskDialog by remember { mutableStateOf(false) }
    var savedNotice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val mappingStore = remember(context) { ObfuscationMappingStore(context) }
    var mappingInfo by remember { mutableStateOf<ObfuscationMappingStore.Info?>(null) }
    var mappingBusy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        mappingInfo = withContext(Dispatchers.IO) { mappingStore.info() }
    }
    val mappingPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        mappingBusy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "mapping.txt"
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("无法打开所选文件")
                    input.use { mappingStore.importMapping(it, name) }
                }
            }
            mappingBusy = false
            mappingInfo = withContext(Dispatchers.IO) { mappingStore.info() }
            savedNotice = result.fold(
                onSuccess = { "映射表已导入：${it.entryCount} 条类名映射" },
                onFailure = { "映射表导入失败：${it.message ?: "未知错误"}" },
            )
        }
    }

    fun setBoolean(key: String, value: Boolean) {
        if (AppInspectSettings.writeBoolean(key, value)) {
            state = AppInspectSettings.read()
        }
    }

    ScaffoldPage(
        title = "应用运行时透视",
        onBack = onBack,
    ) {
        item(key = "app_inspect_general") {
            SmallTitle("功能与运行环境")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                SwitchPreference(
                    title = "启用应用运行时透视",
                    summary = "Root 只读，零注入",
                    startAction = { CouiIconTile(Icons.Rounded.AdminPanelSettings) },
                    checked = state.enabled,
                    onCheckedChange = { enabled ->
                        setBoolean(Prefs.Keys.AGENT_APP_INSPECT_ENABLED, enabled)
                    },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "Root 状态",
                    summary = if (RootAccess.isGranted) {
                        "Root 授权就绪，透视可执行"
                    } else {
                        "未检测到 Root 授权，透视工具不会公开"
                    },
                    startAction = { CouiIconTile(Icons.Rounded.CheckCircle) },
                    endActions = {
                        CouiRowValue(if (RootAccess.isGranted) "就绪" else "未授权")
                    },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "Artseek 校准",
                    summary = when (val st = artseekStatus) {
                        ArtseekStatus.Idle -> "等待检查，点按重新检查"
                        ArtseekStatus.Checking -> "正在检查程序并校准当前设备…"
                        is ArtseekStatus.Ready -> "已连接 · ${st.version} · 设备校准通过"
                        is ArtseekStatus.Failed -> "校准未通过：${st.message}"
                    },
                    startAction = { CouiIconTile(Icons.Rounded.CheckCircle) },
                    endActions = {
                        CouiRowValue(when (artseekStatus) {
                            is ArtseekStatus.Ready -> "通过"
                            is ArtseekStatus.Failed -> "未通过"
                            ArtseekStatus.Checking -> "检查中"
                            ArtseekStatus.Idle -> "待检查"
                        })
                    },
                    onClick = { ArtseekRuntime.probe(context) },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "原生透视引擎",
summary = "artseek 运行时透视：原生 View 树与活跃对象图（Root 只读）",
                    startAction = { CouiIconTile(Icons.Rounded.Visibility) },
                    endActions = {
                        CouiRowValue(
                            if (RootAccess.isGranted) "随透视运行" else "需 Root",
                        )
                    },
                )
            }
        }
        item(key = "app_inspect_tier") {
            SmallTitle("透视尺度")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                BasicComponent(
                    title = "默认档（标准透视）",
summary = "View 树与列表提取，敏感内容自动过滤",
                    startAction = { CouiIconTile(Icons.Rounded.Visibility) },
                    endActions = {
                        if (!state.advanced) Text(
                            text = "当前",
                            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFF0A84FF),
                            modifier = Modifier
                                .background(Color(0xFF0A84FF).copy(alpha = 0.14f), RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    },
                    enabled = state.enabled,
                    onClick = {
                        setBoolean(Prefs.Keys.AGENT_APP_INSPECT_ADVANCED, false)
                    },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "高级档（深度运行时透视）",
summary = "堆实例检索与对象下钻",
                    startAction = { CouiIconTile(Icons.Rounded.Lock) },
                    endActions = {
                        if (state.advanced) Text(
                            text = "当前",
                            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFF0A84FF),
                            modifier = Modifier
                                .background(Color(0xFF0A84FF).copy(alpha = 0.14f), RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    },
                    enabled = state.enabled,
                    onClick = {
                        if (!state.advanced) showRiskDialog = true
                    },
                )
            }
        }
        item(key = "app_inspect_privacy") {
            SmallTitle("隐私与安全护栏")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                SwitchPreference(
                    title = "过滤敏感鉴权字段",
                    summary = if (state.advanced) {
                        "隐藏 token、cookie 等字段"
                    } else {
                        "默认档强制开启（密码框内容始终脱敏）"
                    },
                    startAction = { CouiIconTile(Icons.Rounded.Lock) },
                    checked = state.effectiveRedact,
                    enabled = state.enabled && state.advanced,
                    onCheckedChange = { redact ->
                        setBoolean(Prefs.Keys.AGENT_APP_INSPECT_REDACT, redact)
                    },
                )
                CouiRowDivider()
                SwitchPreference(
                    title = "允许透视 FLAG_SECURE 窗口",
                    summary = if (state.advanced) {
                        "谨慎开启"
                    } else {
                        "默认档已屏蔽安全隐私窗口"
                    },
                    startAction = { CouiIconTile(Icons.Rounded.Visibility) },
                    checked = state.effectiveAllowSecure,
                    enabled = state.enabled && state.advanced,
                    onCheckedChange = { allow ->
                        setBoolean(Prefs.Keys.AGENT_APP_INSPECT_ALLOW_SECURE, allow)
                    },
                )
                CouiRowDivider()
                PackageListEditor(
                    title = "自定义禁止透视包名（每行一个）",
                    initial = state.blockedPackages,
                    enabled = state.enabled,
                    onSave = { packages ->
                        if (AppInspectSettings.writePackages(
                                Prefs.Keys.AGENT_APP_INSPECT_BLOCKED_PACKAGES,
                                packages,
                            )
                        ) {
                            state = AppInspectSettings.read()
                            savedNotice = "包名规则已保存"
                        }
                    },
                )
                CouiRowDivider()
                PackageListEditor(
                    title = "高级档豁免包名（放行内置黑名单）",
                    initial = state.allowedPackages,
                    enabled = state.enabled && state.advanced,
                    onSave = { packages ->
                        if (AppInspectSettings.writePackages(
                                Prefs.Keys.AGENT_APP_INSPECT_ALLOWED_PACKAGES,
                                packages,
                            )
                        ) {
                            state = AppInspectSettings.read()
                            savedNotice = "包名规则已保存"
                        }
                    },
                )
                savedNotice?.let { notice ->
                    CouiRowDivider()
                    Text(
                        text = notice,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
            Text(
text = "密码框始终脱敏；高级档可能让目标应用短暂停顿。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        item(key = "app_inspect_mapping") {
            SmallTitle("混淆映射表（可选）")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                BasicComponent(
                    title = "导入 mapping.txt",
                    summary = when {
                        mappingBusy -> "正在导入…"
                        (mappingInfo?.entryCount ?: 0) > 0 ->
                            "${mappingInfo?.sourceName} · 透视类名自动还原，find_instances 可传原始名"
                        else -> "导入后透视结果类名自动还原为原始名"
                    },
                    startAction = { CouiIconTile(Icons.Rounded.Lock) },
                    endActions = {
                        CouiRowValue(
                            when {
                                mappingBusy -> "导入中"
                                (mappingInfo?.entryCount ?: 0) > 0 ->
                                    "${mappingInfo?.entryCount} 条"
                                else -> "未导入"
                            },
                        )
                    },
                    enabled = !mappingBusy,
                    onClick = {
                        mappingPicker.launch(arrayOf("text/plain", "text/*", "*/*"))
                    },
                )
                if ((mappingInfo?.entryCount ?: 0) > 0) {
                    CouiRowDivider()
                    BasicComponent(
                        title = "删除映射表",
                        summary = "删除后类名恢复显示混淆名",
                        startAction = { CouiIconTile(Icons.Rounded.Block) },
                        endActions = { CouiRowValue("删除") },
                        enabled = !mappingBusy,
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { mappingStore.clear() }
                                mappingInfo =
                                    withContext(Dispatchers.IO) { mappingStore.info() }
                                savedNotice = "映射表已删除"
                            }
                        },
                    )
                }
            }
        }
    }

    GlassDialog(
        show = showRiskDialog,
        backdrop = currentGlassOverlayBackdrop(),
        title = "确认开启高级透视档？",
        summary = "高级档可检索目标应用堆实例并下钻对象字段，" +
            "可能读到界面上未显示的数据。黑名单、密码脱敏仍生效，" +
            "但请只对可信任务开启，用完切回默认档。",
        onDismissRequest = { showRiskDialog = false },
    ) {
        DialogActions(
            confirmText = "已知晓风险并开启",
            onCancel = { showRiskDialog = false },
            onConfirm = {
                setBoolean(Prefs.Keys.AGENT_APP_INSPECT_ADVANCED, true)
                showRiskDialog = false
            },
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

@Composable
private fun PackageListEditor(
    title: String,
    initial: Set<String>,
    enabled: Boolean,
    onSave: (List<String>) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val textState = remember(initial, expanded) {
        TextFieldState(initial.sorted().joinToString("\n"))
    }
    Column {
        BasicComponent(
            title = title,
            summary = "点开编辑包名名单",
            startAction = { CouiIconTile(Icons.Rounded.Block) },
            endActions = {
                CouiRowValue(if (initial.isEmpty()) "无" else "${initial.size} 个")
            },
            enabled = enabled,
            onClick = { expanded = !expanded },
        )
        if (expanded) {
            GlassTextField(
                state = textState,
                label = "每行一个包名，如 com.example.app",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
            DialogActions(
                confirmText = "保存包名规则",
                onCancel = { expanded = false },
                onConfirm = {
                    onSave(textState.text.toString().lines())
                    expanded = false
                },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}
