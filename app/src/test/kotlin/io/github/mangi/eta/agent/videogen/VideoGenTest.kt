package io.github.mangi.eta.agent.videogen

import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.VideoGenBackend
import io.github.mangi.eta.data.model.VideoGenCredentials
import io.github.mangi.eta.data.model.VideoGenSettings
import io.github.mangi.eta.data.repository.VideoGenSettingsRepository
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VideoGenTest {

    @Test
    fun unconfiguredListsEveryMissingItemWithConfigPath() {
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(enabled = true),
            credentials = VideoGenCredentials(),
            allProviders = emptyList(),
        )
        assertFalse(config.isConfigured)
        assertTrue(config.missingItems().any { it.contains("视频模型名") })
        assertTrue(config.missingItems().any { it.contains("API Key") })
        val message = config.notConfiguredMessage()
        assertTrue(message.contains("生视频尚未配置"))
        assertTrue(message.contains("设置 → 模型与供应商 → 多模态 → 生视频"))
        assertTrue(message.contains("DeepSeek"))
    }

    @Test
    fun clientRefusesToFakeGenerateWhenUnconfigured() {
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(enabled = true),
            credentials = VideoGenCredentials(),
            allProviders = emptyList(),
        )
        try {
            VideoGenClient().generate(
                config = config,
                request = VideoGenRequest("一只猫", 5, "16:9"),
                outputFile = File("/tmp/should-not-exist.mp4"),
            )
            fail("未配置时不应假装生成")
        } catch (failure: VideoGenException) {
            assertEquals("VIDEO_GEN_NOT_CONFIGURED", failure.code)
        }
    }

    @Test
    fun deepSeekLinkedProviderIsExplicitlyUnsupported() {
        val deepSeek = OpenAiCompatibleProviderSetting(
            id = "deepseek",
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            sourceType = "deepseek",
            apiKey = "sk-test",
        )
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(
                enabled = true,
                linkedProviderId = "deepseek",
                model = "some-video-model",
            ),
            credentials = VideoGenCredentials(),
            allProviders = listOf(deepSeek),
        )
        assertFalse(config.isConfigured)
        assertTrue(config.unsupportedReason.contains("不能生视频"))
    }

    @Test
    fun standaloneConfiguredUsesDefaultBaseUrlPerBackend() {
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(
                enabled = true,
                backend = VideoGenBackend.DOUBAO_ARK,
                model = "doubao-seedance-test",
            ),
            credentials = VideoGenCredentials(apiKey = "ark-key"),
            allProviders = emptyList(),
        )
        assertTrue(config.isConfigured)
        assertEquals("https://ark.cn-beijing.volces.com/api/v3", config.baseUrl)
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3/contents/generations/tasks",
            VideoGenClient.createUrl(config),
        )
    }

    @Test
    fun createBodiesMatchEachBackendProtocol() {
        val openAiConfig = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(enabled = true, model = "sora-test"),
            credentials = VideoGenCredentials(apiKey = "k"),
            allProviders = emptyList(),
        )
        val openAiBody = VideoGenClient.buildCreateBody(
            openAiConfig, VideoGenRequest("海浪", 8, "9:16"),
        )
        assertEquals("sora-test", openAiBody.getString("model"))
        assertEquals("8", openAiBody.getString("seconds"))
        assertEquals("720x1280", openAiBody.getString("size"))
        assertEquals("https://api.openai.com/v1/videos", VideoGenClient.createUrl(openAiConfig))

        val arkConfig = openAiConfig.copy(backend = VideoGenBackend.DOUBAO_ARK)
        val arkBody = VideoGenClient.buildCreateBody(
            arkConfig, VideoGenRequest("海浪", 5, "16:9"),
        )
        val text = arkBody.getJSONArray("content").getJSONObject(0).getString("text")
        assertTrue(text.contains("海浪"))
        assertTrue(text.contains("--ratio 16:9"))
        assertTrue(text.contains("--duration 5"))
    }

    @Test
    fun taskStateParsingCoversRunningDoneFailed() {
        assertTrue(
            VideoGenClient.parseTaskState(
                VideoGenBackend.OPENAI_COMPATIBLE,
                JSONObject().put("status", "in_progress"),
            ) is VideoGenClient.TaskState.Running,
        )
        val done = VideoGenClient.parseTaskState(
            VideoGenBackend.DOUBAO_ARK,
            JSONObject()
                .put("status", "succeeded")
                .put("content", JSONObject().put("video_url", "https://example.invalid/v.mp4")),
        ) as VideoGenClient.TaskState.Done
        assertEquals("https://example.invalid/v.mp4", done.videoUrl)
        val failed = VideoGenClient.parseTaskState(
            VideoGenBackend.OPENAI_COMPATIBLE,
            JSONObject()
                .put("status", "failed")
                .put("error", JSONObject().put("message", "内容审核未通过")),
        ) as VideoGenClient.TaskState.Failed
        assertTrue(failed.message.contains("内容审核未通过"))
    }

    @Test
    fun autoLinksExistingOpenAiProviderWithoutStandaloneKey() {
        val openAi = OpenAiCompatibleProviderSetting(
            id = "openai", name = "OpenAI", baseUrl = "https://api.openai.com/v1",
            sourceType = ProviderSourceTypes.OPENAI, apiKey = "sk-test",
        )
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(enabled = true, model = "sora-2"),
            credentials = VideoGenCredentials(),
            allProviders = listOf(openAi),
        )
        assertTrue(config.isConfigured)
        assertEquals("OpenAI", config.linkedProviderName)
    }

    @Test
    fun unsupportedStandaloneEndpointBlockedBeforeRequest() {
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(
                enabled = true, model = "deepseek-chat",
                baseUrl = "https://api.deepseek.com/v1",
                linkedProviderId = VideoGenSettings.STANDALONE_LINK_ID,
            ),
            credentials = VideoGenCredentials(apiKey = "k"),
            allProviders = emptyList(),
        )
        assertFalse(config.isConfigured)
        assertTrue(config.unsupportedReason.contains("不能生视频"))
    }

    @Test
    fun autoLinksVolcengineAcrossBackendWhenNoOpenAiProvider() {
        val volc = OpenAiCompatibleProviderSetting(
            id = "volc", name = "火山引擎",
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            sourceType = ProviderSourceTypes.VOLCENGINE, apiKey = "ark-test",
        )
        // 默认 OpenAI 后端、无 OpenAI 供应商、模型留空：自动切方舟关联火山引擎。
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(enabled = true),
            credentials = VideoGenCredentials(),
            allProviders = listOf(volc),
        )
        assertTrue(config.isConfigured)
        assertEquals(VideoGenBackend.DOUBAO_ARK, config.backend)
        assertEquals("火山引擎", config.linkedProviderName)
        assertTrue(config.model.startsWith("doubao-seedance"))
    }

    @Test
    fun explicitGptModelIsNotConfiguredForVideo() {
        // 1.6.2 实证：显式配置 GPT-6.2 Astra/小栎却显示已配置可生成。
        val custom = OpenAiCompatibleProviderSetting(
            id = "xiaoli", name = "小栎", baseUrl = "https://example.com/v1",
            sourceType = ProviderSourceTypes.CUSTOM, apiKey = "k",
        )
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(
                enabled = true, model = "GPT-6.2 Astra", linkedProviderId = "xiaoli",
            ),
            credentials = VideoGenCredentials(),
            allProviders = listOf(custom),
        )
        assertFalse(config.isConfigured)
        assertTrue(config.unsupportedReason.contains("Seedance"))
    }


    @Test
    fun aliyunBailianWanAutoLinksAndNormalizesBaseUrl() {
        val bailian = OpenAiCompatibleProviderSetting(
            id = "bailian", name = "阿里百炼",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            sourceType = ProviderSourceTypes.BAILIAN, apiKey = "sk-test",
        )
        val config = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(
                enabled = true, backend = VideoGenBackend.ALIYUN_BAILIAN_WAN,
            ),
            credentials = VideoGenCredentials(),
            allProviders = listOf(bailian),
        )
        assertTrue(config.isConfigured)
        assertEquals("阿里百炼", config.linkedProviderName)
        assertEquals("wan2.6-t2v", config.model)
        assertEquals("https://dashscope.aliyuncs.com", config.baseUrl)
        assertEquals(
            "https://dashscope.aliyuncs.com/api/v1/services/aigc/video-generation/video-synthesis",
            VideoGenClient.createUrl(config),
        )
        val body = VideoGenClient.buildCreateBody(config, VideoGenRequest("海浪", 5, "9:16"))
        assertEquals("720*1280", body.getJSONObject("parameters").getString("size"))
        val done = VideoGenClient.parseTaskState(
            VideoGenBackend.ALIYUN_BAILIAN_WAN,
            JSONObject().put(
                "output",
                JSONObject().put("task_status", "SUCCEEDED")
                    .put("video_url", "https://example.invalid/wan.mp4"),
            ),
        ) as VideoGenClient.TaskState.Done
        assertEquals("https://example.invalid/wan.mp4", done.videoUrl)
    }

    @Test
    fun newBackendsHaveDefaultsAndParseStates() {
        // 12 家后端都有默认模型与官方地址，预设列表不出现空入口。
        VideoGenBackend.entries.forEach { backend ->
            assertTrue(backend.label.isNotBlank())
            assertTrue(VideoGenSettingsRepository.defaultModel(backend).isNotBlank())
            assertTrue(
                VideoGenSettingsRepository.defaultBaseUrl(backend).startsWith("https://"),
            )
        }
        // 可灵 JWT 三段式
        val jwt = VideoGenClient.klingJwt("ak-test:sk-test", nowSeconds = 1_700_000_000)
        assertEquals(3, jwt.split(".").size)
        // 海螺成功给 file_id
        val minimax = VideoGenClient.parseTaskState(
            VideoGenBackend.MINIMAX,
            JSONObject().put("status", "Success").put("file_id", "12345"),
        ) as VideoGenClient.TaskState.Done
        assertTrue(minimax.videoUrl.contains("12345"))
        // Veo done + uri
        val veo = VideoGenClient.parseTaskState(
            VideoGenBackend.GEMINI_VEO,
            JSONObject().put("done", true).put(
                "response",
                JSONObject().put(
                    "generateVideoResponse",
                    JSONObject().put(
                        "generatedSamples",
                        org.json.JSONArray().put(
                            JSONObject().put(
                                "video",
                                JSONObject().put("uri", "https://example.invalid/veo.mp4"),
                            ),
                        ),
                    ),
                ),
            ),
        ) as VideoGenClient.TaskState.Done
        assertEquals("https://example.invalid/veo.mp4", veo.videoUrl)
        // Runway output 数组
        val runway = VideoGenClient.parseTaskState(
            VideoGenBackend.RUNWAY,
            JSONObject().put("status", "SUCCEEDED")
                .put("output", org.json.JSONArray().put("https://example.invalid/r.mp4")),
        ) as VideoGenClient.TaskState.Done
        assertEquals("https://example.invalid/r.mp4", runway.videoUrl)
        // 文本模型仍拦截
        val blocked = VideoGenSettingsRepository.resolveRuntimeConfigPure(
            settings = VideoGenSettings(
                enabled = true, backend = VideoGenBackend.ALIYUN_BAILIAN_WAN,
                model = "qwen3-max", linkedProviderId = VideoGenSettings.STANDALONE_LINK_ID,
            ),
            credentials = VideoGenCredentials(apiKey = "k"),
            allProviders = emptyList(),
        )
        // qwen 等文本模型名不冒充视频模型，必须拦截不显示可生成。
        assertFalse(blocked.isConfigured)
        val gptBlocked = VideoGenSettingsRepository.unsupportedEndpointReason(
            "https://dashscope.aliyuncs.com", "gpt-6", VideoGenBackend.ALIYUN_BAILIAN_WAN,
        )
        assertTrue(gptBlocked.isNotBlank())
    }
}
