// 移植自 eta-flat v4.7.0（GPL-3.0），保留原版权与许可声明；Next 同为 GPL-3.0。
package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.question.UserQuestionItem
import io.github.mangi.eta.agent.question.UserQuestionOption
import io.github.mangi.eta.agent.question.UserQuestionPromptSpec
import java.util.UUID
import org.json.JSONObject

/**
 * 单次 Agent run 的循环守卫。
 *
 * - 软提醒：仅在近端 tool_result 尾部追加极短提示，避免修改系统前缀击穿 KV Cache；
 * - 硬熔断：连续失败、连续超时、重复相同失败调用或超过轮次上限时优雅暂停，
 *   构造标准 [UserQuestionPromptSpec] 供用户单手拍板下一步。
 *
 * 2.1.8 放宽（实测 13 轮自检中 type_text 重复失败 2 次就被暂停、任务跑不完）：
 * 阈值整体上调；重复判定收紧为「同工具+同参数+同错误」且任一工具成功推进即清零
 * 硬计数（观察成功后重试同失败不再累计）；观察类工具（observe/screenshot/透视等）
 * 失败不计重复与连续失败；轮次上限到达时若近期有非观察类成功推进则延长而非暂停。
 * 硬熔断保留：无推进地连败/连超时/原样重复到新阈值、或轮次耗尽且无推进，仍暂停。
 */
