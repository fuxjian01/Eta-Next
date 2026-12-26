package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/**
 * 生视频后端。只接真实存在的异步任务型接口（提交 → 轮询 → 下载落盘）：
 * OpenAI Sora、火山方舟 Seedance、可灵、海螺 MiniMax、阿里云百炼通义万相、
 * Vidu、智谱 CogVideoX、腾讯混元（TokenHub）、Runway、Luma、Pika、Google Veo。
 * DeepSeek 等纯文本供应商不能生视频，配置校验会明确指出，不假装可用。
 */
@Serializable
internal enum class VideoGenBackend(val wireValue: String, val label: String) {
    OPENAI_COMPATIBLE("openai_compatible", "OpenAI Sora（Videos 接口）"),
    DOUBAO_ARK("doubao_ark", "火山方舟（豆包 Seedance）"),
    KLING("kling", "可灵 Kling"),
    MINIMAX("minimax", "海螺 MiniMax"),
    ALIYUN_BAILIAN_WAN("aliyun_bailian_wan", "阿里云百炼（通义万相 Wan）"),
    VIDU("vidu", "Vidu"),
    ZHIPU_COGVIDEOX("zhipu_cogvideox", "智谱 CogVideoX"),
    HUNYUAN("hunyuan", "腾讯混元视频"),
    RUNWAY("runway", "Runway"),
    LUMA("luma", "Luma"),
    PIKA("pika", "Pika"),
    GEMINI_VEO("gemini_veo", "Google Veo（Gemini）");

    companion object {
        fun fromWireValue(value: String?): VideoGenBackend =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) }
                ?: OPENAI_COMPATIBLE
    }
}

@Serializable
internal data class VideoGenSettings(
    val enabled: Boolean = false,
    val backend: VideoGenBackend = VideoGenBackend.OPENAI_COMPATIBLE,
    /** 关联已有供应商复用其 Key/Base URL；[STANDALONE_LINK_ID] 表示独立填写。 */
    /** 空=自动关联已有合适供应商；STANDALONE_LINK_ID=独立填写。 */
    val linkedProviderId: String = "",
    val model: String = "",
    val baseUrl: String = "",
    val defaultDurationSeconds: Int = 5,
    /** 画面比例，如 16:9 / 9:16 / 1:1；后端不支持时由服务端报错，不静默改参。 */
    val defaultAspectRatio: String = "16:9",
) {
    companion object {
        const val STANDALONE_LINK_ID = "__standalone__"
    }
}

/** 独立 Key 不随普通设置写明文 DataStore，统一 AndroidKeyStore AES-GCM 加密（同生图凭据做法）。 */
@Serializable
internal data class VideoGenCredentials(
    val apiKey: String = "",
) {
    override fun toString(): String = "VideoGenCredentials(redacted)"
}

/** 生视频运行时配置与缺失项判定：没配齐时逐项说清缺什么，入口显示「未配置」。 */
internal data class VideoGenRuntimeConfig(
    val enabled: Boolean,
    val backend: VideoGenBackend,
    val model: String,
    val baseUrl: String,
    val apiKey: String,
    val defaultDurationSeconds: Int,
    val defaultAspectRatio: String,
    /** 关联供应商名称（独立填写时为空），用于提示文案。 */
    val linkedProviderName: String = "",
    /** 关联供应商明显不能生视频（如 DeepSeek）时的说明；非空即不可用。 */
    val unsupportedReason: String = "",
) {
    override fun toString(): String =
        "VideoGenRuntimeConfig(enabled=$enabled, backend=$backend, model=$model, " +
            "baseUrl=$baseUrl, apiKey=redacted, missing=${missingItems()})"

    fun missingItems(): List<String> = buildList {
        if (unsupportedReason.isNotBlank()) add(unsupportedReason)
        if (model.isBlank()) add("未填写视频模型名")
        if (baseUrl.isBlank()) add("未填写接口地址（Base URL）")
        if (apiKey.isBlank()) {
            add(
                if (linkedProviderName.isNotBlank()) {
                    "关联供应商「$linkedProviderName」未填写 API Key"
                } else {
                    "未填写生视频 API Key"
                },
            )
        }
    }

    val isConfigured: Boolean get() = missingItems().isEmpty()

    /** 面向用户的未配置提示，含配置路径；已配置返回空串。 */
    fun notConfiguredMessage(): String {
        val missing = missingItems()
        if (missing.isEmpty()) return ""
        return "生视频尚未配置：${missing.joinToString("；")}。" +
            "请前往「设置 → 模型与供应商 → 多模态 → 生视频」填写视频供应商的 Key 与模型" +
            "（DeepSeek 等纯文本模型不能生视频，需另配支持视频生成的供应商）。"
    }
}
