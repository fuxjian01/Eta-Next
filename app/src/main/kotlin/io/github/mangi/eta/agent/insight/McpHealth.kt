package io.github.mangi.eta.agent.insight

import io.github.mangi.eta.agent.mcp.BuiltinReaMcp
import io.github.mangi.eta.agent.mcp.McpConnectionStatus
import io.github.mangi.eta.agent.mcp.McpConnectionStatusStore
import io.github.mangi.eta.agent.mcp.McpFailureText
import io.github.mangi.eta.agent.mcp.McpOAuthManager
import io.github.mangi.eta.agent.mcp.McpServerManager
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.repository.McpServerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class McpHealthState {
    /** 诊断时真实连通并发现工具。 */
    OK,
    /** 诊断时连接/发现失败，error 说明原因。 */
    FAILED,
    /** 服务器被禁用，未探测。 */
    DISABLED,
    /** 内置虚拟服务（如 REA），不走网络探测，只报目录状态。 */
    BUILTIN,
}

internal data class McpHealthResult(
    val serverId: String,
    val serverName: String,
    val transport: String,
    val state: McpHealthState,
    /** 诊断发现的工具数；失败/未探测时为已保存目录的工具数。 */
    val toolCount: Int,
    val enabledToolCount: Int,
    val protocolVersion: String?,
    val latencyMs: Long?,
    /** 最近错误（人读）；OK 时为空。 */
    val error: String?,
    /** stdio 进程退出前 stderr 尾行（若有）。 */
    val stderrTail: List<String> = emptyList(),
    val checkedAtMs: Long,
) {
    val isHealthy: Boolean get() = state == McpHealthState.OK || state == McpHealthState.BUILTIN
}

internal data class McpHealthReport(
    val results: List<McpHealthResult>,
    val checkedAtMs: Long,
) {
    val healthyCount: Int get() = results.count { it.isHealthy }
    val failedCount: Int get() = results.count { it.state == McpHealthState.FAILED }
    val summary: String
        get() = when {
            results.isEmpty() -> "未配置 MCP 服务器"
            failedCount == 0 -> "全部正常（$healthyCount/${results.size}）"
            else -> "$failedCount 个异常，$healthyCount 个正常（共 ${results.size}）"
        }
}

/**
 * MCP 健康诊断：对每个已启用服务器真实做一次工具发现（与刷新同一路径，
 * 成功后顺带更新已保存目录），逐个报告通断、工具数、协议、耗时与最近错误。
 * 单个服务器超时/失败不拖垮整份报告；禁用与内置虚拟服务不探测、只报状态。
 */
internal object McpHealth {
    const val PER_SERVER_TIMEOUT_MS = 20_000L

    suspend fun diagnoseAll(
        servers: List<McpServerSetting>? = null,
        timeoutMs: Long = PER_SERVER_TIMEOUT_MS,
        probe: suspend (McpServerSetting) -> McpServerSetting = ::probeServer,
        nowMs: () -> Long = System::currentTimeMillis,
    ): McpHealthReport = coroutineScope {
        val targets = servers ?: McpServerRepository.servers()
        val results = targets.map { server ->
            async(Dispatchers.IO) { diagnoseOne(server, timeoutMs, probe, nowMs) }
        }.awaitAll()
        // 异常排前面，方便一眼看到哪个坏了；同组内保持配置顺序。
        val ordered = results.sortedBy { if (it.state == McpHealthState.FAILED) 0 else 1 }
        McpHealthReport(results = ordered, checkedAtMs = nowMs())
    }

    internal suspend fun diagnoseOne(
        server: McpServerSetting,
        timeoutMs: Long,
        probe: suspend (McpServerSetting) -> McpServerSetting,
        nowMs: () -> Long,
    ): McpHealthResult {
        val base = McpHealthResult(
            serverId = server.id,
            serverName = server.name,
            transport = server.transport,
            state = McpHealthState.DISABLED,
            toolCount = server.tools.size,
            enabledToolCount = server.enabledToolNames.size,
            protocolVersion = server.lastProtocolVersion,
            latencyMs = null,
            error = null,
            checkedAtMs = nowMs(),
        )
        if (BuiltinReaMcp.isVirtual(server)) {
            return base.copy(
                state = McpHealthState.BUILTIN,
                error = if (server.tools.isEmpty()) "内置目录为空，可能尚未完成准备" else null,
            )
        }
        if (!server.enabled) return base

        val startedAt = nowMs()
        return try {
            val discovered = withTimeoutOrNull(timeoutMs) { probe(server) }
            if (discovered == null) {
                base.copy(
                    state = McpHealthState.FAILED,
                    latencyMs = nowMs() - startedAt,
                    error = "诊断超时（${timeoutMs / 1000} 秒内未完成工具发现）",
                    stderrTail = stderrTailOf(server.id),
                    checkedAtMs = nowMs(),
                )
            } else {
                McpConnectionStatusStore.markConnected(server.id, discovered.tools.size)
                base.copy(
                    state = McpHealthState.OK,
                    toolCount = discovered.tools.size,
                    enabledToolCount = discovered.enabledToolNames.size,
                    protocolVersion = discovered.lastProtocolVersion,
                    latencyMs = nowMs() - startedAt,
                    error = discovered.toolsTruncationReason?.let {
                        "工具目录被截断（${it.wireValue}），仅导入 ${discovered.tools.size} 个"
                    },
                    checkedAtMs = nowMs(),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            val reason = McpFailureText.describe(failure)
            McpConnectionStatusStore.update(
                server.id,
                McpConnectionStatus.Failed(reason, stderrTailOf(server.id)),
            )
            base.copy(
                state = McpHealthState.FAILED,
                latencyMs = nowMs() - startedAt,
                error = reason,
                stderrTail = stderrTailOf(server.id),
                checkedAtMs = nowMs(),
            )
        }
    }

    /** 真实探测：解析令牌后做工具发现并回写目录（与手动刷新一致）。 */
    private suspend fun probeServer(server: McpServerSetting): McpServerSetting =
        withContext(Dispatchers.IO) {
            val token = McpOAuthManager.resolveAccessToken(server)
            val discovered = McpServerManager.discover(
                server = server,
                bearerToken = token,
                onUnauthorizedRefresh = { rejected ->
                    McpOAuthManager.refreshOnUnauthorized(server, rejected)
                },
            )
            McpServerRepository.update(discovered)
            discovered
        }

    private fun stderrTailOf(serverId: String): List<String> =
        (McpConnectionStatusStore.get(serverId) as? McpConnectionStatus.Failed)
            ?.stderrTail.orEmpty()
}
