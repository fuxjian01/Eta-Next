package io.github.mangi.eta.agent.patrol

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 工具红字失败台账（主动巡检数据源）：只记工具名/错误码/时间，不记参数与报错原文。
 * 上限 200 条滚动保留；巡检按 24 小时窗口汇总。
 */
internal object ToolFailureLedger {
    private const val PREFS = "tool_failure_ledger"
    private const val KEY = "entries"
    private const val MAX_ENTRIES = 200

    data class Entry(val toolName: String, val code: String, val atMs: Long)

    @Synchronized
    fun record(context: Context, toolName: String, code: String) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val array = JSONArray(prefs.getString(KEY, "[]"))
            array.put(
                JSONObject()
                    .put("tool", toolName.take(64))
                    .put("code", code.take(64))
                    .put("at", System.currentTimeMillis()),
            )
            val trimmed = JSONArray()
            val start = (array.length() - MAX_ENTRIES).coerceAtLeast(0)
            for (i in start until array.length()) trimmed.put(array.get(i))
            prefs.edit().putString(KEY, trimmed.toString()).apply()
        }
    }

    fun recent(context: Context, sinceMs: Long): List<Entry> = runCatching {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val array = JSONArray(prefs.getString(KEY, "[]"))
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val at = item.optLong("at")
                if (at >= sinceMs) {
                    add(Entry(item.optString("tool"), item.optString("code"), at))
                }
            }
        }
    }.getOrDefault(emptyList())
}
