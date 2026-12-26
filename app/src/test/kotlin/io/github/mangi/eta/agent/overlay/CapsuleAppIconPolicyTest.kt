package io.github.mangi.eta.agent.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleAppIconPolicyTest {

    @Test
    fun virtualDisplayPackageWinsOverForeground() {
        assertEquals(
            "com.example.virtual",
            CapsuleAppIconPolicy.resolveIconPackage(
                virtualDisplayActive = true,
                virtualDisplayPackage = "com.example.virtual",
                foregroundPackage = "com.example.main",
            ),
        )
    }

    @Test
    fun virtualDisplayUnknownPackageDoesNotFallBackToMain() {
        assertNull(
            CapsuleAppIconPolicy.resolveIconPackage(
                virtualDisplayActive = true,
                virtualDisplayPackage = "",
                foregroundPackage = "com.example.main",
            ),
        )
        assertNull(
            CapsuleAppIconPolicy.resolveIconPackage(
                virtualDisplayActive = true,
                virtualDisplayPackage = "com.android.systemui",
                foregroundPackage = "com.example.main",
            ),
        )
    }

    @Test
    fun foregroundUsedWhenNoVirtualDisplay() {
        assertEquals(
            "com.example.main",
            CapsuleAppIconPolicy.resolveIconPackage(
                virtualDisplayActive = false,
                virtualDisplayPackage = "com.example.virtual",
                foregroundPackage = " com.example.main ",
            ),
        )
        assertNull(
            CapsuleAppIconPolicy.resolveIconPackage(
                virtualDisplayActive = false,
                virtualDisplayPackage = "",
                foregroundPackage = null,
            ),
        )
        assertNull(
            CapsuleAppIconPolicy.resolveIconPackage(
                virtualDisplayActive = false,
                virtualDisplayPackage = "",
                foregroundPackage = "android",
            ),
        )
    }

    @Test
    fun excludedPackagesCoverShellOwnAndHome() {
        assertTrue(CapsuleAppIconPolicy.isExcludedPackage(null))
        assertTrue(CapsuleAppIconPolicy.isExcludedPackage("  "))
        assertTrue(CapsuleAppIconPolicy.isExcludedPackage("com.android.systemui"))
        assertTrue(
            CapsuleAppIconPolicy.isExcludedPackage(
                "io.github.mangi.eta",
                ownPackage = "io.github.mangi.eta",
            ),
        )
        assertTrue(
            CapsuleAppIconPolicy.isExcludedPackage(
                "com.example.launcher",
                homePackage = "com.example.launcher",
            ),
        )
        assertFalse(
            CapsuleAppIconPolicy.isExcludedPackage(
                "com.example.app",
                ownPackage = "io.github.mangi.eta",
                homePackage = "com.example.launcher",
            ),
        )
    }
}
