package io.github.mangi.eta.ui.animation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * 全仓可见动画的统一规范。所有页面级切换、弹窗/抽屉的自绘部分、设置页展开、
 * 消息操作、思考/工具行展开折叠、列表项增删、开关与卡片入场都应从这里取规格，
 * 不再在调用点散写时长与曲线。
 *
 * 节奏分三档，避免过短（<150ms）造成的闪变，也避免把阅读路径拖慢：
 * - [FastMillis] 200ms：快速反馈——按压、开关、图标/颜色切换、消息操作行显隐。
 * - [StandardMillis] 340ms：标准——展开折叠、列表项增删、卡片入场、内容切换。
 * - [EmphasizedMillis] 420ms：强调——整块区域出现、弹窗/抽屉自绘入场、页面级状态切换。
 * 退出统一 [ExitMillis] 220ms：比进入略快让出画面，但不闪变。
 *
 * 曲线统一 [FastOutSlowInEasing]（先快后慢，落点干净）；空间量（尺寸、位移、缩放）
 * 优先用阻尼比 [DampingRatio] 的弹簧，可被打断且速度连续。
 *
 * 不适用范围（保持原速，不要套用本规范）：流式节流、加载转圈、进度推进、打字机、
 * 呼吸/扫光等功能性循环、消息正文入场、滚动与手势跟随。
 *
 * 性能约束：只驱动 alpha / offset / scale / 尺寸；扁平模式不引入毛玻璃；
 * 下面的过渡对象都是单例，绘制阶段不分配新对象。
 */
object MotionTokens {
    /** 快速反馈：按压、开关、颜色/图标切换。 */
    const val FastMillis = 200

    /** 标准：展开折叠、显隐、列表项增删、卡片入场。 */
    const val StandardMillis = 340

    /** 强调：整块区域出现、弹窗/抽屉自绘入场、页面级状态切换。 */
    const val EmphasizedMillis = 420

    /** 退出：略快于进入，但不低于快速反馈档，避免闪变。 */
    const val ExitMillis = 220

    /** 统一曲线：先快后慢。 */
    val Easing: Easing = FastOutSlowInEasing

    /** 弹簧阻尼比：轻微过冲后干净落定（规范区间 0.85–0.9）。 */
    const val DampingRatio = 0.88f

    /** 按压弹簧阻尼比：贴手、几乎不过冲。 */
    const val PressDampingRatio = 0.9f

    /** 松开回弹弹簧阻尼比：带一点弹性复位。 */
    const val ReleaseDampingRatio = 0.85f

    // 弹簧刚度：数值越大越快。空间量约标准档落定，按压贴手，松开稍缓。
    private const val SpatialStiffness = 380f
    private const val PressStiffness = 900f
    private const val ReleaseStiffness = 420f

    /** 整块内容上移进入的最大位移（像素），内容再高也只走这一小段。 */
    private const val RiseMaxPx = 72

    fun <T> fast(delayMillis: Int = 0): FiniteAnimationSpec<T> =
        tween(FastMillis, delayMillis = delayMillis, easing = Easing)

    fun <T> standard(delayMillis: Int = 0): FiniteAnimationSpec<T> =
        tween(StandardMillis, delayMillis = delayMillis, easing = Easing)

    fun <T> emphasized(delayMillis: Int = 0): FiniteAnimationSpec<T> =
        tween(EmphasizedMillis, delayMillis = delayMillis, easing = Easing)

    fun <T> exit(delayMillis: Int = 0): FiniteAnimationSpec<T> =
        tween(ExitMillis, delayMillis = delayMillis, easing = Easing)

    /** 空间量的默认规格：尺寸、位移、缩放、圆角等都用它，可打断、速度连续。 */
    fun <T> spatial(): FiniteAnimationSpec<T> = spring(
        dampingRatio = DampingRatio,
        stiffness = SpatialStiffness,
    )

    /** 按下：迅速贴手。 */
    fun <T> press(): FiniteAnimationSpec<T> = spring(
        dampingRatio = PressDampingRatio,
        stiffness = PressStiffness,
    )

    // 卡片物理弹簧（2.1.7 侧栏/设置常用卡共用，参数一致）：缓慢平滑、弹性回弹。
    /** 入场错落滑入：低刚度慢弹簧带过冲回弹。 */
    fun <T> cardEntrance(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.72f,
        stiffness = 260f,
    )

    /** 卡片按压下沉：贴手。 */
    fun <T> cardPress(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.85f,
        stiffness = 700f,
    )

