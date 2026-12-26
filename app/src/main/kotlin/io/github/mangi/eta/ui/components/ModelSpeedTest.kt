package io.github.mangi.eta.ui.components

import io.github.mangi.eta.ui.model.AgentModelOptionUi
import io.github.mangi.eta.ui.model.AgentModelProviderGroupUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** 单个模型的测速状态；每个模型独立推进，互不影响。 */
internal sealed interface ModelSpeedState {
    /** 已排队，等待并发名额。 */
    data object Pending : ModelSpeedState

    /** 正在请求。 */
    data object Running : ModelSpeedState

    /** 测速成功，[elapsedMs] 为请求耗时毫秒。 */
    data class Success(val elapsedMs: Long) : ModelSpeedState

    /** 测速失败，[reason] 为可直接展示的简短原因。 */
    data class Failed(val reason: String) : ModelSpeedState

    /** 用户取消时尚未完成。 */
    data object Cancelled : ModelSpeedState

    val isTerminal: Boolean
        get() = this is Success || this is Failed || this is Cancelled
}

internal object ModelSpeedTestPolicy {
    /**
     * 全局并发上限 5：ping 请求极小，5 路足够把几十个模型压到几轮内测完；
     * 再高只会放大同出口 IP 的突发流量、增加被供应商限流（429）的概率，
     * 对总耗时收益有限。
     */
    const val MAX_CONCURRENT = 5

    /**
     * 同一供应商并发上限 2：同一把 Key 的 RPM/并发配额最容易被打满，
     * 限到 2 路既能并行，又不会因为测速本身触发限流把好模型误判为失败。
     */
    const val PER_PROVIDER_LIMIT = 2
}

/**
 * 并发测速全部 [targets]，每个模型的状态变化经 [onState] 实时回调
 * （回调可能来自任意线程，调用方需自行保证线程安全）。
 *
 * - 全局最多 [maxConcurrent] 路同时请求，同一供应商（[providerKey] 相同）
 *   最多 [perProviderLimit] 路；先占供应商名额再占全局名额，避免某个供应商
 *   的排队者占住全局名额饿死其他供应商。
 * - 单个模型失败只标记自身为 [ModelSpeedState.Failed]，不影响其他模型。
 * - 取消外层协程后：已完成的保留原结果，未开始/未完成的标记
 *   [ModelSpeedState.Cancelled]，随后取消照常向外传播。
 *
 * [probe] 返回耗时毫秒，抛异常视为失败。[targets] 应互不重复。
 */
internal suspend fun <T> runModelSpeedTests(
    targets: List<T>,
    providerKey: (T) -> String,
    maxConcurrent: Int = ModelSpeedTestPolicy.MAX_CONCURRENT,
    perProviderLimit: Int = ModelSpeedTestPolicy.PER_PROVIDER_LIMIT,
    onState: (T, ModelSpeedState) -> Unit,
    probe: suspend (T) -> Long,
): Map<T, ModelSpeedState> {
    require(maxConcurrent >= 1) { "maxConcurrent must be >= 1" }
    require(perProviderLimit >= 1) { "perProviderLimit must be >= 1" }
    if (targets.isEmpty()) return emptyMap()

    val globalSemaphore = Semaphore(maxConcurrent)
    val providerSemaphores = targets
        .map(providerKey)
        .distinct()
        .associateWith { Semaphore(perProviderLimit) }
    val results = arrayOfNulls<ModelSpeedState>(targets.size)

    coroutineScope {
        targets.mapIndexed { index, target ->
            async {
                fun emit(state: ModelSpeedState) {
                    results[index] = state
                    onState(target, state)
                }
                try {
                    providerSemaphores.getValue(providerKey(target)).withPermit {
                        globalSemaphore.withPermit {
                            emit(ModelSpeedState.Running)
                            emit(ModelSpeedState.Success(probe(target)))
                        }
                    }
                } catch (e: CancellationException) {
                    emit(ModelSpeedState.Cancelled)
                    throw e
                } catch (e: Exception) {
                    if (!currentCoroutineContext().isActive) {
                        // 请求被取消打断时抛出的普通异常同样按已取消处理。
                        emit(ModelSpeedState.Cancelled)
                        throw CancellationException("Model speed test cancelled")
                    }
                    emit(ModelSpeedState.Failed(speedFailureReason(e)))
                }
            }
        }.awaitAll()
    }
    return targets.zip(results.map { it ?: ModelSpeedState.Cancelled }).toMap()
}

/** 把异常压成一行简短原因，避免把整段堆栈/响应体塞进列表行。 */
internal fun speedFailureReason(error: Throwable): String {
    val message = error.message
        ?.lineSequence()
        ?.firstOrNull { it.isNotBlank() }
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        ?.take(48)
    return message?.takeIf { it.isNotEmpty() }
        ?: error::class.simpleName
        ?: "Unknown error"
}

/**
 * 全部测完（或取消）后的一次性排序：组内成功按耗时升序，失败、已取消、
 * 未测依次排最后且保持原相对顺序；分组按组内最快成功耗时升序，
 * 无成功模型的分组保持原相对顺序排在后面。
 */
internal fun sortProviderGroupsBySpeed(
    groups: List<AgentModelProviderGroupUi>,
    states: Map<String, ModelSpeedState>,
): List<AgentModelProviderGroupUi> {
    fun rank(model: AgentModelOptionUi): Int = when (states[model.id]) {
        is ModelSpeedState.Success -> 0
        is ModelSpeedState.Failed -> 1
        is ModelSpeedState.Cancelled -> 2
        else -> 3
    }

    fun elapsed(model: AgentModelOptionUi): Long =
        (states[model.id] as? ModelSpeedState.Success)?.elapsedMs ?: Long.MAX_VALUE

    return groups
        .map { group ->
            group.copy(
                models = group.models.withIndex()
                    .sortedWith(
                        compareBy(
                            { rank(it.value) },
                            { elapsed(it.value) },
                            { it.index },
                        ),
                    )
                    .map { it.value },
            )
        }
        .withIndex()
        .sortedWith(
            compareBy(
                { indexed ->
                    indexed.value.models.minOfOrNull { elapsed(it) } ?: Long.MAX_VALUE
                },
                { it.index },
            ),
        )
        .map { it.value }
}

/**
 * 单个模型测速：状态推进与整体测速一致（Running → Success/Failed/Cancelled），
 * 失败只标记自身并带简短原因；取消时标记 Cancelled 后照常向外传播。
 * [onState] 可能来自任意线程，调用方需自行保证线程安全。
 */
internal suspend fun <T> runSingleModelSpeedTest(
    target: T,
    onState: (T, ModelSpeedState) -> Unit,
    probe: suspend (T) -> Long,
) {
    onState(target, ModelSpeedState.Running)
    try {
        onState(target, ModelSpeedState.Success(probe(target)))
    } catch (e: CancellationException) {
        onState(target, ModelSpeedState.Cancelled)
        throw e
    } catch (e: Exception) {
        if (!currentCoroutineContext().isActive) {
            onState(target, ModelSpeedState.Cancelled)
            throw CancellationException("Model speed test cancelled")
        }
        onState(target, ModelSpeedState.Failed(speedFailureReason(e)))
    }
}

/**
 * 排序数据源只收终态结果：单模型复测进入 Running/Pending 时保留上一次终态，
 * 行不会因为复测中途掉到队尾；终态到达才更新排序依据。
 */
internal fun mergeSpeedSortState(
    current: Map<String, ModelSpeedState>,
    modelId: String,
    state: ModelSpeedState,
): Map<String, ModelSpeedState> =
    if (state.isTerminal) current + (modelId to state) else current
