package io.github.mangi.eta.ui.components.chat

import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 聊天主页顶部中间的玩偶动画覆盖层（2.1.0 新增，用户指定位置）。
 *
 * 位置与大小照 Muse App 同款实测：白色圆圈直径约屏幕宽度 22%，中心 x=50%。
 * 2.1.1 真机反馈：原中心 y=屏幕高 12% 时圆圈上半截被标题+模型选择胶囊盖住，
 * 故圆圈顶边锚定顶栏底边（topInset）下方 5dp，整体下移约 34dp，
 * 中心约在屏幕高 15.8%，玩偶头部完整露出。覆盖层不参与布局、不拦截触摸。
 *
 * 工作动画严格跟随真实工作状态切换（不变）：等待输出=呼吸、
 * 思考中=福尔摩斯眨眼思考、工具/任务运行=敲键盘、
 * 生图/生成类动作=魔法挥棒、任务失败=沮丧、
 * 任务成功=撒花（终态短暂显示后回待机）。
 * 待机静止时在静止眨眼段之间穿插轮换小动作（挠头/犯困/张望/
 * 伸懒腰/放大镜，0.8 倍速播一次，随机不重复上次）；
 * 待机单击轮换互动（转圈/蹦跳比心/鞠躬/掏口袋/撒花/魔法，
 * 随机不重复上次，连点 3 次固定撒花）。共播 15 个动画，
 * 打哈欠/竹蜻蜓已从轮换移除、不再播放。
 */
/**
 * 横向填充系数（2.1.8 追加）：圆圈直径不变（屏宽 22%），玩偶在圈内放大填充。
 * 实测静止段帧（720×720）玩偶本体高约 645px、已占圆直径约 90%，宽仅约
 * 389px（约 54%），旧注释「高 482px/占 67%」为缩略图误测——若按 67%→88%
 * 等比放大 1.31 倍，帽尖与脚会被圆圈裁掉约 50/73px。故纵向只等比放大
 * 1.06 倍（各状态系数同乘 1.06、相对关系不变，整体上移直径 2% 重新居中，
 * 本体高占直径约 95%、头脚各留约 1–3% 边距不裁），横向再乘 1.11 填充
 * 左右内边距（本体宽占直径约 54%→64%），轻微变宽不显形变；工作/魔法段
 * 桌子、星光等道具边缘可被圆圈裁，头脚不裁。
 */
internal const val DOLL_HORIZONTAL_FILL_SCALE = 1.11f

internal enum class DollState(
    val assetPath: String,
    /** 播放层纵向缩放：2.1.1 各状态等大系数同乘 1.06 放大填充（2.1.8）。 */
    val scale: Float,
    /** 垂直对齐偏移（圆圈直径的比例，正数下移）；放大后整体上移 2% 居中。 */
    val yOffsetFraction: Float = -0.020f,
) {
    // 基准：静止段玩偶本体高约 645px/720 画布（占圆圈直径约 90%），
    // 放大 1.06 后约 95%，上移 2% 后帽尖/脚底各留约 1–3% 边距。
    // 待机素材为 12 秒长版（2.1.1）：前段安静站着偶尔眨眼微笑，
    // 9.3 秒起是挠头段。Idle 只播前段静止眨眼（穿插在轮换小动作
    // 之间，进入时 seek 回 0、时长封顶在挠头段之前）；
    // Scratch 与 Idle 共用同一素材，seek 到 9.3 秒播挠头段一次。
    Idle("doll/doll_idle.mp4", 1.06f),
    Scratch("doll/doll_idle.mp4", 1.06f),
    // 本体较静止段小，2.1.1 取 1.30 对齐，2.1.8 同乘 1.06。
    Breathing("doll/doll_breathing.mp4", 1.38f),
    // 同上：2.1.1 取 1.32，2.1.8 同乘 1.06。
    Thinking("doll/doll_thinking.mp4", 1.40f),
    // 坐姿敲键盘：2.1.1 按头宽对齐取 1.14，2.1.8 同乘 1.06；
    // 桌子下缘本就贴圆圈底边，道具边缘可裁，头不裁。
    Working("doll/doll_working.mp4", 1.21f),
    // 2.1.1 取 1.14 并下移直径 2.8% 保帽尖；2.1.8 同乘 1.06 并随整体
    // 上移 2%，净下移约 1.0%。
    Magic("doll/doll_magic.mp4", 1.21f, yOffsetFraction = 0.010f),
    // 本体与静止基本一致，2.1.1 微放大 1.02，2.1.8 同乘 1.06。
    Frustrated("doll/doll_frustrated.mp4", 1.08f),
    // 2.1.1 放大 1.20 对齐，2.1.8 同乘 1.06，跳跃时帽尖仍在圆圈内。
    Success("doll/doll_success.mp4", 1.27f),
    // 2.1.8 新增段：与静止段同一画框，随基准同乘 1.06。
    // 待机轮换组其余四段（挠头 Scratch 见上；打哈欠/竹蜻蜓
    // 已从轮换移除、不播，故无对应状态）：
    Sleepy("doll/doll_sleepy.mp4", 1.06f),
    LookAround("doll/doll_look.mp4", 1.06f),
    Stretch("doll/doll_stretch.mp4", 1.06f),
    Magnifier("doll/doll_magnifier.mp4", 1.06f),
    // 单击互动组其余四段（撒花 Success/魔法 Magic 见上，
    // 与工作/终态共用素材、按上下文区分倍速与循环）：
    Spin("doll/doll_spin.mp4", 1.06f),
    Heart("doll/doll_heart.mp4", 1.06f),
    Bow("doll/doll_bow.mp4", 1.06f),
    Pocket("doll/doll_pocket.mp4", 1.06f),
    ;

    /** 当前状态静帧图（视频首帧垫底，播放器未渲染出帧时即时显示，防空白闪现）。 */
    val posterPath: String
        get() = assetPath.replace("doll/doll_", "doll/poster_").replace(".mp4", ".png")
}