    /** 卡片松手/落位：弹性弹回。 */
    fun <T> cardRelease(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.68f,
        stiffness = 320f,
    )

    /** 拖动时其他卡让位：顺滑慢弹簧。 */
    fun <T> cardYield(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.82f,
        stiffness = 300f,
    )

    /** 每卡入场错落间隔。 */
    const val CardStaggerMillis = 70L

    /** 松开：带一点回弹地复位。 */
    fun <T> release(): FiniteAnimationSpec<T> = spring(
        dampingRatio = ReleaseDampingRatio,
        stiffness = ReleaseStiffness,
    )

    // 带可见阈值的具体类型规格：差值小于 1 像素即结束，不拖长尾帧。
    val SpatialSize: FiniteAnimationSpec<IntSize> = spring(
        dampingRatio = DampingRatio,
        stiffness = SpatialStiffness,
        visibilityThreshold = IntSize.VisibilityThreshold,
    )
    val SpatialOffset: FiniteAnimationSpec<IntOffset> = spring(
        dampingRatio = DampingRatio,
        stiffness = SpatialStiffness,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )

    /** 纵向展开（思考/工具行、设置分组）：高度走弹簧，内容稍后淡入，避免文字挤压。 */
    val ExpandEnter: EnterTransition =
        expandVertically(animationSpec = SpatialSize, expandFrom = Alignment.Top) +
            fadeIn(animationSpec = standard(delayMillis = 40))

    /** 纵向收起：与 [ExpandEnter] 对称，退出档时长。 */
    val CollapseExit: ExitTransition =
        shrinkVertically(animationSpec = exit(), shrinkTowards = Alignment.Top) +
            fadeOut(animationSpec = exit())

    /** 小行展开（消息操作行、来源行）：快速档，不拖慢阅读。 */
    val ExpandFastEnter: EnterTransition =
        expandVertically(animationSpec = fast(), expandFrom = Alignment.Top) +
            fadeIn(animationSpec = fast())

    val CollapseFastExit: ExitTransition =
        shrinkVertically(animationSpec = exit(), shrinkTowards = Alignment.Top) +
            fadeOut(animationSpec = exit())

    /** 横向展开（工具栏/地址栏控件显隐）：快速档。 */
    val ExpandHorizontalFastEnter: EnterTransition =
        expandHorizontally(animationSpec = fast(), expandFrom = Alignment.Start) +
            fadeIn(animationSpec = fast())

    val CollapseHorizontalFastExit: ExitTransition =
        shrinkHorizontally(animationSpec = exit(), shrinkTowards = Alignment.Start) +
            fadeOut(animationSpec = exit())

    /** 整块内容的出现：轻微上移并淡入，强调档。 */
    val RiseEnter: EnterTransition =
        slideInVertically(animationSpec = SpatialOffset) { minOf(it / 12, RiseMaxPx) } +
            fadeIn(animationSpec = emphasized())

    val SinkExit: ExitTransition =
        slideOutVertically(animationSpec = exit()) { minOf(it / 16, RiseMaxPx / 2) } +
            fadeOut(animationSpec = exit())

    /** 弹窗/卡片自绘入场：轻微缩放并淡入，强调档；只驱动 scale 与 alpha。 */
    val DialogEnter: EnterTransition =
        scaleIn(animationSpec = emphasized(), initialScale = 0.96f) +
            fadeIn(animationSpec = emphasized())

    val DialogExit: ExitTransition =
        scaleOut(animationSpec = exit(), targetScale = 0.96f) +
            fadeOut(animationSpec = exit())

    /** 纯淡入淡出：标准进入、退出档退出。 */
    val FadeEnter: EnterTransition = fadeIn(animationSpec = standard())
    val FadeExit: ExitTransition = fadeOut(animationSpec = exit())

    /** 纯淡入淡出快速档：控件显隐、视频控制层等高频面。 */
    val FadeFastEnter: EnterTransition = fadeIn(animationSpec = fast())
    val FadeFastExit: ExitTransition = fadeOut(animationSpec = exit())

    /**
     * 同一位置的内容切换（状态文案、模式、数值）：旧内容退出档淡出，
     * 新内容标准档淡入，宽高变化走弹簧不突跳。
     */
    val CrossFade: ContentTransform = ContentTransform(
        targetContentEnter = fadeIn(animationSpec = standard(delayMillis = 60)),
        initialContentExit = fadeOut(animationSpec = exit()),
        sizeTransform = SizeTransform(clip = false) { _, _ -> SpatialSize },
    )
}
