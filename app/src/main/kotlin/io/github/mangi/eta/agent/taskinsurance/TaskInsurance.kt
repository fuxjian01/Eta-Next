package io.github.mangi.eta.agent.taskinsurance

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
* 任务保险检查点模型（纯 JVM，可单测）。
*
* 长任务运行中持续落盘「目标 / 已完成步骤 / 上下文摘要」；崩溃、被杀或用户停止后，
* 检查点仍在，用户说「继续」即可凭此断点续跑，而不是从零重做。
* 只存脱敏后的一行步骤说明，不存工具原始参数、截图与密钥。
*/
@Serializable
internal enum class TaskInsuranceStatus {
/** 正在运行；进程被杀后文件停留在此状态，重启后即视为中断待续。 */
RUNNING,
STOPPED,
FAILED,
}

@Serializable
internal data class TaskInsuranceCheckpoint(
val version: Int = VERSION,
val conversationId: String,
val runId: String,
val goal: String,
val completedSteps: List<String> = emptyList(),
val contextSummary: String = "",
val lastError: String = "",
val status: TaskInsuranceStatus = TaskInsuranceStatus.RUNNING,
val toolCount: Int = 0,
val createdAt: Long,
val updatedAt: Long,
) {
fun encode(): String = codec.encodeToString(this)

fun withCompletedStep(step: String, now: Long): TaskInsuranceCheckpoint {
val cleaned = step.replace(Regex("\\s+"), " ").trim().take(MAX_STEP_CHARS)
val steps = if (cleaned.isEmpty() || completedSteps.lastOrNull() == cleaned) {
completedSteps
} else {
(completedSteps + cleaned).takeLast(MAX_STEPS)
}
return copy(
completedSteps = steps,
toolCount = toolCount + 1,
status = TaskInsuranceStatus.RUNNING,
updatedAt = now,
)
}

fun withFailedStep(error: String, now: Long): TaskInsuranceCheckpoint = copy(
lastError = error.replace(Regex("\\s+"), " ").trim().take(MAX_STEP_CHARS),
toolCount = toolCount + 1,
status = TaskInsuranceStatus.RUNNING,
updatedAt = now,
)

/** 续跑时注入模型的恢复上下文：先核对现状、已完成步骤不重做。 */
fun resumePrompt(): String = buildString {
appendLine("")
appendLine("用户要求继续此前未完成的任务。以下是中断前落盘的检查点，不要从零开始：")
appendLine("任务目标：${goal.take(MAX_GOAL_CHARS)}")
if (completedSteps.isNotEmpty()) {
appendLine("已完成步骤（不要重复执行，除非核对后发现实际未生效）：")
completedSteps.forEachIndexed { index, step -> appendLine("${index + 1}. $step")}
}
if (contextSummary.isNotBlank()) {
appendLine("上下文摘要：${contextSummary.take(MAX_SUMMARY_CHARS)}")
}
if (lastError.isNotBlank()) {
appendLine("中断前最后一次失败：$lastError")
}
append(
"恢复要求：界面与外部状态可能已变化，先重新观察/核对当前状态再继续；" +
"已确认完成的步骤直接跳过，从未完成处接着做；无法确认是否生效的动作先核对，不要盲目重放。",
)
}

companion object {
const val VERSION = 1
const val MAX_STEPS = 40
const val MAX_STEP_CHARS = 160
const val MAX_GOAL_CHARS = 600
const val MAX_SUMMARY_CHARS = 1_200

private val codec = Json {
ignoreUnknownKeys = true
encodeDefaults = true
coerceInputValues = true
}

fun decode(raw: String?): TaskInsuranceCheckpoint? {
val trimmed = raw?.trim()?.takeIf { it.isNotEmpty()}?: return null
return runCatching { codec.decodeFromString<TaskInsuranceCheckpoint>(trimmed)}
.getOrNull()
?.takeIf { it.conversationId.isNotBlank() && it.goal.isNotBlank()}
}
}
}

/** 「停后说继续」意图识别（纯函数）：短句命中才续跑，长新任务不被误劫持。 */
internal object TaskInsuranceContinueIntent {
private val exact = setOf(
"继续", "接着", "继续做", "接着做", "继续任务", "接着任务", "继续刚才的任务",
"继续上次的任务", "往下做", "继续执行", "接着执行",
"continue", "go on", "resume", "keep going", "continue please",
)

fun isContinue(prompt: String): Boolean {
val normalized = prompt.trim()
.trim('。', '！', '!', '？', '?', '，', ',', '、', ' ', '\n')
.lowercase()
if (normalized.isEmpty()) return false
if (normalized in exact) return true
if (normalized.length > 24) return false
return normalized.startsWith("继续") ||
normalized.startsWith("接着") ||
normalized.startsWith("continue") ||
normalized.startsWith("resume")
}
}
