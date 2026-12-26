package io.github.mangi.eta.data.repository

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.VideoGenBackend
import io.github.mangi.eta.data.model.VideoGenCredentials
import io.github.mangi.eta.data.model.VideoGenRuntimeConfig
import io.github.mangi.eta.data.model.VideoGenSettings
import io.github.mangi.eta.data.provider.ProviderSourceRegistry
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal class VideoGenCredentialsUnavailable :
    IllegalStateException("生视频凭据暂时不可用，请重新填写并保存")

/**
 * 生视频设置与凭据（Next 1.3.2 P2）。凭据加密方式与生图一致（AndroidKeyStore AES-GCM），
 * 独立 prefs/别名，互不影响；普通设置走 SettingsDataStore。
 */
internal object VideoGenSettingsRepository {
    private const val PREFS_NAME = "eta_video_gen_secrets"
    private const val KEY_CREDENTIALS = "credentials"
    private const val KEYSTORE_ALIAS = "eta_video_gen_credentials_v1"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun settingsFlow(): Flow<VideoGenSettings> = SettingsDataStore.videoGenSettingsFlow()

    suspend fun settings(): VideoGenSettings = SettingsDataStore.videoGenSettings()

    suspend fun save(settings: VideoGenSettings) = SettingsDataStore.setVideoGenSettings(settings)

