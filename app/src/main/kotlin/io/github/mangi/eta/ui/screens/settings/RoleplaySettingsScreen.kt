package io.github.mangi.eta.ui.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.FindReplace
import androidx.compose.material.icons.rounded.Quickreply
import androidx.compose.material.icons.rounded.SportsBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.nextai.SettingsIcon
import io.github.mangi.eta.ui.components.nextai.settingsGroup
import io.github.mangi.eta.ui.navigation.AppRoute

/**
 * 角色扮演独立页面：角色 / 世界书 / 正则替换 / 快捷消息四入口，
 * 不再在设置主页下拉展开，单独成页、返回逐级回设置主页。
 * 四入口路由与原下拉完全一致，不做第二套状态。
 */
@Composable
internal fun RoleplaySettingsScreen(
    onBack: () -> Unit,
    onNavigate: (AppRoute) -> Unit,
) {
    ScaffoldPage(title = stringResource(R.string.settings_roleplay_title), onBack = onBack) {
        settingsGroup(key = "roleplay", titleRes = null) {
            ArrowPreference(
                title = stringResource(R.string.conversation_dock_characters),
                summary = stringResource(R.string.settings_row_summary_characters),
                startAction = { SettingsIcon(Icons.Rounded.SportsBar) },
                onClick = { onNavigate(AppRoute.Characters) },
            )
            ArrowPreference(
                title = stringResource(R.string.maple_lore_title),
                summary = stringResource(R.string.settings_row_summary_lore),
                startAction = { SettingsIcon(Icons.Rounded.AutoStories) },
                onClick = { onNavigate(AppRoute.LoreBooks) },
            )
            ArrowPreference(
                title = stringResource(R.string.maple_regex_title),
                summary = stringResource(R.string.settings_row_summary_regex),
                startAction = { SettingsIcon(Icons.Rounded.FindReplace) },
                onClick = { onNavigate(AppRoute.RegexRules) },
            )
            ArrowPreference(
                title = stringResource(R.string.maple_quick_title),
                summary = stringResource(R.string.settings_row_summary_quick),
                startAction = { SettingsIcon(Icons.Rounded.Quickreply) },
                onClick = { onNavigate(AppRoute.QuickMessages) },
            )
        }
    }
}
