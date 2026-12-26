package io.github.mangi.eta.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryMapGraphTest {

    private fun topic(id: String, title: String, preview: String, updated: Long) =
        MemoryMapGraph.ConversationTopic(id, title, preview, updated)

    @Test
    fun buildsConversationAndMemoryNodesWithKeywordEdges() {
        val graph = MemoryMapGraph.build(
            conversations = listOf(
                topic("c1", "Next 虚拟屏胶囊", "虚拟屏任务时胶囊形态", 300),
                topic("c2", "Next 交付规范", "交付两件套与虚拟屏安装", 200),
                topic("c3", "周末做饭", "番茄炒蛋的做法", 100),
            ),
            memoryEntries = listOf(
                MemoryEntries.Entry("习惯", "", "虚拟屏操作不要切主屏", 5, structured = true),
            ),
        )
        assertEquals(4, graph.nodes.size)
        assertEquals(
            3,
            graph.nodes.count { it.kind == MemoryMapGraph.NodeKind.CONVERSATION },
        )
        assertEquals(1, graph.nodes.count { it.kind == MemoryMapGraph.NodeKind.MEMORY })
        // 最近的会话排在球面正面，点它能拿回 conversationId 跳回原对话。
        val center = graph.nodes.first()
        assertEquals("c1", center.id)
        assertTrue(center.sz > 0.5f)
        // 共享「虚拟屏」等主题词的节点之间有连线，且连线带共享词。
        assertTrue(graph.edges.isNotEmpty())
        assertTrue(graph.edges.all { it.sharedKeywords.isNotEmpty() })
        assertTrue(
            graph.edges.any {
                setOf(it.fromId, it.toId) == setOf("c1", "c2")
            },
        )
        // 详情卡正文透传现有数据：会话节点带预览、记忆节点带要点原文。
        assertEquals("虚拟屏任务时胶囊形态", center.detail)
        assertEquals(300L, center.updatedAtMillis)
        val memoryNode = graph.nodes.first {
            it.kind == MemoryMapGraph.NodeKind.MEMORY
        }
        assertEquals("虚拟屏操作不要切主屏", memoryNode.detail)
        // 每个节点都提炼出主题关键词且不超过上限。
        assertTrue(graph.nodes.all { it.keywords.isNotEmpty() })
        assertTrue(
            graph.nodes.all {
                it.keywords.size <= MemoryMapGraph.MAX_KEYWORDS_PER_NODE
            },
        )
    }

    @Test
    fun keywordExtractionDropsStopWords() {
        val terms = MemoryMapGraph.rawTerms("the Next virtual display and 我们 的 虚拟屏")
        assertTrue(terms.containsKey("next"))
        assertTrue(terms.containsKey("virtual"))
        assertTrue(!terms.containsKey("the"))
        assertTrue(!terms.containsKey("and"))
        assertTrue(terms.keys.any { it.contains("虚拟") || it.contains("拟屏") })
        assertTrue(!terms.containsKey("我们"))
    }

    @Test
    fun emptyAndCapsAreRespected() {
        assertTrue(MemoryMapGraph.build(emptyList(), emptyList()).nodes.isEmpty())
        val many = (1..80).map { i ->
            topic("c$i", "话题$i Next", "预览$i", i.toLong())
        }
        val graph = MemoryMapGraph.build(many, emptyList())
        assertEquals(MemoryMapGraph.MAX_CONVERSATION_NODES, graph.nodes.size)
        // 保留最近的会话。
        assertEquals("c80", graph.nodes.first().id)
        // 节点都在单位球面上，正面与背面都有分布。
        assertTrue(
            graph.nodes.all {
                val length = it.sx * it.sx + it.sy * it.sy + it.sz * it.sz
                length in 0.99f..1.01f
            },
        )
        assertTrue(graph.nodes.any { it.sz > 0f })
        assertTrue(graph.nodes.any { it.sz < 0f })
        // 每节点连线数不超过上限。
        val degree = mutableMapOf<String, Int>()
        graph.edges.forEach {
            degree[it.fromId] = (degree[it.fromId] ?: 0) + 1
            degree[it.toId] = (degree[it.toId] ?: 0) + 1
        }
        assertTrue(degree.values.all { it <= MemoryMapGraph.MAX_EDGES_PER_NODE })
    }

    @Test
    fun spherePositionIsDeterministicAndOnUnitSphere() {
        assertEquals(
            MemoryMapGraph.SpherePoint(0f, 0f, 1f),
            MemoryMapGraph.spherePosition(0, 1),
        )
        assertEquals(
            MemoryMapGraph.spherePosition(3, 10),
            MemoryMapGraph.spherePosition(3, 10),
        )
        // 靠前的在正面、靠后的在背面。
        assertTrue(MemoryMapGraph.spherePosition(0, 10).z > 0f)
        assertTrue(MemoryMapGraph.spherePosition(9, 10).z < 0f)
    }

    @Test
    fun projectionDepthDrivesScaleAndAlpha() {
        val front = MemoryMapGraph.SpherePoint(0f, 0f, 1f)
        val back = MemoryMapGraph.SpherePoint(0f, 0f, -1f)
        val frontProjected = MemoryMapGraph.project(front, yaw = 0f, pitch = 0f)
        val backProjected = MemoryMapGraph.project(back, yaw = 0f, pitch = 0f)
        assertTrue(frontProjected.isFront)
        assertTrue(!backProjected.isFront)
        // 背面节点更小更淡。
        assertTrue(backProjected.scale < frontProjected.scale)
        assertTrue(backProjected.alpha < frontProjected.alpha)
        assertTrue(backProjected.alpha < 0.25f)
        // 绕 Y 轴转半圈，正面点转到背面。
        val rotated = MemoryMapGraph.project(front, yaw = Math.PI.toFloat(), pitch = 0f)
        assertTrue(rotated.depth < -0.99f)
        // 正面点跟随手指：yaw 增大右移，pitch 增大下移。
        assertTrue(MemoryMapGraph.project(front, yaw = 0.5f, pitch = 0f).x > 0f)
        assertTrue(MemoryMapGraph.project(front, yaw = 0f, pitch = 0.5f).y > 0f)
        // 无限制旋转滚动：pitch 不钳制，转过整圈回到原位，翻过头顶连续。
        assertEquals(0f, MemoryMapGraph.normalizeAngle((2.0 * Math.PI).toFloat()), 0.0001f)
        assertEquals(
            MemoryMapGraph.project(front, yaw = 0f, pitch = 0f).depth,
            MemoryMapGraph.project(front, yaw = 0f, pitch = (2.0 * Math.PI).toFloat()).depth,
            0.0001f,
        )
        // 俯仰翻过 90° 后正面点继续下移并转到背面，不卡在上限。
        assertTrue(MemoryMapGraph.project(front, yaw = 0f, pitch = 2.2f).depth < 0f)
    }

    @Test
    fun backEdgesAreHiddenAndWeakEdgesNotBuilt() {
        // 两端都在背面不画，一端在背面极淡，正面最实。
        assertEquals(0f, MemoryMapGraph.edgeAlphaFactor(-0.5f, -0.2f))
        val crossing = MemoryMapGraph.edgeAlphaFactor(0.8f, -0.5f)
        val front = MemoryMapGraph.edgeAlphaFactor(0.8f, 0.6f)
        assertTrue(crossing > 0f && crossing < front * 0.5f)
        // 只共享 1 个主题词属于弱关联，不连线；共享 2 个才连。
        val weak = MemoryMapGraph.build(
            conversations = listOf(
                topic("w1", "alpha beta", "", 200),
                topic("w2", "alpha gamma", "", 100),
            ),
            memoryEntries = emptyList(),
        )
        assertTrue(weak.edges.isEmpty())
        val strong = MemoryMapGraph.build(
            conversations = listOf(
                topic("s1", "alpha beta", "", 200),
                topic("s2", "alpha beta gamma", "", 100),
            ),
            memoryEntries = emptyList(),
        )
        assertEquals(1, strong.edges.size)
        assertTrue(
            strong.edges.single().weight >= MemoryMapGraph.MIN_SHARED_KEYWORDS,
        )
    }

    @Test
    fun inertiaVelocityDecaysToZero() {
        var velocity = 3f
        repeat(600) { velocity = MemoryMapGraph.decayedVelocity(velocity, 1f / 60f) }
        assertEquals(0f, velocity)
        // 单帧只衰减一小部分，滑动平滑不急停。
        val afterOneFrame = MemoryMapGraph.decayedVelocity(3f, 1f / 60f)
        assertTrue(afterOneFrame in 2.8f..3f)
        assertEquals(3f, MemoryMapGraph.decayedVelocity(3f, 0f))
    }
}
