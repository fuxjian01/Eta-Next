package io.github.mangi.eta.ui.components.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast
import androidx.core.content.FileProvider
import com.yunx.app.data.db.AppDatabase
import com.yunx.app.data.db.DownloadTaskEntity
import com.yunx.app.data.download.ChunkDownloader
import com.yunx.app.data.download.DownloadManager
import com.yunx.app.data.network.BaiduApi
import com.yunx.app.data.network.C139Api
import com.yunx.app.data.network.C139DeviceInfo
import com.yunx.app.data.network.GuangYaApi
import com.yunx.app.data.network.HttpClients
import com.yunx.app.data.network.ILanzouApi
import com.yunx.app.data.network.LanzouApi
import com.yunx.app.data.network.Pan115Api
import com.yunx.app.data.network.Pan123Api
import com.yunx.app.data.network.ParsedShare
import com.yunx.app.data.network.QuarkApi
import com.yunx.app.data.network.ShareLinkParser
import com.yunx.app.data.network.UCApi
import com.yunx.app.data.network.XunleiApi
import com.yunx.app.data.prefs.SettingsRepository
import com.yunx.app.data.repository.BaiduAccountRepository
import com.yunx.app.data.repository.BaiduResolveRepository
import com.yunx.app.data.repository.C139AccountRepository
import com.yunx.app.data.repository.C139ResolveRepository
import com.yunx.app.data.repository.GuangYaAccountRepository
import com.yunx.app.data.repository.GuangYaResolveRepository
import com.yunx.app.data.repository.ILanzouAccountRepository
import com.yunx.app.data.repository.ILanzouResolveRepository
import com.yunx.app.data.repository.LanzouAccountRepository
import com.yunx.app.data.repository.LanzouResolveRepository
import com.yunx.app.data.repository.Pan115AccountRepository
import com.yunx.app.data.repository.Pan115ResolveRepository
import com.yunx.app.data.repository.Pan123AccountRepository
import com.yunx.app.data.repository.Pan123ResolveRepository
import com.yunx.app.data.repository.QuarkAccountRepository
import com.yunx.app.data.repository.QuarkResolveRepository
import com.yunx.app.data.repository.UCAccountRepository
import com.yunx.app.data.repository.UCResolveRepository
import com.yunx.app.data.repository.XunleiAccountRepository
import com.yunx.app.data.repository.XunleiResolveRepository
import com.yunx.app.ui.viewmodel.ResolveUiState
import com.yunx.app.ui.viewmodel.ResolveViewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 云析对话直达下载（2.1.8）：对话里发送云析支持的网盘分享链接时，不走模型，
 * 直接复用云析 [ResolveViewModel] 全链路（识别平台→解析列表→全选→取直链→
 * [DownloadManager] 入队下载），进度由余额胶囊的液体填充显示（见
 * BalanceCapsuleOverlay），完成/失败回调对话追加消息。
 *
 * 识别口径保守：[ShareLinkParser] 能解析出分享链接、且去掉链接与分享套话后
 * 剩余文字很少（纯链接/链接+提取码/典型分享文案）才直达；带问题、带长说明的
 * 消息识别不准，按普通消息发给模型。
 */
internal object YunxiChatDownload {

    enum class Phase { Resolving, Downloading, Paused, Completed, Failed }

    data class UiState(
        val phase: Phase,
        val platformName: String,
        val fileName: String = "",
        val fileCount: Int = 0,
        /** 0..1；总大小未知时为 null（胶囊显示不确定液体）。 */
        val fraction: Float? = null,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val speedBps: Long = 0L,
        val remainMs: Long = -1L,
        val error: String? = null,
        val savePaths: List<String> = emptyList(),
    )

    sealed interface Event {
        data class Started(val platformName: String, val fileNames: List<String>) : Event
        data class Completed(val fileNames: List<String>, val savePaths: List<String>) : Event
        data class Failed(val message: String) : Event
        data object Cancelled : Event
    }

