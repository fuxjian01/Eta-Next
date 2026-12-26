package io.github.mangi.eta.ui.components.pane

import android.content.Context
import top.yukonga.miuix.kmp.basic.Button
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.nextai.rememberNextAiHaptics
import java.io.File
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 侧栏左上角的圆形图标：默认显示应用图标，可换成任意图片，并支持缩放、平移与恢复默认。
 *
 * 设置保存在本地偏好里（图片路径、缩放、偏移），换图后立即生效，不用重启。
 */

/**
 * 按目标边长安全解码图片：先读尺寸做降采样，避免大图（相机原图）直接解码导致 OOM 闪退。
 * 解码失败返回 null，界面回落到默认应用图标。
 */
internal fun loadScaledBitmap(path: String, targetPx: Int): android.graphics.Bitmap? = runCatching {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
        sample *= 2
    }
    android.graphics.BitmapFactory.decodeFile(
        path,
        android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        },
    )
}.getOrNull()

/** 侧栏图标变更信号：换图、缩放、拖动、恢复默认都递增，主图标据此立即重读设置。 */
private val paneIconRevision = androidx.compose.runtime.mutableStateOf(0)

internal fun notifyPaneIconChanged() {
    paneIconRevision.value++
}

internal object PaneBrandIconSettings {
    private const val KEY_PATH = "nextai_pane_brand_icon_path"
    private const val KEY_SCALE = "nextai_pane_brand_icon_scale"
    private const val KEY_OFFSET_X = "nextai_pane_brand_icon_offset_x"
    private const val KEY_OFFSET_Y = "nextai_pane_brand_icon_offset_y"

    fun imagePath(): String? =
        Prefs.localAgentPreferences()?.getString(KEY_PATH, null)?.takeIf { it.isNotBlank() }

    fun scale(): Float = Prefs.localAgentPreferences()?.getFloat(KEY_SCALE, 1f) ?: 1f

    fun offsetX(): Float = Prefs.localAgentPreferences()?.getFloat(KEY_OFFSET_X, 0f) ?: 0f

    fun offsetY(): Float = Prefs.localAgentPreferences()?.getFloat(KEY_OFFSET_Y, 0f) ?: 0f

    fun save(path: String?, scale: Float, offsetX: Float, offsetY: Float) {
        Prefs.localAgentPreferences()?.edit()?.apply {
            if (path.isNullOrBlank()) remove(KEY_PATH) else putString(KEY_PATH, path)
            putFloat(KEY_SCALE, scale)
            putFloat(KEY_OFFSET_X, offsetX)
            putFloat(KEY_OFFSET_Y, offsetY)
        }?.apply()
    }

    /** 恢复默认：清掉自定义图与变换。 */
    fun reset() {
        Prefs.localAgentPreferences()?.edit()?.apply {
            remove(KEY_PATH)
            putFloat(KEY_SCALE, 1f)
            putFloat(KEY_OFFSET_X, 0f)
            putFloat(KEY_OFFSET_Y, 0f)
        }?.apply()
    }

    /** 把选中的图片复制到应用私有目录，避免原图被删后图标丢失。 */
    fun importImage(context: Context, uri: android.net.Uri): String? = runCatching {
        val dir = File(context.filesDir, "brand").apply { mkdirs() }
        val target = File(dir, "pane_icon_${System.currentTimeMillis()}.img")
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: return@runCatching null
        target.absolutePath
    }.getOrNull()
}

/**
 * 圆形品牌图标本体：直径与右侧「新建对话」按钮一致。
 * 图片按设置缩放、平移，超出圆形范围的部分被裁掉。
 */
