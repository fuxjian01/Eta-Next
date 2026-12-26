package io.github.mangi.eta.agent.subagent

import org.json.JSONObject

/**
* 子代理派发的软件侧硬约束与给主模型的派发指导（单一事实源）。
*
* 职责划分：软件负责并行上限、排队、失败隔离与结果截断等确定性机制；
* 主模型负责判断是否值得拆、怎么拆、以及汇总核对。指导文本与硬上限
* 放在同一处，避免提示词宣称的数字与运行时实际行为漂移。
*
* 上限取值：每个子代理都是一次完整的模型会话（自带系统提示与工具目录），
* 并行数直接放大瞬时 token 速率与服务商限流（429）概率。用户拍板默认
* 3 路并行（无并行数设置项，此常量即单一事实源，信号量/排队判定/提示词/
* 工具目录同源读取）；超出 3 路的同批派发排队等名额并在界面显示排队位，
* 单轮 8 个封顶防止一次派发失控，超额部分明确拒绝并告知可下一轮再派，
* 而不是静默排队烧 token。
*/
internal object SubagentDispatchPolicy {
/** 同时真正执行的子代理上限；超出部分在同批内排队等待名额。 */
const val MAX_PARALLEL = 3

/** 单轮（同一批工具调用）可接受的子代理派发上限；超额拒绝并提示拆到下一轮。 */
const val MAX_PER_BATCH = 8

/** 回传主上下文的单个子代理摘要上限，防止汇总阶段 token 爆炸。 */
const val MAX_SUMMARY_CHARS = 12_000

/** 一批 [batchSize] 个派发中实际执行的个数，其余按超额拒绝。 */
fun acceptedCount(batchSize: Int): Int = batchSize.coerceIn(0, MAX_PER_BATCH)

/** 批内第 [index] 个（0 起）派发在启动时是否需要排队等并行名额。 */
fun isQueued(index: Int): Boolean = index >= MAX_PARALLEL

/** 批内第 [index] 个派发的排队位（1 起）；不排队时为 0。界面据此显示「排队第 N 位」。 */
fun queuePosition(index: Int): Int = if (isQueued(index)) index - MAX_PARALLEL + 1 else 0

/**
* 同一子代理失败后允许的单独重试次数（resume 续跑计入）。
* 超过后结果 retryable=false，协调者应自己接手或如实报告卡点，不再重派。
*/
const val MAX_RETRIES = 1

/** 已失败 [failureCount] 次（含本次）后是否还可单独重试；取消不可重试。 */
fun isRetryable(failureCount: Int, cancelled: Boolean): Boolean =
!cancelled && failureCount in 1..MAX_RETRIES

/**
* 批次结果验收清单：协调者汇总前逐项核对的确定性部分。
*
* 软件只统计成功/失败/超额拒绝/摘要截断并点名失败份（附 retryable），
* 结论冲突的语义判断仍由协调者完成——清单明确要求标注分歧与采信理由，
* 避免失败或截断的部分被含糊合并成「已完成」。单份结果不生成清单。
*/
fun batchAcceptanceNote(results: List<JSONObject>): String? {
if (results.size < 2) return null
val succeeded = results.count { it.optBoolean("ok") }
val rejected = results.filter { it.optString("code") == "SUBAGENT_BATCH_LIMIT" }
val failed = results.filter { !it.optBoolean("ok") && it.optString("code") != "SUBAGENT_BATCH_LIMIT" }
val truncated = results.filter { it.optBoolean("summary_truncated") }
fun label(result: JSONObject): String =
result.optString("description").ifBlank { result.optString("subagent_id") }
.ifBlank { result.optString("code").ifBlank { "子任务" } }
return buildString {
append("本批子代理验收：成功 $succeeded 份、失败 ${failed.size} 份、超额未执行 ${rejected.size} 份。")
if (failed.isNotEmpty()) {
append("失败份：")
append(failed.joinToString("；") { result ->
"${label(result)}（${result.optString("code").ifBlank { "FAILED" }}，" +
if (result.optBoolean("retryable")) "可单独重试这一份）" else "不可再重试，自己接手或报告卡点）"
})
append("。")
}
if (truncated.isNotEmpty()) {
append("摘要被截断份：${truncated.joinToString("；") { label(it) }}，截断部分未验证，需要时 resume 追问细节。")
}
append(
"汇总前逐项验收：核对每份结论的证据、彼此冲突时标注分歧点与采信哪份及理由、" +
"失败/截断/未执行的部分不得说成已完成；只重试失败那一份，不重跑已成功份。",
)
}
}

fun batchLimitMessage(): String =
"单轮最多派发 $MAX_PER_BATCH 个子代理，本次超额未执行；" +
"请先汇总已派发的结果，确有必要时下一轮再派剩余子任务，或由主 Agent 直接完成。"

/** 截断回传摘要并报告是否发生截断，完整输出仍可在子代理详情中查看。 */
fun truncateSummary(content: String): Pair<String, Boolean> =
if (content.length <= MAX_SUMMARY_CHARS) {
content to false
} else {
content.truncateWithEllipsis(MAX_SUMMARY_CHARS) to true
}

/**
* 注入主模型系统提示的派发指导。虚拟屏/GUI 不可派发的说明由调用方
* 按当前开关状态追加，本指导只讲派发决策本身。
*/
fun systemGuidance(): String =
"子代理功能已开启即视为已授权：长任务中你可自主拆分并派发子智能体，" +
"无需用户手动开启分工、也无需逐个征求确认。可调用 subagent 派发子智能体，" +
"既可使用内置预设（explore、researcher、plan、coder、writer、data-analyst、file-organizer、terminal-ops、device-inspector、bug-hunter、code-reviewer、verifier、test-runner、release-verifier、regression-guard）" +
"或用户已保存的预设，也可直接传入任意自定义英文标识作为 subagent_type（并可按需指定 role 与 tools）" +
"当场拉起临时专职 Subagent，无需也不要每次都保存为持久化模板；" +
"只有当用户明确要求‘保存/添加一个以后可复用的自定义 Subagent 模板’时，才调用 subagent_profile(action=\"save\",...)。" +
"何时派：任务可拆成两个及以上互不依赖的方向（多文件/多模块排查、多源取证、多方案比较），" +
"或单方向检索/终端操作耗时且中间原始输出很大、隔离在子上下文能显著节省主上下文时，主动派发，不要自己串行硬扛。" +
"怎么派：同一轮一并发出多个 subagent 调用即自动并行，通常派 2–3 个；" +
"运行时最多 $MAX_PARALLEL 个并行（超出排队）、单轮最多 $MAX_PER_BATCH 个（超额会被拒绝并提示下一轮再派），" +
"不要为了凑并行把任务拆碎。每个子代理只领一个可独立验收的目标，prompt 写清目标、范围与已知路径/线索、约束和期望汇报格式；" +
"子代理没有当前会话上下文，缺失的背景必须写进 prompt。多个子代理写文件时按文件/模块切分，禁止并行改同一文件。" +
"何时不派：简单单步、一两次工具调用就能完成的事直接自己做，不要为显得在分工而派子代理白烧 token；" +
"预计子代理汇报与你自己查到的信息量差不多、或拆分后仍需你逐份复核全部原始输出时也不派；" +
"后一步依赖前一步结果的强顺序任务不要并行派；" +
"需要用户拍板确认的决策不要派给子代理代替用户决定；只需主上下文已有信息就能回答时不要派。" +
"汇总职责：你是协调者，子代理结果只回传给你；汇总前先验收：逐份核对结论是否有证据支撑、" +
"彼此是否冲突（冲突时标注分歧点与采信哪份及理由，不要含糊合并）、失败/被截断（summary_truncated）的部分是否已补齐或如实标注未验证；" +
"批次结果附带的 batch_acceptance 清单列出了成功/失败/超额与截断情况，验收时逐项对照。" +
"验收后再统一向用户作答，不要原样转发子代理汇报，也不要把失败或未验证的部分说成已完成。" +
"失败隔离：单个子代理失败不影响其他子代理与主任务。结果 ok=false 时先看 partial_output 与 resume_hint：" +
"retryable=true 时可用 resume 单独重试这一份（不重跑已成功的其他子代理）、缩小粒度重派，或自己接手完成；" +
"同一子任务最多重试 1 次，retryable=false 或重试仍失败就自己做或如实报告卡点，不要无限重派。"
}
