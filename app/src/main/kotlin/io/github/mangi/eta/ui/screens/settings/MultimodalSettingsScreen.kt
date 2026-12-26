package io.github.mangi.eta.ui.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.nextai.settingsGroup
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.screens.videogen.VideoGenSettingsHost

/**
 * 多模态独立页面：生图入口 + 图片理解桥 + 生视频表单都很长，
 * 不再在设置主页下拉展开，单独成页、返回逐级回设置主页。
 * 各开关存储原样复用，不做第二套状态。
 */
@Composable
internal fun MultimodalSettingsScreen(
    onBack: () -> Unit,
    onNavigate: (AppRoute) -> Unit,
) {
    ScaffoldPage(title = "多模态", onBack = onBack) {
        settingsGroup(key = "multimodal", titleRes = null) {
            ArrowPreference(
                title = stringResource(R.string.image_gen_settings_title),
                summary = stringResource(R.string.settings_row_summary_imagegen),
                
                onClick = { onNavigate(AppRoute.ImageGenSettings) },
            )
            VisionBridgeSettingsRows()
            VideoGenSettingsHost()
        }
    }
}
