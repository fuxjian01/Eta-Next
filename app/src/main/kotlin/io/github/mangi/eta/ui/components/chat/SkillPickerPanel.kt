package io.github.mangi.eta.ui.components.chat

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import io.github.mangi.eta.agent.skill.SkillIndexEntry
import io.github.mangi.eta.agent.skill.SkillRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 单个技能键入文本：/技能名称 + 空格，可直接接着写需求。 */
internal fun skillInvokeText(name: String): String = "/${name.trim()} "

/** 多选确认键入文本：/甲、/乙、/丙 + 空格，中间以「、」隔开。 */
internal fun skillInvokeText(names: List<String>): String =
    names.map { it.trim() }.filter { it.isNotEmpty() }
        .joinToString("、") { "/$it" } + if (names.isEmpty()) "" else " "

/** 技能分类：优先 metadata 声明，否则按名称/介绍关键词归类。 */
internal fun skillCategory(skill: SkillIndexEntry): String {
    skill.metadata["category"]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val text = (skill.name + " " + skill.description).lowercase()
    return when {
        listOf("code", "代码", "编程", "开发", "debug", "git", "android", "前端", "后端", "测试")
            .any { it in text } -> "开发"
        listOf("写", "文案", "翻译", "总结", "文档", "报告", "ppt", "演示")
            .any { it in text } -> "写作"
        listOf("数据", "分析", "表格", "excel", "统计", "图表")
            .any { it in text } -> "数据"
        listOf("设计", "ui", "图片", "视觉", "图标", "配色")
            .any { it in text } -> "设计"
        listOf("搜索", "研究", "调研", "浏览", "网页")
            .any { it in text } -> "研究"
        else -> "其他"
    }
}

/** 短简介：取第一句并截断，面板加宽后两行能显示更多（2.1.1 上限 42→84 字）。 */
internal fun skillShortIntro(description: String): String {
    val first = description.trim().substringBefore("。").substringBefore(". ").trim()
    return if (first.length > 84) first.take(84) + "…" else first
}

private const val SKILL_PICKER_PREFS = "skill_picker"
private const val KEY_FAVORITES = "favorites"
private const val KEY_RECENT = "recent"
private const val KEY_PINNED = "pinned"

/** 置顶优先排序：置顶按置顶顺序排最前，其余保持原顺序（分类/搜索同样适用）。 */
internal fun <T> sortPinnedFirst(items: List<T>, pinnedIds: List<String>, idOf: (T) -> String): List<T> {
    if (pinnedIds.isEmpty()) return items
    val order = pinnedIds.withIndex().associate { it.value to it.index }
    return items.sortedWith(compareBy { order[idOf(it)] ?: Int.MAX_VALUE })
}

internal fun decodeSkillPickerIdList(raw: String?): List<String> =
    raw.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

internal fun encodeSkillPickerIdList(ids: List<String>): String =
    ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")

/** 右滑置顶切换：新置顶排最前，再次右滑取消；纯函数供单测覆盖写入前状态。 */
internal fun togglePinnedSkillId(pinned: List<String>, skillId: String): List<String> =
    if (skillId in pinned) pinned - skillId else listOf(skillId) + pinned

// 右滑直达置顶参数（2.1.9 定版）：不再露出置顶按钮，右滑行程过
// 72dp 阈值松手直接置顶/取消置顶，未过回弹；阈值内 1:1 跟手，
// 超过阈值后超出部分橡皮筋 0.45；回弹与重排共用同一弹簧。
internal const val SKILL_SWIPE_TRIGGER_THRESHOLD_DP = 72f
internal const val SKILL_SWIPE_RUBBER_BAND_FACTOR = 0.45f
internal const val SKILL_SWIPE_SPRING_STIFFNESS = 439f
internal const val SKILL_SWIPE_SPRING_DAMPING_RATIO = 0.85f

/**
 * 手指行程 → 行视觉位移：阈值内 1:1 跟手，超过阈值后超出部分
 * 只走 0.45 倍（橡皮筋）。触发按手指行程判定，不按视觉位移。
 */
internal fun skillSwipeVisualOffsetPx(rawPx: Float, thresholdPx: Float): Float = when {
    rawPx <= 0f -> 0f
    rawPx <= thresholdPx -> rawPx
    else -> thresholdPx + (rawPx - thresholdPx) * SKILL_SWIPE_RUBBER_BAND_FACTOR
}

