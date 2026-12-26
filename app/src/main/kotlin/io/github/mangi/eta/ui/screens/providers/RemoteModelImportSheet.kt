package io.github.mangi.eta.ui.screens.providers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.coui.CouiSearchCapsule
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.data.repository.catalog.RemoteModelCatalog
import io.github.mangi.eta.ui.components.ModelSpeedState
import io.github.mangi.eta.ui.components.probeModelSpeedConfig
import io.github.mangi.eta.ui.components.runModelSpeedTests
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.glassOverlayFieldBackgroundColor
import io.github.mangi.eta.ui.model.ModelSearchQuery
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** 一次拉取的待选结果；确认时保留连接和账号绑定，避免将过期目录写到另一连接。 */
internal data class RemoteModelImport(
    val catalog: RemoteModelCatalog,
    val candidates: List<Model>,
)


/** 测速失败（超时/报错/无响应）的候选自动隐藏且不可选；取消/未测不隐藏。 */
internal fun isRemoteImportModelHidden(state: ModelSpeedState?, showFailed: Boolean): Boolean =
    state is ModelSpeedState.Failed && !showFailed

internal fun isRemoteImportModelSelectable(state: ModelSpeedState?): Boolean =
    state !is ModelSpeedState.Failed

@Composable
internal fun RemoteModelImportSheet(
    pending: RemoteModelImport?,
    onDismissRequest: () -> Unit,
    onConfirm: (RemoteModelImport, Set<String>) -> Unit,
) {
    var shown by remember { mutableStateOf(pending) }
    if (pending != null) shown = pending
    var selected by remember(pending) { mutableStateOf(emptySet<String>()) }
    val confirmText = if (selected.isNotEmpty()) {
        stringResource(R.string.remote_model_import_confirm, selected.size)
    } else {
        stringResource(R.string.remote_model_import_pick_hint)
    }
    GlassBottomSheet(
        show = pending != null,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = false,
        title = stringResource(R.string.remote_model_import_title),
        onDismissRequest = onDismissRequest,
        onDismissFinished = { if (pending == null) shown = null },
        insideMargin = DpSize(0.dp, 0.dp),
    ) { _ ->
        shown?.let { current ->
            key(current) {
                RemoteModelImportContent(
                    pending = current,
                    selected = selected,
                    onSelectionChange = { selected = it },
                    confirmText = confirmText,
                    onConfirm = { selected -> onConfirm(current, selected) },
                )
            }
        }
    }
}