/** 生图/生视频/开放式 UI 生成类工具：运行中显示魔法挥棒。 */
private val DollMagicTools = setOf("generate_image", "generate_video", "show_widget")

/**
 * 待机静止轮换组（2.1.8 定版）：挠头/犯困/张望/伸懒腰/放大镜，
 * 在静止眨眼段之间穿插，0.8 倍速播一次（不循环，播完回眨眼段），
 * 随机且不重复上次。打哈欠/竹蜻蜓已移除、不播。
 */
internal val DollIdleVariants = listOf(
    DollState.Scratch,
    DollState.Sleepy,
    DollState.LookAround,
    DollState.Stretch,
    DollState.Magnifier,
)

/**
 * 单击互动轮换组（2.1.8 定版）：转圈/蹦跳比心/鞠躬/掏口袋/撒花/魔法，
 * 随机且不重复上次；连点 3 次固定撒花（见 handleDollTap）。
 */
internal val DollTapReactions = listOf(
    DollState.Spin,
    DollState.Heart,
    DollState.Bow,
    DollState.Pocket,
    DollState.Success,
    DollState.Magic,
)

/** 待机轮换小动作倍速：0.8 倍速播一次（2.1.9 用户定版，由 0.5 改 0.8）。 */
internal const val DOLL_IDLE_VARIANT_SPEED = 0.8f

/** 单击互动倍速（2.1.5 定版，不变）：1.15 倍速播一次回待机。 */
internal const val DOLL_TAP_REACTION_SPEED = 1.15f

/** 静止眨眼穿插段时长（毫秒，随机区间）：封顶 8.5 秒，
 * 保证眨眼段在 9.3 秒挠头段之前结束、不会自行播出挠头。 */
internal const val DOLL_BLINK_SEGMENT_MIN_MS = 6_000L
internal const val DOLL_BLINK_SEGMENT_MAX_MS = 8_500L

/** 挠头段在 12 秒待机素材中的起始位置（毫秒）。 */
internal const val DOLL_SCRATCH_SEEK_MS = 9_300

/** 轮换/互动随机抽一段，不重复上次（池内仅一段时只能重复）。 */
internal fun pickDollVariant(
    pool: List<DollState>,
    last: DollState?,
    random: Random = Random,
): DollState {
    val candidates = if (pool.size > 1) pool.filter { it != last } else pool
    return candidates.random(random)
}

/**
 * 连点撒花窗口：1.6 秒内点满 3 次固定撒花（2.1.9 保留）。
 * 不设单击防抖——每次单击都必须有反应，快速连点逐次计数、不被吞。
 */
internal const val DOLL_COMBO_WINDOW_MS = 1_600L
internal const val DOLL_COMBO_TAPS = 3

/** 记录一次单击：返回（保留的点击时刻，是否凑满连点）。凑满后清空重新计数。 */
internal fun registerDollTap(
    tapTimes: List<Long>,
    nowMs: Long,
): Pair<List<Long>, Boolean> {
    val recent = (tapTimes + nowMs).filter { nowMs - it < DOLL_COMBO_WINDOW_MS }
    return if (recent.size >= DOLL_COMBO_TAPS) {
        emptyList<Long>() to true
    } else {
        recent to false
    }
}

/**
 * 单击滑动容差：系统 touchSlop 偏小，手指落点/抬点天然漂移就容易超限、
 * 把单击误判成滑动吞掉（2.1.9 真机反馈单击没反应）。放宽到圆直径的
 * 22%（约 19dp），真滑动滚动的位移远大于此，仍不会误触发。
 */
internal fun dollTapSlopPx(diameterPx: Float, touchSlopPx: Float): Float =
    maxOf(touchSlopPx, diameterPx * 0.22f)

/**
 * 待机轮换段 0.8 倍速下的预期播放时长（毫秒，按素材实测时长折算，2.1.9 倍速改版同步）：
 * 挠头段 12−9.3=2.7 秒→约 3.38 秒，伸懒腰 2.5 秒→约 3.13 秒，
 * 张望约 3.08 秒→约 3.85 秒，其余 3 秒→3.75 秒。
 * 仅作播完回调未到时的兜底超时基数，正常以播放完成回调为准。
 */
internal fun dollIdleVariantPlayMs(state: DollState): Long = when (state) {
    DollState.Scratch -> 3_375L
    DollState.Stretch -> 3_125L
    DollState.LookAround -> 3_850L
    else -> 3_750L
}

/** 当前一轮（最后一条用户消息之后）的消息段，状态判定只看这一段。 */
private fun currentTurn(messages: List<AgentChatMessageUi>): List<AgentChatMessageUi> {
    val lastUser = messages.indexOfLast { it is UserMessageUi }
    return if (lastUser >= 0) messages.drop(lastUser + 1) else messages
}

/**
 * 运行中的实时状态。信号全部来自现有消息流与 isStreaming，不新造状态系统：
 * - 有工具在跑：生成类工具=魔法，其余=敲键盘
 * - 思考消息流式中：福尔摩斯
 * - 正文流式输出中：敲键盘（正在干活输出）
 * - 已发送但还没开始输出/步间等待：呼吸
 * - 没在跑：待机
 */
