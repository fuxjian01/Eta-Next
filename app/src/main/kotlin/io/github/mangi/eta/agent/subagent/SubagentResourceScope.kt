package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AndroidAgentLogger
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * 单个子代理激活周期的资源容器（Eta SubagentResourceScope 的 Next 适配版）。
 *
 * Next 子代理禁止 GUI 与 browser_use（虚拟屏由主 Agent 亲自操作），因此不移植 Eta 的
 * 离屏浏览器隔离/并发信号量；保留与 Next 调度互补的两件：记录本子代理提交的后台命令
 * （terminal_job start/stop），结束时随结果回报主 Agent；以及 attachCloseable 的统一回收。
 */
internal class SubagentResourceScope(
    private val subagentId: String,
    private val isCancelled: () -> Boolean,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private val startedJobIds = LinkedHashSet<String>()
    private val delegatesToClose = mutableListOf<AutoCloseable>()

    fun attachCloseable(resource: AutoCloseable) {
        synchronized(lock) {
            if (closed.get()) {
                closeResource(resource)
            } else {
                delegatesToClose += resource
            }
        }
    }

    fun executeWithResourceGuards(
        call: AgentModelClient.ToolCall,
        delegate: AgentModelClient.ToolExecutor,
    ): AgentModelClient.ToolResult {
        check(!closed.get() && !isCancelled()) { "Subagent resource scope already closed: $subagentId" }
        val result = delegate.execute(call)
        if (call.name == "terminal_job") {
            trackBackgroundTerminalJob(result.content)
        }
        return result
    }

    fun startedTerminalJobIds(): List<String> = synchronized(startedJobIds) {
        startedJobIds.toList()
    }

    private fun trackBackgroundTerminalJob(resultJson: String) {
        val parsed = runCatching { JSONObject(resultJson) }.getOrNull() ?: return
        if (!parsed.optBoolean("ok", false)) return
        val action = parsed.optString("action")
        val jobId = parsed.optString("job_id").trim()
        if (jobId.isEmpty()) return
        synchronized(startedJobIds) {
            when (action) {
                "start" -> startedJobIds += jobId
                "stop" -> startedJobIds -= jobId
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val toClose: List<AutoCloseable>
        synchronized(lock) {
            toClose = delegatesToClose.toList()
            delegatesToClose.clear()
        }
        toClose.forEach(::closeResource)
    }

    private fun closeResource(resource: AutoCloseable) {
        runCatching { resource.close() }.onFailure { err ->
            AndroidAgentLogger.warn("Subagent attached resource close failed: type=${err.javaClass.simpleName}")
        }
    }
}