    private val _state = MutableStateFlow<UiState?>(null)
    val state: StateFlow<UiState?> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sessionSeq = 0L
    private var trackJob: Job? = null
    private var manager: DownloadManager? = null
    private var taskIds: List<Long> = emptyList()
    private var onEvent: ((Event) -> Unit)? = null

    private val urlRegex = Regex("""https?://[^\s]+""")
    private val shareBoilerplate = listOf(
        "通过网盘分享的文件", "复制这段内容", "打开", "即可", "保存", "查看", "链接",
        "分享", "下载", "文件", "提取码", "访问码", "密码", "网盘", "夸克", "百度",
        "迅雷", "蓝奏", "光鸭", "请", "帮我", "一下", "这个", "帮忙",
        "调用", "连接器", "云析", "我用", "分享了", "点击", "复制", "整段",
        "内容", "即可获取", "获取", "APP", "app", "用", "的", "了", "把",
    )

    /** 保守识别：能解析出云析支持的分享链接且正文基本就是链接本身时返回解析结果。 */
    fun detect(text: String): ParsedShare? {
        // 带提问/求分析的句子是问模型，不是让下载：识别不准按普通消息。
        if (listOf("?", "？", "什么", "怎么", "为什么", "分析", "介绍", "讲讲")
                .any { it in text }
        ) {
            return null
        }
        val parsed = ShareLinkParser.parse(text) ?: return null
        var rest = urlRegex.replace(text, " ")
        // 分享套话里的文件名「…」与口令 /~…~:/ 不是实质提问，剥掉再判。
        rest = Regex("""「[^」]*」""").replace(rest, " ")
        rest = Regex("""/~[^~]*~:/""").replace(rest, " ")
        rest = Regex("""(?:提取码|访问码|密码)[：:]\s*[A-Za-z0-9]{4,8}""").replace(rest, " ")
        for (word in shareBoilerplate) rest = rest.replace(word, " ")
        val meaningful = rest.filter { it.isLetterOrDigit() }
        // 剩余实质文字较多（提问/长说明）视为识别不准，交回普通消息。
        val explicitDownload = "下载" in text || "云析" in text
        return if (meaningful.length <= if (explicitDownload) 24 else 12) parsed else null
    }

    fun start(context: Context, text: String, parsed: ParsedShare, listener: (Event) -> Unit) {
        val appContext = context.applicationContext
        val session = ++sessionSeq
        onEvent = listener
        trackJob?.cancel()
        taskIds = emptyList()
        _state.value = UiState(phase = Phase.Resolving, platformName = parsed.platform.displayName)
        trackJob = scope.launch {
            runCatching { runSession(appContext, session, text, parsed) }
                .onFailure { e ->
                    if (session == sessionSeq) {
                        fail(session, e.message ?: "解析下载失败")
                    }
                }
        }
    }

    private suspend fun runSession(
        context: Context,
        session: Long,
        text: String,
        parsed: ParsedShare,
    ) {
        val downloadManager = obtainManager(context)
        val viewModel = buildResolveViewModel(context, downloadManager)
        val beforeIds = downloadManager.tasks.first().map { it.id }.toSet()
        withContext(Dispatchers.Main) { viewModel.startResolve(text, parsed.pwd) }
        // 等解析结果：Detail=列表就绪，Error=解析失败。
        val detail = waitFor(session, timeoutMs = 90_000) {
            when (val ui = viewModel.uiState) {
                is ResolveUiState.Detail -> ui
                is ResolveUiState.Error -> throw IllegalStateException(ui.message)
                else -> null
            }
        } ?: throw IllegalStateException("解析超时，请稍后再试或到云析里手动解析")
        if (session != sessionSeq) return
        val files = detail.files
        if (files.isEmpty()) throw IllegalStateException("分享里没有可下载的文件")
        withContext(Dispatchers.Main) {
            viewModel.enterMultiSelect(files.first())
            if (files.size > 1) viewModel.toggleSelectAll(files)
            viewModel.batchDownload()
        }
        // 等取链入队结束（isBatchWorking 落下），再认领本轮新建的下载任务。
        waitFor(session, timeoutMs = 180_000) {
            if (!viewModel.isBatchWorking) true else null
        }
        if (session != sessionSeq) return
        val newTasks = downloadManager.tasks.first().filter { it.id !in beforeIds }
        if (newTasks.isEmpty()) {
            throw IllegalStateException(
                viewModel.downloadError?.takeIf { it.isNotBlank() } ?: "获取下载链接失败",
            )
        }
        taskIds = newTasks.map { it.id }
        onEvent?.invoke(
            Event.Started(
                platformName = parsed.platform.displayName,
                fileNames = newTasks.map { it.fileName },
            ),
        )
        trackTasks(context, session, downloadManager, parsed.platform.displayName)
    }