internal fun deriveDollLiveState(
    messages: List<AgentChatMessageUi>,
    isStreaming: Boolean,
    previous: DollState = DollState.Idle,
): DollState {
    if (!isStreaming) return DollState.Idle
    val turn = currentTurn(messages)
    // 以当前阶段为准：只看本轮最后一条相关消息的活跃信号，避免旧消息
    // isStreaming/status 残留与新阶段交替翻转、把状态来回拽（真机轮播 Bug）。
    val runningTools = turn.filterIsInstance<ToolActivityMessageUi>()
        .filter { it.status == ToolActivityStatusUi.Running }
    if (runningTools.isNotEmpty()) {
        val last = runningTools.last()
        return if (last.toolName in DollMagicTools) DollState.Magic else DollState.Working
    }
    val lastRelevant = turn.lastOrNull {
        it is ThinkingMessageUi || it is ToolActivityMessageUi ||
            (it is AgentMessageUi && it.content.isNotBlank())
    }
    return when (lastRelevant) {
        is ThinkingMessageUi -> if (lastRelevant.isStreaming) {
            DollState.Thinking
        } else {
            // 思考刚结束、步间空档：保持上一状态，不回呼吸。
            previous.takeIf { it != DollState.Breathing && it != DollState.Idle }
                ?: DollState.Thinking
        }
        is AgentMessageUi -> DollState.Working
        is ToolActivityMessageUi -> {
            // 工具刚结束、等下一步：保持上一工作状态，不回呼吸。
            previous.takeIf {
                it == DollState.Working || it == DollState.Magic || it == DollState.Thinking
            } ?: DollState.Working
        }
        // 本轮尚无任何思考/工具/正文输出：才是等待呼吸。
        else -> DollState.Breathing
    }
}

/** 非待机动画每轮约 5 秒（0.6 倍速），最小驻留播满一整轮才允许切换。 */
internal const val DOLL_MIN_DWELL_MS = 5_000L

/**
 * 最小驻留剩余毫秒：终态（成功/失败）、回待机（用户停止）、从待机出发
 * 立即切；其余状态必须播满一整轮，期间目标变化只记最新待切、到点再切，
 * 禁止思考/工作/呼吸三段快速轮播。
 */
internal fun dollMinDwellRemainingMs(
    current: DollState,
    target: DollState,
    elapsedInCurrentMs: Long,
): Long {
    val immediate = target == current ||
        target == DollState.Idle ||
        target == DollState.Success ||
        target == DollState.Frustrated ||
        current == DollState.Idle
    return if (immediate) 0L else (DOLL_MIN_DWELL_MS - elapsedInCurrentMs).coerceAtLeast(0L)
}

/**
 * 一轮结束时的终态：失败/空结果/中断=沮丧；有正文产出或工具成功=撒花；
 * 用户主动停止或无产出=null（直接回待机，不演）。
 */
internal fun deriveDollTerminalState(messages: List<AgentChatMessageUi>): DollState? {
    val turn = currentTurn(messages)
    val notices = turn.filterIsInstance<SystemNoticeMessageUi>()
    if (notices.any {
            it.code == SystemNoticeCode.RuntimeFailed ||
                it.code == SystemNoticeCode.EmptyResult ||
                it.code == SystemNoticeCode.Interrupted
        }
    ) {
        return DollState.Frustrated
    }
    if (notices.any { it.code == SystemNoticeCode.Stopped }) return null
    val produced = turn.any { it is AgentMessageUi && it.content.isNotBlank() } ||
        turn.any {
            it is ToolActivityMessageUi && it.status == ToolActivityStatusUi.Success
        }
    return if (produced) DollState.Success else null
}

