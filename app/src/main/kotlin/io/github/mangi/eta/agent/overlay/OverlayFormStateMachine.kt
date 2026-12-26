package io.github.mangi.eta.agent.overlay

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 虚拟屏舞台形变状态机（1.0.18）：纯逻辑、无 Android / Compose 依赖，可单测。
 *
 * 形态：
 * - [OverlayForm.BALL] 执行中小球（只在左上/右上角落停留）；
 * - [OverlayForm.CAPSULE] 胶囊（点按展开/收起控制按键行）；
 * - [OverlayForm.STAGE] 虚拟屏舞台（基准尺寸）；
 * - [OverlayForm.STAGE_ENLARGED] 虚拟屏舞台单击放大态（画面宽 = 屏宽约 45%，
 *   高按比例，受屏幕钳制；再单击缩回最小尺寸，屏宽 18%）；
 * - [OverlayForm.COMPLETION_BALL] 完成绿勾小球，与执行中小球严格区分：
 *   点按回对话，绝不被「小球点按变胶囊」抢走。
 *
 * 初始形态（[initialForm]）：虚拟屏任务一开始就是舞台，不先出胶囊；
 * 非虚拟屏任务初始胶囊，按设定秒数闲置变小球。虚拟屏激活期间不闲置
 * 收球（舞台/胶囊都不自动变小球），小球只能由舞台拖进角落磁吸得到。
 *
 * 转换表（事件 → 下一形态 / 副作用）；表外组合一律原地不动、无副作用：
 * ```
 * BALL            TAP_BALL（VD）        → STAGE          ENTER_STAGE（点球直接看虚拟屏）
 * BALL            TAP_BALL（无 VD）      → CAPSULE        MOVE_TOP_CENTER
 * BALL/CAPSULE    DRAG_AWAY_FROM_CORNER → STAGE          ENTER_STAGE（VD 激活时；
 *                                                          拖离左右上角区域松手）
 * BALL            DRAG_RELEASE_IN_CORNER→ BALL           SNAP_BALL_*（吸附该角）
 * CAPSULE         DRAG_RELEASE_IN_CORNER→ CAPSULE        NONE（停留原地）
 * CAPSULE         DRAG_CAPSULE_PULL_DOWN→ STAGE          ENTER_STAGE（VD 时下拉变虚拟屏）
 * CAPSULE         DRAG_RELEASE_IN_TOP_CENTER→ CAPSULE    SNAP_CAPSULE_TOP_CENTER
 * CAPSULE         TAP_CAPSULE           → CAPSULE        TOGGLE_CONTROLS
 * CAPSULE         IDLE_TIMEOUT（无 VD） → BALL           MOVE_BALL_TOP_RIGHT
 * CAPSULE/STAGE_* IDLE_TIMEOUT（VD）    → 不变           NONE（虚拟屏不闲置收球）
 * STAGE/STAGE_ENLARGED TAP_STAGE        → STAGE          SHRINK_STAGE（非最小单击缩到最小，1.6.4）
 * STAGE（最小）        TAP_STAGE        → STAGE_ENLARGED ENLARGE_STAGE（最小单击恢复之前大小，1.6.5）
 * STAGE_*         DOUBLE_TAP_STAGE      → STAGE_*（不变） TOGGLE_MUTE
 * STAGE_*         DRAG_TO_CORNER_LEFT   → BALL           SNAP_BALL_TOP_LEFT
 * STAGE_*         DRAG_TO_CORNER_RIGHT  → BALL           SNAP_BALL_TOP_RIGHT
 * STAGE_*         DRAG_STAGE_TO_TOP_CENTER→ CAPSULE      SNAP_CAPSULE_TOP_CENTER
 *                                                          （顶部中心第三磁吸点，
 *                                                          吸入后变胶囊吸附顶部中心）
 * STAGE_*         DRAG_RELEASE_OUTSIDE  → STAGE_*（不变） NONE（停留原地）
 * STAGE_*         HANDLE_RESIZE         → STAGE_*（不变） NONE
 * BALL/CAPSULE/
 * STAGE_*         TASK_FINISHED         → COMPLETION_BALL MOVE_BALL_TOP_RIGHT
 * COMPLETION_BALL TAP_BALL              → COMPLETION_BALL RETURN_TO_CONVERSATION
 * COMPLETION_BALL 其余事件              → COMPLETION_BALL NONE（10 秒消失由计时负责）
 * ```
 * 贴边耳、补充输入面板是非 VD / 临时子态，不进本状态机：贴边耳点按先回
 * CAPSULE，补充面板关闭后回胶囊控制行，两者都不改变上表语义。
 * 每次形态变化（[Transition.morph]）宿主都做尺寸/圆角/位置连续 morph、
 * 内容交叉淡入并轻震一下；同形态副作用（静音/展开控制区）不 morph。
 */
