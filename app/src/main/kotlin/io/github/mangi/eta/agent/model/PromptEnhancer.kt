package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.ProviderClientFactory
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * 输入框提示词优化（1.7.6）：用当前选中模型把大白话改写成规范、专业的提示词，
 * 只回改写结果。失败返回 null，调用方保留原文并人话提示。
 */
internal class PromptEnhancer(
    private val loadConfig: suspend () -> AgentModelClient.ModelConfig? =
        RuntimeConfigRepository::currentRuntimeConfig,
    private val providerFor: (AgentModelClient.ModelConfig) -> AgentProviderClient =
        ProviderClientFactory::getClient,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    suspend fun enhance(original: String): String? {
        val text = original.trim()
        if (text.isEmpty()) return null
        val config = loadConfig() ?: return null
        val raw = runCatching {
            withTimeout(timeoutMs) { request(config, text) }
        }.getOrNull() ?: return null
        return sanitize(raw)?.takeIf { it.isNotBlank() && it != text }
    }

    private suspend fun request(
        config: AgentModelClient.ModelConfig,
        text: String,
    ): String? = coroutineScope {
        val controller = AgentRunController()
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
            .put(AgentConversationCodec.userTextMessage(text))
        val work = async(Dispatchers.IO) {
            val response = providerFor(config).complete(
                ProviderRequest(
                    config = config,
                    messages = messages,
                    tools = JSONArray(),
                    purpose = ProviderRequestPurpose.REPLY_REWRITE,
                ),
                controller,
            ) { event ->
                if (event is ProviderEvent.HostedToolStarted ||
                    (event is ProviderEvent.BlockStart && event.kind == AssistantBlockKind.TOOL_CALL)
                ) {
                    throw IllegalStateException("prompt_enhancer_tool_call_rejected")
                }
            }
            if (response.stopReason != AssistantStopReason.END_TURN) return@async null
            response.assistantMessage.optString("content")
        }
        try {
            work.await()
        } catch (cancelled: CancellationException) {
            controller.cancel()
            throw cancelled
        }
    }

    internal companion object {
        const val TIMEOUT_MS = 30_000L

        const val SYSTEM_PROMPT =
            "你是提示词优化助手。把用户输入改写成规范、专业、清晰的提示词，让 AI 一眼看懂：" +
                "补清目标、背景、具体要求与输出形式；保留原意，不添加用户没提到的事实；" +
                "保留原文中的 /技能名称、链接、代码、专有名词原样不动；语言与原文一致。" +
                "只输出改写后的提示词本身，不要解释、不要加引号、不要加前缀。"

        fun sanitize(raw: String): String? {
            var text = raw.trim()
            if (text.startsWith("```")) {
                text = text.removePrefix("```").trim()
                if (text.endsWith("```")) text = text.removeSuffix("```").trim()
            }
            for (prefix in listOf("优化后：", "优化后:", "改写后：", "改写后:")) {
                if (text.startsWith(prefix)) text = text.removePrefix(prefix).trim()
            }
            return text.takeIf { it.isNotBlank() }
        }
    }
}
