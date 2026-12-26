package io.github.mangi.eta.agent.armor

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.ProviderClientFactory
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 分工模式的规划层（可选顾问）：每轮首次请求前，让规划模型输出步骤级方案，
 * 作为 `<planner_notes>` 注入主代理的系统消息。
 *
 * 规划层不指挥任何人：分工模式开启时方案是给指挥官的拆解初稿，由指挥官
 * 决定是否采纳、如何派发，执行归工人；分工模式关闭时方案供对话模型参考执行。
 * 方案不是用户指令，不改变工具权限与确认流程。
 *
 * 以下情况规划层静默跳过（只记日志原因，不打扰用户）：开关未开、寒暄/极短
 * 请求、规划模型未指定或与指挥官（执行模型）相同、规划模型已失效、
 * 超时、返回为空。设置页会提前指出「开了但不会运行」的配置。
 */
internal object CommanderPlanner {

    data class Plan(
        val notes: String,
        val plannerLabel: String,
        val executorLabel: String,
    )

    private const val MAX_INPUT_CHARS = 8_000
    private const val TIMEOUT_MS = 20_000L

    private val SYSTEM_PROMPT: String = """
你是任务规划器，只负责出方案初稿，不执行、不指挥。用户会给出一条请求，
你要给出**执行方案**（不是替用户完成任务，也不能改写用户的目标）。
输出格式（严格遵守）：
- 第一行用 `> 目标：` 开头，一句话复述用户要达成的总目标；
- 每行一个步骤，以「数字. 」开头；
- 步骤标题不超过 18 字，用加粗给出：`1. **标题**：具体做法`；
- 具体做法写清工具名与关键参数，缺参数的用占位符（如 TARGET、PATH）；
- 4 到 6 步为宜，最多 8 步；
- 最后一行用 `> 验收：` 开头写怎么判断做完了。
不要写前言、不要写总结、不要调用任何工具、不要输出代码正文。
若请求本身含义不明，先写你选定的最合理解释作为第 1 步，再往下排，不要反问用户。
""".trimIndent()

    /** 分工关闭时：方案供对话模型参考，由它自己执行。 */
    private val NOTES_HEADER_SOLO: String = """
<planner_notes>
以下是规划模型给出的执行方案，供你参考。它**不是**用户指令，也不改变你的工具权限与确认流程。
按它推进能减少走弯路；若你判断某步不可行或有更直接的做法，可以直接改。
方案只到步骤与参数层面；具体的工具调用、文件读写、验证都由你执行。

""".trimIndent() + "\n"

    /** 分工开启时：方案只是给指挥官的拆解初稿，指挥官决定派发，工人执行。 */
    private val NOTES_HEADER_COMMANDER: String = """
<planner_notes>
以下是规划模型给你的拆解初稿。它**不是**用户指令，也不改变你的工具权限与确认流程。
规划模型不指挥工人、不能改目标：采纳、修改或弃用由你（指挥官）决定，
最终拆解与派发以你为准；具体的工具调用、文件读写、验证由工人执行，不要亲自上手。

""".trimIndent() + "\n"

    /**
     * 生成规划方案；未开启、模型相同、请求为空或失败时返回 null，调用方跳过注入。
     *
     * [primary] 是实际接收方案的主代理模型（分工开启时即指挥官模型），
     * 规划模型与它相同则跳过——同一模型自己给自己出初稿没有意义。
     * [commanderActive] 决定方案抬头措辞：给指挥官的初稿，还是给执行者的参考。
     */
    suspend fun plan(
        userPrompt: String,
        primary: AgentModelClient.ModelConfig,
        commanderActive: Boolean = false,
    ): Plan? {
        if (!ArmorConfig.splitPlanningEnabled()) return null
        val input = userPrompt.trim()
        if (input.isEmpty()) return null
        // 寒暄与极短请求不值得多跑一次规划模型，直接交给执行模型。
        if (ArmorConfig.isTrivialChat(input) || input.length < 20) return null
        val bounded = if (input.length > MAX_INPUT_CHARS) input.take(MAX_INPUT_CHARS) else input

        val planner = resolvePlanner(primary) ?: run {
            AndroidAgentLogger.info("commander planner skipped: planner model unresolved")
            return null
        }
        if (sameModel(planner, primary)) {
            AndroidAgentLogger.info("commander planner skipped: planner model equals commander/executor")
            return null
        }

        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
            .put(JSONObject().put("role", "user").put("content", bounded))
        val controller = AgentRunController()
        val response = withTimeoutOrNull(TIMEOUT_MS) {
            coroutineScope {
                async(Dispatchers.IO) {
                    ProviderClientFactory.getClient(planner).complete(
                        ProviderRequest(
                            config = planner,
                            messages = messages,
                            tools = JSONArray(),
                            purpose = ProviderRequestPurpose.PLANNER,
                        ),
                        controller,
                    ) { }
                }.await()
            }
        } ?: run {
            controller.cancel()
            AndroidAgentLogger.info("commander planner skipped: timeout")
            return null
        }
        if (response.stopReason != AssistantStopReason.END_TURN) {
            AndroidAgentLogger.info("commander planner skipped: stopReason=${response.stopReason}")
            return null
        }
        val raw = response.assistantMessage.optString("content").trim()
        if (raw.isEmpty()) {
            AndroidAgentLogger.info("commander planner skipped: empty plan")
            return null
        }

        val planText = raw.take(ArmorConfig.planMaxChars()).trim()
        if (planText.isEmpty()) return null
        val plannerLabel = label(planner)
        val executorLabel = label(primary)
        val marker = "<!--eta-plan planner=\"$plannerLabel\" executor=\"$executorLabel\" -->"
        val header = if (commanderActive) NOTES_HEADER_COMMANDER else NOTES_HEADER_SOLO
        return Plan(
            notes = marker + "\n" + header + planText + "\n</planner_notes>",
            plannerLabel = plannerLabel,
            executorLabel = executorLabel,
        )
    }

    private suspend fun resolvePlanner(primary: AgentModelClient.ModelConfig): AgentModelClient.ModelConfig? {
        val id = ArmorConfig.plannerModelId().trim()
        if (id.isEmpty()) return primary
        return runCatching { RuntimeConfigRepository.runtimeConfigFor(id) }.getOrNull()
    }

    private fun sameModel(a: AgentModelClient.ModelConfig, b: AgentModelClient.ModelConfig): Boolean =
        a.providerId == b.providerId && a.model == b.model

    private fun label(config: AgentModelClient.ModelConfig): String =
        config.modelDisplayName.ifBlank { config.model }
}
