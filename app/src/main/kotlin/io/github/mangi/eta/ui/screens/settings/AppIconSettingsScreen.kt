package io.github.mangi.eta.ui.screens.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.pane.PaneBrandIconSettings
import io.github.mangi.eta.ui.components.pane.notifyPaneIconChanged
import io.github.mangi.eta.ui.icon.CustomShortcutHelper
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import io.github.mangi.eta.ui.components.coui.Card
import top.yukonga.miuix.kmp.basic.Icon
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AppIconSettingsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showApplyConfirm by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var customBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var customScale by remember { mutableFloatStateOf(1f) }
    var customOffsetX by remember { mutableFloatStateOf(0f) }
    var customOffsetY by remember { mutableFloatStateOf(0f) }
    val draftPrefs = remember {
        context.getSharedPreferences("launcher_icon_draft", android.content.Context.MODE_PRIVATE)
    }
    val shortcutNameState = remember {
        TextFieldState(
            draftPrefs.getString("name", null)?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.app_name),
        )
    }
    // 选图/取景/改名即时落盘，重进页面恢复（2.0.5 真机反馈状态丢失修）
    LaunchedEffect(Unit) {
        val file = File(context.filesDir, "brand/custom_draft_icon.png")
        if (file.isFile) {
            val bmp = withContext(Dispatchers.IO) {
                runCatching { android.graphics.BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            }
            if (bmp != null) {
                customBitmap = bmp
                customScale = draftPrefs.getFloat("scale", 1f)
                customOffsetX = draftPrefs.getFloat("offset_x", 0f)
                customOffsetY = draftPrefs.getFloat("offset_y", 0f)
            }
        }
    }
    LaunchedEffect(shortcutNameState.text) {
        draftPrefs.edit().putString("name", shortcutNameState.text.toString()).apply()
    }

    val handleSelectedUri: (android.net.Uri?) -> Unit = { uri ->
        if (uri != null) {
            scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    CustomShortcutHelper.loadSquareShortcutBitmap(context, uri)
                }
                if (bmp != null) {
                    customBitmap = bmp
                    customScale = 1f
                    customOffsetX = 0f
                    customOffsetY = 0f
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = File(context.filesDir, "brand").apply { mkdirs() }
                            File(dir, "custom_draft_icon.png").outputStream().use { out ->
                                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                            }
                        }
                    }
                    draftPrefs.edit().putFloat("scale", 1f)
                        .putFloat("offset_x", 0f).putFloat("offset_y", 0f).apply()
                } else {
                    Toast.makeText(
                        context,
                        context.getString(R.string.app_icon_custom_load_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri -> handleSelectedUri(uri) }

    val fallbackPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri -> handleSelectedUri(uri) }

    ScaffoldPage(
        title = stringResource(R.string.app_icon_settings_title),
        onBack = onBack,
    ) {
        item(key = "icon_custom") {
            SmallTitle(text = stringResource(R.string.app_icon_custom_section))
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.app_icon_custom_pick_title),
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.app_icon_custom_pick_summary),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    // 取景框：整个预览面板都可手势——双指捏合缩放、单指拖动移动，
                    // 框内实时预览最终图标效果，确认后按取景结果生成。
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                            .pointerInput(customBitmap) {
                                if (customBitmap != null) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        customScale = (customScale * zoom).coerceIn(1f, 4f)
                                        val limit = 0.5f * customScale
                                        customOffsetX = (customOffsetX + pan.x / size.width)
                                            .coerceIn(-limit, limit)
                                        customOffsetY = (customOffsetY + pan.y / size.height)
                                            .coerceIn(-limit, limit)
                                        draftPrefs.edit()
                                            .putFloat("scale", customScale)
                                            .putFloat("offset_x", customOffsetX)
                                            .putFloat("offset_y", customOffsetY)
                                            .apply()
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = customBitmap
                        if (bmp != null) {
                            Box(
                                modifier = Modifier
                                    .size(112.dp)
                                    .clip(RoundedCornerShape(28.dp))
                                    .border(
                                        width = 1.dp,
                                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(28.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .matchParentSize()
                                        .graphicsLayer {
                                            scaleX = customScale
                                            scaleY = customScale
                                            translationX = customOffsetX * 112.dp.toPx()
                                            translationY = customOffsetY * 112.dp.toPx()
                                        },
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.AddPhotoAlternate,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.app_icon_custom_gesture_hint),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    // 桌面预览：图标 + 任意名字
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.app_icon_custom_preview),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            val bmp = customBitmap
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .matchParentSize()
                                        .graphicsLayer {
                                            scaleX = customScale
                                            scaleY = customScale
                                            translationX = customOffsetX * 64.dp.toPx()
                                            translationY = customOffsetY * 64.dp.toPx()
                                        },
                                )
                            }
                        }
                        Text(
                            text = shortcutNameState.text.toString().ifBlank { "Next" },
                            style = MiuixTheme.textStyles.footnote1,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassTextField(
                        state = shortcutNameState,
                        label = stringResource(R.string.app_icon_custom_name_hint),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            text = stringResource(R.string.app_icon_pick_from_gallery),
                            onClick = {
                                photoPicker.launch(
                                    PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly,
                                    ),
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            text = stringResource(R.string.app_icon_pick_fallback),
                            onClick = { fallbackPicker.launch(arrayOf("image/*")) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    TextButton(
                        text = if (applying) "正在应用…" else "应用为主图标（root）",
                        enabled = customBitmap != null && !applying,
                        onClick = { showApplyConfirm = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "真换桌面主图标和名字，不改桌面数据库。需先在 LSPosed 里把系统桌面" +
                            "勾进 Next 模块作用域；应用后会重启桌面一次。恢复默认随时可点。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    TextButton(
                        text = stringResource(R.string.app_icon_custom_pin_action) + "（备用）",
                        enabled = customBitmap != null,
                        onClick = {
                            val bmp = customBitmap ?: return@TextButton
                            val rendered = renderTransformedIcon(
                                bmp, customScale, customOffsetX, customOffsetY,
                            )
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    val dir = File(context.filesDir, "brand").apply { mkdirs() }
                                    val target = File(dir, "custom_shortcut_icon.png")
                                    target.outputStream().use { out ->
                                        rendered.compress(Bitmap.CompressFormat.PNG, 100, out)
                                    }
                                    PaneBrandIconSettings.save(target.absolutePath, 1f, 0f, 0f)
                                    notifyPaneIconChanged()
                                }
                            }
                            val ok = CustomShortcutHelper.pinCustomShortcut(
                                context,
                                shortcutNameState.text.toString(),
                                rendered,
                            )
                            Toast.makeText(
                                context,
                                context.getString(
                                    if (ok) R.string.app_icon_custom_pin_sent
                                    else R.string.app_icon_custom_pin_unsupported,
                                ),
                                Toast.LENGTH_LONG,
                            ).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        text = stringResource(R.string.app_icon_custom_restore),
                        enabled = !applying,
                        onClick = {
                            customBitmap = null
                            customScale = 1f
                            customOffsetX = 0f
                            customOffsetY = 0f
                            shortcutNameState.edit {
                                replace(0, length, context.getString(R.string.app_name))
                            }
                            PaneBrandIconSettings.reset()
                            notifyPaneIconChanged()
                            draftPrefs.edit().clear().apply()
                            runCatching {
                                File(context.filesDir, "brand/custom_draft_icon.png").delete()
                            }
                            applying = true
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    writeLauncherIconConfig(context, enabled = false, name = "", pngB64 = "")
                                }
                                applying = false
                                Toast.makeText(
                                    context,
                                    if (ok) "已恢复默认图标和名字，桌面重启后生效"
                                    else "恢复失败：LSPosed 未连接，请确认模块已启用",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        item(key = "icon_selfcheck") {
            SmallTitle(text = "生效自检")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                val remote = remember(applying) { Prefs.remotePreferencesForUi(EtaApp.serviceInstance) }
                val cfgEnabled = remote?.getBoolean(Prefs.Keys.LAUNCHER_ICON_ENABLED, false) ?: false
                val cfgName = remote?.getString(Prefs.Keys.LAUNCHER_ICON_NAME, "") ?: ""
                val cfgPng = remote?.getString(Prefs.Keys.LAUNCHER_ICON_PNG_B64, "")?.length ?: 0
                val launchers = remember {
                    listOf("com.android.launcher", "com.oplus.launcher").filter { pkg ->
                        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "LSPosed 连接：" + if (EtaApp.serviceInstance != null) "已连接" else "未连接（模块未启用或未重启）",
                        style = MiuixTheme.textStyles.footnote1,
                    )
                    Text(
                        text = "配置写入：" + when {
                            remote == null -> "无法读取"
                            cfgEnabled && cfgPng > 0 -> "已写入（名字「$cfgName」，图片 ${cfgPng / 1024}KB）"
                            else -> "未应用（先选图点应用为主图标）"
                        },
                        style = MiuixTheme.textStyles.footnote1,
                    )
                    Text(
                        text = "系统桌面包：" + if (launchers.isEmpty()) "未找到" else launchers.joinToString("、"),
                        style = MiuixTheme.textStyles.footnote1,
                    )
                    Text(
                        text = "作用域请在 LSPosed 里确认系统桌面已勾选；勾选后需重启桌面或手机，图标缓存才会刷新。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }

    GlassDialog(
        show = showApplyConfirm,
        backdrop = currentGlassOverlayBackdrop(),
        title = "应用为主图标？",
        summary = "将通过 LSPosed 桌面 Hook 把 Next 桌面主图标换成所选图片、名字改成所填名字，" +
            "并用 root 重启桌面一次（桌面会闪一下）。不改桌面数据库，其他图标不受影响；" +
            "应用前会备份当前配置，点恢复默认即可还原。" +
            "请先确认已在 LSPosed 里把系统桌面勾进 Next 模块作用域。",
        onDismissRequest = { showApplyConfirm = false },
    ) {
        DialogActions(
            confirmText = "确认应用",
            onCancel = { showApplyConfirm = false },
            onConfirm = {
                showApplyConfirm = false
                val bmp = customBitmap ?: return@DialogActions
                val rendered = renderTransformedIcon(
                    bmp, customScale, customOffsetX, customOffsetY,
                )
                val name = shortcutNameState.text.toString().trim()
                applying = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = File(context.filesDir, "brand").apply { mkdirs() }
                            val target = File(dir, "custom_shortcut_icon.png")
                            target.outputStream().use { out ->
                                rendered.compress(Bitmap.CompressFormat.PNG, 100, out)
                            }
                            PaneBrandIconSettings.save(target.absolutePath, 1f, 0f, 0f)
                            notifyPaneIconChanged()
                            val scaled = Bitmap.createScaledBitmap(rendered, 192, 192, true)
                            val bytes = java.io.ByteArrayOutputStream().also { out ->
                                scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
                            }.toByteArray()
                            val b64 = android.util.Base64.encodeToString(
                                bytes, android.util.Base64.NO_WRAP,
                            )
                            writeLauncherIconConfig(
                                context, enabled = true, name = name, pngB64 = b64,
                            )
                        }.getOrDefault(false)
                    }
                    applying = false
                    Toast.makeText(
                        context,
                        if (result) "已应用为主图标，桌面重启后生效"
                        else "应用失败：LSPosed 未连接或 root 未授权，已保留原图标",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            },
        )
    }
}

/** 按取景框缩放/偏移把原图渲染成 256px 方形图标，与预览效果一致。 */
private fun renderTransformedIcon(
    src: Bitmap,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
): Bitmap {
    val size = 256
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val dst = size * scale.coerceIn(1f, 4f)
    val left = (size - dst) / 2f + offsetX * size
    val top = (size - dst) / 2f + offsetY * size
    canvas.drawBitmap(
        src,
        null,
        RectF(left, top, left + dst, top + dst),
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
    )
    return out
}

/**
 * 写桌面主图标配置到 LSPosed remote prefs 并 root 重启桌面（2.0.2）。
 * 写前备份旧配置到本地 prefs；失败返回 false 不动现状。
 */
private fun writeLauncherIconConfig(
    context: android.content.Context,
    enabled: Boolean,
    name: String,
    pngB64: String,
): Boolean {
    val remote = Prefs.remotePreferencesForUi(EtaApp.serviceInstance) ?: return false
    val backup = context.getSharedPreferences("launcher_icon_backup", android.content.Context.MODE_PRIVATE)
    backup.edit()
        .putBoolean("enabled", remote.getBoolean(Prefs.Keys.LAUNCHER_ICON_ENABLED, false))
        .putString("name", remote.getString(Prefs.Keys.LAUNCHER_ICON_NAME, ""))
        .putString("png_b64", remote.getString(Prefs.Keys.LAUNCHER_ICON_PNG_B64, ""))
        .apply()
    val committed = runCatching {
        remote.edit()
            .putBoolean(Prefs.Keys.LAUNCHER_ICON_ENABLED, enabled)
            .putString(Prefs.Keys.LAUNCHER_ICON_NAME, name)
            .putString(Prefs.Keys.LAUNCHER_ICON_PNG_B64, pngB64)
            .commit()
    }.getOrDefault(false)
    if (!committed) return false
    restartLauncherWithRoot()
    return true
}

/** root 重启系统桌面让新图标/名字生效；失败不影响配置，桌面下次重启也会生效。 */
private fun restartLauncherWithRoot() {
    runCatching {
        val process = ProcessBuilder(
            RootAccess.suBinary(), "-c",
            "am force-stop com.android.launcher; am force-stop com.oplus.launcher",
        ).redirectErrorStream(true).start()
        process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)
    }
}
