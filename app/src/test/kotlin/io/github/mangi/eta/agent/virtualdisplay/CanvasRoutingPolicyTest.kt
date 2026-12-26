package io.github.mangi.eta.agent.virtualdisplay

import android.view.Display
import io.github.mangi.eta.agent.virtualdisplay.CanvasRoutingPolicy.CanvasTarget
import io.github.mangi.eta.agent.virtualdisplay.CanvasRoutingPolicy.RequestedDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasRoutingPolicyTest {

    @Test
    fun crossAppDelegationRoutesToVirtualDisplayByDefault() {
        val target = CanvasRoutingPolicy.decideLaunchTarget(
            virtualDisplayEnabled = true,
            backendAvailable = true,
            requested = RequestedDisplay.AUTO,
            targetPackage = "com.sankuai.meituan",
            foregroundPackageOnMainDisplay = "com.tencent.mm",
        )
        assertEquals(CanvasTarget.VIRTUAL_DISPLAY, target)
    }

    @Test
    fun appAlreadyInForegroundOnMainDisplayStaysOnMainDisplayToPreventTaskStealing() {
        val target = CanvasRoutingPolicy.decideLaunchTarget(
            virtualDisplayEnabled = true,
            backendAvailable = true,
            requested = RequestedDisplay.AUTO,
            targetPackage = "com.xingin.xhs",
            foregroundPackageOnMainDisplay = "com.xingin.xhs",
        )
        assertEquals(CanvasTarget.MAIN_DISPLAY, target)
    }

    @Test
    fun systemUiAndEtaOwnPackageAlwaysStayOnMainDisplay() {
        listOf(
            "io.github.mangi.eta",
            "com.android.systemui",
            "com.miui.home",
            "com.oppo.launcher",
        ).forEach { pkg ->
            val target = CanvasRoutingPolicy.decideLaunchTarget(
                virtualDisplayEnabled = true,
                backendAvailable = true,
                requested = RequestedDisplay.VIRTUAL,
                targetPackage = pkg,
                foregroundPackageOnMainDisplay = "com.tencent.mm",
            )
            assertEquals(pkg, CanvasTarget.MAIN_DISPLAY, target)
        }
    }

    @Test
    fun explicitMainRequestOrDisabledSettingRoutesToMainDisplay() {
        assertEquals(
            CanvasTarget.MAIN_DISPLAY,
            CanvasRoutingPolicy.decideLaunchTarget(
                virtualDisplayEnabled = true,
                backendAvailable = true,
                requested = RequestedDisplay.MAIN,
                targetPackage = "com.jingdong.app.mall",
                foregroundPackageOnMainDisplay = "io.github.mangi.eta",
            ),
        )
        assertEquals(
            CanvasTarget.MAIN_DISPLAY,
            CanvasRoutingPolicy.decideLaunchTarget(
                virtualDisplayEnabled = false,
                backendAvailable = true,
                requested = RequestedDisplay.AUTO,
                targetPackage = "com.jingdong.app.mall",
                foregroundPackageOnMainDisplay = "io.github.mangi.eta",
            ),
        )
        assertEquals(
            CanvasTarget.MAIN_DISPLAY,
            CanvasRoutingPolicy.decideLaunchTarget(
                virtualDisplayEnabled = true,
                backendAvailable = false,
                requested = RequestedDisplay.VIRTUAL,
                targetPackage = "com.jingdong.app.mall",
                foregroundPackageOnMainDisplay = "io.github.mangi.eta",
            ),
        )
    }

    @Test
    fun requestedDisplayParsesValidModesAndRejectsUnknownValues() {
        assertEquals(RequestedDisplay.AUTO, RequestedDisplay.parse(null))
        assertEquals(RequestedDisplay.AUTO, RequestedDisplay.parse(""))
        assertEquals(RequestedDisplay.AUTO, RequestedDisplay.parse("auto"))
        assertEquals(RequestedDisplay.VIRTUAL, RequestedDisplay.parse("virtual"))
        assertEquals(RequestedDisplay.MAIN, RequestedDisplay.parse("main"))
        assertNull(RequestedDisplay.parse("invalid_display"))
    }

    @Test
    fun isVirtualDisplayDistinguishesVirtualIdsFromDefaultAndInvalidDisplays() {
        assertFalse(CanvasRoutingPolicy.isVirtualDisplay(Display.DEFAULT_DISPLAY))
        assertFalse(CanvasRoutingPolicy.isVirtualDisplay(Display.INVALID_DISPLAY))
        assertTrue(CanvasRoutingPolicy.isVirtualDisplay(2))
    }

    @Test
    fun trustedInteractiveFlagsUsePlatformFocusBitsAndDestroyContentOnRemoval() {
        val flags = CanvasRoutingPolicy.TRUSTED_INTERACTIVE_FLAGS
        assertTrue((flags and CanvasRoutingPolicy.FLAG_TRUSTED) != 0)
        assertTrue((flags and (1 shl 16)) != 0)
        assertTrue((flags and (1 shl 14)) != 0)
        assertFalse((flags and (1 shl 15)) != 0)
        assertFalse((flags and CanvasRoutingPolicy.FLAG_ROTATES_WITH_CONTENT) != 0)
        assertTrue((flags and CanvasRoutingPolicy.FLAG_DESTROY_CONTENT_ON_REMOVAL) != 0)
    }

    @Test
    fun displayMustExposeAllIsolationFlagsAfterCreation() {
        val platformDisplayFlags = (1 shl 7) or (1 shl 11) or (1 shl 12)
        assertTrue(CanvasRoutingPolicy.hasRequiredDisplayFlags(platformDisplayFlags))
        for (requiredBit in listOf(7, 11, 12)) {
            assertFalse(CanvasRoutingPolicy.hasRequiredDisplayFlags(platformDisplayFlags and (1 shl requiredBit).inv()))
        }
        assertFalse(CanvasRoutingPolicy.hasRequiredDisplayFlags(CanvasRoutingPolicy.FLAG_TRUSTED))
    }

    @Test
    fun missingDisplayFlagsDescriptionReportsMissingBits() {
        val full = (1 shl 7) or (1 shl 11) or (1 shl 12)
        assertEquals("", CanvasRoutingPolicy.missingDisplayFlagsDescription(full))
        assertEquals(
            "OWN_FOCUS,STEAL_TOP_FOCUS_DISABLED",
            CanvasRoutingPolicy.missingDisplayFlagsDescription(1 shl 7),
        )
        assertEquals(
            "TRUSTED,OWN_FOCUS,STEAL_TOP_FOCUS_DISABLED",
            CanvasRoutingPolicy.missingDisplayFlagsDescription(0),
        )
    }

    @Test
    fun applyDisplayImePolicyHideRetriesTransientFallbackBeforeSucceeding() {
        class FakeWms {
            var calls = 0
            var policy = CanvasRoutingPolicy.DISPLAY_IME_POLICY_FALLBACK_DISPLAY
            fun setDisplayImePolicy(displayId: Int, newPolicy: Int) {
                calls++
                if (calls >= 2 && displayId == 5) {
                    policy = newPolicy
                }
            }
            fun getDisplayImePolicy(displayId: Int): Int =
                if (displayId == 5) policy else CanvasRoutingPolicy.DISPLAY_IME_POLICY_LOCAL
        }
        val delays = mutableListOf<Long>()
        val result = CanvasRoutingPolicy.applyDisplayImePolicyHide(
            wms = FakeWms(),
            displayId = 5,
            retryDelaysMs = longArrayOf(15L, 30L),
            sleep = { delays.add(it) },
        )
        assertTrue(result.ok)
        assertEquals(CanvasRoutingPolicy.DISPLAY_IME_POLICY_HIDE, result.actualPolicy)
        assertEquals(listOf(15L), delays)
    }

    @Test
    fun applyDisplayImePolicyHideReportsMismatchAndExceptionsExplicitly() {
        class MismatchedWms {
            fun setDisplayImePolicy(displayId: Int, newPolicy: Int) = Unit
            fun getDisplayImePolicy(displayId: Int): Int = CanvasRoutingPolicy.DISPLAY_IME_POLICY_FALLBACK_DISPLAY
        }
        val mismatch = CanvasRoutingPolicy.applyDisplayImePolicyHide(
            wms = MismatchedWms(),
            displayId = 3,
            retryDelaysMs = longArrayOf(10L),
            sleep = {},
        )
        assertFalse(mismatch.ok)
        assertEquals("IME_POLICY_MISMATCH", mismatch.reason)
        assertEquals(CanvasRoutingPolicy.DISPLAY_IME_POLICY_FALLBACK_DISPLAY, mismatch.actualPolicy)

        class ThrowingWms {
            fun setDisplayImePolicy(displayId: Int, newPolicy: Int) {
                throw SecurityException("denied")
            }
            fun getDisplayImePolicy(displayId: Int): Int = 1
        }
        val failed = CanvasRoutingPolicy.applyDisplayImePolicyHide(
            wms = ThrowingWms(),
            displayId = 3,
        )
        assertFalse(failed.ok)
        assertEquals("IME_POLICY_EXCEPTION", failed.reason)
        assertEquals("SecurityException", failed.errorType)

        class IncompleteWms {
            fun setDisplayImePolicy(displayId: Int, newPolicy: Int) = Unit
        }
        val missingGet = CanvasRoutingPolicy.applyDisplayImePolicyHide(
            wms = IncompleteWms(),
            displayId = 3,
        )
        assertFalse(missingGet.ok)
        assertEquals("GET_POLICY_METHOD_MISSING", missingGet.reason)
    }

    @Test
    fun decideLaunchPlanReportsDiagnosticReasons() {
        assertEquals(
            "virtual_disabled",
            CanvasRoutingPolicy.decideLaunchPlan(
                virtualDisplayEnabled = false,
                backendAvailable = true,
            ).reason,
        )
        assertEquals(
            "backend_unavailable",
            CanvasRoutingPolicy.decideLaunchPlan(
                virtualDisplayEnabled = true,
                backendAvailable = false,
            ).reason,
        )
        assertEquals(
            "already_on_main",
            CanvasRoutingPolicy.decideLaunchPlan(
                virtualDisplayEnabled = true,
                backendAvailable = true,
                targetPackage = "com.tencent.mm",
                foregroundPackageOnMainDisplay = "com.tencent.mm",
            ).reason,
        )
        assertEquals(
            "auto_virtual",
            CanvasRoutingPolicy.decideLaunchPlan(
                virtualDisplayEnabled = true,
                backendAvailable = true,
                targetPackage = "com.sankuai.meituan",
                foregroundPackageOnMainDisplay = "com.tencent.mm",
            ).reason,
        )
    }

    @Test
    fun forcedLaunchAlwaysRoutesToVirtualDisplayAndNeverFallsBackToMain() {
        // 虚拟屏已存在/自动创建成功：使用其 displayId。
        val plan = CanvasRoutingPolicy.decideLaunchPlan(
            virtualDisplayEnabled = true,
            backendAvailable = true,
            requested = RequestedDisplay.AUTO,
            targetPackage = "com.sankuai.meituan",
            foregroundPackageOnMainDisplay = "com.tencent.mm",
            forceVirtualDisplay = true,
        )
        assertEquals(CanvasTarget.VIRTUAL_DISPLAY, plan.target)
        assertFalse(plan.blocked)
        assertEquals(
            CanvasRoutingPolicy.LaunchOutcome.Virtual(7),
            CanvasRoutingPolicy.resolveLaunchOutcome(plan, virtualDisplayId = 7),
        )
        // 虚拟屏不存在且创建/启动失败（null 或非虚拟 id）：阻断，绝不回退主屏。
        assertEquals(
            CanvasRoutingPolicy.LaunchOutcome.Blocked("virtual_create_failed"),
            CanvasRoutingPolicy.resolveLaunchOutcome(plan, virtualDisplayId = null),
        )
        assertEquals(
            CanvasRoutingPolicy.LaunchOutcome.Blocked("virtual_create_failed"),
            CanvasRoutingPolicy.resolveLaunchOutcome(plan, virtualDisplayId = Display.DEFAULT_DISPLAY),
        )
        // display=main 与目标已在主屏前台都不构成例外，一律改走虚拟屏。
        assertEquals(
            "forced_virtual_overrides_main",
            CanvasRoutingPolicy.decideLaunchPlan(
                virtualDisplayEnabled = true, backendAvailable = true,
                requested = RequestedDisplay.MAIN, targetPackage = "com.jingdong.app.mall",
                foregroundPackageOnMainDisplay = "io.github.mangi.eta", forceVirtualDisplay = true,
            ).reason,
        )
        val alreadyOnMain = CanvasRoutingPolicy.decideLaunchPlan(
            virtualDisplayEnabled = true, backendAvailable = true,
            requested = RequestedDisplay.AUTO, targetPackage = "com.xingin.xhs",
            foregroundPackageOnMainDisplay = "com.xingin.xhs", forceVirtualDisplay = true,
        )
        assertEquals(CanvasTarget.VIRTUAL_DISPLAY, alreadyOnMain.target)
        assertEquals("forced_virtual_already_on_main", alreadyOnMain.reason)
    }

    @Test
    fun forcedLaunchBlocksWhenVirtualDisplayDisabledUnavailableOrMainOnly() {
        val disabled = CanvasRoutingPolicy.decideLaunchPlan(
            virtualDisplayEnabled = false, backendAvailable = true,
            targetPackage = "com.sankuai.meituan", forceVirtualDisplay = true,
        )
        assertTrue(disabled.blocked)
        assertEquals(
            CanvasRoutingPolicy.LaunchOutcome.Blocked("forced_virtual_disabled"),
            CanvasRoutingPolicy.resolveLaunchOutcome(disabled, virtualDisplayId = 7),
        )
        val noBackend = CanvasRoutingPolicy.decideLaunchPlan(
            virtualDisplayEnabled = true, backendAvailable = false,
            targetPackage = "com.sankuai.meituan", forceVirtualDisplay = true,
        )
        assertTrue(noBackend.blocked)
        assertEquals("forced_backend_unavailable", noBackend.reason)
        // 桌面/SystemUI 不能在虚拟屏打开，也不为它切主屏。
        listOf("com.android.systemui", "com.miui.home").forEach { pkg ->
            val mainOnly = CanvasRoutingPolicy.decideLaunchPlan(
                virtualDisplayEnabled = true, backendAvailable = true,
                targetPackage = pkg, forceVirtualDisplay = true,
            )
            assertTrue(pkg, mainOnly.blocked)
            assertEquals("forced_main_only_package", mainOnly.reason)
        }
        // Next 自身不是其他应用，仍走主屏。
        val own = CanvasRoutingPolicy.decideLaunchPlan(
            virtualDisplayEnabled = true, backendAvailable = true,
            targetPackage = "io.github.mangi.eta", ownPackage = "io.github.mangi.eta",
            forceVirtualDisplay = true,
        )
        assertEquals(CanvasTarget.MAIN_DISPLAY, own.target)
        assertFalse(own.blocked)
    }

    @Test
    fun switchOffRestoresLegacyRoutingAndMainFallback() {
        val plan = CanvasRoutingPolicy.decideLaunchPlan(
            virtualDisplayEnabled = true, backendAvailable = true,
            requested = RequestedDisplay.AUTO, targetPackage = "com.sankuai.meituan",
            foregroundPackageOnMainDisplay = "com.tencent.mm", forceVirtualDisplay = false,
        )
        assertEquals(CanvasTarget.VIRTUAL_DISPLAY, plan.target)
        // 关：虚拟屏创建失败回退主屏（原行为）。
        assertEquals(
            CanvasRoutingPolicy.LaunchOutcome.Main,
            CanvasRoutingPolicy.resolveLaunchOutcome(plan, virtualDisplayId = null),
        )
        assertEquals(
            CanvasTarget.MAIN_DISPLAY,
            CanvasRoutingPolicy.decideLaunchTarget(
                virtualDisplayEnabled = true, backendAvailable = true,
                requested = RequestedDisplay.MAIN, targetPackage = "com.jingdong.app.mall",
                forceVirtualDisplay = false,
            ),
        )
    }

    @Test
    fun presentToMainRequiresUserConfirmationOnlyWhenForced() {
        // 用户明确要求/确认移交：允许；Agent 自行移交：拒绝。
        assertTrue(CanvasRoutingPolicy.canPresentToMain(forceVirtualDisplay = true, confirmedByUser = true))
        assertFalse(CanvasRoutingPolicy.canPresentToMain(forceVirtualDisplay = true, confirmedByUser = false))
        // 开关关：恢复原行为。
        assertTrue(CanvasRoutingPolicy.canPresentToMain(forceVirtualDisplay = false, confirmedByUser = false))
    }

    @Test
    fun guiMutationOnMainDisplayBlockedOnlyWhenForced() {
        assertFalse(CanvasRoutingPolicy.canMutateDisplay(forceVirtualDisplay = true, displayId = Display.DEFAULT_DISPLAY))
        assertTrue(CanvasRoutingPolicy.canMutateDisplay(forceVirtualDisplay = true, displayId = 7))
        assertTrue(CanvasRoutingPolicy.canMutateDisplay(forceVirtualDisplay = false, displayId = Display.DEFAULT_DISPLAY))
    }

    @Test
    fun guiMutationOnOwnSettingsAllowedButOtherMainAppsStillBlocked() {
        // 自检/设置合法路径：主屏前台是 Next 自身时允许操作自身界面。
        assertTrue(
            CanvasRoutingPolicy.canMutateDisplay(
                forceVirtualDisplay = true,
                displayId = Display.DEFAULT_DISPLAY,
                foregroundPackageOnMainDisplay = "io.github.mangi.eta",
                ownPackage = "io.github.mangi.eta",
            ),
        )
        assertTrue(
            CanvasRoutingPolicy.canMutateDisplay(
                forceVirtualDisplay = true,
                displayId = Display.DEFAULT_DISPLAY,
                foregroundPackageOnMainDisplay = "io.github.mangi.eta",
                ownPackage = "io.github.mangi.eta",
            ),
        )
        // 前台是其他应用/桌面/未知：仍拦截，不放开主屏。
        assertFalse(
            CanvasRoutingPolicy.canMutateDisplay(
                forceVirtualDisplay = true,
                displayId = Display.DEFAULT_DISPLAY,
                foregroundPackageOnMainDisplay = "com.ss.android.ugc.aweme",
                ownPackage = "io.github.mangi.eta",
            ),
        )
        assertFalse(
            CanvasRoutingPolicy.canMutateDisplay(
                forceVirtualDisplay = true,
                displayId = Display.DEFAULT_DISPLAY,
                foregroundPackageOnMainDisplay = "com.oppo.launcher",
                ownPackage = "io.github.mangi.eta",
            ),
        )
        assertFalse(
            CanvasRoutingPolicy.canMutateDisplay(
                forceVirtualDisplay = true,
                displayId = Display.DEFAULT_DISPLAY,
                foregroundPackageOnMainDisplay = null,
                ownPackage = "io.github.mangi.eta",
            ),
        )
        assertFalse(CanvasRoutingPolicy.isOwnPackage("io.github.mangi.eta.evil", ownPackage = "io.github.mangi.eta"))
        assertFalse(CanvasRoutingPolicy.isOwnPackage("", ownPackage = "io.github.mangi.eta"))
        assertFalse(CanvasRoutingPolicy.isOwnPackage(null, ownPackage = "io.github.mangi.eta"))
    }
}