internal enum class OverlayForm {
    BALL,
    CAPSULE,
    STAGE,
    STAGE_ENLARGED,
    COMPLETION_BALL,
}

internal enum class OverlayFormEvent {
    TAP_BALL,
    TAP_CAPSULE,
    TAP_STAGE,
    DOUBLE_TAP_STAGE,
    DRAG_STAGE_TO_CORNER_LEFT,
    DRAG_STAGE_TO_CORNER_RIGHT,
    DRAG_STAGE_RELEASE_OUTSIDE,
    /** 小球/胶囊被拖离左右上角区域后松手（VD 激活时变虚拟屏舞台）。 */
    DRAG_AWAY_FROM_CORNER,
    /** 小球/胶囊在左右上角区域内松手（小球吸附角落，胶囊停留）。 */
    DRAG_RELEASE_IN_CORNER_LEFT,
    DRAG_RELEASE_IN_CORNER_RIGHT,
    /** 舞台拖到顶部中心磁吸点松手（变胶囊吸附顶部中心）。 */
    DRAG_STAGE_TO_TOP_CENTER,
    /** 胶囊下拉手势松手（VD 激活时变虚拟屏舞台）。 */
    DRAG_CAPSULE_PULL_DOWN,
    /** 胶囊在顶部中心保留区内松手（吸附回顶部中心，保持胶囊）。 */
    DRAG_RELEASE_IN_TOP_CENTER,
    HANDLE_RESIZE,
    IDLE_TIMEOUT,
    TASK_FINISHED,
}

internal enum class OverlayFormEffect {
    NONE,
    MOVE_TOP_CENTER,
    /** 进入虚拟屏舞台（初始/拖离角落，落点由宿主按场景给）。 */
    ENTER_STAGE,
    /** 最小状态单击恢复之前大小/放大（1.6.5 恢复，1.6.4 曾弄丢）。 */
    ENLARGE_STAGE,
    /** 单击舞台缩到最小大小（屏宽 18%，原地，位置钳制）。 */
    SHRINK_STAGE,
    /** 变胶囊并吸附顶部中心（舞台吸入顶部中心 / 胶囊松手回顶部中心）。 */
    SNAP_CAPSULE_TOP_CENTER,
    SNAP_BALL_TOP_LEFT,
    SNAP_BALL_TOP_RIGHT,
    MOVE_BALL_TOP_RIGHT,
    TOGGLE_CONTROLS,
    TOGGLE_MUTE,
    RETURN_TO_CONVERSATION,
}

internal object OverlayFormStateMachine {

    data class Transition(
        val from: OverlayForm,
        val next: OverlayForm,
        val effect: OverlayFormEffect,
    ) {
        /** 形态真的变了才 morph + 震动；同形态副作用不算形变。 */
        val morph: Boolean get() = next != from
    }

    /** 任务初始形态：虚拟屏任务直接舞台，非虚拟屏任务胶囊。 */
    fun initialForm(virtualDisplayActive: Boolean): OverlayForm =
        if (virtualDisplayActive) OverlayForm.STAGE else OverlayForm.CAPSULE

