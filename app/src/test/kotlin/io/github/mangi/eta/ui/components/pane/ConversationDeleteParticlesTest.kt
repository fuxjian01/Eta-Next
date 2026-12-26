package io.github.mangi.eta.ui.components.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationDeleteParticlesTest {

    @Test
    fun particleFieldIsPreallocatedBoundedAndDeterministic() {
        val field = ConversationDeleteParticlePolicy.createField(seed = 42L)
        assertEquals(ConversationDeleteParticlePolicy.COUNT, field.count)
        // 性能克制：单行粒子数与同时消散行数都有上限，同屏总数封顶。
        assertTrue(ConversationDeleteParticlePolicy.COUNT in 160..200)
        assertTrue(ConversationDeleteParticlePolicy.MAX_BURSTS in 1..8)
        assertEquals(
            ConversationDeleteParticlePolicy.COUNT *
                ConversationDeleteParticlePolicy.MAX_BURSTS,
            ConversationDeleteParticlePolicy.MAX_TOTAL_PARTICLES,
        )
        assertTrue(ConversationDeleteParticlePolicy.MAX_TOTAL_PARTICLES <= 1200)
        assertTrue(ConversationDeleteParticlePolicy.DURATION_MS in 500L..900L)
        assertTrue(field.startXFraction.all { it in 0f..1f })
        assertTrue(field.startYFraction.all { it in 0f..1f })
        assertTrue(field.distanceDp.all { it in 10f..90f })
        assertTrue(field.radiusDp.all { it in 0.5f..3.5f })
        assertTrue(field.baseAlpha.all { it in 0f..1f })
        val again = ConversationDeleteParticlePolicy.createField(seed = 42L)
        assertEquals(field.startXFraction[7], again.startXFraction[7], 0f)
        assertEquals(field.angle[7], again.angle[7], 0f)
    }

    @Test
    fun particlesSpreadOutShrinkAndFade() {
        // 散开先快后慢，进度 1 时完全散开。
        assertEquals(0f, ConversationDeleteParticlePolicy.spreadAt(0f), 0.001f)
        assertEquals(1f, ConversationDeleteParticlePolicy.spreadAt(1f), 0.001f)
        assertTrue(
            ConversationDeleteParticlePolicy.spreadAt(0.5f) > 0.5f,
        )
        // 透明度与半径随进度衰减到消失。
        assertTrue(
            ConversationDeleteParticlePolicy.alphaAt(0f, 0.8f) >
                ConversationDeleteParticlePolicy.alphaAt(0.8f, 0.8f),
        )
        assertEquals(0f, ConversationDeleteParticlePolicy.alphaAt(1f, 0.8f), 0.001f)
        assertTrue(
            ConversationDeleteParticlePolicy.radiusAt(1f, 2f) <
                ConversationDeleteParticlePolicy.radiusAt(0f, 2f),
        )
    }
}
