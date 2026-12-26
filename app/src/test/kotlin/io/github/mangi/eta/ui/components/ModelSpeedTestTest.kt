package io.github.mangi.eta.ui.components

import io.github.mangi.eta.ui.model.AgentModelOptionUi
import io.github.mangi.eta.ui.model.AgentModelProviderGroupUi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSpeedTestTest {

    @Test
    fun run_capsGlobalConcurrencyAtPolicyLimit() = runBlocking {
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val targets = (1..15).map { "model-$it" }

        val results = runModelSpeedTests(
            targets = targets,
            providerKey = { it }, // 各属不同供应商，只受全局上限约束
            onState = { _, _ -> },
        ) {
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                delay(60)
                60L
            } finally {
                inFlight.decrementAndGet()
            }
        }

        assertEquals(ModelSpeedTestPolicy.MAX_CONCURRENT, maxInFlight.get())
        assertTrue(results.values.all { it is ModelSpeedState.Success })
    }

    @Test
    fun run_capsSameProviderConcurrencyLower() = runBlocking {
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val targets = (1..8).map { "model-$it" }

        runModelSpeedTests(
            targets = targets,
            providerKey = { "same-provider" },
            onState = { _, _ -> },
        ) {
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                delay(60)
                60L
            } finally {
                inFlight.decrementAndGet()
            }
        }

        assertEquals(ModelSpeedTestPolicy.PER_PROVIDER_LIMIT, maxInFlight.get())
    }

    @Test
    fun run_failureMarksOnlyItselfWithReason() = runBlocking {
        val states = ConcurrentHashMap<String, ModelSpeedState>()

        runModelSpeedTests(
            targets = listOf("ok", "bad"),
            providerKey = { "p" },
            onState = { target, state -> states[target] = state },
        ) { target ->
            if (target == "bad") throw IllegalStateException("HTTP 429 rate limited\nretry later")
            42L
        }

        assertEquals(ModelSpeedState.Success(42L), states["ok"])
        val failed = states["bad"] as ModelSpeedState.Failed
        assertEquals("HTTP 429 rate limited", failed.reason)
    }

    @Test
    fun run_cancelKeepsCompletedAndMarksRestCancelled() = runBlocking {
        val states = ConcurrentHashMap<String, ModelSpeedState>()
        val firstDone = CompletableDeferred<Unit>()

        val job = launch {
            runModelSpeedTests(
                targets = listOf("fast", "slow-1", "slow-2"),
                providerKey = { "p-$it" },
                onState = { target, state ->
                    states[target] = state
                    if (target == "fast" && state is ModelSpeedState.Success) {
                        firstDone.complete(Unit)
                    }
                },
            ) { target ->
                if (target == "fast") {
                    10L
                } else {
                    delay(60_000)
                    60_000L
                }
            }
        }

        withTimeout(5_000) { firstDone.await() }
        job.cancel()
        withTimeout(5_000) { job.join() }

        assertEquals(ModelSpeedState.Success(10L), states["fast"])
        assertEquals(ModelSpeedState.Cancelled, states["slow-1"])
        assertEquals(ModelSpeedState.Cancelled, states["slow-2"])
    }

    @Test
    fun sort_successByElapsedThenFailedCancelledUntestedLast() {
        val group = group(
            providerId = "p1",
            models = listOf(
                model("slow", "p1"),
                model("failed", "p1"),
                model("fast", "p1"),
                model("untested", "p1"),
                model("cancelled", "p1"),
                model("mid", "p1"),
            ),
        )
        val states = mapOf(
            "slow" to ModelSpeedState.Success(900L),
            "failed" to ModelSpeedState.Failed("HTTP 500"),
            "fast" to ModelSpeedState.Success(120L),
            "cancelled" to ModelSpeedState.Cancelled,
            "mid" to ModelSpeedState.Success(450L),
        )

        val sorted = sortProviderGroupsBySpeed(listOf(group), states)

        assertEquals(
            listOf("fast", "mid", "slow", "failed", "cancelled", "untested"),
            sorted.single().models.map { it.id },
        )
    }

    @Test
    fun sort_groupsByFastestSuccessAndKeepsUntestedGroupsLast() {
        val noSuccess = group("p-none", listOf(model("a", "p-none")))
        val slower = group("p-slow", listOf(model("b", "p-slow")))
        val faster = group(
            "p-fast",
            listOf(model("c", "p-fast"), model("d", "p-fast")),
        )
        val states = mapOf(
            "a" to ModelSpeedState.Failed("timeout"),
            "b" to ModelSpeedState.Success(800L),
            "c" to ModelSpeedState.Success(600L),
            "d" to ModelSpeedState.Success(200L),
        )

        val sorted = sortProviderGroupsBySpeed(listOf(noSuccess, slower, faster), states)

        assertEquals(listOf("p-fast", "p-slow", "p-none"), sorted.map { it.providerId })
        assertEquals(listOf("d", "c"), sorted.first().models.map { it.id })
    }

    @Test
    fun single_successEmitsRunningThenSuccess() = runBlocking {
        val states = mutableListOf<ModelSpeedState>()

        runSingleModelSpeedTest(
            target = "m1",
            onState = { _, state -> states += state },
        ) { 88L }

        assertEquals(
            listOf(ModelSpeedState.Running, ModelSpeedState.Success(88L)),
            states,
        )
    }

    @Test
    fun single_failureCarriesShortReason() = runBlocking {
        val states = mutableListOf<ModelSpeedState>()

        runSingleModelSpeedTest(
            target = "m1",
            onState = { _, state -> states += state },
        ) { throw IllegalStateException("HTTP 401 unauthorized\ndetail") }

        assertEquals(ModelSpeedState.Running, states.first())
        assertEquals(ModelSpeedState.Failed("HTTP 401 unauthorized"), states.last())
    }

    @Test
    fun single_cancelMarksCancelledAndPropagates() = runBlocking {
        val states = ConcurrentHashMap<String, ModelSpeedState>()
        val started = CompletableDeferred<Unit>()

        val job = launch {
            runSingleModelSpeedTest(
                target = "m1",
                onState = { target, state ->
                    states[target] = state
                    if (state is ModelSpeedState.Running) started.complete(Unit)
                },
            ) {
                delay(60_000)
                60_000L
            }
        }

        withTimeout(5_000) { started.await() }
        job.cancel()
        withTimeout(5_000) { job.join() }

        assertEquals(ModelSpeedState.Cancelled, states["m1"])
        assertTrue(job.isCancelled)
    }

    @Test
    fun mergeSortState_runningKeepsPreviousTerminalSoRowDoesNotDrop() {
        val before = mapOf("m1" to ModelSpeedState.Success(120L))

        // 复测进入 Running/Pending 时排序依据不变，行保持原位。
        assertEquals(before, mergeSpeedSortState(before, "m1", ModelSpeedState.Running))
        assertEquals(before, mergeSpeedSortState(before, "m1", ModelSpeedState.Pending))
        // 终态到达才更新排序依据。
        assertEquals(
            mapOf("m1" to ModelSpeedState.Success(300L)),
            mergeSpeedSortState(before, "m1", ModelSpeedState.Success(300L)),
        )
        assertEquals(
            mapOf("m1" to ModelSpeedState.Failed("timeout")),
            mergeSpeedSortState(before, "m1", ModelSpeedState.Failed("timeout")),
        )
    }

    @Test
    fun singleResult_updatesSortingDataAndReorders() {
        val group = group(
            providerId = "p1",
            models = listOf(model("a", "p1"), model("b", "p1"), model("c", "p1")),
        )
        // 整体测速后 a 最快、b 次之、c 未测。
        var sortStates = mapOf<String, ModelSpeedState>(
            "a" to ModelSpeedState.Success(100L),
            "b" to ModelSpeedState.Success(200L),
        )
        assertEquals(
            listOf("a", "b", "c"),
            sortProviderGroupsBySpeed(listOf(group), sortStates).single().models.map { it.id },
        )

        // 单测 c 得到 50ms：排序数据同步更新，c 升到最前。
        sortStates = mergeSpeedSortState(sortStates, "c", ModelSpeedState.Success(50L))
        assertEquals(
            listOf("c", "a", "b"),
            sortProviderGroupsBySpeed(listOf(group), sortStates).single().models.map { it.id },
        )

        // 单测 a 失败：a 落到成功模型之后、仍在未测之前（此处无未测）。
        sortStates = mergeSpeedSortState(sortStates, "a", ModelSpeedState.Failed("HTTP 500"))
        assertEquals(
            listOf("c", "b", "a"),
            sortProviderGroupsBySpeed(listOf(group), sortStates).single().models.map { it.id },
        )
    }

    private fun model(id: String, providerId: String) = AgentModelOptionUi(
        id = id,
        providerId = providerId,
        providerName = providerId,
        providerSourceType = "custom",
        modelId = id,
        displayName = id,
        contextWindow = null,
    )

    private fun group(providerId: String, models: List<AgentModelOptionUi>) =
        AgentModelProviderGroupUi(
            providerId = providerId,
            providerName = providerId,
            providerSourceType = "custom",
            models = models,
        )
}