    fun transition(
        form: OverlayForm,
        event: OverlayFormEvent,
        virtualDisplayActive: Boolean,
        stageAtMin: Boolean = false,
    ): Transition {
        val result = when (form) {
            OverlayForm.BALL -> when (event) {
                // 虚拟屏小球单击直接变虚拟屏；普通任务小球单击变胶囊回顶部中心。
                OverlayFormEvent.TAP_BALL ->
                    if (virtualDisplayActive) {
                        OverlayForm.STAGE to OverlayFormEffect.ENTER_STAGE
                    } else {
                        OverlayForm.CAPSULE to OverlayFormEffect.MOVE_TOP_CENTER
                    }
                OverlayFormEvent.DRAG_AWAY_FROM_CORNER ->
                    if (virtualDisplayActive) {
                        OverlayForm.STAGE to OverlayFormEffect.ENTER_STAGE
                    } else {
                        form to OverlayFormEffect.NONE
                    }
                OverlayFormEvent.DRAG_RELEASE_IN_CORNER_LEFT ->
                    OverlayForm.BALL to OverlayFormEffect.SNAP_BALL_TOP_LEFT
                OverlayFormEvent.DRAG_RELEASE_IN_CORNER_RIGHT ->
                    OverlayForm.BALL to OverlayFormEffect.SNAP_BALL_TOP_RIGHT
                OverlayFormEvent.TASK_FINISHED ->
                    OverlayForm.COMPLETION_BALL to OverlayFormEffect.MOVE_BALL_TOP_RIGHT
                else -> form to OverlayFormEffect.NONE
            }
            OverlayForm.CAPSULE -> when (event) {
                // 胶囊点按只展开/收起控制按键行；进舞台靠拖离角落（或任务初始）。
                OverlayFormEvent.TAP_CAPSULE ->
                    OverlayForm.CAPSULE to OverlayFormEffect.TOGGLE_CONTROLS
                // 胶囊下拉变虚拟屏（仅 VD；无 VD 下拉只是普通拖动停留）。
                OverlayFormEvent.DRAG_CAPSULE_PULL_DOWN ->
                    if (virtualDisplayActive) {
                        OverlayForm.STAGE to OverlayFormEffect.ENTER_STAGE
                    } else {
                        form to OverlayFormEffect.NONE
                    }
                OverlayFormEvent.DRAG_RELEASE_IN_TOP_CENTER ->
                    OverlayForm.CAPSULE to OverlayFormEffect.SNAP_CAPSULE_TOP_CENTER
                OverlayFormEvent.DRAG_AWAY_FROM_CORNER ->
                    if (virtualDisplayActive) {
                        OverlayForm.STAGE to OverlayFormEffect.ENTER_STAGE
                    } else {
                        form to OverlayFormEffect.NONE
                    }
                OverlayFormEvent.IDLE_TIMEOUT ->
                    if (virtualDisplayActive) {
                        // 虚拟屏任务不闲置收球。
                        form to OverlayFormEffect.NONE
                    } else {
                        OverlayForm.BALL to OverlayFormEffect.MOVE_BALL_TOP_RIGHT
                    }
                OverlayFormEvent.TASK_FINISHED ->
                    OverlayForm.COMPLETION_BALL to OverlayFormEffect.MOVE_BALL_TOP_RIGHT
                else -> form to OverlayFormEffect.NONE
            }
            OverlayForm.STAGE, OverlayForm.STAGE_ENLARGED -> when (event) {
                // 1.6.5：非最小单击缩到最小（1.6.4）；已是最小单击
                // 恢复之前大小/放大形态（1.6.4 弄丢，本版恢复），不冲突。
                OverlayFormEvent.TAP_STAGE ->
                    if (stageAtMin) {
                        OverlayForm.STAGE_ENLARGED to OverlayFormEffect.ENLARGE_STAGE
                    } else {
                        OverlayForm.STAGE to OverlayFormEffect.SHRINK_STAGE
                    }
                OverlayFormEvent.DOUBLE_TAP_STAGE ->
                    form to OverlayFormEffect.TOGGLE_MUTE
                OverlayFormEvent.DRAG_STAGE_TO_CORNER_LEFT ->
                    OverlayForm.BALL to OverlayFormEffect.SNAP_BALL_TOP_LEFT
                OverlayFormEvent.DRAG_STAGE_TO_CORNER_RIGHT ->
                    OverlayForm.BALL to OverlayFormEffect.SNAP_BALL_TOP_RIGHT
                OverlayFormEvent.DRAG_STAGE_TO_TOP_CENTER ->
                    OverlayForm.CAPSULE to OverlayFormEffect.SNAP_CAPSULE_TOP_CENTER
                OverlayFormEvent.IDLE_TIMEOUT ->
                    // 虚拟屏舞台不闲置收球（无 VD 时舞台本不存在，同样不动）。
                    form to OverlayFormEffect.NONE
                OverlayFormEvent.TASK_FINISHED ->
                    OverlayForm.COMPLETION_BALL to OverlayFormEffect.MOVE_BALL_TOP_RIGHT
                // 松手在磁吸区外、拉手缩放：形态不变，停留/保持放大标记。
                OverlayFormEvent.DRAG_STAGE_RELEASE_OUTSIDE,
                OverlayFormEvent.HANDLE_RESIZE,
                -> form to OverlayFormEffect.NONE
                else -> form to OverlayFormEffect.NONE
            }
            OverlayForm.COMPLETION_BALL -> when (event) {
                // 完成小球点按只回对话；不展开胶囊、不进舞台、不被闲置计时抢走。
                OverlayFormEvent.TAP_BALL ->
                    OverlayForm.COMPLETION_BALL to OverlayFormEffect.RETURN_TO_CONVERSATION
                else -> form to OverlayFormEffect.NONE
            }
        }
        return Transition(from = form, next = result.first, effect = result.second)
    }

    fun isStage(form: OverlayForm): Boolean =
        form == OverlayForm.STAGE || form == OverlayForm.STAGE_ENLARGED
}

/** 顶部磁吸锚点：左上角、右上角与顶部中心（1.0.18 新增第三磁吸点）。 */
internal enum class OverlayTopCorner { LEFT, RIGHT, CENTER }

