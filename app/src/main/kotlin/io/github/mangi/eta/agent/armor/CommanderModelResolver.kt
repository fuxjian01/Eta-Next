package io.github.mangi.eta.agent.armor

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.runBlocking

/**
 * 分工模式的指挥官模型解析。
 *
 * 配置了指挥官模型时，只有服务商与模型字段改用该模型；工具开关、系统提示、Ultra 编排
 * 与上下文窗口仍沿用当前会话的主模型，避免换模型顺带改变权限面。
 * 未配置或解析失败时完整回退主模型（对话模型当指挥官）；回退原因记入
 * [Resolution.fallback] 并打日志，设置页也会提前指出失效的指挥官模型，
 * 不让用户误以为某个已删除的模型还在指挥。
 */
internal object CommanderModelResolver {

    enum class Fallback {
        /** 已按配置使用指挥官模型。 */
        None,

        /** 未指定指挥官模型：对话模型当指挥官（正常配置，不是错误）。 */
        NotConfigured,

        /** 指定了但解析不到（已删除/停用）：回退对话模型。 */
        Unresolved,

        /** 指定了但模型名为空：回退对话模型。 */
        EmptyModel,
    }

    data class Resolution(
        val config: AgentModelClient.ModelConfig,
        val overridden: Boolean,
        val label: String,
        val fallback: Fallback = Fallback.None,
    )

    fun resolve(
        primary: AgentModelClient.ModelConfig,
        commanderModelId: String,
    ): Resolution {
        val id = commanderModelId.trim()
        if (id.isEmpty()) {
            return Resolution(primary, false, primary.displayLabel(), Fallback.NotConfigured)
        }
        val resolved = runCatching {
            runBlocking(kotlinx.coroutines.Dispatchers.IO) { RuntimeConfigRepository.runtimeConfigFor(id) }
        }.getOrNull() ?: run {
            AndroidAgentLogger.warn("commander model unresolved, falling back to conversation model")
            return Resolution(primary, false, primary.displayLabel(), Fallback.Unresolved)
        }
        if (resolved.model.isEmpty()) {
            AndroidAgentLogger.warn("commander model empty, falling back to conversation model")
            return Resolution(primary, false, primary.displayLabel(), Fallback.EmptyModel)
        }
        val shaped = applyCommanderShape(primary, resolved)
        return Resolution(shaped, true, shaped.displayLabel())
    }

    /**
     * 用主模型的工具开关、系统提示、Ultra 标志与上下文窗口覆盖指挥官模型的对应字段，
     * 其余（服务商、地址、密钥、模型名、推理能力）取指挥官模型。
     */
    private fun applyCommanderShape(
        primary: AgentModelClient.ModelConfig,
        commander: AgentModelClient.ModelConfig,
    ): AgentModelClient.ModelConfig = commander.copy(
        contextWindow = commander.contextWindow ?: primary.contextWindow,
        systemPrompt = primary.systemPrompt,
        terminalTools = primary.terminalTools,
        browserTools = primary.browserTools,
        deviceDirectTools = primary.deviceDirectTools,
        deviceSensitiveReadTools = primary.deviceSensitiveReadTools,
        deviceSensitiveActionTools = primary.deviceSensitiveActionTools,
        subagentTools = primary.subagentTools,
        thinkingEnabled = primary.thinkingEnabled,
        reasoningEffort = primary.reasoningEffort,
        reasoningCapabilities = commander.reasoningCapabilities ?: primary.reasoningCapabilities,
        autoCompactionEnabled = primary.autoCompactionEnabled,
    )

    private fun AgentModelClient.ModelConfig.displayLabel(): String =
        modelDisplayName.ifBlank { model }
}
