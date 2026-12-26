package io.github.mangi.eta.ui.screens.providers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.SwapHoriz
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.configuredProtocol
import io.github.mangi.eta.data.provider.allowedProtocols
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.ui.components.GlassSpinnerPreference
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.TextField
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
internal fun ProviderConnectionFields(
    provider: ProviderSetting,
    draft: ProviderConfigDraft,
    onDraftChange: (ProviderConfigDraft) -> Unit,
    loginState: ProviderLoginState,
    enabled: Boolean,
    browserError: String?,
    onOpenBrowser: () -> Unit,
    onManageUsage: () -> Unit,
    onLogin: () -> Unit,
    onDisconnect: () -> Unit,
    onCancel: () -> Unit,
) {
    val nameState = rememberDraftTextFieldState(draft.name) { onDraftChange(draft.copy(name = it)) }
    val baseUrlState = rememberDraftTextFieldState(draft.baseUrl) { onDraftChange(draft.copy(baseUrl = it)) }
    val apiKeyState = rememberDraftTextFieldState(draft.apiKey) { onDraftChange(draft.copy(apiKey = it)) }
    val vertexProjectState = rememberDraftTextFieldState(draft.vertexProject) { onDraftChange(draft.copy(vertexProject = it)) }
    val vertexLocationState = rememberDraftTextFieldState(draft.vertexLocation) { onDraftChange(draft.copy(vertexLocation = it)) }
    val anthropicVersionState = rememberDraftTextFieldState(draft.anthropicVersion) { onDraftChange(draft.copy(anthropicVersion = it)) }
    var apiKeyVisible by remember(provider.id) { mutableStateOf(false) }
    val oauth = ProviderAuthModes.isOAuth(draft.authMode)
    val accountMode = providerAccountAuthMode(provider)
    // 2.2.0 六协议界面可选：按供应商过滤（内置 Gemini 只列 Gemini 三协议，
    // 其余含 DeepSeek 等列全部六协议），保存时转换类型真路由。
    val selectedProtocol = ApiProtocol.fromWire(draft.endpointMode)
        ?: when (draft.endpointMode) {
            OpenAiEndpointMode.RESPONSES -> ApiProtocol.OPENAI_RESPONSES
            GeminiEndpointMode.VERTEX_AI -> ApiProtocol.GEMINI_VERTEX_AI
            GeminiEndpointMode.GENERATE_CONTENT -> ApiProtocol.GEMINI_GENERATE_CONTENT
            GeminiEndpointMode.AI_STUDIO -> ApiProtocol.GEMINI_INTERACTIONS
            else -> provider.configuredProtocol
        }
    val protocolOptions = provider.allowedProtocols(isNew = false)
        .let { if (selectedProtocol in it) it else it + selectedProtocol }
    val isGeminiVertex = selectedProtocol == ApiProtocol.GEMINI_VERTEX_AI
    val showWebSearchSwitch = selectedProtocol.supportsHostedWebSearch
    val geminiPlatformTitle = stringResource(R.string.provider_i18n_gemini_platform)
    val authMethodTitle = stringResource(R.string.provider_i18n_auth_method)
    val accountLoginLabel = stringResource(R.string.provider_i18n_auth_account_login)
    val apiKeyToggleDescription = stringResource(
        if (apiKeyVisible) R.string.page_hide_bb0e7e else R.string.page_show_71b677,
    )

    Column(modifier = Modifier.padding(16.dp)) {
        TextField(
            state = nameState,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = stringResource(R.string.ui_name_1be7ae),
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (accountMode != null) {
        GlassSpinnerPreference(
            startAction = { CouiIconTile(icon = Icons.Rounded.Key) },
            title = authMethodTitle,
            items = listOf(DropdownItem(text = "API Key"), DropdownItem(text = accountLoginLabel)),
            selectedIndex = if (oauth) 1 else 0,
            enabled = enabled,
            onSelectedIndexChange = { index ->
                onDraftChange(draft.withAuthMode(if (index == 0) ProviderAuthModes.API_KEY else accountMode, provider))
            },
        )
    }
    if (oauth) {
        ProviderAccountControls(
            state = loginState,
            authMode = draft.authMode,
            enabled = enabled,
            browserError = browserError,
            onOpenBrowser = onOpenBrowser,
            onManageUsage = onManageUsage,
            onLogin = onLogin,
            onDisconnect = onDisconnect,
            onCancel = onCancel,
        )
    } else {
        Column(modifier = Modifier.padding(16.dp)) {
            TextField(
                state = baseUrlState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "Base URL",
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(12.dp))
            SecureTextField(
                state = apiKeyState,
                label = "API Key",
                enabled = enabled,
                visible = apiKeyVisible,
                trailingIcon = {
                    IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                        Icon(
                            imageVector = if (apiKeyVisible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                            contentDescription = apiKeyToggleDescription,
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (isGeminiVertex) {
                Spacer(modifier = Modifier.height(12.dp))
                TextField(
                    state = vertexProjectState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "Project ID / Number",
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(12.dp))
                TextField(
                    state = vertexLocationState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "Location",
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (selectedProtocol == ApiProtocol.ANTHROPIC_MESSAGES) {
                Spacer(modifier = Modifier.height(12.dp))
                TextField(
                    state = anthropicVersionState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "anthropic-version",
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        // 备用 Key（多 Key 轮换）：仅 API Key 模式，主 Key 下方收进同一连接区。
        ProviderExtraKeysSection(
            extraApiKeys = draft.extraApiKeys,
            enabled = enabled,
            onExtraApiKeysChange = { onDraftChange(draft.copy(extraApiKeys = it)) },
        )
        GlassSpinnerPreference(
            startAction = { CouiIconTile(icon = Icons.Rounded.SwapHoriz) },
            title = "接口协议",
            items = protocolOptions.map { DropdownItem(text = it.displayName) },
            selectedIndex = protocolOptions.indexOf(selectedProtocol).coerceAtLeast(0),
            enabled = enabled,
            onSelectedIndexChange = { index ->
                val protocol = protocolOptions[index]
                onDraftChange(
                    draft.copy(
                        endpointMode = protocol.wireId,
                        hostedWebSearchEnabled = draft.hostedWebSearchEnabled &&
                            protocol.supportsHostedWebSearch,
                    ),
                )
            },
        )
    }
    if (showWebSearchSwitch) {
        SwitchPreference(
            title = if (selectedProtocol.isGemini) "Google Search" else stringResource(R.string.ui_server_side_web_search_ddb8e0),
            summary = if (selectedProtocol.isGemini) null
            else stringResource(R.string.ui_allows_the_model_to_call_web_searches_provided_by_th_2f752f),
            checked = draft.hostedWebSearchEnabled,
            enabled = enabled,
            onCheckedChange = { onDraftChange(draft.copy(hostedWebSearchEnabled = it)) },
        )
    }
}