/**
 * 舞台尺寸与磁吸的纯几何策略。
 *
 * 舞台画面无外框、无内边距贴边铺满画面区；窗口在画面四周只留一圈
 * 紧凑的 [STAGE_SHADOW_MARGIN_DP] 透明边距承载整圈柔和阴影（1.0.18
 * 由 20dp 缩到 6dp，消除透明框感与触摸死区，阴影同步收紧），
 * 窗口宽 = 画面宽 + 2×边距。
 * 初始画面宽 = 屏宽 18%。[stageScale] 以 [STAGE_BASE_WIDTH_DP] 为 1.0
 * 基准（画面宽 dp / 基准），拉手拖动位移与画面宽变化 1:1 对应。
 */
internal object OverlayStageGeometry {

    /** stageScale = 1 时的画面宽（dp），接近 1.0.15 默认画布宽，旧持久化值不跳变。 */
    const val STAGE_BASE_WIDTH_DP = 160f

    /** 初始舞台画面宽占屏宽比例（沿用 1.0.15 最小口径）。 */
    const val STAGE_MIN_WIDTH_FRACTION = 0.18f

    /** 单击舞台放大目标：画面宽占屏宽约 45%（参照截图抖音舞台大小），高按比例。 */
    const val STAGE_ENLARGED_WIDTH_FRACTION = 0.45f

    /**
     * 舞台窗口四周为整圈阴影预留的透明边距（dp）。1.0.17 的 20dp 边距
     * 形成一圈透明框/触摸死区；1.0.18 收紧到 6dp，阴影 elevation 同步
     * 降低（见舞台 UI），整圈阴影保留但不再有透明框感，死区只剩 6dp 窄环。
     */
    const val STAGE_SHADOW_MARGIN_DP = 6

    /** 舞台窗口宽（dp）= 画面宽 + 两侧阴影边距。 */
    fun stageWindowWidthDp(scale: Float): Float =
        stageWidthDp(scale) + STAGE_SHADOW_MARGIN_DP * 2f

    /** 舞台窗口高（dp）= 画面高 + 上下阴影边距。 */
    fun stageWindowHeightDp(scale: Float, aspectRatio: Float): Float =
        stageHeightDp(scale, aspectRatio) + STAGE_SHADOW_MARGIN_DP * 2f

    /** 单击放大目标画面宽（dp）= 屏宽 × [STAGE_ENLARGED_WIDTH_FRACTION]。 */
    fun enlargedWidthDp(screenWidthDp: Float): Float =
        screenWidthDp * STAGE_ENLARGED_WIDTH_FRACTION

    /**
     * 单击放大目标倍率：画面宽到屏宽约 45%，钳制到 [maxScale]（不超屏），
     * 且不小于当前倍率（当前已 ≥45% 时返回当前值，宿主据此不进放大态，
     * 避免单击无变化却翻转放大标记）。
     */
    fun enlargedScale(currentScale: Float, screenWidthDp: Float, maxScale: Float): Float =
        minOf(enlargedWidthDp(screenWidthDp) / STAGE_BASE_WIDTH_DP, maxScale)
            .coerceAtLeast(currentScale)

    /** 当前尺寸单击后是否真的能放大（放大后宽至少多 1%）。 */
    fun canEnlarge(currentScale: Float, screenWidthDp: Float, maxScale: Float): Boolean =
        enlargedScale(currentScale, screenWidthDp, maxScale) > currentScale * 1.01f

    /** 拉手可缩到的最小画面宽占屏宽比例（略小于最小形态，留一点手感余量）。 */
    const val STAGE_HANDLE_MIN_WIDTH_FRACTION = 0.14f

    /**
     * 舞台磁吸触发的紧贴距离（dp）：量的是画面边缘到屏幕边的间隙——
     * 左/右上角要求画面侧边距屏幕侧边、画面顶边距顶部安全线
     * （状态栏/挖孔 inset 下沿）都 ≤14dp 才触发粒子与吸入；顶部中心
     * 要求画面顶边紧贴顶部安全线 ≤14dp 且画面顶部中心与前置摄像头
     * 挖孔中心横向对齐 ≤[MAGNETIC_CENTER_TOLERANCE_DP]。不再隔空吸
     * （1.0.18 为角距锚点 48dp，远离角落也会被吸）。
     * 画面四周有 [STAGE_SHADOW_MARGIN_DP] 阴影边距且窗口被钳在安全区
     * 内，间隙最小约 6dp，强度按「间隙从 14dp 收紧到 6dp」归一。
     */
    const val MAGNETIC_THRESHOLD_DP = 14

    /** 顶部中心磁吸的横向对齐容差（dp）：画面顶部中心距挖孔中心。 */
    const val MAGNETIC_CENTER_TOLERANCE_DP = 16

