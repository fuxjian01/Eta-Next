package io.github.mangi.eta.agent.tool

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.accessibility.AccessibilityProtectionClient
import io.github.mangi.eta.agent.appfunctions.AppFunctionNativeBridge
import io.github.mangi.eta.agent.appfunctions.AppFunctionsTool
import io.github.mangi.eta.agent.device.AgentNotificationHistoryService
import io.github.mangi.eta.agent.device.RootAccessState
import io.github.mangi.eta.agent.device.RootAccess
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.tool.device.SystemStateControls
import io.github.mangi.eta.agent.tool.personal.AgentPersonalContextTools

/** 每轮冻结的运行条件；不包含用户开关，也不触发授权请求。 */
internal data class AgentToolCapabilities(
    val rootAvailable: Boolean,
    val rootState: RootAccessState? = null,
    val lsposedAvailable: Boolean = false,
    val accessibilityAvailable: Boolean = true,
    val accessibilityRecoveryAvailable: Boolean = false,
    val notificationsAllowed: Boolean = true,
    val usageAllowed: Boolean = true,
    val locationAllowed: Boolean = true,
    val colorOs: Boolean = true,
    val calendarReadable: Boolean = true,
    val calendarWritable: Boolean = true,
    val flashlightAvailable: Boolean = true,
    val hotspotAvailable: Boolean = true,
    val nfcAvailable: Boolean = true,
    val nightLightAvailable: Boolean = true,
    val appFunctionsSdkSupported: Boolean = true,
    val appFunctionsNativeReady: Boolean = false,
    /** `null` 表示测试/未扫描默认态；空列表表示本机实测无支持 AppFunctions 的应用（模型目录隐藏以保零开销）。 */
    val appFunctionProviders: List<String>? = null,
) {
    val appFunctionsAvailable: Boolean
        get() = appFunctionsSdkSupported && (rootAvailable || appFunctionsNativeReady)

    fun unavailableCode(name: String): String? {
        AgentConsolidatedTools.find(name)?.let { spec ->
            val codes = spec.members.map { unavailableCode(it.legacyName) }
            if (codes.any { it == null }) return null
            return codes.firstOrNull { it in PERMISSION_UNAVAILABLE_CODES }
                ?: codes.firstOrNull { it == "ROOT_REQUIRED" }
                ?: codes.firstOrNull()
        }
        if (name in setOf("get_flashlight", "set_flashlight") && !flashlightAvailable) return "DEVICE_UNSUPPORTED"
        if (name in setOf("get_hotspot", "set_hotspot") && !hotspotAvailable) return "DEVICE_UNSUPPORTED"
        if (name == AppFunctionsTool.TOOL_NAME) {
            if (!appFunctionsSdkSupported) return "DEVICE_UNSUPPORTED"
            if (!rootAvailable && !appFunctionsNativeReady) return "ROOT_REQUIRED"
            if (appFunctionProviders != null && appFunctionProviders.isEmpty()) return "NO_APP_FUNCTION_PROVIDERS"
            return null
        }
        val requirement = AgentToolRequirements.find(name) ?: return "UNKNOWN_TOOL"
        if (requirement.rootRequirement == RootRequirement.REQUIRED && !rootAvailable) return "ROOT_REQUIRED"
        if (requirement.lsposedRequirement == LsposedRequirement.REQUIRED && !lsposedAvailable) return "LSPOSED_REQUIRED"
        if (requirement.colorOs && !colorOs) return "DEVICE_UNSUPPORTED"
        if (requirement.accessibility && !accessibilityAvailable && !accessibilityRecoveryAvailable) {
            return ACCESSIBILITY_UNAVAILABLE
        }
        return when (requirement.systemAccess) {
            ToolSystemAccess.CALENDAR_READ -> if (rootAvailable || calendarReadable) null else "CALENDAR_PERMISSION_REQUIRED"
            ToolSystemAccess.CALENDAR_WRITE -> if (rootAvailable || calendarWritable) null else "CALENDAR_PERMISSION_REQUIRED"
            ToolSystemAccess.NONE -> null
            ToolSystemAccess.NOTIFICATIONS -> if (notificationsAllowed ||
                (rootAvailable && (name == "recent_notifications" ||
                    (name == "search_personal_orders" && colorOs)))
            ) null else "NOTIFICATION_ACCESS_REQUIRED"
            ToolSystemAccess.USAGE -> if (usageAllowed) null else "APP_USAGE_ACCESS_REQUIRED"
            ToolSystemAccess.LOCATION -> if (locationAllowed) null else "LOCATION_PERMISSION_REQUIRED"
        }
    }

    /** 带参数的精确可用性复核：归并工具按具体判别器检查对应子动作，非法判别器留给执行器返回 INVALID_ARGUMENT。 */
    fun unavailableCode(name: String, arguments: JSONObject): String? {
        if (AgentConsolidatedTools.find(name) != null) {
            return when (val resolved = AgentConsolidatedTools.resolve(name, arguments)) {
                is AgentConsolidatedTools.Resolution.Matched -> unavailableCode(resolved.legacyName)
                is AgentConsolidatedTools.Resolution.InvalidSelector -> null
            }
        }
        return unavailableCode(name)
    }

    /**
     * 目录投影：无障碍是瞬时状态（服务被系统杀掉、正在重绑），不是用户开关。
     * 若因它把 observe_screen/手势/输入等 GUI 工具从目录里静默删掉，模型只会看到
     * launch_app 却没有观察与操作工具，进而误判「虚拟屏/GUI 工具未接入」并让用户
     * 手动开启。因此这类工具始终留在目录里：launch_app 本身不依赖无障碍可先启动
     * 应用，观察/手势执行前由 AgentAccessibilityKeeper 尝试恢复，仍不可用时返回
     * 精确的 ACCESSIBILITY_UNAVAILABLE 错误码（执行边界不变，依旧 fail closed）。
     * Root/权限/设备不支持等稳定能力缺失仍按原规则隐藏。
     */
    fun project(tools: JSONArray): JSONArray {
        val rootProjected = AgentToolRequirements.project(tools, rootAvailable)
        return JSONArray().also { visible ->
            for (index in 0 until rootProjected.length()) {
                val tool = rootProjected.getJSONObject(index)
                val name = tool.getJSONObject("function").getString("name")
                val projectedTool = if (AgentConsolidatedTools.find(name) != null) {
                    AgentConsolidatedTools.filterTool(tool) { member ->
                        isCatalogVisible(member.legacyName)
                    } ?: continue
                } else {
                    if (!isCatalogVisible(name)) continue
                    tool
                }
                narrowSwitchTargetsIfNeeded(projectedTool.getJSONObject("function"), name)
                enrichAppFunctionsDescriptionIfNeeded(projectedTool.getJSONObject("function"), name)
                visible.put(projectedTool)
            }
        }
    }

    /** 目录可见性：仅无障碍瞬时不可用不隐藏工具，其余不可用原因照常隐藏。 */
    fun isCatalogVisible(name: String): Boolean =
        unavailableCode(name).let { it == null || it == ACCESSIBILITY_UNAVAILABLE }

    private fun narrowSwitchTargetsIfNeeded(function: JSONObject, name: String) {
        if (nfcAvailable && nightLightAvailable) return
        val propertyKey = when (name) {
            "get_device_state", "set_device_state", "device_control" -> "target"
            "device_info" -> "switch_target"
            else -> return
        }
        val target = function.optJSONObject("parameters")
            ?.optJSONObject("properties")
            ?.optJSONObject(propertyKey)
            ?: return
        target.put(
            "enum",
            JSONArray(
                SystemStateControls.targets.filterNot {
                    it == "nfc" && !nfcAvailable || it == "night_light" && !nightLightAvailable
                },
            ),
        )
    }

    private fun enrichAppFunctionsDescriptionIfNeeded(function: JSONObject, name: String) {
        val providers = appFunctionProviders
        if (name != AppFunctionsTool.TOOL_NAME || providers.isNullOrEmpty()) return
        val preview = buildString {
            providers.take(MAX_DESCRIPTION_APP_FUNCTION_PROVIDERS).forEachIndexed { index, pkg ->
                if (index > 0) append("、")
                append(pkg)
            }
            if (providers.size > MAX_DESCRIPTION_APP_FUNCTION_PROVIDERS) {
                append(" 等 ").append(providers.size).append(" 个应用")
            }
        }
        val base = function.optString("description")
        function.put("description", "$base 已检测应用：$preview。")
    }

    companion object {
        private const val MAX_DESCRIPTION_APP_FUNCTION_PROVIDERS = 8

        /** 无障碍服务瞬时未连接：工具仍进目录，执行时由 keeper 恢复或返回此码。 */
        const val ACCESSIBILITY_UNAVAILABLE = "ACCESSIBILITY_UNAVAILABLE"

        private val PERMISSION_UNAVAILABLE_CODES = setOf(
            "NOTIFICATION_ACCESS_REQUIRED",
            "APP_USAGE_ACCESS_REQUIRED",
            "LOCATION_PERMISSION_REQUIRED",
            "CALENDAR_PERMISSION_REQUIRED",
        )
        fun isColorOsDevice(): Boolean = Build.MANUFACTURER.lowercase(Locale.ROOT) in
            setOf("oppo", "oneplus", "realme")

        fun capture(context: Context): AgentToolCapabilities {
            val root = RootAccess.state.value
            return AgentToolCapabilities(
                rootAvailable = root.isGranted,
                rootState = root,
                lsposedAvailable = EtaApp.serviceInstance != null,
                accessibilityAvailable = AgentAccessibilityService.isAvailable(),
                accessibilityRecoveryAvailable = EtaApp.serviceInstance != null &&
                    AccessibilityProtectionClient.isEnabled(context),
                notificationsAllowed = AgentNotificationHistoryService.isEnabled(context),
                usageAllowed = AgentPersonalContextTools.hasUsageAccess(context),
                locationAllowed = context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED &&
                    (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED),
                colorOs = isColorOsDevice(),
                calendarReadable = io.github.mangi.eta.agent.device.CalendarPermissions.granted(context, false),
                calendarWritable = io.github.mangi.eta.agent.device.CalendarPermissions.granted(context, true),
                flashlightAvailable = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH),
                hotspotAvailable = Build.VERSION.SDK_INT >= 36,
                nfcAvailable = context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC),
                nightLightAvailable = context.resources.getIdentifier("config_nightDisplayAvailable", "bool", "android").let { it != 0 && context.resources.getBoolean(it) },
                appFunctionsSdkSupported = Build.VERSION.SDK_INT >= 36,
                appFunctionsNativeReady = AppFunctionNativeBridge.isNativeReady(context),
                appFunctionProviders = if (Build.VERSION.SDK_INT >= 36) {
                    AppFunctionNativeBridge.listInstalledProviderPackages(context)
                } else {
                    emptyList()
                },
            )
        }
    }
}
