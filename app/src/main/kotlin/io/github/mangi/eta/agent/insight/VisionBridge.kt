package io.github.mangi.eta.agent.insight

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.ProviderClientFactory
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.InsightSettings
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderModel
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** 桥转述结果：成功带描述与所用模型名；失败带人读原因，绝不假装看过图。 */
internal sealed interface VisionBridgeOutcome {
    data class Described(
        val description: String,
        val bridgeModelName: String,
        val describedImages: Int,
        val skippedImages: Int,
    ) : VisionBridgeOutcome

    data class Unavailable(val reason: String) : VisionBridgeOutcome
}

/**
 * 图片理解桥：当前模型是纯文本（isKnownTextOnly）且本轮带图时，先用一个
 * 支持视觉的已配置模型把图片转成文字描述，再喂给纯文本模型，并在注入文本
 * 里明确标明「桥转述」与所用模型，避免模型把转述当成自己亲眼所见。
 *
 * 选模：设置指定模型优先（须已启用且支持视觉）；否则自动挑第一个已启用、
 * 支持视觉、且供应商有可用凭据的模型。没配/失败时返回 Unavailable，
 * 调用方把「图片未能转述」如实写进本轮输入，不把图片硬塞给纯文本模型。
 */
internal object VisionBridge {
    const val TIMEOUT_MS = 60_000L
    const val MAX_DESCRIPTION_CHARS = 6_000

    /** 纯函数选模，便于单测。 */
    fun pickBridgeModel(
        providers: List<ProviderSetting>,
        settings: InsightSettings,
        excludeModelId: String? = null,
    ): ProviderModel? {
        fun usable(provider: ProviderSetting, model: Model): Boolean =
            provider.isEnabled && model.isEnabled && model.supportsVision &&
                model.id != excludeModelId &&
                (ProviderAuthModes.isOAuth(provider.authMode) || provider.apiKey.isNotBlank())

        val preferredId = settings.visionBridgeModelId.takeIf { it.isNotBlank() }
        if (preferredId != null) {
            for (provider in providers) {
                val model = provider.models.firstOrNull { it.id == preferredId } ?: continue
                if (usable(provider, model)) return ProviderModel(provider, model)
            }
            // 指定模型不可用时不悄悄换别的：返回 null 让上层如实提示去改设置。
            return null
        }
        for (provider in providers.sortedBy { it.sortOrder }) {
            val model = provider.models
                .filter { usable(provider, it) }
                .minByOrNull { it.sortOrder }
            if (model != null) return ProviderModel(provider, model)
        }
        return null
    }

    /** 把转述拼进本轮输入，标明来源；纯函数，便于单测。 */
    fun composePrompt(userPrompt: String, outcome: VisionBridgeOutcome): String = when (outcome) {
        is VisionBridgeOutcome.Described -> buildString {
            append(userPrompt.trim())
            if (isNotEmpty()) append("\n\n")
            append("[图片理解桥转述] 当前模型不支持看图，以下是视觉模型「")
            append(outcome.bridgeModelName)
            append("」对用户所发 ")
            append(outcome.describedImages)
            append(" 张图片的文字转述，不是你亲眼所见；回答涉及图片内容时请说明依据的是桥转述，")
            append("转述没写清的地方不要臆测。")
            if (outcome.skippedImages > 0) {
                append("另有 ${outcome.skippedImages} 张图片超出单轮转述上限，未转述。")
            }
            append("\n<vision_bridge_description>\n")
            append(outcome.description.trim().take(MAX_DESCRIPTION_CHARS))
            append("\n</vision_bridge_description>")
        }
        is VisionBridgeOutcome.Unavailable -> buildString {
            append(userPrompt.trim())
            if (isNotEmpty()) append("\n\n")
            append("[图片未能转述] 用户发了图片，但图片理解桥不可用：")
            append(outcome.reason)
            append("。你无法看到图片内容，请如实告诉用户，并给出配置路径")
            append("（设置→模型与供应商→多模态→图片理解桥，选择一个支持视觉的模型），不要臆测图片内容。")
        }
    }

    /**
     * 历史里若带图片部件（之前用视觉模型聊的），切到纯文本模型后把图片部件
     * 换成占位文本，避免请求被服务商拒掉；其余内容原样保留。纯函数。
     */
    fun stripHistoryImages(
        history: List<AgentModelClient.ConversationMessage>,
    ): List<AgentModelClient.ConversationMessage> = history.map { message ->
        if (message.contentJson.isBlank() || !message.contentJson.contains("image")) {
            message
        } else {
            val stripped = stripImageParts(message.contentJson) ?: return@map message
            message.copy(contentJson = stripped)
        }
    }

    internal fun stripImageParts(contentJson: String): String? {
        val parsed = runCatching { JSONArray(contentJson) }.getOrNull() ?: return null
        var changed = false
        val out = JSONArray()
        for (i in 0 until parsed.length()) {
            val part = parsed.optJSONObject(i)
            val type = part?.optString("type").orEmpty()
            if (part != null && (type in IMAGE_PART_TYPES || part.has("image_url") || part.has("source"))) {
                changed = true
                out.put(
                    JSONObject()
                        .put("type", "text")
                        .put("text", "[历史图片：当前纯文本模型无法查看，未经桥转述]"),
                )
            } else {
                out.put(parsed.opt(i))
            }
        }
        return if (changed) out.toString() else null
    }

