package io.github.mangi.eta.agent.overlay.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 小球/贴边耳右下角徽标与虚拟屏信息片共用的目标应用图标（胶囊本体固定 Next 枫叶）。
 *
 * 包名来自虚拟屏快照或主屏前台窗口事件（见 CapsuleAppIconPolicy）；图标经
 * PackageManager.getApplicationIcon 在 IO 线程加载并按包名 LRU 缓存，
 * 应用切换时保留上一张图标直到新图标就绪，避免闪烁回阶段点；
 * 包名为空、应用不存在或加载失败时渲染 [fallback]（由调用方传入）。
 * QUERY_ALL_PACKAGES 已在清单中声明（应用发现需要），此处不新增权限。
 */
@Composable
internal fun CapsuleAppIcon(
    packageName: String?,
    size: Dp,
    phase: AgentOverlayPhase,
    accent: Color,
    modifier: Modifier = Modifier,
    showPhaseDot: Boolean = true,
    /** 小球右下角徽标形态：圆形裁剪 + 较粗描边，与中心枫叶拉开层级。 */
    circularBadge: Boolean = false,
    /** 徽标描边色（取小球表面色，像镶嵌环一样把徽标从枫叶上托起来）。 */
    badgeBorderColor: Color = Color.Unspecified,
    fallback: @Composable () -> Unit,
) {
    val bitmap = rememberCapsuleAppIcon(packageName)
    if (packageName.isNullOrBlank() || bitmap == null) {
        // 首次加载未完成也走 fallback；切换应用时 rememberCapsuleAppIcon 保留旧图，不会走到这里。
        Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) { fallback() }
        return
    }
    val iconShape = if (circularBadge) CircleShape else RoundedCornerShape(percent = 28)
    Box(modifier = modifier.size(size)) {
        Crossfade(targetState = bitmap, label = "capsule_app_icon") { icon ->
            Image(
                bitmap = icon,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(size)
                    .clip(iconShape)
                    .border(
                        width = if (circularBadge) 1.4.dp else 0.6.dp,
                        color = if (circularBadge && badgeBorderColor != Color.Unspecified) {
                            badgeBorderColor
                        } else {
                            MiuixTheme.colorScheme.onSurface.copy(alpha = 0.14f)
                        },
                        shape = iconShape,
                    ),
            )
        }
        if (showPhaseDot) {
            // 图标取代阶段指示后，用右下角小点保留运行/暂停/结束语义。
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        if (phase == AgentOverlayPhase.PAUSED) {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        } else {
                            accent
                        },
                        CircleShape,
                    )
                    .border(1.2.dp, MiuixTheme.colorScheme.background, CircleShape),
            )
        }
    }
}

/**
 * 按包名异步加载应用图标；切换包名期间返回上一张已加载图标（防闪烁），
 * 新包名确认加载失败则返回 null 交给 fallback，不长期展示错误应用的图标。
 */
@Composable
private fun rememberCapsuleAppIcon(packageName: String?): ImageBitmap? {
    val appContext = LocalContext.current.applicationContext
    var shown by remember { mutableStateOf<Pair<String, ImageBitmap>?>(null) }
    LaunchedEffect(packageName) {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) {
            shown = null
            return@LaunchedEffect
        }
        CapsuleAppIconCache.get(pkg)?.let { cached ->
            shown = pkg to cached
            return@LaunchedEffect
        }
        if (CapsuleAppIconCache.isKnownMissing(pkg)) {
            shown = null
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) { loadAppIconBitmap(appContext, pkg) }
        // 加载期间包名又切换时 LaunchedEffect 已取消旧协程，这里不会覆盖新包名结果。
        if (loaded != null) {
            CapsuleAppIconCache.put(pkg, loaded)
            shown = pkg to loaded
        } else {
            CapsuleAppIconCache.markMissing(pkg)
            shown = null
        }
    }
    return shown?.second
}

private fun loadAppIconBitmap(context: Context, packageName: String): ImageBitmap? {
    CapsuleAppIconCache.get(packageName)?.let { return it }
    val drawable = try {
        context.packageManager.getApplicationIcon(packageName)
    } catch (_: PackageManager.NameNotFoundException) {
        return null
    } catch (_: Exception) {
        return null
    }
    // 自适应图标按完整画布绘制，圆角由 Compose 侧统一裁剪（28%），与桌面图标观感一致。
    val bitmap = Bitmap.createBitmap(ICON_RENDER_PX, ICON_RENDER_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, ICON_RENDER_PX, ICON_RENDER_PX)
    drawable.draw(canvas)
    return bitmap.asImageBitmap()
}

private const val ICON_RENDER_PX = 144

/** 包名 -> 图标 LRU（上限 24）+ 已知缺失负缓存，避免未知包名反复打 PackageManager。 */
private object CapsuleAppIconCache {
    private const val MAX_ENTRIES = 24
    private val icons = object : LinkedHashMap<String, ImageBitmap>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>): Boolean =
            size > MAX_ENTRIES
    }
    private val missing = LinkedHashSet<String>()

    @Synchronized
    fun get(packageName: String): ImageBitmap? = icons[packageName]

    @Synchronized
    fun put(packageName: String, icon: ImageBitmap) {
        icons[packageName] = icon
        missing.remove(packageName)
    }

    @Synchronized
    fun isKnownMissing(packageName: String): Boolean = packageName in missing

    @Synchronized
    fun markMissing(packageName: String) {
        missing.add(packageName)
        while (missing.size > MAX_ENTRIES) {
            missing.remove(missing.first())
        }
    }
}
