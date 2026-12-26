package io.github.mangi.eta.agent.widget

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AppStrings
import org.json.JSONArray
import org.json.JSONObject

/**
 * 执行 `show_widget`：校验参数 → 沙箱预跑 → 把结论写回模型。
 *
 * 通过时界面显示图示；未通过时界面只留一条失败记录，模型拿到带行号的错误后改正重发。
 * 结果不回传代码本身，`message` 面向用户，`next` 面向模型。
 */
internal class InlineWidgetToolExecutor(
    private val verifier: InlineWidgetVerifier,
    private val cancelled: () -> Boolean = { false },
) {
    /** 本轮 show_widget 已尝试次数；失败必须带原因让模型改代码重试，上限内不许放弃绕路。 */
    private var attempts = 0

    fun execute(call: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        attempts++
        val spec = when (val parsed = InlineWidget.parse(call.argumentsJson)) {
            is InlineWidget.Parsed.Invalid -> return invalid(parsed)
            is InlineWidget.Parsed.Valid -> parsed.spec
        }
        if (cancelled()) return unavailable("cancelled")
        var check = runCatching { verifier.verify(spec.code, cancelled) }.getOrElse {
            InlineWidgetCheck(InlineWidgetCheck.Status.UNVERIFIED, detail = "the check could not run")
        }
        // 检查本身没跑完（WebView 冷启动/超时）先内部重试一次，不把设备问题甩给模型。
        if (check.status == InlineWidgetCheck.Status.UNVERIFIED && !cancelled()) {
            check = runCatching { verifier.verify(spec.code, cancelled) }.getOrElse { check }
        }
        if (cancelled()) return unavailable("cancelled")
        return when (check.status) {
            InlineWidgetCheck.Status.FAILED -> failed(check)
            InlineWidgetCheck.Status.PASSED -> shown(check, spec.mediaCount)
            // 静态校验已通过、沙箱 CSP 与请求拦截仍在：检查未完成也显示卡片，
            // 不再因本机检查问题让用户看不到图示、模型绕路写独立 HTML 文件。
            InlineWidgetCheck.Status.UNVERIFIED -> shownUnverified(check, spec.mediaCount)
        }
    }

    private fun retryDirective(): String =
        if (attempts < MAX_WIDGET_ATTEMPTS) {
            "This was attempt $attempts of $MAX_WIDGET_ATTEMPTS. You MUST call show_widget again now " +
                "with complete corrected widget_code. Do NOT write a standalone HTML file, " +
                "do NOT deliver the interaction as a file, and do NOT substitute a text/table-only " +
                "answer for the interactive card the user asked for. If the code was long or complex, " +
                "simplify drastically: one inline SVG or canvas, one or two range sliders, plain JS, " +
                "under 12000 characters, no animation loop unless essential."
        } else {
            "All $MAX_WIDGET_ATTEMPTS attempts failed. Explain briefly in text what could not be shown; " +
                "still do NOT write a standalone HTML file as a substitute."
        }

    private fun shownUnverified(check: InlineWidgetCheck, mediaCount: Int): AgentModelClient.ToolResult {
        val json = JSONObject()
            .put("ok", true)
            .put("code", "WIDGET_SHOWN_UNVERIFIED")
            .put("message", AppStrings.get(R.string.maple_widget_result_shown, "已显示交互图示"))
            .put("checked", false)
            .put("check_skipped", check.detail)
        if (mediaCount > 0) json.put("external_media", JSONObject().put("count", mediaCount).put("checked", false))
        json.put(
            "next",
            "The card was added inline, but the offline runtime check did not complete on this device; " +
                "do not claim the controls were verified. Continue in text referring to its controls. " +
                "Do not retry show_widget, do not repeat the widget code, and do not write a standalone HTML file.",
        )
        return AgentModelClient.ToolResult(json.toString())
    }

    private fun unavailable(detail: String?): AgentModelClient.ToolResult = AgentModelClient.ToolResult(
        JSONObject().put("ok", false).put("code", "WIDGET_UNVERIFIED").put("checked", false)
            .put("message", AppStrings.get(R.string.maple_widget_result_unverified, "本机未完成运行检查，未显示交互图示"))
            .put("check_skipped", detail)
            .put("next", "The widget was not shown because the run was cancelled. Do not write a standalone HTML file as a substitute.")
            .toString(),
    )

    private fun shown(check: InlineWidgetCheck, mediaCount: Int): AgentModelClient.ToolResult {
        val json = JSONObject()
            .put("ok", true)
            .put("code", "WIDGET_SHOWN")
            .put("message", AppStrings.get(R.string.maple_widget_result_shown, "已显示交互图示"))
            .put("checked", true)
        check.heightCssPx?.let { json.put("height_px", it) }
        check.controls?.let { json.put("controls", it) }
        if (mediaCount > 0) json.put("external_media", JSONObject().put("count", mediaCount).put("checked", false))
        if (check.warnings.isNotEmpty()) json.put("warnings", check.warnings.toJson())
        json.put("next", buildString {
            append("The card was added inline. Continue in text, referring to its controls. Do not repeat the widget code or submit another copy.")
            if (mediaCount > 0) append(" Remote media loads only on display. Do not claim it loaded, played or was verified.")
            if (check.warnings.isNotEmpty()) append(" Mention any significant limitation affecting the explanation.")
        })
        return AgentModelClient.ToolResult(json.toString())
    }

    private fun failed(check: InlineWidgetCheck): AgentModelClient.ToolResult {
        val first = check.errors.firstOrNull()?.brief().orEmpty()
        val json = JSONObject()
            .put("ok", false)
            .put("code", "WIDGET_SCRIPT_ERROR")
            .put("message", AppStrings.get(R.string.maple_widget_result_failed, "交互图示运行出错：%1\$s", first))
            .put("errors", check.errors.toJson())
        if (check.warnings.isNotEmpty()) json.put("warnings", check.warnings.toJson())
        json.put(
            "next",
            "The user did not see this widget. Fix every error above (line numbers refer to widget_code). " +
                retryDirective(),
        )
        return AgentModelClient.ToolResult(json.toString())
    }

    private fun invalid(parsed: InlineWidget.Parsed.Invalid): AgentModelClient.ToolResult {
        val message = when (parsed.code) {
            "EXTERNAL_RESOURCE_BLOCKED" -> AppStrings.get(R.string.maple_widget_result_external, "外部资源仅支持公开的 HTTPS 图片和视频直链")
            "WIDGET_TOO_LARGE" -> AppStrings.get(R.string.maple_widget_result_too_large, "交互图示代码超过 %1\$d 字符", InlineWidget.MAX_CODE_CHARS)
            else -> AppStrings.get(R.string.maple_widget_result_invalid, "交互图示参数无效：%1\$s", parsed.message)
        }
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", false)
                .put("code", parsed.code)
                .put("message", message)
                .put("detail", parsed.message)
                .put(
                    "next",
                    "The user did not see this widget. Correct the arguments: title within " +
                        "${InlineWidget.MAX_TITLE_CHARS} chars, widget_code a self-contained HTML fragment " +
                        "within ${InlineWidget.MAX_CODE_CHARS} chars, inline JS/CSS only, no external " +
                        "libraries/links/frames. " + retryDirective(),
                )
                .toString(),
        )
    }

    private fun List<InlineWidgetIssue>.toJson(): JSONArray = JSONArray().also { array -> forEach { array.put(it.toJson()) } }
}

internal const val MAX_WIDGET_ATTEMPTS = 4