    private val IMAGE_PART_TYPES = setOf("image_url", "input_image", "image")

    /**
     * 执行转述。阻塞式调用（与 AgentModelClient.complete 同线程模型），
     * 内部用超时+取消控制器兜底；任何失败都收敛为 Unavailable。
     */
    suspend fun describe(
        userPrompt: String,
        images: List<AgentModelClient.ModelImage>,
        settings: InsightSettings,
        excludeModelId: String? = null,
        loadProviders: suspend () -> List<ProviderSetting> = {
            ProviderRepository.ensureBuiltInsMerged()
            ProviderRepository.allProviders()
        },
        providerFor: (AgentModelClient.ModelConfig) -> AgentProviderClient =
            ProviderClientFactory::getClient,
        timeoutMs: Long = TIMEOUT_MS,
    ): VisionBridgeOutcome {
        if (images.isEmpty()) return VisionBridgeOutcome.Unavailable("本轮没有图片")
        val providers = runCatching { loadProviders() }.getOrElse {
            return VisionBridgeOutcome.Unavailable("读取供应商配置失败")
        }
        val picked = pickBridgeModel(providers, settings, excludeModelId)
            ?: return VisionBridgeOutcome.Unavailable(
                if (settings.visionBridgeModelId.isNotBlank()) {
                    "设置里指定的桥模型不可用（未启用或不支持视觉）"
                } else {
                    "未配置支持视觉的模型"
                },
            )
        val config = RuntimeConfigRepository.buildRuntimeConfig(picked.provider, picked.model)
            .copy(
                terminalTools = false,
                browserTools = false,
                deviceDirectTools = false,
                deviceSensitiveReadTools = false,
                deviceSensitiveActionTools = false,
                subagentTools = false,
                hostedWebSearchEnabled = false,
                autoCompactionEnabled = false,
            )
        val taken = images.take(settings.visionBridgeMaxImages.coerceIn(1, 8))
        val instruction = buildString {
            append("你是图片转述员。用户的问题是：")
            append(userPrompt.trim().ifBlank { "（用户只发了图片，未附文字）" })
            append("\n请只根据图片本身，详细转述与问题相关的内容：画面主体、可见文字（逐字抄录）、")
            append("数字、布局、颜色与状态；看不清的明确说看不清。不要回答问题本身，不要推测图片之外的信息。")
            if (taken.size > 1) append("多张图片请按顺序分别转述并标明第几张。")
        }
        val messages = JSONArray()
            .put(
                JSONObject()
                    .put("role", "system")
                    .put("content", "你只做图片内容的忠实转述，输出简体中文纯文本。"),
            )
            .put(AgentConversationCodec.userMessage(instruction, taken))
        val controller = AgentRunController()
        val raw = try {
            withTimeout(timeoutMs) {
                coroutineScope {
                    val work = async(Dispatchers.IO) {
                        providerFor(config).complete(
                            ProviderRequest(
                                config = config,
                                messages = messages,
                                tools = JSONArray(),
                                purpose = ProviderRequestPurpose.VISION_BRIDGE,
                            ),
                            controller,
                        ).assistantMessage.optString("content")
                    }
                    try {
                        work.await()
                    } catch (cancelled: CancellationException) {
                        controller.cancel()
                        throw cancelled
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            controller.cancel()
            // 超时与外部取消都收敛为不可用，不拖垮主对话。
            return VisionBridgeOutcome.Unavailable("视觉模型转述超时或被取消")
        } catch (failure: Throwable) {
            return VisionBridgeOutcome.Unavailable(
                "视觉模型转述失败：${failure.message?.take(120) ?: failure.javaClass.simpleName}",
            )
        }
        val description = raw.trim()
        if (description.isBlank()) {
            return VisionBridgeOutcome.Unavailable("视觉模型未返回转述内容")
        }
        return VisionBridgeOutcome.Described(
            description = description,
            bridgeModelName = picked.model.displayName.ifBlank { picked.model.modelId },
            describedImages = taken.size,
            skippedImages = images.size - taken.size,
        )
    }

    /** 供 AgentModelClient.complete 调用的阻塞入口：读设置、转述、拼 prompt。 */
    fun bridgeBlocking(
        userPrompt: String,
        images: List<AgentModelClient.ModelImage>,
        excludeModelId: String?,
    ): String {
        val settings = runCatching {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) { SettingsDataStore.insightSettings() }
        }.getOrDefault(InsightSettings())
        if (!settings.visionBridgeEnabled) {
            return composePrompt(
                userPrompt,
                VisionBridgeOutcome.Unavailable("图片理解桥已在设置中关闭"),
            )
        }
        val outcome = runCatching {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                describe(userPrompt, images, settings, excludeModelId)
            }
        }.getOrElse { failure ->
            VisionBridgeOutcome.Unavailable(
                "转述异常：${failure.message?.take(120) ?: failure.javaClass.simpleName}",
            )
        }
        return composePrompt(userPrompt, outcome)
    }
}
