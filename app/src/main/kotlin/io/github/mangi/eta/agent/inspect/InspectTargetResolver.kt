package io.github.mangi.eta.agent.inspect

import android.content.Context
import android.content.pm.PackageManager
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import org.json.JSONObject

/**
 * 透视目标解析（2.0.3 真机 QQ 反馈）：package_name 缺失/传应用名/误传自身时，
 * 自动落到当前虚拟屏前台应用，绝不默认 io.github.mangi.eta 被自拦截后让模型盲重试。
 */
internal object InspectTargetResolver {
    fun rawTarget(args: JSONObject): String =
        listOf("package_name", "pkg", "package", "app_package", "app_name", "app", "name")
            .firstNotNullOfOrNull { args.optString(it).trim().takeIf(String::isNotEmpty) }
            .orEmpty()

    /** 返回可透视的目标包名；解析不到返回空串（调用方给人话下一步）。 */
    fun resolve(context: Context, args: JSONObject): String {
        val raw = rawTarget(args)
        val own = context.packageName
        if (raw.isNotBlank() && !raw.equals(own, ignoreCase = true)) {
            if (raw.contains('.') && raw.all { it.isLetterOrDigit() || it in "._" }) return raw
            labelToPackage(context, raw)?.let { return it }
        }
        // 缺失/应用名对不上/误传自身：取虚拟屏前台（QQ 等目标通常在虚拟屏），
        // 再退主屏非自身前台；都没有返回空，绝不返回自身。
        val service = AgentAccessibilityService.current()
        val displayId = if (args.has("display_id")) args.optInt("display_id") else null
        val candidates = listOfNotNull(
            displayId?.let { service?.currentPackageName(it) },
            service?.virtualForegroundPackageName(),
            service?.mainForegroundPackageName(),
        )
        return candidates.firstOrNull {
            it.isNotBlank() && !it.equals(own, ignoreCase = true) &&
                !it.startsWith("com.android.systemui")
        }.orEmpty()
    }

    private fun labelToPackage(context: Context, label: String): String? = runCatching {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val exact = apps.firstOrNull {
            pm.getApplicationLabel(it).toString().equals(label, ignoreCase = true)
        }
        val fuzzy = exact ?: apps.firstOrNull {
            pm.getApplicationLabel(it).toString().contains(label, ignoreCase = true)
        }
        fuzzy?.packageName?.takeIf { it != context.packageName }
    }.getOrNull()
}