    private suspend fun trackTasks(
        context: Context,
        session: Long,
        downloadManager: DownloadManager,
        platformName: String,
    ) {
        while (session == sessionSeq) {
            val tasks = downloadManager.tasks.first().filter { it.id in taskIds }
            if (tasks.isEmpty()) return
            val stats = downloadManager.stats.value
            val total = tasks.sumOf { it.totalSize.coerceAtLeast(0L) }
            val done = tasks.sumOf { it.downloadedSize.coerceAtLeast(0L) }
            val speed = tasks.sumOf { stats[it.id]?.speed ?: 0L }
            val remain = if (speed > 0 && total > done) {
                (total - done) * 1000L / speed
            } else {
                tasks.mapNotNull { stats[it.id]?.remainMillis?.takeIf { ms -> ms >= 0 } }
                    .maxOrNull() ?: -1L
            }
            val allCompleted = tasks.all { it.status == DownloadTaskEntity.STATUS_COMPLETED }
            val anyFailed = tasks.any { it.status == DownloadTaskEntity.STATUS_FAILED }
            val allTerminal = tasks.all {
                it.status == DownloadTaskEntity.STATUS_COMPLETED ||
                    it.status == DownloadTaskEntity.STATUS_FAILED
            }
            val anyActive = tasks.any {
                it.status == DownloadTaskEntity.STATUS_DOWNLOADING ||
                    it.status == DownloadTaskEntity.STATUS_PENDING
            }
            val phase = when {
                allCompleted -> Phase.Completed
                allTerminal && anyFailed -> Phase.Failed
                !anyActive -> Phase.Paused
                else -> Phase.Downloading
            }
            _state.value = UiState(
                phase = phase,
                platformName = platformName,
                fileName = tasks.firstOrNull()?.fileName.orEmpty(),
                fileCount = tasks.size,
                fraction = when {
                    phase == Phase.Completed -> 1f
                    total > 0 -> (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    else -> null
                },
                downloadedBytes = done,
                totalBytes = total,
                speedBps = speed,
                remainMs = remain,
                error = tasks.firstOrNull {
                    it.status == DownloadTaskEntity.STATUS_FAILED
                }?.errorMsg?.takeIf { it.isNotBlank() },
                savePaths = tasks.map { it.savePath }.filter { it.isNotBlank() },
            )
            when (phase) {
                Phase.Completed -> {
                    vibrate(context)
                    onEvent?.invoke(
                        Event.Completed(
                            fileNames = tasks.map { it.fileName },
                            savePaths = tasks.map { it.savePath }.filter { it.isNotBlank() },
                        ),
                    )
                    // 绿色✓停留 2 秒后恢复余额显示（用户定版）。
                    delay(2_000)
                    if (session == sessionSeq) _state.value = null
                    return
                }
                Phase.Failed -> {
                    val message = _state.value?.error ?: "下载失败"
                    onEvent?.invoke(Event.Failed(message))
                    delay(8_000)
                    if (session == sessionSeq) _state.value = null
                    return
                }
                else -> delay(400)
            }
        }
    }

    private fun fail(session: Long, message: String) {
        val platformName = _state.value?.platformName ?: "网盘"
        _state.value = UiState(
            phase = Phase.Failed,
            platformName = platformName,
            error = message,
        )
        onEvent?.invoke(Event.Failed(message))
        scope.launch {
            delay(8_000)
            if (session == sessionSeq) _state.value = null
        }
    }

    fun pause() {
        val current = _state.value ?: return
        if (current.phase != Phase.Downloading) return
        taskIds.forEach { manager?.pause(it) }
        _state.value = current.copy(phase = Phase.Paused, speedBps = 0L)
    }

    fun resume() {
        val current = _state.value ?: return
        if (current.phase != Phase.Paused) return
        taskIds.forEach { manager?.start(it) }
        _state.value = current.copy(phase = Phase.Downloading)
    }

    fun cancel() {
        sessionSeq++
        trackJob?.cancel()
        taskIds.forEach { manager?.remove(it, deleteLocal = false) }
        taskIds = emptyList()
        _state.value = null
        onEvent?.invoke(Event.Cancelled)
    }

    fun dismiss() {
        if (_state.value?.phase == Phase.Completed || _state.value?.phase == Phase.Failed) {
            sessionSeq++
            _state.value = null
        }
    }

    /** 打开已下载文件（与云析下载页同一口径：content 直开、路径经 FileProvider）。 */
    fun openFile(context: Context, savePath: String) {
        if (savePath.isBlank()) return
        runCatching {
            val uri = if (savePath.startsWith("content://")) {
                Uri.parse(savePath)
            } else {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    File(savePath),
                )
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "打开文件").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }.onFailure {
            Toast.makeText(context, "无法打开该文件", Toast.LENGTH_SHORT).show()
        }
    }

