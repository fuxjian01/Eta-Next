package io.github.mangi.eta.ui.screens.settings

import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.mangi.eta.agent.imagegen.ImageGenClient
import io.github.mangi.eta.agent.imagegen.ImageGenException
import io.github.mangi.eta.agent.imagegen.ImageGenRequest
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.ImageGenAspectRatio
import io.github.mangi.eta.data.repository.AppearanceSettingsRepository
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.chat.DollCustomStore
import io.github.mangi.eta.ui.components.chat.DollPackException
import io.github.mangi.eta.ui.components.chat.DollState
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.SmallTitle
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「外观 → Next 形象 → 更换形象」子页（2.1.9 子任务 D）。
 *
 * 形象图 / 各状态动画 / 形象包导入导出 / 恢复默认都在这里；
 * 名字与长按玩偶改名同源（AppearanceSettings.dollName），两边改一处另一处即时跟随。
 * COUI 分组白卡（阴影沿用余额胶囊同款，见 coui Card），子项收在本母选项内。
 */
@Composable
internal fun DollCustomSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appearance = LocalAppearanceSettings.current
    val revision by DollCustomStore.revision.collectAsState()
    var busyText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var previewState by remember { mutableStateOf<DollState?>(null) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var showAiDialog by remember { mutableStateOf(false) }
    var pendingAnimationState by remember { mutableStateOf<DollState?>(null) }

    fun toast(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    /** 统一跑 IO 操作：忙碌提示 + 人话报错，成功后 toast。 */
    fun runIo(busy: String, success: String, block: suspend () -> Unit) {
        if (busyText != null) return
        busyText = busy
        errorText = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                toast(success)
            } catch (error: DollPackException) {
                errorText = error.message
            } catch (error: ImageGenException) {
                errorText = error.message
            } catch (error: Exception) {
                errorText = "操作失败，再试一次（${error.javaClass.simpleName}）"
            } finally {
                busyText = null
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            runIo("正在换形象…", "已换上新形象") {
                DollCustomStore.importImageFromUri(context, uri)
            }
        }
    }
    val packImporter = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runIo("正在导入形象包…", "形象包导入成功") {
                val packName = DollCustomStore.importPack(context, uri)
                AppearanceSettingsRepository.update { it.copy(dollName = packName) }
            }
        }
    }
    val packExporter = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            val name = appearance.dollName
            runIo("正在导出形象包…", "形象包已导出") {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: throw DollPackException("打不开保存位置，换个位置再试")
                output.use { DollCustomStore.exportPack(context, name, it) }
            }
        }
    }
    val animationImporter = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val state = pendingAnimationState
        pendingAnimationState = null
        if (uri != null && state != null) {
            val label = DollCustomStore.stateLabels.first { it.first == state }.second
            runIo("正在导入「$label」动画…", "「$label」动画已换上") {
                DollCustomStore.importAnimationFromUri(context, state, uri)
            }
        }
    }

    ScaffoldPage(title = "更换形象", onBack = onBack) {
        item(key = "doll_preview") {
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 预览圆圈：白底 + 余额胶囊同款阴影，与对话页玩偶同形态。
                    Box(
                        modifier = Modifier
                            .size(104.dp)
                            .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                            .balanceCapsuleDropShadow(cornerRadius = 52.dp, elevationDp = 6f)
                            .clip(CircleShape)
                            .background(Color.White),
                    ) {
                        DollStatePreview(state = DollState.Idle, revision = revision)
                    }
                    Text(
                        text = appearance.dollName.ifBlank { "Next" },
                        style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val hasCustom = remember(revision) {
                        DollCustomStore.hasAnyCustom(context)
                    }
                    val status = busyText ?: errorText
                        ?: if (hasCustom) "当前是自定义形象" else "当前是默认形象"
                    Text(
                        text = status,
                        style = MiuixTheme.textStyles.footnote1,
                        color = if (errorText != null && busyText == null) {
                            MiuixTheme.colorScheme.error
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                    )
                }
            }
        }

        item(key = "doll_name") {
            SmallTitle(text = "名字")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                val nameState = remember(appearance.dollName) {
                    TextFieldState(appearance.dollName)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassTextField(
                        state = nameState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "玩偶名字（清空恢复默认）",
                        modifier = Modifier.weight(1f),
                    )
                    DollChipButton(text = "保存", primary = true) {
                        val name = nameState.text.toString().trim().take(12)
                        scope.launch {
                            AppearanceSettingsRepository.update { it.copy(dollName = name) }
                            toast(if (name.isEmpty()) "已恢复默认名字" else "名字已保存")
                        }
                    }
                }
            }
        }

        item(key = "doll_replace") {
            SmallTitle(text = "换形象")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                ArrowPreference(
                    title = "选图换形象",
                    summary = "从相册选一张图，各状态先显示这张图",
                    onClick = {
                        imagePicker.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly,
                            ),
                        )
                    },
                )
                ArrowPreference(
                    title = "AI 生图换形象",
                    summary = "用已配置的生图供应商生成新形象",
                    onClick = {
                        if (busyText != null) return@ArrowPreference
                        errorText = null
                        scope.launch {
                            val config = runCatching {
                                ImageGenSettingsRepository.resolveRuntimeConfig(context)
                            }.getOrNull()
                            val hint = when {
                                config == null || !config.enabled ->
                                    "还没开启 AI 生图。去「设置 → 多模态 → AI 生图」打开开关、" +
                                        "填好供应商后，再回来生成形象"
                                config.apiKey.isBlank() ->
                                    "AI 生图还没填 API Key（或没关联供应商）。" +
                                        "去「设置 → 多模态 → AI 生图」填好后再来"
                                config.model.isBlank() || config.baseUrl.isBlank() ->
                                    "AI 生图的模型或接口地址还没填全。" +
                                        "去「设置 → 多模态 → AI 生图」检查后再来"
                                else -> null
                            }
                            if (hint != null) errorText = hint else showAiDialog = true
                        }
                    },
                )
                ArrowPreference(
                    title = "导入形象包",
                    summary = "导入 zip 形象包（图片、各状态动画和名字）",
                    onClick = {
                        packImporter.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/octet-stream",
                            ),
                        )
                    },
                )
                ArrowPreference(
                    title = "导出形象包",
                    summary = "把当前形象打包成 zip，可分享或备份",
                    onClick = {
                        val name = appearance.dollName
                        packExporter.launch(
                            if (name.isBlank()) "Next形象包.zip" else "Next形象包-$name.zip",
                        )
                    },
                )
                ArrowPreference(
                    title = "恢复默认形象",
                    summary = "清掉自定义图片、动画和名字",
                    onClick = { showRestoreConfirm = true },
                )
            }
        }

        item(key = "doll_animations") {
            SmallTitle(text = "各状态动画")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                val hasImage = remember(revision) {
                    DollCustomStore.imageFile(context) != null
                }
                DollCustomStore.stateLabels.forEach { (state, label) ->
                    val hasCustom = remember(revision, state) {
                        DollCustomStore.animationFile(context, state) != null
                    }
                    BasicComponent(
                        title = label,
                        summary = when {
                            hasCustom -> "已自定义动画"
                            hasImage -> "显示形象图"
                            else -> "默认动画"
                        },
                        endActions = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                DollChipButton(text = "预览") { previewState = state }
                                DollChipButton(text = "导入") {
                                    pendingAnimationState = state
                                    animationImporter.launch(arrayOf("video/mp4"))
                                }
                                if (hasCustom) {
                                    DollChipButton(text = "恢复") {
                                        runIo("正在恢复…", "「$label」已恢复默认") {
                                            DollCustomStore.clearAnimation(context, state)
                                        }
                                    }
                                }
                            }
                        },
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // 状态动画预览：循环播放当前生效画面（自定义动画 / 形象图 / 默认动画）。
    previewState?.let { state ->
        val label = DollCustomStore.stateLabels.first { it.first == state }.second
        GlassDialog(
            show = true,
            backdrop = currentGlassOverlayBackdrop(),
            title = "$label 预览",
            onDismissRequest = { previewState = null },
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(180.dp)
                        .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                        .balanceCapsuleDropShadow(cornerRadius = 90.dp, elevationDp = 6f)
                        .clip(CircleShape)
                        .background(Color.White),
                ) {
                    DollStatePreview(state = state, revision = revision)
                }
                DialogActions(
                    confirmText = "关闭",
                    onCancel = { previewState = null },
                    onConfirm = { previewState = null },
                )
            }
        }
    }

    if (showAiDialog) {
        val promptState = remember { TextFieldState("") }
        GlassDialog(
            show = true,
            backdrop = currentGlassOverlayBackdrop(),
            title = "AI 生图换形象",
            onDismissRequest = { showAiDialog = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "描述你想要的形象，会生成一张方形图换上（各状态先显示这张图）。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                GlassTextField(
                    state = promptState,
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 4),
                    label = "比如：一只戴红围巾的圆滚滚小猫",
                    modifier = Modifier.fillMaxWidth(),
                )
                DialogActions(
                    confirmText = "生成并换上",
                    onCancel = { showAiDialog = false },
                    onConfirm = {
                        val userPrompt = promptState.text.toString().trim()
                        showAiDialog = false
                        runIo("正在生成形象…", "已换上 AI 生成的形象") {
                            val config = ImageGenSettingsRepository
                                .resolveRuntimeConfig(context)
                            if (!config.isReady) {
                                throw DollPackException(
                                    "AI 生图还没配置好，去「设置 → 多模态 → AI 生图」填好后再来",
                                )
                            }
                            val prompt = (userPrompt.ifBlank {
                                "A cute round mascot character"
                            }) + ". Square 1:1 mascot character portrait, centered, " +
                                "full body, clean pure white background, no text, no watermark."
                            val outputs = ImageGenClient.generate(
                                config = config,
                                request = ImageGenRequest(
                                    prompt = prompt,
                                    aspectRatio = ImageGenAspectRatio.RATIO_1_1,
                                    resolution = config.effectiveDefaultResolution,
                                    count = 1,
                                ),
                                runController = AgentRunController(),
                            )
                            val first = outputs.firstOrNull()
                                ?: throw DollPackException("这次没生成出图片，再试一次")
                            DollCustomStore.importImageBytes(context, first.bytes)
                        }
                    },
                )
            }
        }
    }

    if (showRestoreConfirm) {
        GlassDialog(
            show = true,
            backdrop = currentGlassOverlayBackdrop(),
            title = "恢复默认形象？",
            onDismissRequest = { showRestoreConfirm = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "自定义图片、各状态动画和名字都会清掉，回到默认玩偶。想留备份可先导出形象包。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                DialogActions(
                    confirmText = "恢复默认",
                    destructive = true,
                    onCancel = { showRestoreConfirm = false },
                    onConfirm = {
                        showRestoreConfirm = false
                        runIo("正在恢复默认…", "已恢复默认形象") {
                            DollCustomStore.clearAll(context)
                            AppearanceSettingsRepository.update { it.copy(dollName = "") }
                        }
                    },
                )
            }
        }
    }
}

