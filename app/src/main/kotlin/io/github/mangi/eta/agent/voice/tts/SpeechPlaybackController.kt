package io.github.mangi.eta.agent.voice.tts

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import io.github.mangi.eta.agent.voice.audio.SpeechAudioLease
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.SpeechPcmOutput
import io.github.mangi.eta.agent.voice.audio.SpeechSegmentFade
import io.github.mangi.eta.agent.voice.audio.speechFailure
import io.github.mangi.eta.agent.voice.audio.validateSpeechSettings

internal data class SpeechPlaybackState(
    val messageId: String? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** 长按连播进行中；[queuePosition] 为当前条在队列中的序号（从 1 起），[queueMessageIds] 为整队顺序。 */
    val queueActive: Boolean = false,
    val queuePosition: Int = 0,
    val queueTotal: Int = 0,
    val queueMessageIds: List<String> = emptyList(),
)

/** 连播队列中的一条 AI 回复（正文为原始 Markdown，朗读前统一经 [SpeechText.readable] 清洗）。 */
internal data class SpeechQueueEntry(val messageId: String, val text: String)

/** 从 [messageId] 起截取本会话 AI 回复队列；会话快照里找不到该条时只播这一条。 */
internal fun speechQueueFrom(
    answers: List<SpeechQueueEntry>,
    messageId: String,
    fallbackText: String,
): List<SpeechQueueEntry> {
    val start = answers.indexOfFirst { it.messageId == messageId }
    if (start < 0) return listOf(SpeechQueueEntry(messageId, fallbackText))
    // 首条用按键处最新正文，避免快照落后于刚编辑/刚完成的内容。
    return answers.drop(start).mapIndexed { index, entry ->
        if (index == 0) entry.copy(text = fallbackText) else entry
    }.filter { it.text.isNotBlank() }
}

/**
 * 连播期间会话是否出现了新消息：以开播时的消息 id 顺序为基线，
 * 基线之后追加了新 id（新发送/新回复/重新生成）或基线消息已整体不在列表里（切换会话）都算打断；
 * 向前加载更早历史只是往头部补 id，不打断。
 */
internal fun speechQueueInterrupted(baselineIds: List<String>, currentIds: List<String>): Boolean {
    if (baselineIds.isEmpty()) return false
    val baseline = baselineIds.toSet()
    val lastBaselineIndex = currentIds.indexOfLast { it in baseline }
    if (lastBaselineIndex < 0) return true
    return currentIds.drop(lastBaselineIndex + 1).any { it !in baseline }
}

