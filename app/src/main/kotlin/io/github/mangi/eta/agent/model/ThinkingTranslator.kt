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
 * 思考过程显示层中文兜底（2.0.0）：模型内部推理语言无法锁死，
 * 思考文本英文占比过高时，段落完成后用当前模型小调用只翻这一段
 * （不带整段上下文），失败返回 null 显示原文。
 */
internal object ThinkingTranslator {
    private val cache = mutableMapOf<Int, String>()

    /** 英文字母占（英文+中文）比例，代码块/行内代码/URL 先剔除。 */
    fun englishRatio(text: String): Float {
        val stripped = text
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("`[^`]*`"), " ")
            .replace(Regex("https?://\\S+"), " ")
        var en = 0; var zh = 0
        for (c in stripped) {
            when {
                c in 'a'..'z' || c in 'A'..'Z' -> en++
                c in '一'..'鿿' -> zh++
            }
        }
        if (en + zh < 40) return 0f
        return en.toFloat() / (en + zh)
    }

    fun needsTranslation(text: String): Boolean = englishRatio(text) > 0.5f

    suspend fun translate(text: String): String? {
        val key = text.hashCode()
        synchronized(cache) { cache[key]?.let { return it } }
        val config = RuntimeConfigRepository.currentRuntimeConfig() ?: return null
        val raw = runCatching {
            withTimeout(60_000L) { request(config, text.take(12_000)) }
        }.getOrNull() ?: return null
        val out = raw.trim().takeIf { it.isNotBlank() && it != text.trim() } ?: return null
        synchronized(cache) {
            if (cache.size > 64) cache.clear()
            cache[key] = out
        }
        return out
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
            val response = ProviderClientFactory.getClient(config).complete(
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
                    throw IllegalStateException("thinking_translator_tool_call_rejected")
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

    private const val SYSTEM_PROMPT =
        "把下面这段 AI 思考过程翻译成简体中文。保留 Markdown 结构；代码、命令、路径、URL、" +
            "报错原文、协议字段与专有名词保持原样不翻。只输出译文，不要解释、不要加前缀。"
}
