package io.github.mangi.eta.ui.screens.skills

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.skill.SkillInstallResult
import io.github.mangi.eta.agent.skill.SkillMarketSearchResult
import io.github.mangi.eta.agent.skill.SkillDescriptionTranslator
import io.github.mangi.eta.agent.skill.SkillMarketplaceService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentSkillsAction
import io.github.mangi.eta.ui.model.AgentSkillsUiState
import io.github.mangi.eta.ui.model.SkillItemUi
import io.github.mangi.eta.ui.model.canDeleteUserSkill
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun AgentSkillsScreen(
    state: AgentSkillsUiState,
    onAction: (AgentSkillsAction) -> Unit,
    modifier: Modifier = Modifier,
    // 市场安装成功后刷新已装列表（与 zip 导入共用同一份技能存储）。
    onSkillsChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val marketScope = rememberCoroutineScope()
    val marketService = remember(context) { SkillMarketplaceService.create(context) }
    val descriptionTranslator = remember { SkillDescriptionTranslator() }
    var marketState by remember { mutableStateOf(SkillMarketplaceUiState()) }
    var marketSearchJob by remember { mutableStateOf<Job?>(null) }
    var marketSearchSeq by remember { mutableStateOf(0) }
    var deleteTarget by remember { mutableStateOf<SkillItemUi?>(null) }
    var retainedDeleteTarget by remember { mutableStateOf<SkillItemUi?>(null) }
    if (deleteTarget != null) retainedDeleteTarget = deleteTarget
    var retainedReplacement by remember { mutableStateOf(state.replacement) }
    if (state.replacement != null) retainedReplacement = state.replacement
    var retainedNotice by remember { mutableStateOf(state.notice) }
    if (state.notice != null) retainedNotice = state.notice
    val operationPending = state.isImporting || state.busySkillId != null
    val zipPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onAction(AgentSkillsAction.ImportZip(uri.toString()))
    }
    val openZipPicker = {
        zipPicker.launch(
            arrayOf(
                "application/zip",
                "application/x-zip-compressed",
                "application/octet-stream",
            ),
        )
    }

    val installed = state.skills.filter { it.installed }
    val builtinInstalled = installed.filter { it.source == "builtin" }
    val userInstalled = installed.filter { it.canDeleteUserSkill }
    val removed = state.skills.filter { !it.installed }

    ScaffoldPage(
        title = stringResource(R.string.route_skills),
        onBack = { onAction(AgentSkillsAction.NavigateBack) },
        modifier = modifier,
        overlay = {
            val overlayBackdrop = currentGlassOverlayBackdrop()
            val activeReplacement = state.replacement ?: retainedReplacement
            GlassDialog(
                show = state.replacement != null,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.ui_replace_user_skills_250e98),
                summary = activeReplacement?.let { replacement ->
                    stringResource(R.string.skills_replace_summary, replacement.name, replacement.id)
                },
                onDismissRequest = { onAction(AgentSkillsAction.CancelZipReplacement) },
                onDismissFinished = { if (state.replacement == null) retainedReplacement = null },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.skills_replace),
                    confirmEnabled = !operationPending && activeReplacement != null,
                    onCancel = { onAction(AgentSkillsAction.CancelZipReplacement) },
                    onConfirm = { onAction(AgentSkillsAction.ConfirmZipReplacement) },
                )
            }

            val activeDeleteSkill = deleteTarget ?: retainedDeleteTarget
            GlassDialog(
                show = deleteTarget != null,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.ui_delete_user_skills_f319a9),
                summary = activeDeleteSkill?.let { skill ->
                    stringResource(R.string.skills_delete_summary, skill.name)
                },
                onDismissRequest = { deleteTarget = null },
                onDismissFinished = { if (deleteTarget == null) retainedDeleteTarget = null },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.ui_delete_3755f5),
                    destructive = true,
                    confirmEnabled = !operationPending && activeDeleteSkill != null,
                    onCancel = { deleteTarget = null },
                    onConfirm = {
                        val target = activeDeleteSkill
                        deleteTarget = null
                        if (target != null) onAction(AgentSkillsAction.DeleteSkill(target.id))
                    },
                )
            }

            val activeNotice = state.notice ?: retainedNotice
            GlassDialog(
                show = state.notice != null,
                backdrop = overlayBackdrop,
                title = activeNotice?.title,
                summary = activeNotice?.message,
                onDismissRequest = { onAction(AgentSkillsAction.DismissNotice) },
                onDismissFinished = { if (state.notice == null) retainedNotice = null },
            ) {
                GlassDialogButton(
                    onClick = { onAction(AgentSkillsAction.DismissNotice) },
                    role = if (activeNotice?.isError == true) {
                        GlassDialogButtonRole.Normal
                    } else {
                        GlassDialogButtonRole.Primary
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.ui_knew_cb63c6),
                        style = MiuixTheme.textStyles.button,
                    )
                }
            }
        },
    ) {
        item(key = "marketplace") {
            SkillMarketplaceSection(
                state = marketState,
                onQueryChange = { marketState = marketState.copy(query = it) },
                onRepositoryInputChange = { marketState = marketState.copy(repositoryInput = it) },
                onSearch = {
                    val query = marketState.query
                    val repository = marketState.repositoryInput
                    // 新搜索取消旧搜索；不清空已显示项，分段结果回来再追加替换。
                    marketSearchJob?.cancel()
                    marketService.cancelActiveSearch()
                    val seq = ++marketSearchSeq
                    marketState = marketState.copy(loading = true, notice = null, offlineMessage = null)
                    marketSearchJob = marketScope.launch {
                        val result = try {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    marketService.search(query, repository) { partial ->
                                        // 分段结果（缓存/精选先显示）：回主线程更新，
                                        // 旧搜索或已出最终结果时丢弃，避免覆盖。
                                        marketScope.launch {
                                            if (seq != marketSearchSeq || !marketState.loading) {
                                                return@launch
                                            }
                                            if (partial is SkillMarketSearchResult.Success) {
                                                marketState = marketState.copy(
                                                    entries = partial.entries,
                                                    notice = partial.notice,
                                                    offlineMessage = null,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (failure: CancellationException) {
                            throw failure
                        }
                        if (seq != marketSearchSeq) return@launch
                        marketState = when (val value = result.getOrNull()) {
                            is SkillMarketSearchResult.Success -> marketState.copy(
                                loading = false,
                                entries = value.entries,
                                offlineMessage = null,
                                notice = value.notice
                                    ?: if (value.entries.isEmpty()) "未找到匹配技能" else null,
                            )
                            is SkillMarketSearchResult.OfflineFallback -> marketState.copy(
                                loading = false,
                                entries = value.entries,
                                offlineMessage = value.message,
                                notice = null,
                            )
                            null -> {
                                val failure = result.exceptionOrNull()
                                if (failure is CancellationException) {
                                    marketState.copy(loading = false)
                                } else {
                                    marketState.copy(
                                        loading = false,
                                        notice = "搜索失败：${failure?.message ?: "未知错误"}",
                                    )
                                }
                            }
                        }
                    }
                },
                onPreview = { entry ->
                    marketState = marketState.copy(loading = true, notice = null, previewingPath = entry.path)
                    marketScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { marketService.preview(entry) }
                        }
                        val preview = result.getOrNull()
                        marketState = result.fold(
                            onSuccess = { marketState.copy(loading = false, preview = it, previewingPath = null) },
                            onFailure = {
                                marketState.copy(
                                    loading = false,
                                    previewingPath = null,
                                    notice = "预览失败：${it.message ?: "未知错误"}",
                                )
                            },
                        )
                        // 英文说明模型翻译成中文（标注模型翻译）；失败保留英文。
                        if (preview != null && preview.description.isNotBlank()) {
                            val translated = runCatching {
                                descriptionTranslator.translateToChinese(preview.description)
                            }.getOrNull()
                            if (!translated.isNullOrBlank() &&
                                marketState.preview?.entry?.path == preview.entry.path
                            ) {
                                marketState = marketState.copy(
                                    preview = preview.copy(descriptionZh = translated),
                                )
                            }
                        }
                    }
                },
                onConfirmInstall = { preview ->
                    marketState = marketState.copy(installing = true, notice = null)
                    marketScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                marketService.install(
                                    preview,
                                    replaceExisting = preview.alreadyInstalled,
                                )
                            }
                        }
                        marketState = when (val value = result.getOrNull()) {
                            is SkillInstallResult.Success -> {
                                onSkillsChanged()
                                marketState.copy(
                                    installing = false,
                                    preview = null,
                                    entries = marketState.entries.map { entry ->
                                        if (entry.path == preview.entry.path) {
                                            entry.copy(installed = true)
                                        } else {
                                            entry
                                        }
                                    },
                                    notice = "已安装技能：${
                                        value.installed.joinToString("、") { it.name }
                                            .ifBlank { preview.entry.name }
                                    }",
                                )
                            }
                            is SkillInstallResult.Conflict -> marketState.copy(
                                installing = false,
                                notice = "与已装技能冲突：${
                                    value.conflicts.joinToString("、") { it.name }
                                }，未安装",
                            )
                            is SkillInstallResult.Failure -> marketState.copy(
                                installing = false,
                                notice = "安装失败：${value.error.message}",
                            )
                            null -> marketState.copy(
                                installing = false,
                                notice = "安装失败：${result.exceptionOrNull()?.message ?: "未知错误"}",
                            )
                        }
                    }
                },
                onInstallEntry = { entry ->
                    // 一键安装：内部仍走 preview 权限扫描（同一 commit），
                    // 扫描通过直接安装，结果含权限面摘要告知用户。
                    marketState = marketState.copy(installing = true, notice = null)
                    marketScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                val preview = marketService.preview(entry)
                                preview to marketService.install(
                                    preview,
                                    replaceExisting = preview.alreadyInstalled,
                                )
                            }
                        }
                        val pair = result.getOrNull()
                        marketState = when (val value = pair?.second) {
                            is SkillInstallResult.Success -> {
                                onSkillsChanged()
                                marketState.copy(
                                    installing = false,
                                    entries = marketState.entries.map {
                                        if (it.path == entry.path &&
                                            it.repository == entry.repository
                                        ) it.copy(installed = true) else it
                                    },
                                    notice = "已安装技能：${
                                        value.installed.joinToString("、") { it.name }
                                            .ifBlank { entry.name }
                                    }（${pair.first.permissionSummary}）",
                                )
                            }
                            is SkillInstallResult.Conflict -> marketState.copy(
                                installing = false,
                                notice = "与已装技能冲突：${
                                    value.conflicts.joinToString("、") { it.name }
                                }，未安装",
                            )
                            is SkillInstallResult.Failure -> marketState.copy(
                                installing = false,
                                notice = "安装失败：${value.error.message}",
                            )
                            null -> marketState.copy(
                                installing = false,
                                notice = "安装失败：${result.exceptionOrNull()?.message ?: "未知错误"}",
                            )
                        }
                    }
                },
                onDismissPreview = { marketState = marketState.copy(preview = null) },
                onHealthCheck = {
                    marketScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { marketService.healthCheck() }
                        }
                        marketState = result.fold(
                            onSuccess = { marketState.copy(healthReports = it, notice = null) },
                            onFailure = {
                                marketState.copy(notice = "体检失败：${it.message ?: "未知错误"}")
                            },
                        )
                    }
                },
            )
        }

        item(key = "zip-import") {
            SmallTitle(stringResource(R.string.ui_install_087db6))
            Card(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            ) {
                ArrowPreference(
                    title = if (state.isImporting) stringResource(R.string.skills_checking_package) else stringResource(R.string.skills_import_zip),
                    summary = if (state.isImporting) {
                        stringResource(R.string.skills_installing_package)
                    } else {
                        stringResource(R.string.skills_choose_package)
                    },
                    endActions = {
                        if (state.isImporting) {
                            InfiniteProgressIndicator(size = 20.dp)
                        }
                    },
                    enabled = !operationPending,
                    onClick = openZipPicker,
                )
            }
        }

        if (builtinInstalled.isNotEmpty()) {
            item(key = "builtin") {
                SmallTitle(stringResource(R.string.ui_built_in_skills_1ceedf))
                Card(
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                ) {
                    builtinInstalled.forEach { skill ->
                        key(skill.id) {
                            SkillSwitchRow(
                                skill = skill,
                                enabled = !operationPending,
                                onToggle = { enabled ->
                                    onAction(AgentSkillsAction.ToggleSkill(skill.id, enabled))
                                },
                            )
                        }
                    }
                }
            }
        }

        if (userInstalled.isNotEmpty()) {
            item(key = "user") {
                SmallTitle(stringResource(R.string.ui_user_skills_748e7f))
                Card(
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                ) {
                    userInstalled.forEach { skill ->
                        key(skill.id) {
                            SkillSwitchRow(
                                skill = skill,
                                enabled = !operationPending,
                                onToggle = { enabled ->
                                    onAction(AgentSkillsAction.ToggleSkill(skill.id, enabled))
                                },
                                onDelete = { deleteTarget = skill },
                            )
                        }
                    }
                }
            }
        }

        if (removed.isNotEmpty()) {
            item(key = "removed") {
                SmallTitle(stringResource(R.string.ui_removed_4e5c49))
                Card(
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                ) {
                    removed.forEach { skill ->
                        key(skill.id) {
                            BasicComponent(
                                title = skill.name,
                                summary = stringResource(R.string.ui_click_to_reinstall_dc60de),
                                enabled = !operationPending,
                                onClick = {
                                    onAction(AgentSkillsAction.ReinstallBuiltin(skill.id))
                                },
                            )
                        }
                    }
                }
            }
        }

        if (state.skills.isEmpty() && state.isLoading) {
            item(key = "loading") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    InfiniteProgressIndicator(size = 24.dp)
                }
            }
        }
        if (state.skills.isEmpty() && !state.isLoading) {
            item(key = "empty") {
                ListEmptyState(
                    title = stringResource(R.string.ui_no_skills_installed_yet_4e960f),
                    summary = stringResource(R.string.skills_choose_package),
                    icon = Icons.Rounded.FolderZip,
                    action = {
                        TextButton(
                            text = stringResource(R.string.skills_import_zip),
                            enabled = !operationPending,
                            onClick = openZipPicker,
                        )
                    },
                )
            }
        }
    }
}