/** 视觉位移 → 等效手指行程（回弹中再次抓起时还原坐标不跳位）。 */
internal fun skillSwipeRawFromVisualPx(visualPx: Float, thresholdPx: Float): Float = when {
    visualPx <= 0f -> 0f
    visualPx <= thresholdPx -> visualPx
    else -> thresholdPx + (visualPx - thresholdPx) / SKILL_SWIPE_RUBBER_BAND_FACTOR
}

/** 松手触发：行程严格超过阈值才置顶/取消置顶，否则回弹不触发。 */
internal fun skillSwipeArmed(rawPx: Float, thresholdPx: Float): Boolean =
    rawPx > thresholdPx

private fun loadIdList(context: Context, key: String): List<String> =
    decodeSkillPickerIdList(
        context.getSharedPreferences(SKILL_PICKER_PREFS, Context.MODE_PRIVATE)
            .getString(key, ""),
    )

private fun saveIdList(context: Context, key: String, ids: List<String>) {
    // commit 同步落盘：置顶/收藏/最近都是小数据，避免 apply 异步刷盘前
    // 进程被杀或外部自检读文件时看到空值，误判右滑置顶没写进去。
    context.getSharedPreferences(SKILL_PICKER_PREFS, Context.MODE_PRIVATE)
        .edit().putString(key, encodeSkillPickerIdList(ids)).commit()
}

/**
 * 输入框 + 号右边的技能键（拼图块图标，1.7.6）与技能选择面板。
 *
 * 面板：顶部搜索框 + 标签排（全部/最近/收藏/各分类），收藏在全部里置顶；
 * 单列列表，每行名称在上、短介绍在下，点勾选圈/名称多选、点介绍展开
 * 详情，星标收藏；右滑过阈值松手直接置顶/取消置顶，不露按钮；
 * 底部确认把全部选中一次性键入（中间以、隔开），并记入最近。
 */
@Composable
internal fun SkillPickerButton(
    onInsertText: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPanel by remember { mutableStateOf(false) }
    IconButton(
        onClick = { showPanel = true },
        modifier = modifier.size(36.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Extension,
            contentDescription = "选择技能",
            modifier = Modifier.size(20.dp),
            tint = MiuixTheme.colorScheme.onSurface,
        )
    }
    if (showPanel) {
        SkillPickerPanel(
            onDismiss = { showPanel = false },
            onInsertText = { text ->
                showPanel = false
                onInsertText(text)
            },
        )
    }
}