@Composable
internal fun DollOverlay(
    messages: List<AgentChatMessageUi>,
    isStreaming: Boolean,
    displayName: String = "Next",
    visible: Boolean = true,
    /** 顶栏（标题+模型选择胶囊）底边位置，圆圈顶边锚定在其下方 5dp。 */
    topInset: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    // 终态短暂显示：只在一轮真结束（streaming 由真变假）时触发，进页面看历史不演。
    var terminalFlash by remember { mutableStateOf<DollState?>(null) }
    var wasStreaming by remember { mutableStateOf(false) }
    val latestMessages by rememberUpdatedState(messages)
    LaunchedEffect(isStreaming) {
        if (isStreaming) {
            terminalFlash = null
        } else if (wasStreaming) {
            terminalFlash = deriveDollTerminalState(latestMessages)
            if (terminalFlash != null) {
                delay(5_000)
                terminalFlash = null
            }
        }
        wasStreaming = isStreaming
    }
    var state by remember { mutableStateOf(DollState.Idle) }
    var stateSinceMs by remember { mutableStateOf(System.currentTimeMillis()) }
    // 单击互动反应段：待机单击在转圈/蹦跳比心/鞠躬/掏口袋/撒花/魔法中
    // 随机播一段（不重复上次，连点 3 次固定撒花），播完回待机；
    // 只影响动画片段，胶囊状态文字仍读真实 state，不冒充任务完成/施展魔法。
    var reactionState by remember { mutableStateOf<DollState?>(null) }
    // 待机轮换段（2.1.8 定版）：静止眨眼段与轮换小动作交替——眨眼段
    // 6–8.5 秒后随机抽挠头/犯困/张望/伸懒腰/放大镜一段（不重复上次），
    // 0.8 倍速播一次（不循环，以播放完成回调收尾，超时兜底），
    // 播完回眨眼段再抽下一段。一有真实工作状态、单击反应、页面不可见
    // 或退到后台立即让位并停轮换，回来从眨眼段重新开始。
    // 胶囊状态文字仍只读真实 state。
    var idleVariant by remember { mutableStateOf<DollState?>(null) }
    var lastIdleVariant by remember { mutableStateOf<DollState?>(null) }
    var idleVariantDone by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow
        .collectAsState()
    // 仅对话页面常驻：切设置/侧栏/其他页面不显示并暂停省电，回对话页按当前状态恢复。
    val shouldPlay = visible && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(state, reactionState, visible, shouldPlay) {
        if (state != DollState.Idle || reactionState != null || !visible || !shouldPlay) {
            idleVariant = null
            return@LaunchedEffect
        }
        while (true) {
            // 静止眨眼穿插段：进入时播放层已 seek 回素材开头，
            // 时长封顶在挠头段（9.3 秒）之前。
            delay(
                Random.nextLong(
                    DOLL_BLINK_SEGMENT_MIN_MS,
                    DOLL_BLINK_SEGMENT_MAX_MS + 1,
                ),
            )
            val pick = pickDollVariant(DollIdleVariants, lastIdleVariant)
            lastIdleVariant = pick
            val done = CompletableDeferred<Unit>()
            idleVariantDone = done
            idleVariant = pick
            // 0.8 倍速播一次：等播放完成回调；回调未到（播放器异常等）
            // 时按预期时长 +2.5 秒兜底收尾，不卡在轮换段。
            withTimeoutOrNull(dollIdleVariantPlayMs(pick) + 2_500L) { done.await() }
            idleVariant = null
            idleVariantDone = null
        }
    }
    // 反应/轮换只在真待机时占画面：工作状态一到立即让位（工作动画不变），
    // 不等反应段播完。
    val effectiveState = reactionState.takeIf { state == DollState.Idle }
        ?: idleVariant.takeIf { state == DollState.Idle }
        ?: state
    // 自定义形象（2.1.9）：状态动画 > 形象图 > 默认素材；设置页改完 bump revision 即时生效。
    val dollContext = LocalContext.current
    val dollRevision by DollCustomStore.revision.collectAsState()
    val customImageFile = remember(dollRevision) { DollCustomStore.imageFile(dollContext) }
    val customAnimFile = remember(dollRevision, effectiveState) {
        DollCustomStore.animationFile(dollContext, effectiveState)
    }
    val showCustomImage = customAnimFile == null && customImageFile != null
    val hasCustomVisual = customAnimFile != null || customImageFile != null
    fun dollSourceKey(forState: DollState): String {
        val custom = DollCustomStore.animationFile(dollContext, forState)
        return if (custom != null) {
            "custom:${custom.absolutePath}:${custom.lastModified()}:${custom.length()}"
        } else {
            "asset:${forState.assetPath}"
        }
    }
    // 长按改名（2.1.8）：长按圆圈或名字胶囊弹出改名框，持久化到外观设置；
    // 自定义名非空时胶囊显示它（宽度随名字自适应、始终居中），清空恢复默认名。
    val dollCustomName = LocalAppearanceSettings.current.dollName
    val shownName = dollCustomName.ifBlank { displayName }
    var showRenameDialog by remember { mutableStateOf(false) }
    val targetState = terminalFlash ?: deriveDollLiveState(messages, isStreaming, previous = state)
    val targetUpdated by rememberUpdatedState(targetState)
    // 最小驻留锁存：每个动画至少播满一整轮（非待机约 5 秒）才切下一个，
    // 期间目标交替翻转只记最新待切、到点再切，禁止三段快速轮播；
    // 终态与用户停止回待机立即切。胶囊状态文字读同一 state，同步切换。
    LaunchedEffect(targetState) {
        if (targetState == state) return@LaunchedEffect
        val remaining = dollMinDwellRemainingMs(
            current = state,
            target = targetState,
            elapsedInCurrentMs = System.currentTimeMillis() - stateSinceMs,
        )
        if (remaining > 0) delay(remaining)
        val latest = targetUpdated
        if (latest != state) {
            state = latest
            stateSinceMs = System.currentTimeMillis()
        }
    }

    // 状态切换时缩放平滑过渡，不跳；同一状态保持倍数不变。
    val dollScale by animateFloatAsState(
        targetValue = if (hasCustomVisual) 1f else effectiveState.scale,
        animationSpec = tween(durationMillis = 300),
        label = "dollScale",
    )
    val dollYOffsetFraction by animateFloatAsState(
        targetValue = if (hasCustomVisual) 0f else effectiveState.yOffsetFraction,
        animationSpec = tween(durationMillis = 300),
        label = "dollYOffset",
    )

    val context = LocalContext.current
    val shouldPlayUpdated by rememberUpdatedState(shouldPlay)
    val visibleUpdated by rememberUpdatedState(visible)
    // 单击互动（2.1.1 定版，2.1.5 增强）：仅圆圈可点，胶囊不可点击触摸穿透；无波纹、轻震动；滑动不触发。
    val haptic = LocalHapticFeedback.current
    val pulse = remember { Animatable(1f) }
    val tapScope = rememberCoroutineScope()
    val jumpY = remember { Animatable(0f) }
    var speechText by remember { mutableStateOf<String?>(null) }
    val speechAlpha = remember { Animatable(0f) }
    var particleBurst by remember { mutableStateOf(0) }
    var particleCount by remember { mutableStateOf(0) }
    val particleProgress = remember { Animatable(1f) }
    var lastReaction by remember { mutableStateOf<DollState?>(null) }
    var tapTimes by remember { mutableStateOf(listOf<Long>()) }
    var reactionJob by remember { mutableStateOf<Job?>(null) }
    var speechJob by remember { mutableStateOf<Job?>(null) }
    var particleJob by remember { mutableStateOf<Job?>(null) }
    var jumpJob by remember { mutableStateOf<Job?>(null) }
    // 工作状态一到，单击反应立即作废（画面已由 effectiveState 让位），
    // 免得工作结束回待机时残留反应复活。
    LaunchedEffect(state) {
        if (state != DollState.Idle) {
            reactionState = null
            reactionJob?.cancel()
            reactionJob = null
        }
    }
    // 倍速（播放器变速不转码，切换立即响应）：工作/终态动画不变，
    // 约 0.6 倍速、每轮约 5 秒循环；静止眨眼段 1.0 倍速；
    // 待机轮换小动作 0.8 倍速播一次；单击互动 1.15 倍速播一次。
    // 撒花/魔法按上下文区分：反应段 1.15 倍速，工作/终态 0.6 倍速。
    val stateUpdated by rememberUpdatedState(effectiveState)
    val reactionUpdated by rememberUpdatedState(reactionState)
    val idleVariantUpdated by rememberUpdatedState(idleVariant)
    fun applyPlaybackSpeed(mp: MediaPlayer, forState: DollState) {
        runCatching {
            mp.playbackParams = mp.playbackParams.setSpeed(
                when {
                    reactionUpdated != null && forState == reactionUpdated ->
                        DOLL_TAP_REACTION_SPEED
                    idleVariantUpdated != null && forState == idleVariantUpdated ->
                        DOLL_IDLE_VARIANT_SPEED
                    forState == DollState.Idle -> 1.0f
                    else -> 0.6f
                },
            )
        }
    }
    val player = remember { MediaPlayer() }
    var surface by remember { mutableStateOf<Surface?>(null) }
    var loadedAsset by remember { mutableStateOf<String?>(null) }
    // 重载素材后的待 seek 位置（挠头段重载时 seek 到 9.3 秒），
    // 在 Prepared 回调里执行（Preparing 态 seek 不可靠）。
    var pendingSeekMs by remember { mutableStateOf(0) }
    val pendingSeekUpdated by rememberUpdatedState(pendingSeekMs)
    val loadedAssetUpdated by rememberUpdatedState(loadedAsset)
    // 一次性片段（待机轮换/单击互动，isLooping=false）播完收尾：
    // 互动段清反应回眨眼段，轮换段通知轮换协程进下一眨眼段。
    // 守卫 loadedAsset 与当前段素材一致，防连点换段瞬间旧片段的
    // 完成回调误清新段（换段 reset 后旧回调本就不会再来，双保险）。
    val onOneShotComplete by rememberUpdatedState {
        val reaction = reactionState
        val variant = idleVariant
        when {
            reaction != null && loadedAssetUpdated == dollSourceKey(reaction) -> {
                reactionState = null
                reactionJob?.cancel()
                reactionJob = null
            }
            variant != null && loadedAssetUpdated == dollSourceKey(variant) ->
                idleVariantDone?.complete(Unit)
        }
    }

    DisposableEffect(player) {
        player.setVolume(0f, 0f)
        player.isLooping = true
        player.setOnPreparedListener {
            if (pendingSeekUpdated > 0) {
                runCatching { it.seekTo(pendingSeekUpdated) }
            }
            applyPlaybackSpeed(it, stateUpdated)
            if (shouldPlayUpdated) it.start()
        }
        player.setOnCompletionListener { onOneShotComplete() }
        player.setOnErrorListener { _, _, _ -> true }
        onDispose {
            runCatching { player.stop() }
            player.release()
        }
    }

    // 状态切换换片段；同一片段不重载。页面不可见时暂停，回来恢复。
    // 一次性片段（待机轮换/单击互动）关循环、播一次靠完成回调收尾；
    // 眨眼段/工作/终态开循环。挠头与眨眼共用待机素材不重载，
    // 靠 seek 在 0（眨眼段开头）与 9.3 秒（挠头段）之间切换，
    // seek 后若播放器已播完/暂停且应播放则重新 start。
    val oneShot = state == DollState.Idle &&
        (effectiveState == reactionState || effectiveState == idleVariant) &&
        effectiveState != DollState.Idle
    LaunchedEffect(
        effectiveState, surface, reactionState, idleVariant, shouldPlay,
        dollRevision, showCustomImage,
    ) {
        if (showCustomImage) {
            // 形象图静态显示：暂停播放器并清加载标记，视频层隐藏。
            runCatching { if (player.isPlaying) player.pause() }
            loadedAsset = null
            return@LaunchedEffect
        }
        val targetSurface = surface ?: return@LaunchedEffect
        val sourceKey = dollSourceKey(effectiveState)
        if (loadedAsset != sourceKey) {
            runCatching {
                player.reset()
                player.setSurface(targetSurface)
                if (customAnimFile != null) {
                    player.setDataSource(customAnimFile.absolutePath)
                } else {
                    context.assets.openFd(effectiveState.assetPath).use { fd ->
                        player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                    }
                }
                player.isLooping = !oneShot
                player.setVolume(0f, 0f)
                pendingSeekMs = if (customAnimFile == null &&
                    effectiveState == DollState.Scratch
                ) {
                    DOLL_SCRATCH_SEEK_MS
                } else {
                    0
                }
                player.prepareAsync()
                loadedAsset = sourceKey
            }.onFailure { loadedAsset = null }
        } else {
            runCatching {
                player.setSurface(targetSurface)
                player.isLooping = !oneShot
                // 眨眼/挠头共用素材靠 seek 切换只适用于默认素材；
                // 自定义动画各状态独立文件，同来源即同片段、不 seek。
                if (customAnimFile != null) return@runCatching
                when (effectiveState) {
                    DollState.Scratch -> {
                        player.seekTo(DOLL_SCRATCH_SEEK_MS)
                        if (shouldPlay && !player.isPlaying) player.start()
                    }
                    DollState.Idle -> {
                        player.seekTo(0)
                        if (shouldPlay && !player.isPlaying) player.start()
                    }
                    else -> Unit
                }
            }
        }
    }
    LaunchedEffect(effectiveState, loadedAsset, reactionState, idleVariant) {
        if (loadedAsset != null) applyPlaybackSpeed(player, effectiveState)
    }
    LaunchedEffect(shouldPlay, loadedAsset, surface, showCustomImage) {
        runCatching {
            if (shouldPlay && !showCustomImage) {
                if (loadedAsset != null && !player.isPlaying) player.start()
            } else if (player.isPlaying) {
                player.pause()
            }
        }
    }

    // 侧栏打开时不卸载：visible=false 只把整层 alpha 置 0 并暂停播放，
    // TextureView 与播放器保持挂载、保留最后一帧；关侧栏回对话页 alpha
    // 立即恢复、画面即时显示，不再空白约 1 秒后闪现（2.1.3 真机 Bug：
    // 原 if (!visible) return 会销毁 TextureView，回来要等播放器重新
    // 绑定 Surface 并渲染首帧）。切设置/其他页时本层随对话页一起离开
    // 组合、不显示，口径不变；后台 shouldPlay=false 暂停不耗电。
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = if (visible) 1f else 0f }
            .clearAndSetSemantics { },
    ) {
        val containerMaxWidth = maxWidth
        val diameter = maxWidth * 0.22f
        // 圆圈顶边锚定顶栏底边下方 5dp（2.1.1 下移约 34dp，中心约屏幕高
        // 15.8%）；拿不到顶栏锚点时回退到中心 15.8% 的比例定位。
        val circleTop = if (topInset > 0.dp) {
            topInset + 5.dp
        } else {
            maxHeight * 0.158f - diameter / 2
        }
        val diameterPx = with(LocalDensity.current) { diameter.toPx() }
        fun handleDollTap() {
            // 2.1.9：取消 220ms 防抖，每次单击都有反应；快速连点逐次
            // 轮换互动段，1.6 秒内点满 3 次固定撒花。
            val now = System.currentTimeMillis()
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            val (recentTaps, combo) = registerDollTap(tapTimes, now)
            tapTimes = recentTaps
            // 弹性跳跃：下压-上弹-落地回弹，约 0.5 秒；连点重启不叠加。
            jumpJob?.cancel()
            jumpJob = tapScope.launch {
                jumpY.animateTo(7f, tween(durationMillis = 90))
                jumpY.animateTo(-30f, tween(durationMillis = 180, easing = FastOutSlowInEasing))
                jumpY.animateTo(5f, tween(durationMillis = 130))
                jumpY.animateTo(0f, tween(durationMillis = 110, easing = FastOutSlowInEasing))
            }
            tapScope.launch {
                pulse.animateTo(1.07f, tween(durationMillis = 110))
                pulse.animateTo(0.97f, tween(durationMillis = 130))
                pulse.animateTo(1f, tween(durationMillis = 180, easing = FastOutSlowInEasing))
            }
            // 星星/爱心粒子向上飘散，连点大反应更密。
            particleCount = if (combo) 22 else 11
            particleBurst++
            particleJob?.cancel()
            particleJob = tapScope.launch {
                particleProgress.snapTo(0f)
                particleProgress.animateTo(1f, tween(durationMillis = 950, easing = FastOutSlowInEasing))
            }
            val idlePhrases = listOf("在呢", "别戳啦", "嘿嘿", "陪你干活", "被你发现啦")
            val workPhrases = listOf("干活中", "马上好", "别催别催", "认真工作中")
            speechText = when {
                combo -> "哇！撒花！"
                state == DollState.Idle -> idlePhrases.random()
                else -> workPhrases.random()
            }
            speechJob?.cancel()
            speechJob = tapScope.launch {
                speechAlpha.snapTo(0f)
                speechAlpha.animateTo(1f, tween(durationMillis = 160))
                delay(1_300)
                speechAlpha.animateTo(0f, tween(durationMillis = 320))
                speechText = null
            }
            if (state == DollState.Idle) {
                // 待机单击互动轮换（2.1.8 定版）：转圈/蹦跳比心/鞠躬/
                // 掏口袋/撒花/魔法随机播一段、不重复上次；连点 3 次
                // 固定撒花。1.15 倍速播一次，播完靠完成回调回静止眨眼段，
                // 4 秒超时兜底防回调未到卡住。先清待机轮换段让位，
                // 反应结束后轮换从眨眼段重新开始。
                idleVariant = null
                val pick = if (combo) {
                    DollState.Success
                } else {
                    pickDollVariant(DollTapReactions, lastReaction)
                }
                lastReaction = pick
                reactionJob?.cancel()
                if (pick == reactionState || loadedAsset == dollSourceKey(pick)) {
                    // 同素材已加载（连点撒花、或上一段刚播完停在尾帧）：
                    // 加载逻辑不会重载同一来源，必须 seek 回开头重播，
                    // 否则这次单击画面纹丝不动、像没反应。
                    runCatching {
                        player.isLooping = false
                        player.seekTo(0)
                        if (shouldPlayUpdated && !player.isPlaying) player.start()
                    }
                }
                reactionState = pick
                reactionJob = tapScope.launch {
                    delay(4_000)
                    if (reactionState == pick) reactionState = null
                }
            }
            // 工作中单击只跳跃脉冲+粒子+短句，不打断动画与状态文字。
        }
        Box(
            modifier = Modifier
                .offset(
                    x = (maxWidth - diameter) / 2,
                    y = circleTop,
                )
                .size(diameter)
                // 阴影与余额胶囊同款同组件（balanceCapsuleDropShadow，
                // GlassShadows.Regular），强度 6dp 同参数；圆圈内部纯白 #FFFFFF，
                // 无灰底/渐变/内阴影/描边，与动画纯白底融为一体。
                .graphicsLayer {
                    outsets = balanceCapsuleShadowOutsets()
                    scaleX = pulse.value
                    scaleY = pulse.value
                    translationY = jumpY.value
                }
                .balanceCapsuleDropShadow(cornerRadius = diameter / 2, elevationDp = 6f)
                .clip(CircleShape)
                .background(Color.White)
        ) {
            // 静帧垫底：切页回来播放器重建/首帧未渲染时先显示当前状态静帧，
            // 视频帧到达后无缝盖上，不出现空白圆圈。缩放/偏移与视频层一致。
            val customImageBitmap = remember(customImageFile?.absolutePath, dollRevision) {
                customImageFile?.let { file ->
                    runCatching {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.absolutePath, bounds)
                        var sample = 1
                        while (bounds.outWidth / (sample * 2) >= 720 &&
                            bounds.outHeight / (sample * 2) >= 720
                        ) {
                            sample *= 2
                        }
                        BitmapFactory.decodeFile(
                            file.absolutePath,
                            BitmapFactory.Options().apply { inSampleSize = sample },
                        )
                    }.getOrNull()
                }
            }
            if (customImageBitmap != null) {
                // 形象图整幅裁剪填满圆圈；自定义动画播放时作垫底、首帧到达后被盖住。
                Image(
                    bitmap = customImageBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (customAnimFile == null) {
                val posterBitmap = remember(effectiveState) {
                    runCatching {
                        context.assets.open(effectiveState.posterPath)
                            .use { BitmapFactory.decodeStream(it) }
                    }.getOrNull()
                }
                if (posterBitmap != null) {
                    Image(
                        bitmap = posterBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = dollScale * DOLL_HORIZONTAL_FILL_SCALE
                                scaleY = dollScale
                                transformOrigin = TransformOrigin(0.5f, 390f / 720f)
                                translationY = dollYOffsetFraction * diameterPx
                            },
                    )
                }
            }
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        // 透明纹理：首帧未渲染时透出下层静帧图，不盖空白/黑块。
                        isOpaque = false
                        // 不可点击、无波纹、触摸不消费：手指划过玩偶也能滚动下层聊天。
                        isClickable = false
                        isLongClickable = false
                        isFocusable = false
                        setOnTouchListener { _, _ -> false }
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

                            override fun onSurfaceTextureDestroyed(
                                texture: SurfaceTexture,
                            ): Boolean {
                                runCatching { player.setSurface(null) }
                                surface = null
                                return true
                            }

                            override fun onSurfaceTextureUpdated(
                                texture: SurfaceTexture,
                            ) = Unit
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    // 各状态按静止比例等大缩放：以玩偶中心（画布 y≈390/720）
                    // 为缩放原点，魔法段另下移保帽尖；圆圈裁切在外层，
                    // 缩放后露出的是视频纯白底，不露方边/色差。
                    .graphicsLayer {
                        alpha = if (showCustomImage) 0f else 1f
                        scaleX = dollScale *
                            if (customAnimFile != null) 1f else DOLL_HORIZONTAL_FILL_SCALE
                        scaleY = dollScale
                        transformOrigin = TransformOrigin(0.5f, 390f / 720f)
                        translationY = dollYOffsetFraction * diameterPx
                    },
            )
        }
        // 名字胶囊：与圆圈同中轴线，随圆圈下移，顶边压住圆圈底边重叠约 5dp，
        // 图层在玩偶之上。两行：第一行助手名（普通 Next / 角色名），第二行当前工作
        // 状态小字，与动画联动；待机只有一行高 29dp，工作时平滑长高到 53dp 显示
        // 第二行，顶边不动、向下生长。宽度按两行较长一行自适应（左右各 14dp 内边距），
        // 始终水平居中。整体不可点击、触摸穿透（无任何 pointerInput/clickable）。
        val statusText = when (state) {
            DollState.Idle -> null
            DollState.Breathing -> "等待回复中"
            DollState.Thinking -> "努力思考中"
            DollState.Working -> "努力工作中"
            DollState.Magic -> "施展魔法中"
            DollState.Frustrated -> "任务失败了"
            DollState.Success -> "任务完成了"
            // 待机轮换/单击互动段不进状态判定，胶囊不显示状态行。
            DollState.Scratch, DollState.Sleepy, DollState.LookAround,
            DollState.Stretch, DollState.Magnifier,
            DollState.Spin, DollState.Heart, DollState.Bow,
            DollState.Pocket -> null
        }
        // 定向展开：顶边锚定压住圆圈底边不动，高度向下生长、向上收起，
        // 不从中心上下胀缩；约 400ms 缓动，宽度自适应同步平滑。
        val capsuleHeight by animateDpAsState(
            targetValue = if (statusText == null) 29.dp else 53.dp,
            animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
            label = "dollCapsuleHeight",
        )
        var lastStatusText by remember { mutableStateOf<String?>(null) }
        if (statusText != null) lastStatusText = statusText
        val statusAlpha by animateFloatAsState(
            targetValue = if (statusText == null) 0f else 1f,
            animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
            label = "dollStatusAlpha",
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset(y = circleTop + diameter - 5.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            // 阴影画在外层 Box：animateContentSize 会裁切其内部绘制，
            // 2.1.0 阴影在它里面被裁成矩形方块（截图胶囊左右灰色方斑）；
            // 移到外层后阴影柔和散开，内层只管尺寸动画与白底裁切。
            Box(
                modifier = Modifier
                    .widthIn(max = containerMaxWidth * 0.8f)
                    .graphicsLayer {
                        outsets = balanceCapsuleShadowOutsets()
                    }
                    .balanceCapsuleDropShadow(
                        cornerRadius = capsuleHeight / 2,
                        elevationDp = 6f,
                    )
                    // 长按胶囊改名（2.1.8）：Initial pass 只观察不消费，普通点击/
                    // 滑动照常穿透到下层聊天；按住满 500ms 不动才触发并消费。
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val down = awaitPointerEvent(PointerEventPass.Initial)
                                    .changes.firstOrNull { it.changedToDown() }
                                    ?: continue
                                if (!visibleUpdated) continue
                                val downWallMs = System.currentTimeMillis()
                                var moved = false
                                var longPressed = false
                                while (true) {
                                    val change = if (!moved && !longPressed) {
                                        val remaining = 500L -
                                            (System.currentTimeMillis() - downWallMs)
                                        if (remaining <= 0L) {
                                            longPressed = true
                                            haptic.performHapticFeedback(
                                                HapticFeedbackType.LongPress,
                                            )
                                            showRenameDialog = true
                                            awaitPointerEvent(PointerEventPass.Initial)
                                                .changes.firstOrNull { it.id == down.id }
                                                ?: continue
                                        } else {
                                            withTimeoutOrNull(remaining) {
                                                awaitPointerEvent(PointerEventPass.Initial)
                                            }?.changes?.firstOrNull { it.id == down.id }
                                                ?: continue
                                        }
                                    } else {
                                        awaitPointerEvent(PointerEventPass.Initial)
                                            .changes.firstOrNull { it.id == down.id }
                                            ?: continue
                                    }
                                    if (longPressed) change.consume()
                                    if ((change.position - down.position).getDistance() >
                                        viewConfiguration.touchSlop
                                    ) {
                                        moved = true
                                    }
                                    if (change.changedToUp() || !change.pressed) break
                                }
                            }
                        }
                    }
            ) {
            Box(
                modifier = Modifier
                    // 高度只由 animateDpAsState 一条动画驱动（顶边锚定、向下生长/
                    // 向上收起）。2.1.1 在这里还叠了 animateContentSize，它按内容
                    // 尺寸另算一遍并裁切，与 height 动画互相抵消，展开动画被吞掉，
                    // 真机看不到展开效果（2.1.2 修复，见 error-log）。
                    .height(capsuleHeight)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(Color.White)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxHeight().padding(top = 5.dp, bottom = 5.dp),
                ) {
                    Text(
                        text = shownName.ifBlank { "Next" },
                        color = Color.Black,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (lastStatusText != null && statusAlpha > 0f) {
                        // 2.1.9：状态行下移，位于名字与胶囊底部正中间。
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = lastStatusText.orEmpty(),
                            color = Color(0xFF8A8A8A),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.graphicsLayer {
                                alpha = statusAlpha
                                // 展开时第二行随高度向下滑入，收起时先淡出上收。
                                translationY = (1f - statusAlpha) * 8f
                            },
                        )
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
            }
        }


        // 粒子层：圆圈周围星星/爱心向上飘散消失，不拦截触摸。
        if (particleProgress.value < 1f && visible) {
            val burst = particleBurst
            Box(
                modifier = Modifier
                    .offset(x = (maxWidth - diameter) / 2, y = circleTop)
                    .size(diameter),
            ) {
                repeat(particleCount) { i ->
                    val rnd = remember(burst, i) { Random(burst * 131 + i * 17) }
                    val angle = remember(burst, i) { rnd.nextFloat() * 6.283f }
                    val dist = remember(burst, i) { 0.55f + rnd.nextFloat() * 0.55f }
                    val glyph = if (i % 3 == 0) "♥" else "★"
                    val color = listOf(Color(0xFFFFC53D), Color(0xFFFF7A93), Color(0xFF6EC6FF))[i % 3]
                    val prog = particleProgress.value
                    Text(
                        text = glyph,
                        color = color,
                        fontSize = (11 + (i % 4) * 3).sp,
                        modifier = Modifier
                            .offset(
                                x = diameter * (0.5f + cos(angle) * dist * prog) - 8.dp,
                                y = diameter * (0.45f + sin(angle) * dist * prog * 0.7f - prog * 0.55f) - 8.dp,
                            )
                            .graphicsLayer { alpha = (1f - prog).coerceIn(0f, 1f) },
                    )
                }
            }
        }
        // 短句小气泡：玩偶右上方，不挡胶囊文字，约 1.5 秒淡出。
        val speech = speechText
        if (speech != null && visible) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset(y = circleTop + diameter * 0.08f),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .offset(x = diameter * 0.62f)
                        .graphicsLayer {
                            alpha = speechAlpha.value
                            translationY = (1f - speechAlpha.value) * 10f
                            outsets = balanceCapsuleShadowOutsets()
                        }
                        .balanceCapsuleDropShadow(cornerRadius = 14.dp, elevationDp = 6f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = speech,
                        color = Color.Black,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
        // 2.2.0 单击修复：透明点击层置于最上层（圆圈/TextureView/胶囊/粒子/
        // 气泡之上），标准 detectTapGestures 认单击与长按。此前手势挂在圆圈
        // 底层 Box 的 Initial pass 自定义循环，真机被上层 AndroidView
        // (TextureView) 与胶囊层拦截、单击无反应（2.1.8/2.1.9 两轮未修好）。
        // 只覆盖圆圈方形区，圆外不拦截；连续单击逐次触发不防抖；
        // 工作中单击只跳跃/粒子/短句，不打断工作动画（handleDollTap 内判定）。
        if (visible) {
            Box(
                modifier = Modifier
                    .offset(x = (maxWidth - diameter) / 2, y = circleTop)
                    .size(diameter)
                    .clip(CircleShape)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { handleDollTap() },
                            onLongPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                showRenameDialog = true
                            },
                        )
                    },
            )
        }
    }
    // 改名弹窗（2.1.8，2.1.9 COUI 化）：圆角白卡（深色随 Miuix surface）+
    // 胶囊输入框 + 蓝色确认键，阴影沿用余额胶囊同款；保存即持久化，
    // 胶囊宽度随名字自适应居中；清空保存 = 恢复默认名（助手名/角色名）。
    if (showRenameDialog) {
        var draft by remember(shownName) { mutableStateOf(shownName) }
        Dialog(onDismissRequest = { showRenameDialog = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                    .balanceCapsuleDropShadow(cornerRadius = 24.dp, elevationDp = 6f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MiuixTheme.colorScheme.surface)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "给玩偶改个名字",
                    style = MiuixTheme.textStyles.title3,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                SettingsTextField(
                    label = "名字",
                    value = draft,
                    onChange = { draft = it.take(12) },
                )
                DialogActions(
                    confirmText = "保存",
                    onCancel = { showRenameDialog = false },
                    onConfirm = {
                        val name = draft.trim()
                        tapScope.launch {
                            SettingsDataStore.updateAppearanceSettings {
                                it.copy(dollName = name)
                            }
                        }
                        showRenameDialog = false
                    },
                )
            }
        }
    }
}