    suspend fun credentials(context: Context): VideoGenCredentials = withContext(Dispatchers.IO) {
        val encoded = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CREDENTIALS, null) ?: return@withContext VideoGenCredentials()
        try {
            val bytes = Base64.getDecoder().decode(encoded)
            require(bytes.size > 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, 12))
            json.decodeFromString<VideoGenCredentials>(
                cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8),
            )
        } catch (_: Exception) {
            throw VideoGenCredentialsUnavailable()
        }
    }

    suspend fun saveCredentials(context: Context, credentials: VideoGenCredentials) =
        withContext(Dispatchers.IO) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.iv +
                cipher.doFinal(json.encodeToString(credentials).toByteArray(Charsets.UTF_8))
            check(
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_CREDENTIALS, Base64.getEncoder().encodeToString(encrypted))
                    .commit(),
            ) { "生视频凭据保存失败" }
        }

    suspend fun resolveRuntimeConfig(
        context: Context,
        settingsOverride: VideoGenSettings? = null,
        credentialsOverride: VideoGenCredentials? = null,
    ): VideoGenRuntimeConfig = withContext(Dispatchers.IO) {
        val settings = settingsOverride ?: runCatching { settings() }.getOrDefault(VideoGenSettings())
        val credentials = credentialsOverride
            ?: runCatching { credentials(context) }.getOrDefault(VideoGenCredentials())
        val allProviders = runCatching { ProviderRepository.allProviders() }.getOrDefault(emptyList())
        resolveRuntimeConfigPure(settings, credentials, allProviders)
    }

    /**
     * 凭据与地址绑定同一连接：关联模式完全用该供应商的 Key/Base URL；
     * 独立模式用设置里的 Base URL（留空按后端给官方默认）与独立 Key。
     * 明显不能生视频的关联供应商（DeepSeek/Anthropic/Gemini）直接标 unsupported，不假装。
     */
    internal fun resolveRuntimeConfigPure(
        settings: VideoGenSettings,
        credentials: VideoGenCredentials,
        allProviders: List<ProviderSetting>,
    ): VideoGenRuntimeConfig {
        val standaloneKey = credentials.apiKey.trim()
        val explicitId = settings.linkedProviderId.trim()
            .takeUnless { it.isEmpty() || it == VideoGenSettings.STANDALONE_LINK_ID }
        // 1.5.9 自动关联：未填独立 Key 时，自动找已有合适供应商复用 Key/Base URL，
        // 不再要求用户先手动选关联；填了独立 Key 则完全走独立配置，凭据不串供应商。
        var backend = settings.backend
        var model = settings.model.trim()
        var linked = if (standaloneKey.isNotEmpty()) {
            null
        } else if (explicitId != null) {
            allProviders.firstOrNull { it.id == explicitId && !ProviderAuthModes.isOAuth(it.authMode) }
        } else {
            autoLinkProvider(settings.backend, allProviders)
        }
        // 1.6.2 跨后端自动关联：当前后端（如默认 OpenAI）没有可关联供应商、
        // 未填独立 Key、未显式指定关联时，已有另一后端供应商（火山引擎→方舟）
        // 就自动切过去关联，不再拿不支持的地址硬发请求吃 404。
        // 显式指定关联/独立 Key 时尊重用户选择，拦截文案照旧指路。
        if (linked == null && standaloneKey.isEmpty() && explicitId == null) {
            // 按枚举顺序找第一家能自动关联的后端（火山优先于后加的各家，保持旧行为）。
            for (otherBackend in VideoGenBackend.entries) {
                if (otherBackend == settings.backend) continue
                val otherLinked = autoLinkProvider(otherBackend, allProviders) ?: continue
                backend = otherBackend
                linked = otherLinked
                if (model.isBlank() ||
                    VideoGenBackend.entries.any { defaultModel(it).equals(model, ignoreCase = true) }
                ) {
                    model = defaultModel(backend)
                }
                break
            }
        }
        if (linked != null && model.isBlank()) model = defaultModel(backend)
        val baseUrl = when {
            linked != null -> normalizeLinkedBaseUrl(backend, linked.baseUrl)
                .ifBlank { defaultBaseUrl(backend) }
            settings.baseUrl.isNotBlank() -> normalizeLinkedBaseUrl(backend, settings.baseUrl)
            else -> defaultBaseUrl(backend)
        }
        val unsupported = when {
            linked != null -> unsupportedReasonFor(linked, backend, model)
            else -> unsupportedEndpointReason(baseUrl, model, backend)
        }
        return VideoGenRuntimeConfig(
            enabled = settings.enabled,
            backend = backend,
            model = model,
            baseUrl = baseUrl,
            apiKey = linked?.apiKey?.trim().orEmpty().ifBlank { standaloneKey },
            defaultDurationSeconds = settings.defaultDurationSeconds.coerceIn(1, 30),
            defaultAspectRatio = settings.defaultAspectRatio.trim().ifBlank { "16:9" },
            linkedProviderName = linked?.name.orEmpty(),
            unsupportedReason = unsupported,
        )
    }

    /**
     * 关联供应商的文本接口地址规范化为生视频接口根：
     * 百炼 compatible-mode 地址剥到 DashScope 根域名（保留业务空间专属域名），
     * 混元 TokenHub 剥掉尾部 /v1（生视频是 /v1/api/video/...），Gemini 保证带 /v1beta。
     */
    internal fun normalizeLinkedBaseUrl(backend: VideoGenBackend, raw: String): String {
        var url = raw.trim().trimEnd('/')
        if (url.isBlank()) return url
        when (backend) {
            VideoGenBackend.ALIYUN_BAILIAN_WAN -> {
                url = url.removeSuffix("/compatible-mode/v1")
                    .removeSuffix("/compatible-mode")
            }
            VideoGenBackend.HUNYUAN -> {
                if (url.endsWith("/v1")) url = url.removeSuffix("/v1")
            }
            VideoGenBackend.GEMINI_VEO -> {
                if (!url.endsWith("/v1beta") && !url.endsWith("/v1")) url += "/v1beta"
            }
            else -> Unit
        }
        return url.trimEnd('/')
    }

    /** 按后端自动匹配已有供应商复用 Key：有对应文本供应商的自动关联，没有的走独立 Key。 */
    internal fun autoLinkProvider(
        backend: VideoGenBackend,
        allProviders: List<ProviderSetting>,
    ): ProviderSetting? {
        val candidates = allProviders.filter {
            !ProviderAuthModes.isOAuth(it.authMode) && it.apiKey.isNotBlank()
        }
        fun bySource(vararg types: String) = candidates.firstOrNull {
            ProviderSourceRegistry.resolve(it) in types
        }
        fun byHostOrName(hostPart: String, vararg names: String) = candidates.firstOrNull {
            it.baseUrl.contains(hostPart, ignoreCase = true) ||
                names.any { name -> it.name.contains(name, ignoreCase = true) }
        }
        return when (backend) {
            VideoGenBackend.DOUBAO_ARK ->
                bySource(ProviderSourceTypes.VOLCENGINE)
                    ?: byHostOrName("volces.com", "火山", "豆包")
            VideoGenBackend.OPENAI_COMPATIBLE ->
                bySource(ProviderSourceTypes.OPENAI)
                    ?: byHostOrName("api.openai.com")
            VideoGenBackend.MINIMAX ->
                bySource(ProviderSourceTypes.MINIMAX)
                    ?: byHostOrName("minimax", "MiniMax", "海螺")
            VideoGenBackend.ALIYUN_BAILIAN_WAN ->
                bySource(ProviderSourceTypes.BAILIAN)
                    ?: byHostOrName("dashscope", "百炼", "通义", "阿里云")
            VideoGenBackend.ZHIPU_COGVIDEOX ->
                bySource(ProviderSourceTypes.ZHIPU)
                    ?: byHostOrName("bigmodel.cn", "智谱")
            VideoGenBackend.HUNYUAN ->
                bySource(ProviderSourceTypes.HUNYUAN)
                    ?: byHostOrName("tencentmaas.com", "混元", "腾讯")
            VideoGenBackend.GEMINI_VEO ->
                bySource(ProviderSourceTypes.GEMINI)
                    ?: byHostOrName("generativelanguage.googleapis.com", "Gemini")
            VideoGenBackend.KLING -> byHostOrName("klingai.com", "可灵", "Kling")
            VideoGenBackend.VIDU -> byHostOrName("vidu.com", "Vidu")
            VideoGenBackend.RUNWAY -> byHostOrName("runwayml.com", "Runway")
            VideoGenBackend.LUMA -> byHostOrName("lumalabs.ai", "Luma")
            VideoGenBackend.PIKA -> byHostOrName("pika.art", "Pika")
        }
    }

    internal fun defaultModel(backend: VideoGenBackend): String = when (backend) {
        VideoGenBackend.OPENAI_COMPATIBLE -> "sora-2"
        VideoGenBackend.DOUBAO_ARK -> "doubao-seedance-2-0-260128"
        VideoGenBackend.KLING -> "kling-v2-6"
        VideoGenBackend.MINIMAX -> "MiniMax-Hailuo-2.3"
        VideoGenBackend.ALIYUN_BAILIAN_WAN -> "wan2.6-t2v"
        VideoGenBackend.VIDU -> "viduq3-pro"
        VideoGenBackend.ZHIPU_COGVIDEOX -> "cogvideox-3"
        VideoGenBackend.HUNYUAN -> "hy-video-1.5"
        VideoGenBackend.RUNWAY -> "gen4.5"
        VideoGenBackend.LUMA -> "ray-2"
        VideoGenBackend.PIKA -> "pika-2.5"
        VideoGenBackend.GEMINI_VEO -> "veo-3.1-generate-preview"
    }

    internal fun defaultBaseUrl(backend: VideoGenBackend): String = when (backend) {
        VideoGenBackend.OPENAI_COMPATIBLE -> "https://api.openai.com/v1"
        VideoGenBackend.DOUBAO_ARK -> "https://ark.cn-beijing.volces.com/api/v3"
        VideoGenBackend.KLING -> "https://api.klingai.com/v1"
        VideoGenBackend.MINIMAX -> "https://api.minimaxi.com/v1"
        VideoGenBackend.ALIYUN_BAILIAN_WAN -> "https://dashscope.aliyuncs.com"
        VideoGenBackend.VIDU -> "https://api.vidu.com"
        VideoGenBackend.ZHIPU_COGVIDEOX -> "https://open.bigmodel.cn/api/paas/v4"
        VideoGenBackend.HUNYUAN -> "https://tokenhub.tencentmaas.com"
        VideoGenBackend.RUNWAY -> "https://api.dev.runwayml.com/v1"
        VideoGenBackend.LUMA -> "https://api.lumalabs.ai/dream-machine/v1"
        VideoGenBackend.PIKA -> "https://api.dev.pika.art"
        VideoGenBackend.GEMINI_VEO -> "https://generativelanguage.googleapis.com/v1beta"
    }

    /** 每家后端可关联的供应商来源类型；自定义中转由用户自担协议兼容。 */
    private fun compatibleSourceTypes(backend: VideoGenBackend): Set<String> = when (backend) {
        VideoGenBackend.OPENAI_COMPATIBLE ->
            setOf(ProviderSourceTypes.OPENAI, ProviderSourceTypes.CUSTOM)
        VideoGenBackend.DOUBAO_ARK ->
            setOf(ProviderSourceTypes.VOLCENGINE, ProviderSourceTypes.CUSTOM)
        VideoGenBackend.MINIMAX ->
            setOf(ProviderSourceTypes.MINIMAX, ProviderSourceTypes.CUSTOM)
        VideoGenBackend.ALIYUN_BAILIAN_WAN ->
            setOf(ProviderSourceTypes.BAILIAN, ProviderSourceTypes.CUSTOM)
        VideoGenBackend.ZHIPU_COGVIDEOX ->
            setOf(ProviderSourceTypes.ZHIPU, ProviderSourceTypes.CUSTOM)
        VideoGenBackend.HUNYUAN ->
            setOf(ProviderSourceTypes.HUNYUAN, ProviderSourceTypes.CUSTOM)
        VideoGenBackend.GEMINI_VEO ->
            setOf(ProviderSourceTypes.GEMINI, ProviderSourceTypes.CUSTOM)
        VideoGenBackend.KLING, VideoGenBackend.VIDU, VideoGenBackend.RUNWAY,
        VideoGenBackend.LUMA, VideoGenBackend.PIKA,
        -> setOf(ProviderSourceTypes.CUSTOM)
    }

    /**
     * 不支持的平台提前拦截并人话指路，不等服务端 404。
     * 文本模型（GPT/Claude/DeepSeek/Gemini 文本等）不许显示可生成，既有定版保留。
     */
    internal fun unsupportedReasonFor(
        provider: ProviderSetting,
        backend: VideoGenBackend = VideoGenBackend.OPENAI_COMPATIBLE,
        model: String = "",
    ): String {
        val sourceType = ProviderSourceRegistry.resolve(provider)
        val name = provider.name
        return when {
            sourceType == ProviderSourceTypes.DEEPSEEK ||
                provider.baseUrl.contains("deepseek", ignoreCase = true) ->
                "关联供应商「$name」是纯文本模型供应商，不能生视频；请在生视频设置里选一家视频供应商预设（如阿里云百炼通义万相、火山方舟 Seedance、可灵）"
            provider is AnthropicProviderSetting || sourceType == ProviderSourceTypes.ANTHROPIC ->
                "关联供应商「$name」不支持视频生成；请在生视频设置里选一家视频供应商预设"
            (provider is GeminiProviderSetting || sourceType == ProviderSourceTypes.GEMINI) &&
                backend != VideoGenBackend.GEMINI_VEO ->
                "关联供应商「$name」是 Gemini，生视频请把接口类型选为 Google Veo（Gemini）预设"
            sourceType !in compatibleSourceTypes(backend) ->
                "关联供应商「$name」与当前生视频接口「${backend.label}」不匹配；" +
                    "请改选对应供应商，或在生视频设置里用预设一键切换、独立填写 Key"
            else -> unsupportedEndpointReason(provider.baseUrl, model, backend)
        }
    }

    /** 独立填写时按地址/模型名拦截明显不支持的平台；各家视频模型名前缀放行。 */
    internal fun unsupportedEndpointReason(
        baseUrl: String,
        model: String,
        backend: VideoGenBackend = VideoGenBackend.OPENAI_COMPATIBLE,
    ): String {
        val host = baseUrl.lowercase()
        val m = model.trim().lowercase()
        // 各家视频模型名前缀：命中即为视频模型，不再按文本模型拦截。
        val videoModelPrefixes = listOf(
            "sora", "doubao-seedance", "kling", "minimax-hailuo", "hailuo",
            "wan2", "wanx", "vidu", "cogvideox", "hy-video", "gen4", "gen3",
            "ray-", "pika", "veo",
        )
        val isVideoModel = videoModelPrefixes.any { m.startsWith(it) }
        return when {
            // GPT/Claude/DeepSeek/Gemini 文本等不是生视频模型，显式配置不得显示可生成。
            !isVideoModel && (m.startsWith("gpt") || m.startsWith("o1") ||
                m.startsWith("o3") || m.startsWith("o4")) ->
                "当前视频模型「$model」是文本模型，不支持生视频接口；" +
                    "请在生视频设置选一家视频供应商预设（如阿里云百炼通义万相、火山方舟 Seedance、OpenAI Sora）"
            "deepseek" in host || m.startsWith("deepseek") ->
                "当前配置指向 DeepSeek，纯文本模型不能生视频；请在生视频设置里选一家视频供应商预设"
            "anthropic" in host || m.startsWith("claude") ->
                "当前配置指向 Anthropic/Claude，不支持视频生成；请在生视频设置里选一家视频供应商预设"
            !isVideoModel && (m.startsWith("qwen") || m.startsWith("glm") ||
                m.startsWith("kimi") || m.startsWith("moonshot") ||
                m.startsWith("llama") || m.startsWith("muse-") ||
                m.startsWith("hunyuan-") || m.startsWith("abab")) ->
                "当前视频模型「$model」是文本模型，不能生视频；" +
                    "请在生视频设置选一家视频供应商预设，模型用该家的视频模型"
            m.startsWith("gemini") ->
                "当前视频模型「$model」是 Gemini 文本模型，不能生视频；" +
                    "生视频请选 Google Veo（Gemini）预设，模型用 veo 开头"
            "generativelanguage.googleapis" in host &&
                backend != VideoGenBackend.GEMINI_VEO ->
                "当前地址是 Gemini 接口，生视频请把接口类型选为 Google Veo（Gemini）"
            else -> ""
        }
    }

    @Synchronized
    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }
}