@Composable
private fun SkillPickerPanel(
    onDismiss: () -> Unit,
    onInsertText: (String) -> Unit,
) {
    val context = LocalContext.current
    var skills by remember { mutableStateOf<List<SkillIndexEntry>?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("全部") }
    var favorites by remember { mutableStateOf(loadIdList(context, KEY_FAVORITES).toSet()) }
    var recent by remember { mutableStateOf(loadIdList(context, KEY_RECENT)) }
    var pinned by remember { mutableStateOf(loadIdList(context, KEY_PINNED)) }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) {
        skills = withContext(Dispatchers.IO) {
            runCatching {
                SkillRuntime.createIndexService(context.applicationContext)
                    .listInstalledSkills()
            }.getOrDefault(emptyList())
        }
    }

    val loaded = skills.orEmpty()
    val categories = remember(loaded) { loaded.map { skillCategory(it) }.distinct() }
    val tabs = listOf("全部", "最近", "收藏") + categories
    val visible = remember(loaded, query, tab, favorites, recent, pinned) {
        val byTab = when (tab) {
            "全部" -> loaded.sortedWith(
                compareByDescending<SkillIndexEntry> { it.id in favorites }
                    .thenBy { it.name.lowercase() },
            )
            "最近" -> recent.mapNotNull { id -> loaded.firstOrNull { it.id == id } }
            "收藏" -> loaded.filter { it.id in favorites }
            else -> loaded.filter { skillCategory(it) == tab }
        }
        val q = query.trim().lowercase()
        val filtered = if (q.isEmpty()) {
            byTab
        } else {
            byTab.filter {
                q in it.name.lowercase() || q in it.description.lowercase() ||
                    q in skillCategory(it).lowercase()
            }
        }
        // 置顶独立于收藏：分类筛选/搜索时置顶仍优先排最前。
        sortPinnedFirst(filtered, pinned) { it.id }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                // 面板加宽到屏宽 92%（两侧各约 16dp），多出宽度全给说明列。
                .fillMaxWidth(0.92f)
                .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                .balanceCapsuleDropShadow(cornerRadius = 24.dp, elevationDp = 6f)
                .clip(RoundedCornerShape(24.dp))
                .background(MiuixTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = "选择技能",
                style = MiuixTheme.textStyles.title3,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(10.dp))
            // 搜索胶囊
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(999.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            text = "搜索技能",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MiuixTheme.textStyles.body2.copy(
                            color = MiuixTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            // 标签排：全部/最近/收藏/分类
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tabs.forEach { label ->
                    val active = tab == label
                    Text(
                        text = label,
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) {
                            MiuixTheme.colorScheme.onPrimary
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (active) {
                                    MiuixTheme.colorScheme.primary
                                } else {
                                    MiuixTheme.colorScheme.surfaceContainerHigh
                                },
                            )
                            .clickable { tab = label }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            // 切标签面板大小不变（1.7.7）：内容区固定 400dp，空态也在同一高度内居中。
            Box(modifier = Modifier.fillMaxWidth().height(400.dp)) {
            when {
                skills == null -> Text(
                    text = "正在读取技能…",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.align(Alignment.Center),
                )
                loaded.isEmpty() -> Text(
                    text = "还没有已启用技能，先到技能页安装或启用。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.align(Alignment.Center),
                )
                visible.isEmpty() -> Text(
                    text = when (tab) {
                        "最近" -> "还没有用过的技能。"
                        "收藏" -> "还没有收藏，点星标收藏。"
                        else -> "没找到匹配的技能。"
                    },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.align(Alignment.Center),
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().height(400.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(visible, key = { it.id }) { skill ->
                        SkillPickerRow(
                            // 置顶飞到顶部/取消飞回原位、其余行补位，
                            // 与右滑回弹共用同一弹簧（439 / 0.85）。
                            modifier = Modifier.animateItem(
                                placementSpec = spring(
                                    dampingRatio = SKILL_SWIPE_SPRING_DAMPING_RATIO,
                                    stiffness = SKILL_SWIPE_SPRING_STIFFNESS,
                                ),
                            ),
                            skill = skill,
                            checked = skill.id in selected,
                            expanded = expandedId == skill.id,
                            favorite = skill.id in favorites,
                            pinned = skill.id in pinned,
                            onToggleCheck = {
                                selected = if (skill.id in selected) {
                                    selected - skill.id
                                } else {
                                    selected + skill.id
                                }
                            },
                            onToggleExpand = {
                                expandedId = if (expandedId == skill.id) null else skill.id
                            },
                            onTogglePin = {
                                pinned = togglePinnedSkillId(pinned, skill.id)
                                saveIdList(context, KEY_PINNED, pinned)
                            },
                            onToggleFavorite = {
                                favorites = if (skill.id in favorites) {
                                    favorites - skill.id
                                } else {
                                    favorites + skill.id
                                }
                                saveIdList(context, KEY_FAVORITES, favorites.toList())
                            },
                        )
                    }
                }
            }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (selected.isEmpty()) "未选择" else "已选 ${selected.size} 个",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "取消",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                val confirmEnabled = selected.isNotEmpty()
                Text(
                    text = "确认键入",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = if (confirmEnabled) {
                        MiuixTheme.colorScheme.onPrimary
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (confirmEnabled) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.surfaceContainerHigh
                            },
                        )
                        .clickable(enabled = confirmEnabled) {
                            val chosen = loaded.filter { it.id in selected }
                            recent = (chosen.map { it.id } + recent).distinct().take(20)
                            saveIdList(context, KEY_RECENT, recent)
                            onInsertText(skillInvokeText(chosen.map { it.name }))
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SkillPickerRow(
    modifier: Modifier = Modifier,
    skill: SkillIndexEntry,
    checked: Boolean,
    expanded: Boolean,
    favorite: Boolean,
    pinned: Boolean,
    onToggleCheck: () -> Unit,
    onToggleExpand: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val intro = skill.description.trim()
    // 右滑直达置顶（2.1.9 定版）：不露置顶按钮，右滑行程过 72dp 阈值
    // 时震动一次并预览置顶/取消后的底色，松手直接触发；未过阈值松手
    // 回弹不触发，退回阈值内取消预览再震。阈值内 1:1 跟手、超过后
    // 橡皮筋 0.45；回弹弹簧 stiffness 439、dampingRatio 0.85 并带手指
    // 初速度；触发后列表重排（animateItem）用同一弹簧飞到顶部/飞回
    // 原位、其余行补位。detectHorizontalDragGestures 自带方向锁定与
    // touch slop，竖直滚动列表不误触。
    val density = LocalDensity.current
    val thresholdPx = with(density) { SKILL_SWIPE_TRIGGER_THRESHOLD_DP.dp.toPx() }
    val dragAnim = remember(skill.id) { Animatable(0f) }
    // 手指等效行程（状态对象现读）：pointerInput 只以 skill.id 为 key
    // 不重启，闭包里不能用组合期快照值判阈值（2.1.7 真机缺陷根因）。
    var rawPositionPx by remember(skill.id) { mutableFloatStateOf(0f) }
    var armed by remember(skill.id) { mutableStateOf(false) }
    var lastDragUptimeMs by remember(skill.id) { mutableLongStateOf(0L) }
    val velocityTracker = remember(skill.id) { VelocityTracker() }
    val rowScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    // 回调经 rememberUpdatedState 取最新值，否则闭包捕获首帧
    // pinned 列表，后续置顶会互相覆盖、持久化写错。
    val currentOnTogglePin by rememberUpdatedState(onTogglePin)
    // 过阈值预览目标态：置顶行预览取消后的普通底色，未置顶行预览
    // 蓝底白字；松手触发后 pinned 翻转与预览一致，不闪烁。
    val effectivePinned = pinned != armed
    val iosBlue = Color(0xFF007AFF)
    val primaryText = if (effectivePinned) Color.White else MiuixTheme.colorScheme.onSurface
    val secondaryText = if (effectivePinned) {
        Color.White.copy(alpha = 0.85f)
    } else {
        MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    val rowBg by animateColorAsState(
        targetValue = when {
            effectivePinned -> iosBlue
            checked -> MiuixTheme.colorScheme.surfaceContainerHigh
            else -> MiuixTheme.colorScheme.surface
        },
        animationSpec = tween(400),
        label = "skill_pin_bg",
    )

    // 回弹走定版弹簧并带初速度。
    fun settleToZero(initialVelocityPxPerSec: Float) {
        rowScope.launch {
            dragAnim.animateTo(
                0f,
                spring(
                    dampingRatio = SKILL_SWIPE_SPRING_DAMPING_RATIO,
                    stiffness = SKILL_SWIPE_SPRING_STIFFNESS,
                ),
                initialVelocity = initialVelocityPxPerSec,
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .offset { IntOffset(dragAnim.value.toInt(), 0) }
            .pointerInput(skill.id) {
                detectHorizontalDragGestures(
                    onDragStart = { startOffset ->
                        // 从当前视觉位移还原等效行程，回弹中再次抓起
                        // 不跳位；速度采样用父坐标（行内坐标 + 行位移），
                        // 否则跟手移动会低估速度。
                        rawPositionPx = skillSwipeRawFromVisualPx(dragAnim.value, thresholdPx)
                        armed = skillSwipeArmed(rawPositionPx, thresholdPx)
                        velocityTracker.resetTracking()
                        velocityTracker.addPosition(
                            SystemClock.uptimeMillis(),
                            Offset(startOffset.x + dragAnim.value, startOffset.y),
                        )
                        lastDragUptimeMs = SystemClock.uptimeMillis()
                        rowScope.launch { dragAnim.stop() }
                    },
                    onDragEnd = {
                        // 松手初速度带入弹簧；手指停住再松手视为零速。
                        val fingerVelocity = if (
                            SystemClock.uptimeMillis() - lastDragUptimeMs > 80L
                        ) {
                            0f
                        } else {
                            velocityTracker.calculateVelocity().x
                        }
                        // 橡皮筋区视觉速度按 0.45 折算，与位移映射一致。
                        val visualVelocity = fingerVelocity * if (
                            rawPositionPx > thresholdPx
                        ) {
                            SKILL_SWIPE_RUBBER_BAND_FACTOR
                        } else {
                            1f
                        }
                        val trigger = skillSwipeArmed(rawPositionPx, thresholdPx)
                        // 先清预览再翻转 pinned，两者同帧生效不闪烁；
                        // 置顶真持久化在上层 onTogglePin（commit 同步
                        // 落盘），行同时回弹并飞向新位置。
                        armed = false
                        rawPositionPx = 0f
                        if (trigger) currentOnTogglePin()
                        settleToZero(visualVelocity)
                    },
                    onDragCancel = {
                        // 取消不触发置顶，直接回弹。
                        armed = false
                        rawPositionPx = 0f
                        settleToZero(0f)
                    },
                ) { change, dragAmount ->
                    change.consume()
                    velocityTracker.addPosition(
                        change.uptimeMillis,
                        Offset(change.position.x + dragAnim.value, change.position.y),
                    )
                    lastDragUptimeMs = change.uptimeMillis
                    rawPositionPx = (rawPositionPx + dragAmount).coerceAtLeast(0f)
                    val visual = skillSwipeVisualOffsetPx(rawPositionPx, thresholdPx)
                    rowScope.launch { dragAnim.snapTo(visual) }
                    // 越过/退回触发阈值各震一次，预览随之切换。
                    val nowArmed = skillSwipeArmed(rawPositionPx, thresholdPx)
                    if (nowArmed != armed) {
                        armed = nowArmed
                        haptic.performHapticFeedback(
                            HapticFeedbackType.GestureThresholdActivate,
                        )
                    }
                }
            }
            .clip(RoundedCornerShape(14.dp))
            .background(rowBg)
            .padding(start = 8.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
    ) {
        // 单列列表行：勾选圈在左，名称在上、短介绍在下占满中间宽度，
        // 展开箭头与收藏星靠右对齐。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            effectivePinned && checked -> Color.White
                            checked -> MiuixTheme.colorScheme.primary
                            effectivePinned -> Color.Transparent
                            else -> MiuixTheme.colorScheme.surface
                        },
                    )
                    .border(
                        width = 1.5.dp,
                        color = when {
                            effectivePinned -> Color.White
                            checked -> MiuixTheme.colorScheme.primary
                            else -> MiuixTheme.colorScheme.outline
                        },
                        shape = CircleShape,
                    )
                    .clickable(onClick = onToggleCheck),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "已选中",
                        modifier = Modifier.size(14.dp),
                        tint = if (effectivePinned) {
                            iosBlue
                        } else {
                            MiuixTheme.colorScheme.onPrimary
                        },
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = skill.name,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onToggleCheck)
                        .padding(vertical = 2.dp),
                )
                Text(
                    text = skillShortIntro(intro).ifEmpty { "暂无介绍" },
                    style = MiuixTheme.textStyles.footnote1,
                    color = secondaryText,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onToggleExpand)
                        .padding(vertical = 2.dp),
                )
            }
            Icon(
                imageVector = if (expanded) {
                    Icons.Rounded.KeyboardArrowUp
                } else {
                    Icons.Rounded.KeyboardArrowDown
                },
                contentDescription = if (expanded) "收起详情" else "展开详情",
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onToggleExpand),
                tint = secondaryText,
            )
            Icon(
                imageVector = if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = if (favorite) "取消收藏" else "收藏",
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onToggleFavorite)
                    .padding(6.dp),
                tint = when {
                    effectivePinned -> Color.White
                    favorite -> MiuixTheme.colorScheme.primary
                    else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
            )
        }
        if (expanded) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "分类：${skillCategory(skill)}",
                style = MiuixTheme.textStyles.footnote1,
                color = primaryText,
                modifier = Modifier.padding(start = 32.dp, end = 8.dp),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "擅长领域：${intro.ifEmpty { "见技能说明" }}",
                style = MiuixTheme.textStyles.footnote1,
                color = primaryText,
                modifier = Modifier.padding(start = 32.dp, end = 8.dp),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "使用方法：点勾选圈或名称勾选（可多选），点确认一次性键入 /${skill.name} 等选中技能，" +
                    "再在后面写你的需求发送即可。右滑过一小段松手，可置顶/取消置顶。",
                style = MiuixTheme.textStyles.footnote1,
                color = secondaryText,
                modifier = Modifier.padding(start = 32.dp, end = 8.dp),
            )
        }
    }
}
