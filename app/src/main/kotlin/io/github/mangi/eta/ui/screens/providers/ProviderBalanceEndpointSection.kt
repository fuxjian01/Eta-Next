package io.github.mangi.eta.ui.screens.providers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.CustomBalanceEndpoint
import io.github.mangi.eta.ui.components.GlassSpinnerPreference
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 供应商详情页「自定义余额接口」区：任意中转站兜底。
 * 配置按供应商 id 存余额胶囊设置（不改供应商表结构），修改防抖自动保存。
 */
@Composable
internal fun ProviderBalanceEndpointSection(providerId: String) {
    if (providerId.isBlank()) return
    val settings by SettingsDataStore.balanceCapsuleSettingsFlow()
        .collectAsStateWithLifecycle(initialValue = null)
    val current = settings ?: return
    ProviderBalanceEndpointFields(
        providerId = providerId,
        initial = current.customEndpoints[providerId]?.normalized() ?: CustomBalanceEndpoint(),
    )
}

@Composable
private fun ProviderBalanceEndpointFields(
    providerId: String,
    initial: CustomBalanceEndpoint,
) {
    var url by remember(providerId) { mutableStateOf(initial.url) }
    var fieldPath by remember(providerId) { mutableStateOf(initial.fieldPath) }
    var currency by remember(providerId) { mutableStateOf(initial.currency) }
    var volcAk by remember(providerId) { mutableStateOf(initial.volcAccessKey) }
    var volcSk by remember(providerId) { mutableStateOf(initial.volcSecretKey) }
    var lastSaved by remember(providerId) { mutableStateOf(initial) }

    LaunchedEffect(url, fieldPath, currency, volcAk, volcSk) {
        val endpoint = CustomBalanceEndpoint(url, fieldPath, currency, volcAk, volcSk).normalized()
        if (endpoint == lastSaved) return@LaunchedEffect
        delay(600L)
        SettingsDataStore.updateBalanceCapsuleSettings { current ->
            val endpoints = current.customEndpoints.toMutableMap()
            if (endpoint.url.isBlank() && endpoint.fieldPath.isBlank() && !endpoint.isVolcConfigured) {
                endpoints.remove(providerId)
            } else {
                endpoints[providerId] = endpoint
            }
            current.copy(customEndpoints = endpoints)
        }
        lastSaved = endpoint
    }

    ProviderSection(title = stringResource(R.string.balance_custom_endpoint_title)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.balance_custom_endpoint_summary),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            TextField(
                state = rememberDraftTextFieldState(url) { url = it },
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.balance_custom_endpoint_url),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.balance_custom_endpoint_url_hint),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(modifier = Modifier.height(12.dp))
            TextField(
                state = rememberDraftTextFieldState(fieldPath) { fieldPath = it },
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.balance_custom_endpoint_field),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.balance_custom_endpoint_field_hint),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "火山引擎余额（AK/SK）",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = "填 AK/SK 后自动查余额",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(modifier = Modifier.height(12.dp))
            TextField(
                state = rememberDraftTextFieldState(volcAk) { volcAk = it },
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "AccessKey ID",
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(12.dp))
            TextField(
                state = rememberDraftTextFieldState(volcSk) { volcSk = it },
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "SecretAccessKey",
                modifier = Modifier.fillMaxWidth(),
            )
        GlassSpinnerPreference(
            title = stringResource(R.string.balance_custom_endpoint_currency),
            items = listOf(
                DropdownItem(text = "USD ($)"),
                DropdownItem(text = "CNY (¥)"),
            ),
            selectedIndex = if (currency == CustomBalanceEndpoint.CURRENCY_CNY) 1 else 0,
            onSelectedIndexChange = { index ->
                currency = if (index == 1) {
                    CustomBalanceEndpoint.CURRENCY_CNY
                } else {
                    CustomBalanceEndpoint.CURRENCY_USD
                }
            },
        )
        Text(
            text = stringResource(R.string.balance_custom_endpoint_saved_hint),
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}
