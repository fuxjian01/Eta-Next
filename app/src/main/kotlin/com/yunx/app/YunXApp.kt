/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.yunx.app

import android.app.Application
import android.content.Context


/** Next 内置云析初始化（原 YunX Application，防篡改/崩溃接管已删）。 */
object YunxInit {


    fun init(app: Application) {
        com.yunx.app.data.network.XunleiDeviceFingerprint.init(app)
        // 123 云盘的设备标识（loginuuid）：账号密码登录与所有业务请求都要带，必须跨启动保持稳定，
        // 否则服务端会把每次启动都当成新设备（登录更容易被要求过验证）
        com.yunx.app.data.network.Pan123DeviceId.install(app)
        // 隐藏 WebView 解析通道：需要跟踪「当前前台 Activity」以便把隐藏 WebView 挂上窗口
        // （不挂窗口的话 requestAnimationFrame / visibilityState 会不对，页面初始化脚本可能卡住）
        com.yunx.app.data.network.video.HeadlessWebView.install(app)
        // 启动时恢复用户配置的 HTTP 代理（任何异常都不得影响应用启动）
        runCatching {
            val prefs = app.getSharedPreferences("yunx_settings", Context.MODE_PRIVATE)
            if (prefs.getBoolean("proxy_enabled", false)) {
                val host = prefs.getString("proxy_host", "")?.takeIf { it.isNotBlank() }
                val port = prefs.getInt("proxy_port", 7890)
                if (host != null && port in 1..65535) {
                    com.yunx.app.data.network.HttpClients.setProxy(host, port)
                }
            }
        }
        purgeDownloadLeftovers(app)
        // 诊断日志：读开关（默认关）并定好落盘目录；开着才起写线程，关着这里几乎零开销
        com.yunx.app.util.DiagnosticLog.install(app)
        // 下载调试：读开关（默认关）。必须在任何下载开始之前装配，否则开关打开后先建的任务收不到事件
        com.yunx.app.data.download.DownloadDebugLog.install(app)
        // 选了 Gopeed 引擎且已导入内核：启动就把它加载起来（失败只记日志，绝不影响应用启动）
        autoStartGopeedIfSelected(app)
    }

}

/** 清理历史版本保存失败遗留的不可见下载半成品（详见 DownloadSaver.purgeOwnPendingFiles）。
 *  必须早于任何下载启动，故放在 Application.onCreate 的后台线程里做一次。 */
private fun purgeDownloadLeftovers(ctx: Context) {
    Thread {
        runCatching { com.yunx.app.data.download.DownloadSaver.purgeOwnPendingFiles(ctx) }
    }.start()
}

/**
 * 选了 Gopeed 引擎时，应用启动就把引擎加载起来（只有导入过内核才做，见 Agent.md §3.32）。
 *
 * 引擎是进程内单例，首次加载要 System.load 56 MB 的 .so 并初始化 Go runtime，提前加载能让第一个
 * 下载任务不必等它；**任何失败都只记日志** —— 引擎起不来不能影响应用启动，下载侧会按失败任务处理。
 *
 * 另外无论选的是哪个下载器，都在这里把引擎的内存状态与真实文件对齐一次（`syncInstalledState`）：
 * 选内置下载器时下面会直接 return、整条启动流程都不会碰引擎，不对齐的话引擎页会以为「未导入内核」。
 */
private fun autoStartGopeedIfSelected(ctx: Context) {
    val engine = com.yunx.app.data.gopeed.GopeedEngine
    val settingsRepo = com.yunx.app.data.prefs.SettingsRepository(ctx)
    engine.syncInstalledState(ctx)
    if (settingsRepo.downloadEngine != com.yunx.app.data.prefs.SettingsRepository.ENGINE_GOPEED) return
    if (!engine.isInstalled(ctx)) {
        // 内核被删了（或从没导入过）但设置还停在 Gopeed：自愈回内置下载器，避免"设置说在用引擎、
        // 实际跑的是内置下载器"的错位（与下载引擎页删内核时的处理一致）。
        settingsRepo.downloadEngine = com.yunx.app.data.prefs.SettingsRepository.ENGINE_BUILTIN
        return
    }
    Thread {
        runCatching {
            engine.start(ctx, engine.resolveDownloadDir(ctx))
        }.onFailure {
            android.util.Log.e("YunX", "启动时自动加载 Gopeed 引擎失败：${it.message}", it)
        }
    }.start()
}

