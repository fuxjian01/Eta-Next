package io.github.mangi.eta.agent.overlay.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StageResizePolicyTest {

    // 基准胶囊宽 296dp @3x = 888px；画布约 151×336dp @3x。
    private val baseWidthPx = 888f
    private val canvasWidthPx = 453f
    private val canvasHeightPx = 1008f
    private val handleSizePx = StageResizePolicy.HANDLE_SIZE_DP * 3f

    @Test
    fun handleHotAreaAtLeast48Dp() {
        assertTrue(StageResizePolicy.HANDLE_MIN_SIZE_DP >= 48)
        // 任何舞台尺寸下热区都不低于 48dp。
        for (width in listOf(40f, 76f, 106f, 160f, 300f)) {
            assertTrue(width.toString(), StageResizePolicy.handleSizeDp(width) >= 48f)
        }
    }

    @Test
    fun rightHandleDragRightEnlargesAndLeftShrinks() {
        // 右拉手以左上角为锚：向右拖一个基准宽，倍率 +1；向左拖缩小。
        assertEquals(
            2f,
            StageResizePolicy.scaleForDrag(1f, baseWidthPx, baseWidthPx, anchorRight = false),
            0.001f,
        )
        assertEquals(
            0.5f,
            StageResizePolicy.scaleForDrag(1f, -baseWidthPx / 2f, baseWidthPx, anchorRight = false),
            0.001f,
        )
    }

    @Test
    fun leftHandleDragLeftEnlargesAndRightShrinks() {
        // 左拉手以右上角为锚：向左拖（负位移）放大，向右拖缩小，与右拉手镜像。
        assertEquals(
            2f,
            StageResizePolicy.scaleForDrag(1f, -baseWidthPx, baseWidthPx, anchorRight = true),
            0.001f,
        )
        assertEquals(
            0.5f,
            StageResizePolicy.scaleForDrag(1f, baseWidthPx / 2f, baseWidthPx, anchorRight = true),
            0.001f,
        )
    }

    @Test
    fun zeroDragKeepsStartScaleAndDegenerateBaseWidthIsSafe() {
        assertEquals(
            0.8f,
            StageResizePolicy.scaleForDrag(0.8f, 0f, baseWidthPx, anchorRight = true),
            0.001f,
        )
        assertEquals(
            0.8f,
            StageResizePolicy.scaleForDrag(0.8f, 0f, 0f, anchorRight = false),
            0.001f,
        )
    }

    @Test
    fun dragScaleIsProportionalToRawDisplacement() {
        // 屏幕坐标总位移决定倍率，与窗口移动无关：拖 74dp（基准宽的 1/4）放大 0.25。
        assertEquals(
            1.25f,
            StageResizePolicy.scaleForDrag(1f, baseWidthPx / 4f, baseWidthPx, anchorRight = false),
            0.001f,
        )
        assertEquals(
            1.25f,
            StageResizePolicy.scaleForDrag(1f, -baseWidthPx / 4f, baseWidthPx, anchorRight = true),
            0.001f,
        )
    }

    @Test
    fun hotAreasCoverBothBottomCornersOnly() {
        val bottomY = canvasHeightPx - 1f
        // 左下角热区内（含贴边点），右拉手判定为否。
        assertTrue(
            StageResizePolicy.isInHotArea(
                1f, bottomY, canvasWidthPx, canvasHeightPx, handleSizePx, anchorRight = true,
            ),
        )
        assertFalse(
            StageResizePolicy.isInHotArea(
                1f, bottomY, canvasWidthPx, canvasHeightPx, handleSizePx, anchorRight = false,
            ),
        )
        // 右下角热区内，左拉手判定为否。
        assertTrue(
            StageResizePolicy.isInHotArea(
                canvasWidthPx - 1f, bottomY, canvasWidthPx, canvasHeightPx,
                handleSizePx, anchorRight = false,
            ),
        )
        assertFalse(
            StageResizePolicy.isInHotArea(
                canvasWidthPx - 1f, bottomY, canvasWidthPx, canvasHeightPx,
                handleSizePx, anchorRight = true,
            ),
        )
        // 画布中部与上半部不属于任何拉手。
        assertFalse(
            StageResizePolicy.isInHotArea(
                canvasWidthPx / 2f, bottomY, canvasWidthPx, canvasHeightPx,
                handleSizePx, anchorRight = true,
            ),
        )
        assertFalse(
            StageResizePolicy.isInHotArea(
                canvasWidthPx / 2f, bottomY, canvasWidthPx, canvasHeightPx,
                handleSizePx, anchorRight = false,
            ),
        )
        assertFalse(
            StageResizePolicy.isInHotArea(
                1f, canvasHeightPx / 2f, canvasWidthPx, canvasHeightPx,
                handleSizePx, anchorRight = true,
            ),
        )
        // 热区外（画布下方）不命中。
        assertFalse(
            StageResizePolicy.isInHotArea(
                1f, canvasHeightPx + 1f, canvasWidthPx, canvasHeightPx,
                handleSizePx, anchorRight = true,
            ),
        )
    }

    @Test
    fun stageGestureDistinguishesDragTapAndDoubleTapWindow() {
        // 位移超过 2.5 倍 touch slop 才算拖动（移动舞台），不触发单击/双击。
        assertTrue(StageGesturePolicy.isDrag(70f, 0f, touchSlopPx = 24f))
        assertFalse(StageGesturePolicy.isDrag(10f, 10f, touchSlopPx = 24f))
        // 短按是点按，长按不算单击切大小。
        assertTrue(StageGesturePolicy.isTap(120L))
        assertFalse(StageGesturePolicy.isTap(StageGesturePolicy.TAP_MAX_DURATION_MS + 1))
        assertEquals(220L, StageGesturePolicy.DOUBLE_TAP_WINDOW_MS)
    }

    @Test
    fun gestureClassifyPrioritizesDragThenLongPressThenDoubleTap() {
        val slop = 24f
        // 位移超阈值必为拖动：哪怕很快抬手、紧接着又点一下也不算双击。
        assertEquals(
            StageGesturePolicy.Gesture.DRAG,
            StageGesturePolicy.classify(80L, 70f, 0f, slop, secondTapWithinWindow = true),
        )
        // 长按不是点按，双击窗口内有第二击也不静音。
        assertEquals(
            StageGesturePolicy.Gesture.IGNORE,
            StageGesturePolicy.classify(
                StageGesturePolicy.TAP_MAX_DURATION_MS + 1, 0f, 0f, slop,
                secondTapWithinWindow = true,
            ),
        )
        // 短按 + 窗口内第二击 = 双击静音；短按无第二击 = 单击切大小。
        assertEquals(
            StageGesturePolicy.Gesture.DOUBLE_TAP,
            StageGesturePolicy.classify(120L, 4f, 4f, slop, secondTapWithinWindow = true),
        )
        assertEquals(
            StageGesturePolicy.Gesture.SINGLE_TAP,
            StageGesturePolicy.classify(120L, 4f, 4f, slop, secondTapWithinWindow = false),
        )
    }

    @Test
    fun handleArcHugsBottomCornerOutsidePicture() {
        // 弧线画在画面底角外侧、与画面圆角（18dp）同心紧贴角：
        // 半径 = 圆角 + 间隙，整条弧在画面外；弧最外点（间隙 +
        // 半线宽）不超出窗口 6dp 边距窄环，不被裁剪、无需加宽边距。
        assertEquals(2.8f, StageResizePolicy.HANDLE_ARC_GAP_DP, 0.001f)
        assertEquals(
            18f + StageResizePolicy.HANDLE_ARC_GAP_DP,
            StageResizePolicy.handleArcRadiusDp(18f),
            0.001f,
        )
        assertTrue(StageResizePolicy.handleArcRadiusDp(18f) > 18f)
        // 静止线宽 3.2dp、按下最粗约 5dp（含黑垫弧约 5.8dp）都不超 6dp。
        assertTrue(StageResizePolicy.handleArcOuterExtentDp(3.2f) <= 6f)
        assertTrue(StageResizePolicy.handleArcOuterExtentDp(5.8f) <= 6f)
    }

    @Test
    fun pinchScaleFollowsFingerDistanceAndClassifyPrioritizesPinch() {
        // 张开一倍放大一倍、收拢一半缩小一半，起始倍率成比例。
        assertEquals(
            1.2f,
            StageGesturePolicy.pinchScale(0.6f, 100f, 200f),
            0.001f,
        )
        assertEquals(
            0.3f,
            StageGesturePolicy.pinchScale(0.6f, 100f, 50f),
            0.001f,
        )
        // 起始距离退化（两指同点）保持原倍率，不爆缩。
        assertEquals(
            0.6f,
            StageGesturePolicy.pinchScale(0.6f, 0f, 200f),
            0.001f,
        )
        // 双指捏合优先级最高：位移再大、双击窗口内有第二击也不触发
        // 拖动/双击/单击。
        assertEquals(
            StageGesturePolicy.Gesture.PINCH,
            StageGesturePolicy.classify(
                80L, 60f, 60f, 24f,
                secondTapWithinWindow = true, pinchActive = true,
            ),
        )
    }

    @Test
    fun handleSizeAdaptsToStageWidth() {
        // 热区为舞台宽一半，保底 48dp、封顶 64dp：初始小舞台（76dp）
        // 热区仍有 48dp，大舞台封顶 64dp。
        assertEquals(53f, StageResizePolicy.handleSizeDp(106f), 0.01f)
        assertEquals(64f, StageResizePolicy.handleSizeDp(160f), 0.01f)
        assertEquals(48f, StageResizePolicy.handleSizeDp(76f), 0.01f)
        assertEquals(48f, StageResizePolicy.handleSizeDp(60f), 0.01f)
    }

    @Test
    fun magneticParticlesArePreallocatedSortedAndBounded() {
        val field = MagneticParticlePolicy.createField()
        assertEquals(MagneticParticlePolicy.COUNT, field.count)
        // 黑雾雾团大半径低 alpha 叠加，数量远少于旧硬粒子点；
        // 帧率节流约 30fps 平衡性能。
        assertEquals(240, MagneticParticlePolicy.COUNT)
        assertTrue(MagneticParticlePolicy.FRAME_MS >= 33L)
        // 范围克制在角落小区域。
        assertTrue(MagneticParticlePolicy.MAX_RADIUS_DP in 120f..160f)
        // 起始半径升序（靠内在前），强度弱时只画内圈。
        for (i in 1 until field.count) {
            assertTrue(field.startRadiusFraction[i] >= field.startRadiusFraction[i - 1])
        }
        assertTrue(field.startRadiusFraction.all { it in 0.1f..1f })
        // 同种子同场（确定性），数组预分配不随帧重建。
        val again = MagneticParticlePolicy.createField()
        assertEquals(field.startRadiusFraction[10], again.startRadiusFraction[10], 0f)
        assertEquals(field.cycleOffset[10], again.cycleOffset[10], 0f)
    }

    @Test
    fun magneticParticlesSpiralInwardAcceleratingAndDarken() {
        // 半径随生命周期收缩且后段收缩更快（加速吸入）。
        val start = 0.9f
        val r0 = MagneticParticlePolicy.radiusFractionAt(start, 0f)
        val rMid = MagneticParticlePolicy.radiusFractionAt(start, 0.5f)
        val rLate = MagneticParticlePolicy.radiusFractionAt(start, 0.9f)
        val rEnd = MagneticParticlePolicy.radiusFractionAt(start, 1f)
        assertEquals(start, r0, 0.001f)
        assertTrue(rMid < r0 && rLate < rMid && rEnd < rLate)
        assertTrue((rLate - rEnd) / 0.1f > (r0 - rMid) / 0.5f)
        // 螺旋转角单调增加且后段角速度更大（越吸越卷）。
        val aMid = MagneticParticlePolicy.spiralAngleAt(0.5f)
        val aLate = MagneticParticlePolicy.spiralAngleAt(0.9f)
        assertTrue(aMid > 0f && aLate > aMid)
        assertTrue((aLate - aMid) / 0.4f > aMid / 0.5f)
        // 越靠近中心越黑；强度为 0 时不显形。
        val nearAlpha = MagneticParticlePolicy.alphaAt(0.05f, 0.5f, 0.8f, 1f)
        val farAlpha = MagneticParticlePolicy.alphaAt(0.9f, 0.5f, 0.8f, 1f)
        assertTrue(nearAlpha > farAlpha)
        assertEquals(0f, MagneticParticlePolicy.alphaAt(0.05f, 0.5f, 0.8f, 0f), 0.001f)
        // 绘制数量随强度增长，满强度全画。
        assertTrue(
            MagneticParticlePolicy.activeCount(0.2f) <
                MagneticParticlePolicy.activeCount(1f),
        )
        assertEquals(
            MagneticParticlePolicy.COUNT,
            MagneticParticlePolicy.activeCount(1f),
        )
        // 形变期间粒子减量，给小球/胶囊/舞台形变让帧。
        assertTrue(
            MagneticParticlePolicy.activeCount(1f, reducedMotion = true) <
                MagneticParticlePolicy.activeCount(1f),
        )
        assertTrue(
            MagneticParticlePolicy.FRAME_MS_MORPH > MagneticParticlePolicy.FRAME_MS,
        )
        // 雾团大半径、低 alpha：单团柔和扩散，叠加成雾而非硬点。
        val fogField = MagneticParticlePolicy.createField()
        assertTrue(fogField.sizeDp.all { it in 16f..44f })
        assertTrue(fogField.baseAlpha.all { it in 0.16f..0.46f })
    }

    @Test
    fun centerCoreIsSmallPointAndFogDissipatesSmoothly() {
        // 顶部中心暗核直接缩成小点：满强度半径也只有 3dp，
        // 不按挖孔直径画大圆心。
        assertEquals(3f, MagneticParticlePolicy.CENTER_CORE_RADIUS_DP, 0.001f)
        assertEquals(
            3f, MagneticParticlePolicy.centerCoreRadiusDp(1f), 0.001f,
        )
        assertTrue(MagneticParticlePolicy.centerCoreRadiusDp(0f) < 3f)
        // 吸入后黑雾消散约半秒（400–600ms）平滑淡出收缩，不闪没。
        assertTrue(MagneticParticlePolicy.DISSIPATE_MS in 400..600)
        assertEquals(1f, MagneticParticlePolicy.dissipateAlpha(0f), 0.001f)
        assertTrue(
            MagneticParticlePolicy.dissipateAlpha(0.5f) in 0.01f..0.99f,
        )
        assertEquals(0f, MagneticParticlePolicy.dissipateAlpha(1f), 0.001f)
        // 消散中半径单调收缩，末端约五成半。
        assertEquals(1f, MagneticParticlePolicy.dissipateRadiusScale(0f), 0.001f)
        assertTrue(
            MagneticParticlePolicy.dissipateRadiusScale(0.5f) <
                MagneticParticlePolicy.dissipateRadiusScale(0f),
        )
        assertEquals(
            0.55f, MagneticParticlePolicy.dissipateRadiusScale(1f), 0.001f,
        )
    }
}