    private fun vibrate(context: Context) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                    ?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private suspend fun <T> waitFor(session: Long, timeoutMs: Long, probe: () -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (session == sessionSeq && System.currentTimeMillis() < deadline) {
            probe()?.let { return it }
            delay(250)
        }
        return null
    }

    /**
     * 与云析 MainScreen 同一套装配（账号仓库/解析仓库/设置提供者逐项对齐），
     * 保证对话直达与云析页面内的登录态、取链方式、下载设置完全一致。
     * DownloadManager 为本入口自有实例，与云析页面实例共用同一任务库。
     */
    @Synchronized
    private fun obtainManager(context: Context): DownloadManager {
        manager?.let { return it }
        val settings = SettingsRepository(context)
        val db = AppDatabase.get(context)
        return DownloadManager(
            context = context,
            dao = db.downloadTaskDao(),
            downloader = ChunkDownloader({ HttpClients.downloadClient() }),
            threadProvider = { platform -> settings.downloadThreadsFor(platform) },
            saveDirProvider = { settings.downloadDirUri },
            concurrencyProvider = { settings.maxConcurrentDownloads },
            speedLimitProvider = { settings.downloadSpeedLimit },
            retryCountProvider = { settings.downloadRetryCount },
            keepWhenLockedProvider = { settings.keepDownloadWhenLocked },
            showSpeedProvider = { settings.notificationShowSpeed },
        ).also { manager = it }
    }

