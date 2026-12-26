package io.github.mangi.eta.ui.screens.settings

import androidx.compose.runtime.Composable
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.nextai.settingsGroup

/**
 * 功能总览独立页面：子菜单很长（全部功能开关+筛选），不再在设置主页
 * 内联展开撑长列表，单独成页、返回逐级回设置主页。开关存储与
 * [FeatureOverviewRows] 原样复用，不做第二套状态。
 */
@Composable
internal fun FeatureOverviewScreen(onBack: () -> Unit) {
    ScaffoldPage(title = "功能总览", onBack = onBack) {
        settingsGroup(key = "feature_overview", titleRes = null) {
            FeatureOverviewRows()
        }
    }
}
