package io.github.mangi.eta.agent.model.provider

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 模块全局 OkHttp 客户端。
 *
 * 模型流与普通 HTTP 请求共享连接池，但独立设置读取等待与重试策略。
 */
internal object AgentHttpClient {

    private const val CONNECT_TIMEOUT_MS = 15_000L
    private const val READ_TIMEOUT_MS = 60_000L
    private const val WRITE_TIMEOUT_MS = 30_000L

    const val MODEL_READ_TIMEOUT_MS = 300_000L

    val modelClient: OkHttpClient by lazy {
        client.newBuilder()
            .readTimeout(MODEL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val compactionClient: OkHttpClient by lazy {
        modelClient.newBuilder()
            .callTimeout(MODEL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    /** 后台回收时主动关空闲连接，避免清理线程在进程被回收期竞态关 socket。 */
    fun evictIdleConnections() {
        runCatching { client.connectionPool.evictAll() }
    }

    fun modelClient(purpose: ProviderRequestPurpose): OkHttpClient =
        if (purpose == ProviderRequestPurpose.COMPACTION) compactionClient else modelClient

    fun vertexClient(client: OkHttpClient): OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .build()

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // 防原生崩溃（1.7.6）：1.7.5 出现 OkHttp ConnectionPool 清理线程
            // SIGSEGV（原生 socket/SSL 关闭竞态，Java 层抓不到）。收紧空闲
            // 连接数与保活时长，减少清理线程批量关连接的竞态面；其余客户端
            // 多为 newBuilder 共享此池。不能保证根除，崩溃仍由系统退出记录留痕。
            .connectionPool(ConnectionPool(5, 60, TimeUnit.SECONDS))
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }
}