    /**
     * 磁吸保持区（dp）：已进入紧贴磁吸后，拖动中放宽到间隙 ≤24dp
     * 仍保持磁吸（防抖，手指微抖不反复进出粒子/吸入判定），松手
     * 在保持区内同样吸入；从未进入紧贴区则 24dp 内不触发。
     */
    const val MAGNETIC_RELEASE_THRESHOLD_DP = 24

    /**
     * 小球/胶囊保留区半径（dp）：量的是窗口中心到锚点的距离，小球吸附
     * 角落时中心距锚点已约 62dp，胶囊顶部中心时中心距锚点约 34dp，
     * 故松手保留区维持 96dp 不随舞台磁吸阈值缩短，否则吸附态小拖即
     * 误判拖离变舞台。粒子显形另用更紧的 [CORNER_PARTICLE_THRESHOLD_DP]。
     */
    const val CORNER_RETENTION_THRESHOLD_DP = 96

    /**
     * 小球/胶囊拖动时角落粒子显形的中心距阈值（dp）：小球吸附角落时
     * 中心距锚点约 62dp，取 72dp 只在真正贴角时显形，不再 96dp
     * 隔空出粒子；松手保留判定仍用 [CORNER_RETENTION_THRESHOLD_DP]。
     */
    const val CORNER_PARTICLE_THRESHOLD_DP = 72

    /** 胶囊下拉变虚拟屏的下拉距离阈值（dp）：下拉超过它且纵向占主导才触发。 */
    const val CAPSULE_PULL_DOWN_THRESHOLD_DP = 56

    fun minScale(screenWidthDp: Float): Float =
        screenWidthDp * STAGE_MIN_WIDTH_FRACTION / STAGE_BASE_WIDTH_DP

    fun handleMinScale(screenWidthDp: Float): Float =
        screenWidthDp * STAGE_HANDLE_MIN_WIDTH_FRACTION / STAGE_BASE_WIDTH_DP

    /**
     * 拉手可放到的最大倍率：画面宽不超屏宽留边，画面高不超可用高
     * （[aspectRatio] = 画面宽 / 高）。下限不低于拉手最小倍率，极端小屏也不倒挂。
     */
    fun handleMaxScale(
        screenWidthDp: Float,
        usableHeightDp: Float,
        aspectRatio: Float,
        edgeMarginDp: Float = 16f,
    ): Float {
        val byWidth = (screenWidthDp - edgeMarginDp) / STAGE_BASE_WIDTH_DP
        val byHeight = if (aspectRatio > 0f) {
            usableHeightDp * aspectRatio / STAGE_BASE_WIDTH_DP
        } else {
            byWidth
        }
        return minOf(byWidth, byHeight).coerceAtLeast(handleMinScale(screenWidthDp))
    }

    fun stageWidthDp(scale: Float): Float = STAGE_BASE_WIDTH_DP * scale

    fun stageHeightDp(scale: Float, aspectRatio: Float): Float =
        if (aspectRatio > 0f) stageWidthDp(scale) / aspectRatio else stageWidthDp(scale)

    /**
     * 胶囊顶部中心落点（小球点按变胶囊 / 舞台吸入顶部中心的终点）：
     * 胶囊水平中心与前置摄像头挖孔中心 [centerXPx] 对齐（读不到挖孔
     * 时传 null 回退屏宽中点）；纵向仍落在顶部安全线下边距处，
     * 不压进状态栏/挖孔区。
     */
    fun topCenterPosition(
        screenWidthPx: Int,
        windowWidthPx: Int,
        topInsetPx: Int,
        edgeMarginPx: Int,
        centerXPx: Int? = null,
    ): OverlayCapsulePosition {
        val maxX = (screenWidthPx - windowWidthPx).coerceAtLeast(0)
        val centerX = centerXPx ?: (screenWidthPx / 2)
        return OverlayCapsulePosition(
            xPx = (centerX - windowWidthPx / 2).coerceIn(0, maxX),
            yPx = topInsetPx.coerceAtLeast(0) + edgeMarginPx.coerceAtLeast(0),
            dockEdge = OverlayDockEdge.NONE,
        )
    }

    /** 舞台窗口左上角落点（虚拟屏任务初始舞台的终点）。 */
    fun topLeftStagePosition(topInsetPx: Int, edgeMarginPx: Int): OverlayCapsulePosition =
        OverlayCapsulePosition(
            xPx = edgeMarginPx.coerceAtLeast(0),
            yPx = topInsetPx.coerceAtLeast(0) + edgeMarginPx.coerceAtLeast(0),
            dockEdge = OverlayDockEdge.NONE,
        )

