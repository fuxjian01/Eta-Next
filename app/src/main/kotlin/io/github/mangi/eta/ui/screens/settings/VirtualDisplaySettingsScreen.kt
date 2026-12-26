package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import android.content.Intent
import android.provider.Settings
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.coui.GlassDropdownPreference
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.CouiRowDivider
import io.github.mangi.eta.ui.components.coui.CouiRowValue
import io.github.mangi.eta.ui.components.coui.SmallTitle
import io.github.mangi.eta.ui.components.coui.SwitchPreference

/**
 * 虚拟屏设置独立页（2.0.4）：原展开子项迁入 + 9 项新设置，
 * 全部写入本地 Agent 配置，运行时现读生效，默认值保持既有行为。
 */
@Composable
internal fun VirtualDisplaySettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.initLocal(context); Prefs.localAgentPreferences() }
    var tick by remember { mutableStateOf(0) }
    fun bool(key: String): Boolean { tick; return Prefs.isEnabled(key) }
    fun setBool(key: String, value: Boolean) {
        prefs?.edit()?.putBoolean(key, value)?.apply(); tick++
    }
    var quality by remember { mutableStateOf(prefs?.getString(Prefs.Keys.VD_QUALITY, "clear") ?: "clear") }
    var trashAction by remember { mutableStateOf(Prefs.vdTrashAction()) }
    var idleMinutes by remember { mutableStateOf(Prefs.vdIdleCollapseMinutes()) }
    var isolation by remember { mutableStateOf(prefs?.getString(Prefs.Keys.VD_TASK_ISOLATION, "shared") ?: "shared") }
    var watched by remember { mutableStateOf(Prefs.vdRealtimeWatchedPackage()) }
    var debounceMs by remember { mutableStateOf(Prefs.vdRealtimeDebounceMs().toInt()) }
    var randomDelaySec by remember { mutableStateOf(Prefs.vdRealtimeRandomDelayMaxSec()) }
    val notificationAccess = remember {
        androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
    }

    ScaffoldPage(title = "虚拟屏设置", onBack = onBack) {
        item(key = "vd_general") {
            SmallTitle("虚拟屏")
            Card(Modifier.padding(horizontal = SettingsDimens.PageHorizontal).padding(bottom = 16.dp)) {
                SwitchPreference(
                    title = "虚拟屏执行", summary = "打开其他应用走虚拟屏",
                    startAction = { CouiIconTile(Icons.Rounded.PictureInPictureAlt) },
                    checked = bool(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED),
                    onCheckedChange = { setBool(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED, it) },
                )
                CouiRowDivider()
                SwitchPreference(
                    title = "强制虚拟屏", summary = "打开应用只走虚拟屏，不落主屏",
                    startAction = { CouiIconTile(Icons.Rounded.PictureInPictureAlt) },
                    checked = bool(Prefs.Keys.AGENT_FORCE_VIRTUAL_DISPLAY_LAUNCH),
                    onCheckedChange = { setBool(Prefs.Keys.AGENT_FORCE_VIRTUAL_DISPLAY_LAUNCH, it) },
                )
                CouiRowDivider()
                // 任务完成自动关虚拟屏 = 停留时长（立即/延迟/常驻不关）
                VirtualDisplayKeepMinutesPref(context = context, prefs = prefs)
            }
        }
        item(key = "vd_behavior") {
            SmallTitle("关闭与复用")
            Card(Modifier.padding(horizontal = SettingsDimens.PageHorizontal).padding(bottom = 16.dp)) {
                SwitchPreference(
                    title = "关虚拟屏不关软件后台", summary = "关屏后里面软件后台保留，下次接着用",
                    startAction = { CouiIconTile(Icons.Rounded.Refresh) },
                    checked = bool(Prefs.Keys.VD_KEEP_APP_BACKGROUND_ON_CLOSE),
                    onCheckedChange = { setBool(Prefs.Keys.VD_KEEP_APP_BACKGROUND_ON_CLOSE, it) },
                )
                CouiRowDivider()
                SwitchPreference(
                    title = "关后台不关虚拟屏", summary = "清掉软件后台，虚拟屏保留",
                    startAction = { CouiIconTile(Icons.Rounded.Refresh) },
                    checked = bool(Prefs.Keys.VD_KEEP_DISPLAY_ON_APP_CLEAR),
                    onCheckedChange = { setBool(Prefs.Keys.VD_KEEP_DISPLAY_ON_APP_CLEAR, it) },
                )
                CouiRowDivider()
                SwitchPreference(
                    title = "新任务复用上次虚拟屏", summary = "保留期内的虚拟屏直接接着用",
                    startAction = { CouiIconTile(Icons.Rounded.Refresh) },
                    checked = bool(Prefs.Keys.VD_REUSE_LAST_DISPLAY),
                    onCheckedChange = { setBool(Prefs.Keys.VD_REUSE_LAST_DISPLAY, it) },
                )
                CouiRowDivider()
                GlassDropdownPreference(
                    title = "多任务隔离", summary = "独立时每个任务用自己的虚拟屏",
                    items = listOf("共用", "独立"),
                    selectedIndex = if (isolation == "isolated") 1 else 0,
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { CouiIconTile(Icons.Rounded.Splitscreen) },
                    onSelectedIndexChange = { index ->
                        isolation = if (index == 1) "isolated" else "shared"
                        prefs?.edit()?.putString(Prefs.Keys.VD_TASK_ISOLATION, isolation)?.apply()
                    },
                )
            }
        }
        item(key = "vd_display") {
            SmallTitle("显示与收起")
            Card(Modifier.padding(horizontal = SettingsDimens.PageHorizontal).padding(bottom = 16.dp)) {
                GlassDropdownPreference(
                    title = "虚拟屏画质", summary = "流畅降低分辨率，下次建屏生效",
                    items = listOf("清晰", "流畅"),
                    selectedIndex = if (quality == "smooth") 1 else 0,
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { CouiIconTile(Icons.Rounded.HighQuality) },
                    onSelectedIndexChange = { index ->
                        quality = if (index == 1) "smooth" else "clear"
                        prefs?.edit()?.putString(Prefs.Keys.VD_QUALITY, quality)?.apply()
                    },
                )
                CouiRowDivider()
                SwitchPreference(
                    title = "锁屏继续跑", summary = "不常亮，锁屏后任务继续，做完通知",
                    startAction = { CouiIconTile(Icons.Rounded.Lock) },
                    checked = bool(Prefs.Keys.VD_LOCKSCREEN_CONTINUE),
                    onCheckedChange = { setBool(Prefs.Keys.VD_LOCKSCREEN_CONTINUE, it) },
                )
                CouiRowDivider()
                GlassDropdownPreference(
                    title = "拖入垃圾桶", summary = "松手后虚拟屏怎么处理",
                    items = listOf("关虚拟屏", "收起", "停止任务"),
                    selectedIndex = when (trashAction) {
                        "collapse" -> 1
                        "stop" -> 2
                        else -> 0
                    },
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { CouiIconTile(Icons.Rounded.Delete) },
                    onSelectedIndexChange = { index ->
                        trashAction = listOf("close", "collapse", "stop")[index]
                        prefs?.edit()?.putString(Prefs.Keys.VD_TRASH_ACTION, trashAction)?.apply()
                    },
                )
                CouiRowDivider()
                GlassDropdownPreference(
                    title = "闲置自动收起", summary = "没操作多久后舞台收成小球",
                    items = listOf("不收起", "1 分钟", "3 分钟", "5 分钟", "10 分钟", "30 分钟"),
                    selectedIndex = listOf(0, 1, 3, 5, 10, 30).indexOf(idleMinutes).coerceAtLeast(0),
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { CouiIconTile(Icons.Rounded.Schedule) },
                    onSelectedIndexChange = { index ->
                        idleMinutes = listOf(0, 1, 3, 5, 10, 30)[index]
                        prefs?.edit()?.putInt(Prefs.Keys.VD_IDLE_COLLAPSE_MINUTES, idleMinutes)?.apply()
                    },
                )
            }
        }

        item(key = "vd_realtime") {
            SmallTitle("实时观察")
            Card(Modifier.padding(horizontal = SettingsDimens.PageHorizontal).padding(bottom = 16.dp)) {
                SwitchPreference(
                    title = "实时观察", summary = "有变化立刻读取，不等固定秒数",
                    startAction = { CouiIconTile(Icons.Rounded.Visibility) },
                    checked = bool(Prefs.Keys.VD_REALTIME_OBSERVE),
                    onCheckedChange = { setBool(Prefs.Keys.VD_REALTIME_OBSERVE, it) },
                )
                CouiRowDivider()
                run {
                    val watchedOptions = listOf("", "com.tencent.mm", "com.tencent.mobileqq", "com.ss.android.ugc.aweme")
                    val watchedLabels = listOf("全部", "微信", "QQ", "抖音")
                    val extra = watched.takeIf { it.isNotEmpty() && it !in watchedOptions }
                    GlassDropdownPreference(
                        title = "盯的软件", summary = "只对这个软件的变化立刻读取",
                        items = if (extra == null) watchedLabels else watchedLabels + extra,
                        selectedIndex = if (extra == null) {
                            watchedOptions.indexOf(watched).coerceAtLeast(0)
                        } else {
                            watchedLabels.size
                        },
                        backdrop = currentGlassOverlayBackdrop(),
                        startAction = { CouiIconTile(Icons.Rounded.Visibility) },
                        onSelectedIndexChange = { index ->
                            watched = (watchedOptions + listOfNotNull(extra))[index]
                            prefs?.edit()?.putString(Prefs.Keys.VD_REALTIME_WATCHED_PACKAGE, watched)?.apply()
                        },
                    )
                }
                CouiRowDivider()
                GlassDropdownPreference(
                    title = "防抖合并", summary = "连发消息合并后再读",
                    items = listOf("不合并", "0.5 秒", "0.8 秒", "1.5 秒", "3 秒"),
                    selectedIndex = listOf(0, 500, 800, 1500, 3000).indexOf(debounceMs).coerceAtLeast(0),
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { CouiIconTile(Icons.Rounded.Schedule) },
                    onSelectedIndexChange = { index ->
                        debounceMs = listOf(0, 500, 800, 1500, 3000)[index]
                        prefs?.edit()?.putInt(Prefs.Keys.VD_REALTIME_DEBOUNCE_MS, debounceMs)?.apply()
                    },
                )
                CouiRowDivider()
                SwitchPreference(
                    title = "回复前确认", summary = "发送回复前先让你确认",
                    startAction = { CouiIconTile(Icons.Rounded.Visibility) },
                    checked = bool(Prefs.Keys.VD_REALTIME_CONFIRM_BEFORE_REPLY),
                    onCheckedChange = { setBool(Prefs.Keys.VD_REALTIME_CONFIRM_BEFORE_REPLY, it) },
                )
                CouiRowDivider()
                GlassDropdownPreference(
                    title = "随机延迟", summary = "命中后随机等一会再继续",
                    items = listOf("不延迟", "0–3 秒", "0–5 秒", "0–10 秒", "0–30 秒"),
                    selectedIndex = listOf(0, 3, 5, 10, 30).indexOf(randomDelaySec).coerceAtLeast(0),
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { CouiIconTile(Icons.Rounded.Schedule) },
                    onSelectedIndexChange = { index ->
                        randomDelaySec = listOf(0, 3, 5, 10, 30)[index]
                        prefs?.edit()?.putInt(Prefs.Keys.VD_REALTIME_RANDOM_DELAY_MAX_SEC, randomDelaySec)?.apply()
                    },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "通知监听权限",
                    summary = if (notificationAccess) "已开启，通知到达立刻唤醒" else "未开启，点这里去系统设置开启",
                    startAction = { CouiIconTile(Icons.Rounded.Notifications) },
                    endActions = { CouiRowValue(if (notificationAccess) "已开启" else "去开启") },
                    onClick = {
                        if (!notificationAccess) {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                    },
                )
                CouiRowDivider()
                BasicComponent(
                    title = "风险提示",
                    summary = "微信等自动回复有封号风险，谨慎使用",
                    startAction = { CouiIconTile(Icons.Rounded.Visibility) },
                )
            }
        }
    }
}
