package io.github.mangi.eta.ui.screens.videogen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.VideoGenCredentials
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.VideoGenSettingsRepository
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.data.model.VideoGenBackend
import io.github.mangi.eta.data.model.VideoGenRuntimeConfig
import io.github.mangi.eta.data.model.VideoGenSettings
import io.github.mangi.eta.ui.components.GlassSpinnerPreference
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import io.github.mangi.eta.ui.components.coui.Card
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 生视频设置区（Next 1.3.2 P2）：开关 + 后端 + 模型/地址/独立 Key + 配置状态。
 *
 * 接线方式（协调者）：放进「模型与供应商 → 多模态」母选项详情；
 * settings 读写 VideoGenSettingsRepository.settings()/save()，
 * apiKey 读写 credentials()/saveCredentials()（加密存储，不进普通设置），
 * runtimeConfig 由 resolveRuntimeConfig() 解析后传入用于显示未配置缺失项。
 * 关联已有供应商的入口由协调者按 linkedProviderId 补选择器（独立填写为默认）。
 */
@Composable
internal fun VideoGenSettingsSection(
    settings: VideoGenSettings,
    apiKey: String,
    runtimeConfig: VideoGenRuntimeConfig?,
    enabled: Boolean,
    onSettingsChange: (VideoGenSettings) -> Unit,
    onApiKeyChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    // 嵌入设置页母选项时不套自己的标题/卡片，与同组行保持一致。
    embedded: Boolean = false,
) {
    val modelState = rememberDraftTextFieldState(settings.model) {
        onSettingsChange(settings.copy(model = it))
    }
    val baseUrlState = rememberDraftTextFieldState(settings.baseUrl) {
        onSettingsChange(settings.copy(baseUrl = it))
    }
    val apiKeyState = rememberDraftTextFieldState(apiKey, onApiKeyChange)
    var apiKeyVisible by remember { mutableStateOf(false) }
    val standalone = settings.linkedProviderId == VideoGenSettings.STANDALONE_LINK_ID || settings.linkedProviderId.isBlank()

    val fields: @Composable () -> Unit = {
            Column {
                SwitchPreference(
                    title = "生视频",
                    summary = "用视频模型按提示词生成视频；需另配支持视频生成的供应商 Key，纯文本模型（如 DeepSeek）不能生视频",
                    checked = settings.enabled,
                    enabled = enabled,
                    onCheckedChange = { onSettingsChange(settings.copy(enabled = it)) },
                )
                GlassSpinnerPreference(
                    title = "接口类型",
                    items = VideoGenBackend.entries.map { DropdownItem(text = it.label) },
                    selectedIndex = VideoGenBackend.entries.indexOf(settings.backend),
                    enabled = enabled && settings.enabled,
                    onSelectedIndexChange = { index ->
                        onSettingsChange(settings.copy(backend = VideoGenBackend.entries[index]))
                    },
                )
                Column(modifier = Modifier.padding(16.dp)) {
                    TextField(
                        state = modelState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "视频模型名",
                        enabled = enabled && settings.enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (standalone) {
                        Spacer(modifier = Modifier.height(12.dp))
                        TextField(
                            state = baseUrlState,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            label = "Base URL（留空用官方默认）",
                            enabled = enabled && settings.enabled,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        SecureTextField(
                            state = apiKeyState,
                            label = "生视频 API Key",
                            enabled = enabled && settings.enabled,
                            visible = apiKeyVisible,
                            trailingIcon = {
                                IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                                    Icon(
                                        imageVector = if (apiKeyVisible) {
                                            Icons.Rounded.Visibility
                                        } else {
                                            Icons.Rounded.VisibilityOff
                                        },
                                        contentDescription = if (apiKeyVisible) "隐藏" else "显示",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = statusText(settings, runtimeConfig),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
    }
    if (embedded) {
        Column(modifier = modifier) { fields() }
    } else {
        Column(modifier = modifier) {
            SmallTitle("生视频")
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            ) {
                fields()
            }
        }
    }
}

/**
 * 生视频设置宿主（1.3.2 接线）：读写 VideoGenSettingsRepository 同一份存储，
 * 独立 Key 走加密凭据；关联供应商选择器复用其 Key/Base URL。
 * 文本编辑本地草稿 + 防抖落盘，避免逐字写 DataStore/加密存储。
 */
@Composable
internal fun VideoGenSettingsHost(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf<VideoGenSettings?>(null) }
    var apiKey by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    val providers by remember { ProviderRepository.providersFlow() }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    LaunchedEffect(Unit) {
        settings = runCatching { VideoGenSettingsRepository.settings() }
            .getOrDefault(VideoGenSettings())
        apiKey = runCatching { VideoGenSettingsRepository.credentials(context).apiKey }
            .getOrDefault("")
        loaded = true
    }
    val current = settings
    // 防抖保存：草稿变化后 600ms 落盘（设置 + 凭据），离开页面时未落盘的
    // 最后几字由下一次进入的已存值覆盖，风险与生图草稿一致且可接受。
    LaunchedEffect(current, apiKey, loaded) {
        if (!loaded || current == null) return@LaunchedEffect
        delay(600)
        runCatching { VideoGenSettingsRepository.save(current) }
        runCatching {
            VideoGenSettingsRepository.saveCredentials(
                context,
                VideoGenCredentials(apiKey = apiKey),
            )
        }
    }
    if (current == null) {
        Text(
            text = "正在读取生视频配置…",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        return
    }
    val linkableProviders = providers.filter { !ProviderAuthModes.isOAuth(it.authMode) }
    val runtimeConfig = remember(current, apiKey, providers) {
        VideoGenSettingsRepository.resolveRuntimeConfigPure(
            current,
            VideoGenCredentials(apiKey = apiKey),
            providers,
        )
    }
    Column(modifier = modifier) {
        if (current.enabled) {
            // 1.5.9 供应商预设：一键填后端/地址/模型并自动关联已有供应商 Key，模型名可再改。
            // 2.0.2：12 家供应商预设，模型与地址取 Repository 官方默认，避免两处写死不一致。
            val presets: List<Triple<String, VideoGenBackend?, Pair<String, String>?>> =
                listOf(Triple("自定义", null, null)) + VideoGenBackend.entries.map { backend ->
                Triple(
                    backend.label,
                    backend,
                    VideoGenSettingsRepository.defaultModel(backend) to
                        VideoGenSettingsRepository.defaultBaseUrl(backend),
                )
            }
            GlassSpinnerPreference(
                title = "供应商预设",
                summary = "一键填好接口与模型；未填独立 Key 时自动关联已有供应商",
                items = presets.map { DropdownItem(text = it.first) },
                selectedIndex = presets.indexOfFirst { it.second == current.backend }
                    .takeIf { it >= 0 } ?: 0,
                onSelectedIndexChange = { index ->
                    val preset = presets[index]
                    val backend = preset.second
                    val modelUrl = preset.third
                    if (backend != null && modelUrl != null) {
                        settings = current.copy(
                            backend = backend,
                            model = modelUrl.first,
                            baseUrl = modelUrl.second,
                            linkedProviderId = "",
                        )
                    }
                },
            )
            val keyHint = when (current.backend) {
                VideoGenBackend.KLING ->
                    "可灵需 AccessKey 与 SecretKey，独立 Key 按「AccessKey:SecretKey」填写"
                VideoGenBackend.ALIYUN_BAILIAN_WAN ->
                    "阿里云百炼通义万相：填百炼 API Key 即可自动关联已有阿里百炼供应商"
                VideoGenBackend.MINIMAX ->
                    "海螺国内站与国际站 Key 不通用，国际 Key 请把 Base URL 改为 api.minimax.io"
                VideoGenBackend.HUNYUAN ->
                    "混元视频走腾讯 TokenHub，提示词最多 200 字"
                VideoGenBackend.GEMINI_VEO ->
                    "Veo 用 Gemini API Key，自动关联已有 Gemini 供应商"
                else -> null
            }
            if (keyHint != null) {
                Text(
                    text = keyHint,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            val linkIds = listOf("", VideoGenSettings.STANDALONE_LINK_ID) +
                linkableProviders.map { it.id }
            GlassSpinnerPreference(
                title = "Key 来源",
                summary = "自动关联已有合适供应商，或独立填写 Key",
                items = listOf(DropdownItem(text = "自动关联已有供应商"), DropdownItem(text = "独立填写")) +
                    linkableProviders.map { DropdownItem(text = it.name) },
                selectedIndex = linkIds.indexOf(current.linkedProviderId)
                    .takeIf { it >= 0 } ?: 0,
                onSelectedIndexChange = { index ->
                    settings = current.copy(linkedProviderId = linkIds[index])
                },
            )
            val aspectRatios = listOf("16:9", "9:16", "1:1", "4:3", "3:4")
            GlassSpinnerPreference(
                title = "默认画面比例",
                items = aspectRatios.map { DropdownItem(text = it) },
                selectedIndex = aspectRatios.indexOf(current.defaultAspectRatio)
                    .takeIf { it >= 0 } ?: 0,
                onSelectedIndexChange = { index ->
                    settings = current.copy(defaultAspectRatio = aspectRatios[index])
                },
            )
            val durations = listOf(5, 10, 15, 30)
            GlassSpinnerPreference(
                title = "默认时长",
                items = durations.map { DropdownItem(text = "$it 秒") },
                selectedIndex = durations.indexOf(current.defaultDurationSeconds)
                    .takeIf { it >= 0 } ?: 0,
                onSelectedIndexChange = { index ->
                    settings = current.copy(defaultDurationSeconds = durations[index])
                },
            )
        }
        VideoGenSettingsSection(
            settings = current,
            apiKey = apiKey,
            runtimeConfig = runtimeConfig,
            enabled = true,
            onSettingsChange = { settings = it },
            onApiKeyChange = { apiKey = it },
            embedded = true,
        )
    }
}

private fun statusText(
    settings: VideoGenSettings,
    runtimeConfig: VideoGenRuntimeConfig?,
): String = when {
    !settings.enabled -> "未开启：开启并配好 Key 后，对话中可让 Agent 生成视频。"
    runtimeConfig == null -> "正在读取配置…"
    runtimeConfig.isConfigured ->
        "已配置：${runtimeConfig.backend.label} · ${runtimeConfig.model}" + (if (runtimeConfig.linkedProviderName.isNotBlank()) " · 已自动关联「${runtimeConfig.linkedProviderName}」" else "") + "，可生成视频。"
    else -> runtimeConfig.notConfiguredMessage()
}