    /** 小球吸附到左上 / 右上角的落点（磁吸松手、闲置、完成共用）。 */
    fun cornerBallPosition(
        corner: OverlayTopCorner,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        ballWidthPx: Int,
        ballHeightPx: Int,
        edgeMarginPx: Int,
    ): OverlayCapsulePosition {
        val margin = edgeMarginPx.coerceAtLeast(0)
        val maxX = (screenWidthPx - ballWidthPx).coerceAtLeast(0)
        val x = when (corner) {
            OverlayTopCorner.LEFT -> margin.coerceIn(0, maxX)
            OverlayTopCorner.RIGHT -> (maxX - margin).coerceIn(0, maxX)
            // 顶部中心不是小球落点（小球只吸附左右角）；防御性取居中。
            OverlayTopCorner.CENTER -> (maxX / 2).coerceIn(0, maxX)
        }
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenHeightPx - bottomInsetPx - ballHeightPx).coerceAtLeast(minY)
        val y = (minY + margin).coerceIn(minY, maxY)
        return OverlayCapsulePosition(xPx = x, yPx = y, dockEdge = OverlayDockEdge.NONE)
    }

    /** 磁吸判定结果：[strength] 0 = 刚进磁吸区边缘，1 = 已贴到角落落点。 */
    data class Magnetic(
        val corner: OverlayTopCorner,
        val strength: Float,
        val distancePx: Float,
    )

    /**
     * 舞台是否紧贴左上/右上角进入磁吸区。量的是画面边缘间隙：
     * 左角 gapX = 画面左边到屏幕左边的距离，右角 gapX = 画面右边
     * 到屏幕右边的距离，gapY = 画面顶边到顶部安全线（[topInsetPx]）
     * 的距离；两侧间隙都 ≤[thresholdPx]（紧贴判定，默认
     * [MAGNETIC_THRESHOLD_DP]，保持区传 [MAGNETIC_RELEASE_THRESHOLD_DP]）
     * 才触发，取间隙更小的一侧。[minGapPx] 为窗口钳制下能达到的
     * 最小间隙（阴影边距），强度按间隙从触发阈值收紧到最小间隙归一，
     * 贴死时强度 1；保持区内（间隙超过触发阈值）强度给下限防抖显形。
     * [windowXPx]/[windowYPx]/[windowWidthPx] 传画面（非窗口）坐标。
     */
    fun magneticCorner(
        windowXPx: Int,
        windowYPx: Int,
        windowWidthPx: Int,
        screenWidthPx: Int,
        topInsetPx: Int,
        thresholdPx: Int,
        triggerThresholdPx: Int = thresholdPx,
        minGapPx: Int = 0,
    ): Magnetic? {
        if (thresholdPx <= 0) return null
        val gapY = windowYPx - topInsetPx.coerceAtLeast(0)
        val leftGap = maxOf(windowXPx, gapY)
        val rightGap = maxOf(screenWidthPx - (windowXPx + windowWidthPx), gapY)
        val (corner, gap) = if (leftGap <= rightGap) {
            OverlayTopCorner.LEFT to leftGap
        } else {
            OverlayTopCorner.RIGHT to rightGap
        }
        if (gap > thresholdPx) return null
        return Magnetic(
            corner = corner,
            strength = tightStrength(gap, triggerThresholdPx, minGapPx, thresholdPx),
            distancePx = gap.toFloat(),
        )
    }

    /**
     * 舞台是否紧贴顶部边并与挖孔对齐进入顶部中心磁吸区：画面顶边
     * 间隙（到顶部安全线）≤[thresholdPx] 且画面顶部中心距挖孔中心
     * [anchorCenterXPx] 横向 ≤[centerTolerancePx] 才触发。松手吸入
     * 后变胶囊，胶囊水平中心与挖孔中心对齐；拖动中粒子向挖孔中心
     * 螺旋吸入。保持区口径同 [magneticCorner]。
     */
    fun magneticTopCenter(
        windowXPx: Int,
        windowYPx: Int,
        windowWidthPx: Int,
        anchorCenterXPx: Int,
        topInsetPx: Int,
        thresholdPx: Int,
        centerTolerancePx: Int,
        triggerThresholdPx: Int = thresholdPx,
        triggerCenterTolerancePx: Int = centerTolerancePx,
        minGapPx: Int = 0,
    ): Magnetic? {
        if (thresholdPx <= 0 || centerTolerancePx <= 0) return null
        val gapY = windowYPx - topInsetPx.coerceAtLeast(0)
        val centerDx = kotlin.math.abs(windowXPx + windowWidthPx / 2 - anchorCenterXPx)
        if (gapY > thresholdPx || centerDx > centerTolerancePx) return null
        // 强度取顶边间隙与横向对齐两者更弱的一个，两者都贴死才满强度。
        val strength = minOf(
            tightStrength(gapY, triggerThresholdPx, minGapPx, thresholdPx),
            tightStrength(centerDx, triggerCenterTolerancePx, 0, centerTolerancePx),
        )
        return Magnetic(
            corner = OverlayTopCorner.CENTER,
            strength = strength,
            distancePx = maxOf(gapY, centerDx).toFloat(),
        )
    }

    /**
     * 紧贴强度：间隙 = [minGapPx]（贴死）为 1，= [triggerThresholdPx]
     * （刚进触发区）为 0；保持区内间隙超过触发阈值时给 0.25 下限，
     * 粒子不突然熄灭。间隙为负（画面越过安全线，钳制下不应发生）
     * 按贴死处理。
     */
    private fun tightStrength(
        gapPx: Int,
        triggerThresholdPx: Int,
        minGapPx: Int,
        gateThresholdPx: Int,
    ): Float {
        val range = (triggerThresholdPx - minGapPx).coerceAtLeast(1)
        val strength = (1f - (gapPx - minGapPx).toFloat() / range).coerceIn(0f, 1f)
        return if (gateThresholdPx > triggerThresholdPx) {
            strength.coerceAtLeast(0.25f)
        } else {
            strength
        }
    }

    /** 角落与顶部中心同时在磁吸区内时取距离更近的锚点；都为 null 返回 null。 */
    fun nearestMagnetic(a: Magnetic?, b: Magnetic?): Magnetic? = when {
        a == null -> b
        b == null -> a
        a.distancePx <= b.distancePx -> a
        else -> b
    }

    /**
     * 胶囊下拉手势判定：下拉位移达到 [thresholdPx] 且纵向明显占主导
     * （|dy| > |dx| × 1.5），横向拖动/斜拖不误判为下拉变虚拟屏。
     */
    fun isCapsulePullDown(totalDxPx: Float, totalDyPx: Float, thresholdPx: Int): Boolean =
        thresholdPx > 0 && totalDyPx >= thresholdPx &&
            totalDyPx > kotlin.math.abs(totalDxPx) * 1.5f

    /**
     * 胶囊是否还在顶部中心保留区内：量胶囊中心到顶部中心落点的胶囊
     * 中心（[anchorCenterYPx] 为胶囊吸附顶部中心时的中心 y）的距离；
     * 区内松手吸附回顶部中心保持胶囊，区外（且非下拉/非角落）拖离变舞台。
     */
    fun nearTopCenter(
        centerXPx: Float,
        centerYPx: Float,
        screenWidthPx: Int,
        anchorCenterYPx: Float,
        thresholdPx: Int,
        anchorCenterXPx: Float = screenWidthPx / 2f,
    ): Magnetic? {
        if (thresholdPx <= 0) return null
        val distance = hypot(centerXPx - anchorCenterXPx, centerYPx - anchorCenterYPx)
        if (distance > thresholdPx) return null
        return Magnetic(
            corner = OverlayTopCorner.CENTER,
            strength = (1f - distance / thresholdPx).coerceIn(0f, 1f),
            distancePx = distance,
        )
    }

    /**
     * 小球/胶囊是否还在左右上角区域内：量窗口中心到角落落点
     * （边距内缩的左上/右上点）的直线距离，取更近一侧；超过
     * [thresholdPx] 返回 null，松手即「拖离角落」变舞台。胶囊在顶部
     * 居中时中心距角落已超阈值，拖动松手自然进舞台；小球吸附在角落
     * 时中心距落点约半个球径，在区内。
     */
    fun nearTopCorner(
        centerXPx: Float,
        centerYPx: Float,
        screenWidthPx: Int,
        topInsetPx: Int,
        edgeMarginPx: Int,
        thresholdPx: Int,
    ): Magnetic? {
        if (thresholdPx <= 0) return null
        val margin = edgeMarginPx.coerceAtLeast(0)
        val anchorY = topInsetPx.coerceAtLeast(0) + margin
        val leftDistance = hypot(centerXPx - margin, centerYPx - anchorY)
        val rightDistance = hypot(centerXPx - (screenWidthPx - margin), centerYPx - anchorY)
        val (corner, distance) = if (leftDistance <= rightDistance) {
            OverlayTopCorner.LEFT to leftDistance
        } else {
            OverlayTopCorner.RIGHT to rightDistance
        }
        if (distance > thresholdPx) return null
        return Magnetic(
            corner = corner,
            strength = (1f - distance / thresholdPx).coerceIn(0f, 1f),
            distancePx = distance,
        )
    }

    /**
     * 磁吸拉拽偏移：拖动中把舞台朝紧贴方向拉一段（角落朝屏幕角、
     * 顶部中心朝挖孔对齐位与顶部安全线），强度越高拉得越狠
     * （strength² 曲线，刚进区几乎不拉、贴紧时明显被吸住），
     * 最多拉掉剩余间隙的一半，手指位置与舞台不脱节、松手判定
     * 仍按原始位置。[windowXPx]/[windowYPx]/[windowWidthPx] 传
     * 画面坐标，[minGapPx] 为贴死间隙（阴影边距），拉拽不越过它。
     */
    fun magneticPullOffsetPx(
        magnetic: Magnetic,
        windowXPx: Int,
        windowYPx: Int,
        windowWidthPx: Int,
        screenWidthPx: Int,
        topInsetPx: Int,
        anchorCenterXPx: Int = screenWidthPx / 2,
        minGapPx: Int = 0,
    ): Pair<Int, Int> {
        val top = topInsetPx.coerceAtLeast(0)
        val (remainingX, remainingY) = when (magnetic.corner) {
            // 剩余间隙：画面边缘距贴死位置还有多远，拉拽方向朝它收紧。
            OverlayTopCorner.LEFT ->
                (minGapPx - windowXPx) to (top + minGapPx - windowYPx)
            OverlayTopCorner.RIGHT ->
                (screenWidthPx - minGapPx - (windowXPx + windowWidthPx)) to
                    (top + minGapPx - windowYPx)
            OverlayTopCorner.CENTER ->
                (anchorCenterXPx - (windowXPx + windowWidthPx / 2)) to
                    (top + minGapPx - windowYPx)
        }
        val factor = magnetic.strength * magnetic.strength * 0.5f
        return (remainingX * factor).roundToInt() to
            (remainingY * factor).roundToInt()
    }
}