internal class SpeechPlaybackController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val beforePlayback: () -> Unit = {},
    private val interruptOnScreenOff: Boolean = true,
    private val afterPlayback: () -> Unit = {},
    private val synthesize: suspend (SpeechSettings, SpeechCredentials, String, (ByteArray) -> Unit) -> Unit = ::synthesizeSpeech,
    /** 整篇单会话流式合成；为 null 时只用逐段请求。 */
    private val streamSynthesize: (suspend (SpeechSettings, SpeechCredentials, List<String>, (ByteArray) -> Unit) -> Unit)? = ::streamSpeech,
    private val createOutput: () -> SpeechAudioOutput = ::SpeechPcmOutput,
) {
    private val mutableState = MutableStateFlow(SpeechPlaybackState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var generation = 0L
    private var output: SpeechAudioOutput? = null
    private var lease: SpeechAudioLease? = null
    private var playbackActive = false
    // 当前会话快照（聊天页随消息变化上报）：连播取队列、新消息打断都以它为准。
    private var sessionAnswers: List<SpeechQueueEntry> = emptyList()
    private var sessionMessageIds: List<String> = emptyList()
    private var queueBaselineIds: List<String> = emptyList()
    // 2.2.0 长按自动跟播：从当前条往后播，后续新完成的 AI 回复自动续播，
    // 不重读整条会话；再点任意朗读键 stop() 退出跟播。
    private var followMode = false
    private var followKnownAnswerIds: Set<String> = emptySet()

    /**
     * 聊天页上报当前会话：[answers] 为已完成的 AI 回复（不含思考/工具/用户消息），
     * [messageIds] 为全部消息 id 顺序。连播中出现新消息或切换会话时立即打断。
     */
    fun updateSession(answers: List<SpeechQueueEntry>, messageIds: List<String>) {
        sessionAnswers = answers
        sessionMessageIds = messageIds
        if (followMode) {
            val fresh = answers.filter { it.messageId !in followKnownAnswerIds }
            if (fresh.isNotEmpty()) {
                followKnownAnswerIds = followKnownAnswerIds + fresh.map { it.messageId }
                // 正在播时新回复先记账，播完由 play 收尾处续播；空闲直接播。
                if (!mutableState.value.queueActive && job?.isActive != true) {
                    play(fresh, queue = true, null, null)
                }
            }
            // 跟播中允许新的 AI 回复续播，但用户新消息/切换会话仍要立即打断；
            // 判断时把新回复从 id 序列里排除，避免把正常续播当成打断。
            val answerIds = answers.map { it.messageId }.toHashSet()
            val messageIdsForInterrupt = messageIds.filter { it !in answerIds || it in queueBaselineIds }
            if (speechQueueInterrupted(queueBaselineIds, messageIdsForInterrupt)) {
                stop()
            }
            return
        }
        if (mutableState.value.queueActive && speechQueueInterrupted(queueBaselineIds, messageIds)) {
            stop()
        }
    }

    fun speak(messageId: String, text: String, settings: SpeechSettings? = null, credentials: SpeechCredentials? = null) {
        play(listOf(SpeechQueueEntry(messageId, text)), queue = false, settings, credentials)
    }

    /** 长按自动跟播：从 [messageId] 起播后续回复，之后新回复自动续播。 */
    fun speakQueueFrom(
        messageId: String,
        text: String,
        settings: SpeechSettings? = null,
        credentials: SpeechCredentials? = null,
    ) {
        followMode = true
        followKnownAnswerIds = sessionAnswers.map { it.messageId }.toSet()
        play(speechQueueFrom(sessionAnswers, messageId, text), queue = true, settings, credentials)
    }

    fun speakQueue(
        entries: List<SpeechQueueEntry>,
        settings: SpeechSettings? = null,
        credentials: SpeechCredentials? = null,
    ) {
        play(entries.filter { it.text.isNotBlank() }, queue = true, settings, credentials)
    }

    /**
     * 单条与连播共用同一条管线：设置/凭据、音频租约与焦点整队只取一次，
     * 云端整队共用一个 PCM 输出逐条合成播放，系统 TTS 逐条走引擎；逐条推进状态供按键显示。
     * 连播中纯代码/表格/链接的回复清洗后为空则跳过，超长回复分片续播不截断；
     * 单条保持原有报错。合成失败整队停止并报错，不静默跳条。
     */
    private fun play(
        entries: List<SpeechQueueEntry>,
        queue: Boolean,
        settings: SpeechSettings?,
        credentials: SpeechCredentials?,
    ) {
        if (entries.isEmpty()) return
        stopInternal()
        val session = generation
        queueBaselineIds = sessionMessageIds
        fun stateFor(index: Int, loading: Boolean) = SpeechPlaybackState(
            messageId = entries[index].messageId,
            loading = loading,
            queueActive = queue,
            queuePosition = if (queue) index + 1 else 0,
            queueTotal = if (queue) entries.size else 0,
            queueMessageIds = if (queue) entries.map { it.messageId } else emptyList(),
        )
        mutableState.value = stateFor(0, loading = true)
        job = scope.launch(Dispatchers.Main.immediate) {
            try {
                lease = SpeechAudioLease(context, interruptOnScreenOff) { stop() }.also { it.acquire(playback = false) }
                val rawConfig = settings ?: SpeechSettingsRepository.settings()
                val rawSecrets = credentials ?: SpeechSettingsRepository.credentials(context)
                val (config, secrets) = SpeechSettingsRepository.resolveDeepSeekFallback(rawConfig, rawSecrets)
                validateSpeechSettings(config, secrets, synthesis = true)
                // 焦点与播放器等第一条真有可朗读正文时再取，纯代码/表格队列不白抢焦点。
                var player: SpeechAudioOutput? = null
                var playedAny = false
                for ((index, entry) in entries.withIndex()) {
                    if (session != generation) return@launch
                    mutableState.value = stateFor(index, loading = true)
                    // SpeechText 已去掉代码块/表格/链接网址/图片，只留可朗读正文。
                    val readable = withContext(Dispatchers.Default) { SpeechText.readable(entry.text) }
                    if (readable.isBlank()) {
                        if (!queue) {
                            throw SpeechFailure(
                                SpeechErrorCode.NO_SPEECH,
                                AppStrings.get(R.string.voice_i18n_playback_no_readable_text, "这条消息没有可朗读的正文"),
                            )
                        }
                        continue
                    }
                    if (!queue && readable.length > 30_000) {
                        throw SpeechFailure(
                            SpeechErrorCode.CONFIGURATION,
                            AppStrings.get(R.string.voice_i18n_playback_text_too_long, "正文过长，请选择较短的回答朗读"),
                        )
                    }
                    if (!playedAny) {
                        lease?.requestPlaybackFocus { beforePlayback(); playbackActive = true }
                        if (config.tts != TtsProvider.SYSTEM) player = createOutput().also { output = it }
                    }
                    playedAny = true
                    val onFirstAudio = {
                        scope.launch(Dispatchers.Main.immediate) {
                            if (session == generation) mutableState.value = stateFor(index, loading = false)
                        }
                        Unit
                    }
                    // 连播超长回复按 30000 字分片续播；单条不超限，一片即整篇。
                    for (part in SpeechText.chunks(readable, limit = 30_000)) {
                        val activePlayer = player
                        if (activePlayer == null) {
                            // 系统 TTS（2.1.6 eta 移植）：免 Key，引擎直出，不走 PCM 管线。
                            playSystemSpeech(context, config, SpeechText.chunks(part), onFirstAudio)
                        } else {
                            playChunks(config, secrets, SpeechText.chunks(part), activePlayer, onFirstAudio)
                        }
                    }
                }
                if (!playedAny) {
                    throw SpeechFailure(
                        SpeechErrorCode.NO_SPEECH,
                        AppStrings.get(R.string.voice_i18n_playback_no_readable_text, "这条消息没有可朗读的正文"),
                    )
                }
                player?.let { activePlayer ->
                    activePlayer.finish()
                    withTimeout(180_000) { while (!activePlayer.drained()) delay(20) }
                }
                if (session == generation) {
                    stopInternal()
                    // 跟播：播期间新到的回复接着播。
                    if (followMode) {
                        val fresh = sessionAnswers.filter { it.messageId !in followKnownAnswerIds }
                        if (fresh.isNotEmpty()) {
                            followKnownAnswerIds = followKnownAnswerIds + fresh.map { it.messageId }
                            play(fresh, queue = true, settings, credentials)
                        }
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
                if (session == generation) {
                    val failure = error.speechFailure()
                    AndroidAgentLogger.warn("Eta speech playback failed: code=${failure.code} type=${error.javaClass.simpleName}")
                    stop()
                    mutableState.value = SpeechPlaybackState(error = failure.userMessage)
                }
            } finally {
                if (session == generation && job?.isActive != true) stopInternal()
            }
        }
    }

    /**
     * 合成按网络速度下载，播放按实时速度写入音轨，两者经队列解耦。若在合成回调里直接写音轨，
     * 读流会被播放节奏拖住，服务端也会长时间等待客户端读取。
     *
     * 优先把整篇放进一个流式合成会话，音频是一条连续的流，整体只在首尾淡入淡出。
     * 流式会话在出声前失败（例如账号未开通实时模型、自定义地址不支持 WebSocket）时，
     * 回落到逐段请求：最多领先播放 [PREFETCH_CHUNKS] 段，接缝处由 [SpeechSegmentFade] 淡入淡出。
     * 已经出声后再失败则直接报错，不从头重读。
     */
    private suspend fun playChunks(
        config: SpeechSettings,
        secrets: SpeechCredentials,
        chunks: List<String>,
        player: SpeechAudioOutput,
        onFirstAudio: () -> Unit,
    ) = coroutineScope {
        val queue = Channel<SpeechQueueItem>(Channel.UNLIMITED)
        val ahead = Semaphore(PREFETCH_CHUNKS)
        launch {
            try {
                var streamed = false
                val stream = streamSynthesize
                if (stream != null && supportsSpeechSession(config)) {
                    try {
                        ahead.acquire()
                        stream(config, secrets, chunks) { bytes ->
                            streamed = true
                            queue.trySend(SpeechQueueItem.Audio(bytes))
                        }
                        queue.send(SpeechQueueItem.ChunkEnd)
                        streamed = true
                    } catch (error: Exception) {
                        if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
                        val failureCode = error.speechFailure().code
                        if (streamed || failureCode in NON_FALLBACK_STREAM_ERRORS) throw error
                        AndroidAgentLogger.warn("Eta speech stream unavailable, using segments: code=$failureCode")
                        ahead.release()
                    }
                }
                if (!streamed) for (chunk in chunks) {
                    ahead.acquire()
                    synthesize(config, secrets, chunk) { bytes -> queue.trySend(SpeechQueueItem.Audio(bytes)) }
                    queue.send(SpeechQueueItem.ChunkEnd)
                }
                queue.close()
            } catch (error: Throwable) {
                // 合成超时是 CancellationException，子协程以它结束不会取消父作用域，必须经队列交给播放端。
                queue.close(error)
            }
        }
        withContext(Dispatchers.IO) {
            var announced = false
            val fade = SpeechSegmentFade()
            // 音轨写满时 write 会休眠重试；可中断才能让宿主取消立即结束这里，随后关闭音轨。
            suspend fun play(bytes: ByteArray) {
                if (bytes.isNotEmpty()) runInterruptible { player.write(bytes) }
            }
            for (item in queue) when (item) {
                is SpeechQueueItem.Audio -> {
                    if (!announced) { announced = true; onFirstAudio() }
                    play(fade.write(item.bytes))
                }
                SpeechQueueItem.ChunkEnd -> {
                    play(fade.end())
                    ahead.release()
                }
            }
        }
    }

    fun stop() {
        followMode = false
        followKnownAnswerIds = emptySet()
        stopInternal()
    }

    private fun stopInternal() {
        generation++
        queueBaselineIds = emptyList()
        output?.close(); output = null
        job?.cancel(); job = null
        lease?.close(); lease = null
        if (playbackActive) afterPlayback()
        playbackActive = false
        mutableState.value = SpeechPlaybackState()
    }
}

private sealed interface SpeechQueueItem {
    class Audio(val bytes: ByteArray) : SpeechQueueItem
    data object ChunkEnd : SpeechQueueItem
}

private const val PREFETCH_CHUNKS = 2
private val NON_FALLBACK_STREAM_ERRORS = setOf(
    SpeechErrorCode.AUTHENTICATION,
    SpeechErrorCode.CONFIGURATION,
    SpeechErrorCode.CREDENTIALS,
    SpeechErrorCode.RATE_LIMITED,
)

internal interface SpeechAudioOutput : Closeable {
    fun write(bytes: ByteArray)
    fun finish()
    fun drained(): Boolean
}