internal class AgentLoopGuard(
    val config: Config = Config(),
    private val promptIdFactory: () -> String = { "guard-${UUID.randomUUID()}" },
) {
    data class Config(
        val softReminderRound: Int = 16,
        val hardStopRound: Int = 40,
        val softConsecutiveFailures: Int = 3,
        val hardConsecutiveFailures: Int = 6,
        val hardConsecutiveTimeouts: Int = 4,
        val hardRepeatedFailureSignature: Int = 4,
        /** 同一失败累计（跨成功不清零）达此次数先软提醒换方法，不暂停。 */
        val softRepeatedFailureSignature: Int = 3,
        /** 到达轮次上限但近期有推进时，每次延长的轮数与最多延长次数。 */
        val hardStopRoundExtension: Int = 20,
        val maxRoundExtensions: Int = 2,
    )

    data class ToolObservation(
        val toolName: String,
        val argsSignature: String,
        val ok: Boolean,
        val timedOut: Boolean,
        val errorCode: String? = null,
        val errorSummary: String? = null,
    )

    sealed interface GuardDecision {
        data object Continue : GuardDecision

        data class SoftRemind(
            val reasonCode: String,
            val reminderText: String,
        ) : GuardDecision

        data class HardStop(
            val reasonCode: String,
            val userSummary: String,
            val questionSpec: UserQuestionPromptSpec,
        ) : GuardDecision
    }

    private var consecutiveFailedRounds = 0
    private var consecutiveTimeoutRounds = 0
    private var softRoundReminded = false
    private var softFailureRemindedForStreak = false
    /** 硬重复计数：同工具+同参数+同错误，且中间无任何成功推进才累计。 */
    private val repeatedFailureCounts = mutableMapOf<String, Int>()
    /** 累计重复计数：只用于软提醒换方法，跨观察成功不清零、同工具成功才清。 */
    private val cumulativeFailureCounts = mutableMapOf<String, Int>()
    private val cumulativeRemindedAt = mutableMapOf<String, Int>()
    private var lastProgressRound = 0
    private var effectiveHardStopRound = config.hardStopRound
    private var roundExtensionsUsed = 0

    fun onToolBatchCompleted(
        round: Int,
        observations: List<ToolObservation>,
    ): GuardDecision {
        if (observations.isEmpty()) return GuardDecision.Continue

        val anySucceeded = observations.any { it.ok }
        // 推进 = 非观察类工具成功；纯观察成功只算拿到信息，不算任务往前走了一步。
        val anyProgress = observations.any { it.ok && !isObservationTool(it.toolName) }
        if (anyProgress) lastProgressRound = round
        val nonObservationFailures = observations.filter { !it.ok && !isObservationTool(it.toolName) }

        if (anySucceeded) {
            // 成功推进清零：连败/连超时/硬重复全部重新计数，自检类
            // 「失败→观察→重试」不再被旧失败拖到暂停。
            consecutiveFailedRounds = 0
            consecutiveTimeoutRounds = 0
            softFailureRemindedForStreak = false
            repeatedFailureCounts.clear()
            val succeededNames = observations.filter { it.ok }.map { it.toolName }.toSet()
            cumulativeFailureCounts.keys.removeAll { key ->
                succeededNames.any { key.startsWith("$it|") }
            }
            cumulativeRemindedAt.keys.removeAll { key ->
                succeededNames.any { key.startsWith("$it|") }
            }
        } else {
            // 只有观察类失败的轮次不计连败/连超时（观察重试是正常自检动作）。
            if (nonObservationFailures.isNotEmpty()) consecutiveFailedRounds += 1
            if (nonObservationFailures.any { it.timedOut }) consecutiveTimeoutRounds += 1
        }

        var triggeredRepeatObs: ToolObservation? = null
        var triggeredRepeatCount = 0
        var softRepeatObs: ToolObservation? = null
        var softRepeatCount = 0
        // 同一轮内多个重复调用只计 1 次，避免单次瞬态抖动误判为跨轮死循环；
        // 观察类失败不计重复；错误不同（同工具同参不同错）分开计数。
        val failedKeysThisRound = linkedSetOf<String>()
        nonObservationFailures.forEach { obs ->
            val signatureKey = failureSignatureKey(obs)
            if (!failedKeysThisRound.add(signatureKey)) return@forEach
            val hardCount = (repeatedFailureCounts[signatureKey] ?: 0) + 1
            repeatedFailureCounts[signatureKey] = hardCount
            if (hardCount >= config.hardRepeatedFailureSignature && triggeredRepeatObs == null) {
                triggeredRepeatObs = obs
                triggeredRepeatCount = hardCount
            }
            val cumulativeCount = (cumulativeFailureCounts[signatureKey] ?: 0) + 1
            cumulativeFailureCounts[signatureKey] = cumulativeCount
            val remindedAt = cumulativeRemindedAt[signatureKey] ?: 0
            if (cumulativeCount >= config.softRepeatedFailureSignature &&
                cumulativeCount - remindedAt >= config.softRepeatedFailureSignature &&
                softRepeatObs == null
            ) {
                softRepeatObs = obs
                softRepeatCount = cumulativeCount
                cumulativeRemindedAt[signatureKey] = cumulativeCount
            }
        }

        val lastFailure = nonObservationFailures.lastOrNull()
            ?: observations.lastOrNull { !it.ok }

        // 硬熔断优先级高于软提醒。
        if (consecutiveTimeoutRounds >= config.hardConsecutiveTimeouts) {
            return hardStop(
                reasonCode = REASON_CONSECUTIVE_TIMEOUTS,
                round = round,
                headline = "工具已连续 $consecutiveTimeoutRounds 轮超时",
                lastFailure = lastFailure,
            )
        }
        if (consecutiveFailedRounds >= config.hardConsecutiveFailures) {
            return hardStop(
                reasonCode = REASON_CONSECUTIVE_FAILURES,
                round = round,
                headline = "工具已连续失败 $consecutiveFailedRounds 轮",
                lastFailure = lastFailure,
            )
        }
        triggeredRepeatObs?.let { repeated ->
            return hardStop(
                reasonCode = REASON_REPEATED_FAILURE,
                round = round,
                headline = "同一失败调用已无推进地重复 $triggeredRepeatCount 次（${repeated.toolName}）",
                lastFailure = repeated,
            )
        }
        if (round >= effectiveHardStopRound) {
            // 长任务只要近期有非观察类成功推进就延长，不因轮数本身打断；
            // 无推进（纯观察打转/连败）或延长次数耗尽才硬熔断。
            val recentlyProgressed = lastProgressRound > 0 &&
                round - lastProgressRound <= PROGRESS_WINDOW_ROUNDS &&
                consecutiveFailedRounds == 0
            if (recentlyProgressed && roundExtensionsUsed < config.maxRoundExtensions) {
                roundExtensionsUsed += 1
                effectiveHardStopRound = round + config.hardStopRoundExtension
                return GuardDecision.SoftRemind(
                    reasonCode = REASON_SOFT_MAX_ROUNDS,
                    reminderText = "\n\n[Runtime 提醒] 本次任务已执行 $round 轮且仍在推进，已自动延长 ${config.hardStopRoundExtension} 轮。请评估剩余步骤，能收敛就收敛作答，避免无必要地继续调用工具。",
                )
            }
            return hardStop(
                reasonCode = REASON_MAX_ROUNDS,
                round = round,
                headline = "已连续执行 $round 轮工具调用且近期无有效推进，达到单轮安全上限",
                lastFailure = lastFailure,
            )
        }

        // 软刹车：同一失败累计多次（中间夹观察成功也不清零）先提醒换方法，不暂停。
        softRepeatObs?.let { repeated ->
            return GuardDecision.SoftRemind(
                reasonCode = REASON_SOFT_REPEATED_FAILURE,
                reminderText = "\n\n[Runtime 提醒] ${repeated.toolName} 以相同参数、相同错误已累计失败 $softRepeatCount 次。不要再原样重试：先观察现状、换参数或换方法（如先 tap 获得焦点再 type_text），仍无把握就调用 ask_user_question 向用户确认。",
            )
        }
        // 同一连续失败阶段或指定轮次仅提醒一次。
        if (consecutiveFailedRounds == config.softConsecutiveFailures && !softFailureRemindedForStreak) {
            softFailureRemindedForStreak = true
            return GuardDecision.SoftRemind(
                reasonCode = REASON_SOFT_CONSECUTIVE_FAILURES,
                reminderText = "\n\n[Runtime 提醒] 工具已连续失败 $consecutiveFailedRounds 轮。请先停下来反思根因，换用不同方法或调用 ask_user_question 向用户确认路径/前提，不要重复失败操作。",
            )
        }
        if (round == config.softReminderRound && !softRoundReminded) {
            softRoundReminded = true
            return GuardDecision.SoftRemind(
                reasonCode = REASON_SOFT_MAX_ROUNDS,
                reminderText = "\n\n[Runtime 提醒] 本次任务已连续执行 $round 轮工具调用。请评估是否已有足够信息可以收敛作答，或先用 1 句人话同步进展。",
            )
        }

        return GuardDecision.Continue
    }

    private fun hardStop(
        reasonCode: String,
        round: Int,
        headline: String,
        lastFailure: ToolObservation?,
    ): GuardDecision {
        val detail = lastFailure?.let { obs ->
            val parts = buildList {
                add("最近失败工具：` ${obs.toolName} `".replace("` ", "`").replace(" `", "`"))
                obs.errorCode?.takeIf { it.isNotBlank() }?.let { add("错误码 `$it`") }
                obs.errorSummary?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            "\n- " + parts.joinToString(" · ")
        }.orEmpty()
        val summary = "已自动暂停（第 $round 轮）：$headline。$detail\n\n请在下方选择下一步，或在「其他」中直接补充准确路径或纠偏说明。"
        val spec = UserQuestionPromptSpec(
            promptId = promptIdFactory(),
            title = "执行已暂停，请确认下一步",
            questions = listOf(
                UserQuestionItem(
                    id = "loop_guard_next_step",
                    question = "$headline，希望我怎么处理？",
                    multiSelect = false,
                    options = listOf(
                        UserQuestionOption(
                            label = "继续执行",
                            description = "沿用当前进度与上下文继续排查处理（守卫计数清零）",
                            recommended = true,
                        ),
                        UserQuestionOption(
                            label = "仅汇总目前已发现的信息",
                            description = "不再调用工具，直接整理现有结论",
                        ),
                        UserQuestionOption(
                            label = "停止当前任务",
                            description = "结束本次操作，保留当前现场",
                        ),
                    ),
                ),
            ),
        )
        return GuardDecision.HardStop(
            reasonCode = reasonCode,
            userSummary = summary,
            questionSpec = spec,
        )
    }

    companion object {
        const val REASON_CONSECUTIVE_TIMEOUTS = "CONSECUTIVE_TIMEOUTS"
        const val REASON_CONSECUTIVE_FAILURES = "CONSECUTIVE_FAILURES"
        const val REASON_REPEATED_FAILURE = "REPEATED_FAILURE"
        const val REASON_MAX_ROUNDS = "MAX_ROUNDS"
        const val REASON_SOFT_CONSECUTIVE_FAILURES = "SOFT_CONSECUTIVE_FAILURES"
        const val REASON_SOFT_MAX_ROUNDS = "SOFT_MAX_ROUNDS"
        const val REASON_SOFT_REPEATED_FAILURE = "SOFT_REPEATED_FAILURE"

        /** 到达轮次上限时，多少轮内有非观察类成功算「仍在推进」。 */
        private const val PROGRESS_WINDOW_ROUNDS = 10

        /**
         * 观察类工具：失败只说明没看清、重试是正常自检动作，
         * 不计失败重复与连续失败；成功也不算任务推进（防纯观察打转绕过轮次上限）。
         */
        private val OBSERVATION_TOOLS = setOf(
            "observe_screen", "screenshot", "take_screenshot",
            "app_inspect", "runtime_inspect", "extract_list",
            "wait", "wait_for_text", "wait_for_package",
            "get_current_context", "get_display_state", "get_device_state",
            "device_info", "search_apps",
        )

        internal fun isObservationTool(toolName: String): Boolean {
            val name = toolName.lowercase()
            return name in OBSERVATION_TOOLS ||
                name.contains("observe") ||
                name.contains("screenshot") ||
                name.contains("inspect")
        }

        /**
         * 重复失败签名：同工具 + 同参数 + 同错误才算同一次失败的重复。
         * 有错误码以错误码为准；无码时用归一化摘要（数字折叠，避免坐标/计数抖动拆散计数）。
         */
        internal fun failureSignatureKey(obs: ToolObservation): String {
            val errorPart = obs.errorCode?.trim()?.takeIf { it.isNotEmpty() }
                ?: obs.errorSummary?.trim()?.takeIf { it.isNotEmpty() }
                    ?.replace(DIGITS_REGEX, "#")
                ?: "no_error_code"
            return "${obs.toolName}|${obs.argsSignature}|$errorPart"
        }

        private val DIGITS_REGEX = Regex("""\d+""")

        private val WHITESPACE_REGEX = Regex("\\s+")
        private const val MAX_SIGNATURE_CHARS = 256
        private const val MAX_ERROR_SUMMARY_CHARS = 120

        fun observeToolOutcome(
            call: AgentModelClient.ToolCall,
            result: AgentModelClient.ToolResult,
        ): ToolObservation {
            val json = runCatching { JSONObject(result.content) }.getOrNull()
            val ok = json?.optBoolean("ok", true) ?: true
            val code = json?.optString("code")?.trim()?.takeIf { it.isNotEmpty() }
            val exitCode = if (json != null && json.has("exit_code") && !json.isNull("exit_code")) {
                json.optInt("exit_code", 0)
            } else {
                null
            }
            val timedOut = json?.optBoolean("timed_out", false) == true ||
                code == "FILE_TIMEOUT" ||
                exitCode == -2
            val rawMessage = json?.optString("message")?.trim().orEmpty()
                .ifBlank { json?.optString("stderr")?.trim().orEmpty() }
                .ifBlank { if (exitCode != null && exitCode != 0) "exit_code=$exitCode" else "" }
            val summary = rawMessage
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .take(MAX_ERROR_SUMMARY_CHARS)
                .takeIf { it.isNotEmpty() }
            return ToolObservation(
                toolName = call.name,
                argsSignature = normalizeArgsSignature(call.argumentsJson),
                ok = ok,
                timedOut = timedOut,
                errorCode = code,
                errorSummary = summary,
            )
        }

        internal fun normalizeArgsSignature(argumentsJson: String): String {
            val trimmed = argumentsJson.trim()
            if (trimmed.isEmpty()) return "{}"
            val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            val canonical = if (parsed != null) {
                parsed.remove("description")
                val keys = parsed.keys().asSequence().toList().sorted()
                buildString {
                    append('{')
                    keys.forEachIndexed { index, key ->
                        if (index > 0) append(',')
                        append(JSONObject.quote(key)).append(':').append(parsed.opt(key)?.toString().orEmpty())
                    }
                    append('}')
                }
            } else {
                trimmed
            }
            return canonical.replace(WHITESPACE_REGEX, " ").take(MAX_SIGNATURE_CHARS)
        }
    }
}