/** 系统上报的挖孔矩形（DisplayCutout.boundingRects 的纯数值镜像，可单测）。 */
internal data class OverlayCutoutRect(
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int,
)

/**
 * 前置摄像头挖孔锚点：顶部中心磁吸的粒子漩涡中心与胶囊对齐位。
 * [fromSystem] = true 表示来自系统 DisplayCutout 实际矩形；
 * false 为读不到时的顶部中心估算回退。
 */
internal data class OverlayCutoutAnchor(
    val centerXPx: Int,
    val centerYPx: Int,
    val diameterPx: Int,
    val fromSystem: Boolean,
)

/**
 * 挖孔锚点解析（纯逻辑）：优先取系统 DisplayCutout.boundingRects
 * 里顶部居中的挖孔（实际中心与直径）；读不到（无挖孔上报/矩形
 * 无效）回退顶部中心估算——中心取屏宽中点、顶部安全线中点，
 * 直径取安全线高度的约六成钳制在常见挖孔范围。一加15（PLK110，
 * 1272×2772）为顶部居中单挖孔，公开参数无直径，故以系统上报为准。
 */
internal object OverlayCutoutPolicy {

    fun resolve(
        rects: List<OverlayCutoutRect>,
        screenWidthPx: Int,
        topInsetPx: Int,
        fallbackDiameterPx: Int,
    ): OverlayCutoutAnchor {
        val top = topInsetPx.coerceAtLeast(0)
        val candidate = rects
            .filter { it.rightPx > it.leftPx && it.bottomPx > it.topPx }
            // 只认顶部挖孔：矩形顶边在屏幕顶部附近（容忍状态栏内偏移），
            // 排除底部/侧边挖孔与刘海以外的上报矩形。
            .filter { it.topPx <= top.coerceAtLeast(1) }
            // 多个顶部矩形时取中心最接近屏宽中点的（居中单挖孔）。
            .minByOrNull {
                kotlin.math.abs((it.leftPx + it.rightPx) / 2 - screenWidthPx / 2)
            }
        if (candidate != null) {
            return OverlayCutoutAnchor(
                centerXPx = (candidate.leftPx + candidate.rightPx) / 2,
                centerYPx = (candidate.topPx + candidate.bottomPx) / 2,
                // 校准（1.0.20）：ColorOS 上报的 boundingRect 是挖孔安全区，
                // 远大于物理挖孔（真机圆心留太大、没对准）。物理挖孔直径
                // 约为安全区短边的五成半，并按屏宽钳上限（一加15 1272 宽
                // 上限约 84px≈4.7mm@450PPI），中心仍取矩形中心精确对准。
                diameterPx = (
                    minOf(
                        candidate.rightPx - candidate.leftPx,
                        candidate.bottomPx - candidate.topPx,
                    ) * 0.55f
                    ).toInt().coerceIn(36, (screenWidthPx * 0.066f).toInt().coerceAtLeast(36)),
                fromSystem = true,
            )
        }
        return OverlayCutoutAnchor(
            centerXPx = screenWidthPx / 2,
            centerYPx = top / 2,
            diameterPx = fallbackDiameterPx.coerceAtLeast(1),
            fromSystem = false,
        )
    }
}