/** 行尾小按钮（预览/导入/恢复/保存），COUI 浅色胶囊形态。 */
@Composable
private fun DollChipButton(
    text: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val primaryColor = MiuixTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (primary) primaryColor.copy(alpha = 0.14f)
                else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
            color = if (primary) primaryColor else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/**
 * 某状态当前生效画面预览：自定义动画 > 形象图 > 默认动画，循环静音播放。
 * 填满父容器（调用方负责圆形裁剪与白底）。
 */
@Composable
private fun DollStatePreview(state: DollState, revision: Long) {
    val context = LocalContext.current
    val customAnim = remember(revision, state) {
        DollCustomStore.animationFile(context, state)
    }
    val customImage = remember(revision) { DollCustomStore.imageFile(context) }
    if (customAnim == null && customImage != null) {
        val bitmap = remember(customImage.absolutePath, revision) {
            runCatching {
                BitmapFactory.decodeFile(customImage.absolutePath)
            }.getOrNull()
        }
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            return
        }
    }
    DollVideoPreview(customFile = customAnim, assetPath = state.assetPath)
}

@Composable
private fun DollVideoPreview(customFile: File?, assetPath: String) {
    val context = LocalContext.current
    val player = remember(customFile?.absolutePath, customFile?.lastModified(), assetPath) {
        MediaPlayer()
    }
    var surface by remember(player) { mutableStateOf<Surface?>(null) }
    DisposableEffect(player) {
        player.setVolume(0f, 0f)
        player.isLooping = true
        player.setOnPreparedListener { it.start() }
        player.setOnErrorListener { _, _, _ -> true }
        onDispose {
            runCatching { player.stop() }
            player.release()
        }
    }
    DisposableEffect(player, surface) {
        val target = surface
        if (target != null) {
            runCatching {
                player.reset()
                player.setSurface(target)
                if (customFile != null) {
                    player.setDataSource(customFile.absolutePath)
                } else {
                    context.assets.openFd(assetPath).use { fd ->
                        player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                    }
                }
                player.isLooping = true
                player.setVolume(0f, 0f)
                player.prepareAsync()
            }
        }
        onDispose { }
    }
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                isClickable = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        texture: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        surface = Surface(texture)
                    }

                    override fun onSurfaceTextureSizeChanged(
                        texture: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) = Unit

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        runCatching { player.setSurface(null) }
                        surface = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}
