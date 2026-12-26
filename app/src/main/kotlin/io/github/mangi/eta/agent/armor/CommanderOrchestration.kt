package io.github.mangi.eta.agent.armor

/**
 * 分工模式的指挥链状态判定（纯逻辑，供设置页提示与单测共用）。
 *
 * 指挥链只有一条：用户给目标 → 指挥官拆解派发 → 工人（子代理）执行 →
 * 指挥官验收汇总 → 回用户。规划层是可选顾问，只给指挥官一份拆解初稿，
 * 不指挥工人、不能改目标。
 *
 * 三个模型槽位互相独立，未指定或已失效时各自回退对话模型：
 * - 指挥官模型：负责拆解、派发、验收、汇总（未指定 = 对话模型当指挥官）；
 * - 工人模型：子代理实际执行所用，与「子代理设置」共用同一配置
 *   （未指定 = 对话模型干活）；
 * - 规划模型：仅规划层开启且与指挥官不同才运行（未指定 = 不运行，
 *   因为规划模型等于执行模型时规划层会被跳过）。
 */
internal object CommanderOrchestration {

    /** 当前配置的问题；设置页逐条指出，用户不用猜为什么没生效。 */
    enum class Issue {
        /** 分工开关没开：普通模式，对话模型自己执行。 */
        CommanderOff,

        /** 子代理工具被关：指挥官无从派发，分工不会生效。 */
        SubagentToolsOff,

        /** 没有任何已启用模型：先去配置服务商与模型。 */
        NoModels,

        /** 指挥官模型已删除/停用：实际回退对话模型当指挥官。 */
        CommanderModelMissing,

        /** 工人模型已删除/停用：实际回退对话模型干活。 */
        WorkerModelMissing,

        /** 规划模型已删除/停用：规划层会被跳过。 */
        PlannerModelMissing,

        /** 规划层开了但规划模型未指定或与指挥官相同：规划层不会运行。 */
        PlannerSameAsCommander,
    }

    data class Input(
        val commanderOn: Boolean,
        val splitPlanningOn: Boolean,
        val subagentToolsOn: Boolean,
        /** 模型列表是否已加载完成；未加载时不判定「模型失效/无模型」。 */
        val modelsLoaded: Boolean,
        val availableModelIds: Set<String>,
        val chatModelId: String,
        val commanderModelId: String,
        val workerModelId: String,
        val plannerModelId: String,
    )

    data class Status(
        val issues: List<Issue>,
        /** 分工此刻是否真的能跑（开关开、能派发、有模型可用）。 */
        val commanderReady: Boolean,
        /** 规划层此刻是否真的会运行（开关开、模型有效且与指挥官不同）。 */
        val plannerWillRun: Boolean,
        /** 实际当指挥官的模型 id（已含回退；空 = 跟随对话模型但对话模型未知）。 */
        val effectiveCommanderId: String,
        /** 实际干活的工人模型 id（已含回退）。 */
        val effectiveWorkerId: String,
    )

    fun evaluate(input: Input): Status {
        val commanderId = input.commanderModelId.trim()
        val workerId = input.workerModelId.trim()
        val plannerId = input.plannerModelId.trim()
        val chatId = input.chatModelId.trim()

        fun missing(id: String): Boolean =
            input.modelsLoaded && id.isNotEmpty() && id !in input.availableModelIds

        val commanderMissing = missing(commanderId)
        val workerMissing = missing(workerId)
        val plannerMissing = missing(plannerId)

        // 未指定或已失效的槽位回退对话模型，与运行时解析保持一致：
        // CommanderModelResolver / RuntimeConfigRepository.subagentRuntimeConfig。
        val effectiveCommanderId = if (commanderId.isEmpty() || commanderMissing) chatId else commanderId
        val effectiveWorkerId = if (workerId.isEmpty() || workerMissing) chatId else workerId

        // 规划层与指挥官同模型时运行时直接跳过（CommanderPlanner），
        // 未指定规划模型等于跟随指挥官，同样不会运行。
        val plannerWillRun = input.splitPlanningOn &&
            plannerId.isNotEmpty() &&
            !plannerMissing &&
            plannerId != effectiveCommanderId

        val issues = buildList {
            if (input.modelsLoaded && input.availableModelIds.isEmpty()) add(Issue.NoModels)
            if (!input.commanderOn) {
                add(Issue.CommanderOff)
            } else {
                if (!input.subagentToolsOn) add(Issue.SubagentToolsOff)
                if (commanderMissing) add(Issue.CommanderModelMissing)
                if (workerMissing) add(Issue.WorkerModelMissing)
            }
            if (input.splitPlanningOn) {
                if (plannerMissing) {
                    add(Issue.PlannerModelMissing)
                } else if (!plannerWillRun) {
                    add(Issue.PlannerSameAsCommander)
                }
            }
        }

        val commanderReady = input.commanderOn &&
            input.subagentToolsOn &&
            !(input.modelsLoaded && input.availableModelIds.isEmpty())

        return Status(
            issues = issues,
            commanderReady = commanderReady,
            plannerWillRun = plannerWillRun,
            effectiveCommanderId = effectiveCommanderId,
            effectiveWorkerId = effectiveWorkerId,
        )
    }
}