@Composable
internal fun PaneBrandIconButton(
    diameter: Dp,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    // 跟随全局版本号：设置面板一改，这里立刻重读，不需要重开软件。
    val revision = paneIconRevision.value
    val path = remember(revision) { PaneBrandIconSettings.imagePath() }
    val scale = remember(revision) { PaneBrandIconSettings.scale() }
    val offsetX = remember(revision) { PaneBrandIconSettings.offsetX() }
    val offsetY = remember(revision) { PaneBrandIconSettings.offsetY() }
    // 偏移是在 132dp 预览圆里拖出来的，换算到实际直径才不会“拖到哪偏到哪”。
    val previewPx = with(androidx.compose.ui.platform.LocalDensity.current) { 132.dp.toPx() }
    val actualPx = with(androidx.compose.ui.platform.LocalDensity.current) { diameter.toPx() }
    val offsetRatio = if (previewPx > 0f) actualPx / previewPx else 1f

    val border = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    Box(
        modifier = modifier
            .size(diameter)
            // 圆形裁切，不再垫底色：避免图标透明留白处透出深色背景看起来像“四角黑边”。
            .clip(CircleShape)
            .border(0.5.dp, border, CircleShape)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        val current = path
        if (current != null && File(current).exists()) {
            Image(
                painter = remember(current) {
                    androidx.compose.ui.graphics.painter.BitmapPainter(
                        loadScaledBitmap(current, 256)?.asImageBitmap()
                            ?: android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
                                .asImageBitmap(),
                    )
                },
                contentDescription = stringResource(R.string.nextai_pane_icon_change),
                // 放大到铺满圆形，裁掉自适应图标自带的透明安全边。
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.32f * scale
                        scaleY = 1.32f * scale
                        translationX = offsetX * offsetRatio
                        translationY = offsetY * offsetRatio
                    },
            )
        } else {
            Image(
                painter = painterResource(R.mipmap.nextai_brand_icon),
                contentDescription = stringResource(R.string.nextai_pane_icon_change),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX * offsetRatio
                        translationY = offsetY * offsetRatio
                    },
            )
        }
    }
}

/**
 * 图标编辑面板：换图、缩放、拖动位置、恢复默认。
 * 拖动与缩放在预览圆里直接操作，实时写回设置。
 */
@Composable
internal fun PaneBrandIconEditorSheet(
    show: Boolean,
    onDismissRequest: () -> Unit,
    onChanged: () -> Unit,
) {
    if (!show) return
    val context = LocalContext.current
    val haptics = rememberNextAiHaptics()
    var path by remember { mutableStateOf(PaneBrandIconSettings.imagePath()) }
    var scale by remember { mutableFloatStateOf(PaneBrandIconSettings.scale()) }
    var offsetX by remember { mutableFloatStateOf(PaneBrandIconSettings.offsetX()) }
    var offsetY by remember { mutableFloatStateOf(PaneBrandIconSettings.offsetY()) }

    val pickLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            PaneBrandIconSettings.importImage(context, uri)?.let { saved ->
                path = saved
                scale = 1f
                offsetX = 0f
                offsetY = 0f
                PaneBrandIconSettings.save(saved, scale, offsetX, offsetY)
                notifyPaneIconChanged()
                onChanged()
            }
        }
    }

    GlassBottomSheet(
        show = true,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.nextai_pane_icon_title),
        onDismissRequest = onDismissRequest,
    ) { contentPadding ->
        fun persistTransform() {
            PaneBrandIconSettings.save(path, scale, offsetX, offsetY)
            notifyPaneIconChanged()
            onChanged()
        }
        // 1.5.8：整个面板双指捏合缩放、单指拖动位置，不只预览圆
        // （按键点按不受影响：变换手势超过触摸阈值才接管）。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(path) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(0.4f, 3f)
                        offsetX = (offsetX + pan.x).coerceIn(-66f, 66f)
                        offsetY = (offsetY + pan.y).coerceIn(-66f, 66f)
                        persistTransform()
                    }
                }
                .padding(contentPadding)
                .padding(horizontal = 20.dp)
                .padding(top = 8.dp, bottom = 24.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(132.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .border(1.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                val current = path
                if (current != null && File(current).exists()) {
                    Image(
                        painter = remember(current) {
                            androidx.compose.ui.graphics.painter.BitmapPainter(
                                loadScaledBitmap(current, 384)?.asImageBitmap()
                                    ?: android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
                                        .asImageBitmap(),
                            )
                        },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                // 与侧栏实际图标同一套变换：同倍率、同直径比例，取景框与成品一致。
                                scaleX = 1.32f * scale
                                scaleY = 1.32f * scale
                                translationX = offsetX
                                translationY = offsetY
                            },
                    )
                } else {
                    Image(
                        painter = painterResource(R.mipmap.nextai_brand_icon),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offsetX
                                translationY = offsetY
                            },
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.nextai_pane_icon_hint),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Spacer(modifier = Modifier.height(12.dp))
            // 两个动作并排同一行：左边换图，右边恢复默认。
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        haptics.click()
                        pickLauncher.launch(
                            androidx.activity.result.PickVisualMediaRequest(
                                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.nextai_pane_icon_change), style = MiuixTheme.textStyles.button)
                }
                Button(
                    onClick = {
                        haptics.click()
                        PaneBrandIconSettings.reset()
                        path = null
                        scale = 1f
                        offsetX = 0f
                        offsetY = 0f
                        notifyPaneIconChanged()
                        onChanged()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.nextai_pane_icon_reset), style = MiuixTheme.textStyles.button)
                }
            }
        }
    }
}