    private fun buildResolveViewModel(
        context: Context,
        downloadManager: DownloadManager,
    ): ResolveViewModel {
        val settings = SettingsRepository(context)
        val db = AppDatabase.get(context)
        val quarkApi = QuarkApi()
        val ucApi = UCApi()
        val xunleiApi = XunleiApi()
        val baiduApi = BaiduApi()
        val c139Api = C139Api(deviceInfoProvider = { C139DeviceInfo.from(context) })
        val pan123Api = Pan123Api()
        val pan115Api = Pan115Api()
        val guangyaApi = GuangYaApi()
        val ilanzouApi = ILanzouApi()
        val lanzouApi = LanzouApi()
        val quarkRepository = QuarkAccountRepository(db.quarkAccountDao(), quarkApi)
        val ucRepository = UCAccountRepository(db.ucAccountDao(), ucApi)
        val xunleiRepository = XunleiAccountRepository(db.xunleiAccountDao(), xunleiApi)
        val baiduRepository = BaiduAccountRepository(db.baiduAccountDao(), baiduApi)
        val c139Repository = C139AccountRepository(db.c139AccountDao())
        val pan123Repository = Pan123AccountRepository(db.pan123AccountDao(), pan123Api)
        val pan115Repository = Pan115AccountRepository(db.pan115AccountDao(), pan115Api)
        val guangyaRepository = GuangYaAccountRepository(db.guangyaAccountDao(), guangyaApi)
        guangyaApi.deviceIdProvider = { guangyaRepository.cachedDeviceId() }
        val ilanzouRepository = ILanzouAccountRepository(db.ilanzouAccountDao(), ilanzouApi)
        val lanzouRepository = LanzouAccountRepository(db.lanzouAccountDao(), lanzouApi)
        xunleiApi.refreshTokenProvider = { deviceId ->
            val acc = xunleiRepository.getAccount()
            if (acc == null || acc.refreshToken.isBlank()) {
                null
            } else {
                xunleiApi.refreshToken(acc.refreshToken, deviceId, acc.authType)?.also { (at, nrt) ->
                    xunleiRepository.updateTokens(at, nrt)
                }
            }
        }
        xunleiApi.webCaptchaRefresher = { deviceId, action ->
            xunleiRepository.refreshWebCaptcha(deviceId, action)
        }
        return ResolveViewModel(
            accountRepository = quarkRepository,
            resolveRepository = QuarkResolveRepository(quarkApi),
            ucAccountRepository = ucRepository,
            ucResolveRepository = UCResolveRepository(ucApi),
            xunleiAccountRepository = xunleiRepository,
            xunleiResolveRepository = XunleiResolveRepository(
                api = xunleiApi,
                accountProvider = { xunleiRepository.getAccount()?.accessToken },
                deviceIdProvider = { xunleiRepository.getAccount()?.deviceId },
                captchaProvider = { xunleiRepository.getAccount()?.captchaToken },
                refreshProvider = {
                    val acc = xunleiRepository.getAccount()
                    if (acc == null || acc.refreshToken.isBlank()) {
                        null
                    } else {
                        xunleiApi.refreshToken(acc.refreshToken, acc.deviceId, acc.authType)
                            ?.also { (at, nrt) -> xunleiRepository.updateTokens(at, nrt) }
                    }
                },
                accountByTokenProvider = { token ->
                    xunleiRepository.getAccounts().firstOrNull { it.accessToken == token }
                },
            ),
            baiduAccountRepository = baiduRepository,
            baiduResolveRepository = BaiduResolveRepository(baiduApi),
            c139AccountRepository = c139Repository,
            c139ResolveRepository = C139ResolveRepository(c139Api),
            pan123AccountRepository = pan123Repository,
            pan123ResolveRepository = Pan123ResolveRepository(
                api = pan123Api,
                tokenProvider = { pan123Repository.getAccount()?.accessToken },
            ),
            pan115AccountRepository = pan115Repository,
            pan115ResolveRepository = Pan115ResolveRepository(pan115Api),
            guangyaAccountRepository = guangyaRepository,
            guangyaResolveRepository = GuangYaResolveRepository(
                api = guangyaApi,
                tokenProvider = { guangyaRepository.ensureAccessToken() },
            ),
            ilanzouAccountRepository = ilanzouRepository,
            ilanzouResolveRepository = ILanzouResolveRepository(ilanzouApi, ilanzouRepository),
            lanzouAccountRepository = lanzouRepository,
            lanzouResolveRepository = LanzouResolveRepository(lanzouApi),
            downloadManager = downloadManager,
            bookmarkDao = db.bookmarkDao(),
            noSaveDownloadProvider = { settings.quarkNoSaveDownload },
            multiAccountDownloadProvider = { settings.multiAccountDownload },
            multiSourceDownloadProvider = { settings.multiSourceActive() },
        )
    }
}