@Composable
private fun RemoteModelImportContent(
    pending: RemoteModelImport,
    selected: Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    confirmText: String,
    onConfirm: (Set<String>) -> Unit,
) {
    val candidates = pending.candidates
    var query by remember { mutableStateOf("") }
    var speedStates by remember { mutableStateOf<Map<String, ModelSpeedState>>(emptyMap()) }
    var speedTesting by remember { mutableStateOf(false) }
    var speedTested by remember { mutableStateOf(false) }
    var showFailed by remember { mutableStateOf(false) }
    var speedJob by remember { mutableStateOf<Job?>(null) }
    val speedControllers = remember { ConcurrentHashMap.newKeySet<AgentRunController>() }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        onDispose {
            speedControllers.forEach { it.cancel() }
            speedJob?.cancel()
        }
    }
    val visible = remember(candidates, query, speedStates, showFailed) {
        val search = ModelSearchQuery(query)
        candidates.filter {
            search.matches(it.displayName, it.modelId) &&
                !isRemoteImportModelHidden(speedStates[it.modelId], showFailed)
        }
    }
    val selectableVisible = visible.filter { isRemoteImportModelSelectable(speedStates[it.modelId]) }
    val allVisibleSelected = selectableVisible.isNotEmpty() &&
        selectableVisible.all { it.modelId in selected }
    val speedDone = speedStates.values.count { it.isTerminal }
    val speedOk = speedStates.values.count { it is ModelSpeedState.Success }
    val speedFailed = speedStates.values.count { it is ModelSpeedState.Failed }
    fun stopSpeedTest() {
        speedControllers.forEach { it.cancel() }
        speedJob?.cancel()
    }
    fun startSpeedTest() {
        if (speedTesting || candidates.isEmpty()) return
        speedTesting = true
        speedTested = false
        showFailed = false
        speedStates = candidates.associate { it.modelId to ModelSpeedState.Pending }
        speedJob = scope.launch {
            try {
                // 同一供应商并发 2 路限流、单模型 15 秒超时，避免打爆供应商或无限等。
                runModelSpeedTests(
                    targets = candidates,
                    providerKey = { pending.catalog.connection.id },
                    maxConcurrent = 3,
                    perProviderLimit = 2,
                    onState = { model, state ->
                        speedStates = speedStates + (model.modelId to state)
                        if (state is ModelSpeedState.Failed && model.modelId in selected) {
                            onSelectionChange(selected - model.modelId)
                        }
                    },
                ) { model ->
                    probeModelSpeedConfig(
                        config = RuntimeConfigRepository.buildRuntimeConfig(
                            pending.catalog.connection,
                            model,
                        ),
                        controllers = speedControllers,
                        timeoutMs = 15_000L,
                    )
                }
                speedTested = true
            } catch (cancelled: CancellationException) {
                // 停止测速：已测结果保留，未测保持可选。
            } finally {
                speedTesting = false
                speedJob = null
            }
        }
    }
    val density = LocalDensity.current
    val sheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.72f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = sheetHeight)
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.remote_model_import_summary, candidates.size),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                text = stringResource(
                    if (speedTesting) {
                        R.string.remote_model_import_speed_stop
                    } else {
                        R.string.remote_model_import_speed_test
                    },
                ),
                onClick = { if (speedTesting) stopSpeedTest() else startSpeedTest() },
                enabled = candidates.isNotEmpty(),
                minWidth = 0.dp,
                minHeight = 32.dp,
                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            )
            val toggleAll: () -> Unit = {
                val ids = selectableVisible.mapTo(mutableSetOf()) { it.modelId }
                onSelectionChange(if (allVisibleSelected) selected - ids else selected + ids)
            }
            val toggleText = stringResource(
                if (allVisibleSelected) R.string.page_select_none_ba20eb else R.string.page_select_all_3e44b2,
            )
            TextButton(
                text = toggleText,
                onClick = toggleAll,
                enabled = selectableVisible.isNotEmpty() && !speedTesting,
                minWidth = 0.dp,
                minHeight = 32.dp,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        if (speedTesting || speedTested || speedFailed > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (speedTesting) {
                        stringResource(
                            R.string.remote_model_import_speed_progress,
                            speedDone, candidates.size, speedOk, speedFailed,
                        )
                    } else if (speedTested) {
                        stringResource(
                            R.string.remote_model_import_speed_done, speedOk, speedFailed,
                        )
                    } else {
                        stringResource(R.string.remote_model_import_speed_hidden, speedFailed)
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                if (speedFailed > 0) {
                    TextButton(
                        text = stringResource(
                            if (showFailed) {
                                R.string.remote_model_import_speed_hide_reasons
                            } else {
                                R.string.remote_model_import_speed_show_reasons
                            },
                        ),
                        onClick = { showFailed = !showFailed },
                        minWidth = 0.dp,
                        minHeight = 28.dp,
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    )
                }
            }
        }
        CouiSearchCapsule(
            query = query,
            onQueryChange = { query = it },
            hint = stringResource(R.string.ui_search_model_df5586),
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 6.dp),
        )
        LazyColumn(
            contentPadding = PaddingValues(vertical = 4.dp),
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth(),
        ) {
            if (visible.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.page_no_matching_model_found_ae7e96),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 48.dp),
                    )
                }
            }
            items(visible, key = { it.modelId }) { model ->
                val checked = model.modelId in selected
                RemoteModelRow(
                    model = model,
                    checked = checked,
                    speedState = speedStates[model.modelId],
                    onToggle = {
                        if (isRemoteImportModelSelectable(speedStates[model.modelId])) {
                            onSelectionChange(
                                if (checked) selected - model.modelId else selected + model.modelId,
                            )
                        }
                    },
                )
            }
        }
        TextButton(
            text = confirmText,
            onClick = { onConfirm(selected) },
            enabled = selected.isNotEmpty() && !speedTesting,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = 12.dp),
        )
    }
}

@Composable
private fun RemoteModelRow(
    model: Model,
    checked: Boolean,
    speedState: ModelSpeedState?,
    onToggle: () -> Unit,
) {
    val name = model.displayName.ifBlank { model.modelId }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .squircleSurface(color = Color.Transparent, cornerRadius = 12.dp)
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!name.equals(model.modelId, ignoreCase = true)) {
                Text(
                    text = model.modelId,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (speedState != null && speedState !is ModelSpeedState.Cancelled) {
            Spacer(modifier = Modifier.width(12.dp))
        }
        // 测速状态在行右侧、选中圆圈左边（2.1.8）：成功绿色毫秒（如 2300ms），
        // 测速中/等待/失败同位置，状态切换行高不变、列表不跳动。
        when (speedState) {
            is ModelSpeedState.Success -> Text(
                text = "${speedState.elapsedMs}ms",
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.Medium,
                ),
                color = Color(0xFF2EAD53),
                maxLines = 1,
            )
            is ModelSpeedState.Failed -> Text(
                text = speedState.reason,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 104.dp),
            )
            ModelSpeedState.Running -> Text(
                text = stringResource(R.string.remote_model_import_speed_running),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
            )
            ModelSpeedState.Pending -> Text(
                text = stringResource(R.string.remote_model_import_speed_waiting),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
            )
            else -> Unit
        }
        Spacer(modifier = Modifier.width(12.dp))
        if (isRemoteImportModelSelectable(speedState)) {
            Checkbox(
                state = if (checked) ToggleableState.On else ToggleableState.Off,
                onClick = onToggle,
            )
        }
    }
}
