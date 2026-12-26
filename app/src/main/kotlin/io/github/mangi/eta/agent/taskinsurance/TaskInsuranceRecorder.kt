package io.github.mangi.eta.agent.taskinsurance

import android.content.Context
import io.github.mangi.eta.agent.model.AgentSensitiveToolPolicy
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.overlay.toolDisplayName
import io.github.mangi.eta.agent.replay.TaskReplayRecorder
import io.github.mangi.eta.agent.replay.TaskReplaySummary
import io.github.mangi.eta.config.Prefs
import java.io.File

/**
 * 任务保险记录器：长任务运行中同步落盘检查点（小 JSON，崩溃/被杀也不丢已完成步骤）。
 *
 * 生命周期：run 开始建检查点 → 每个工具完成追加已完成步骤 → 成功删除、
 * 停止/失败保留待续。设置关闭时全程不落盘，已有检查点也不注入续跑。
 */
internal class TaskInsuranceRecorder private constructor(
    private val root: File,
    initial: TaskInsuranceCheckpoint,
    private val resumedFrom: TaskInsuranceCheckpoint?,
) {
    @Volatile
    private var checkpoint: TaskInsuranceCheckpoint = initial

    /** 断点续跑时注入模型的恢复上下文；新建任务为 null。 */
    fun resumePromptOrNull(): String? = resumedFrom?.resumePrompt()

    @Synchronized
    fun onToolResult(
        context: Context,
        call: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
    ) {
        val sensitive = result.sensitive ||
            AgentSensitiveToolPolicy.isSensitive(call.name, call.argumentsJson)
        val summary = TaskReplaySummary.summarize(result.content)
        // 只有虚拟屏/浏览器步骤带一行说明；终端/文件/子代理等结果正文不进检查点。
        val detail = if (TaskReplayRecorder.isReplayTool(call.name)) summary.detail else ""
        val now = System.currentTimeMillis()
        checkpoint = if (summary.success == false) {
            val error = if (sensitive) {
                "${call.name} 未成功（敏感内容不记录）"
            } else {
                "${call.name}：${detail.ifBlank { "未成功" }}"
            }
            checkpoint.withFailedStep(error, now)
        } else {
            val label = toolDisplayName(context.resources, call.name)
            val step = when {
                sensitive -> "$label（敏感内容不记录）"
                detail.isNotBlank() -> "$label：$detail"
                else -> label
            }
            checkpoint.withCompletedStep(step, now)
        }
        TaskInsuranceStore.save(root, checkpoint)
    }

    @Synchronized
    fun onContextSummary(summary: String) {
        val cleaned = summary.trim()
            .take(TaskInsuranceCheckpoint.MAX_SUMMARY_CHARS)
        if (cleaned.isBlank() || cleaned == checkpoint.contextSummary) return
        checkpoint = checkpoint.copy(
            contextSummary = cleaned,
            updatedAt = System.currentTimeMillis(),
        )
        TaskInsuranceStore.save(root, checkpoint)
    }

    /**
     * run 收尾：成功清检查点；停止/失败只在真做过工具时保留待续，
     * 纯聊天被停不留横幅噪声。进程被杀走不到这里，检查点停留在 RUNNING。
     */
    @Synchronized
    fun finish(ok: Boolean, cancelled: Boolean) {
        val current = checkpoint
        if (ok || current.toolCount == 0) {
            TaskInsuranceStore.clear(root, current.conversationId)
            return
        }
        checkpoint = current.copy(
            status = if (cancelled) {
                TaskInsuranceStatus.STOPPED
            } else {
                TaskInsuranceStatus.FAILED
            },
            updatedAt = System.currentTimeMillis(),
        )
        TaskInsuranceStore.save(root, checkpoint)
    }

    companion object {
        fun isEnabled(): Boolean = Prefs.isEnabled(Prefs.Keys.AGENT_TASK_INSURANCE_ENABLED)

        /**
         * 为一次 run 建记录器。命中「继续」且有旧检查点时保留原目标与已完成步骤；
         * 否则以本轮目标新建（用户改做新任务即覆盖旧检查点）。
         */
        fun create(
            context: Context,
            conversationId: String?,
            runId: String,
            prompt: String,
            preserveExisting: Boolean = false,
        ): TaskInsuranceRecorder? {
            if (!isEnabled() || conversationId.isNullOrBlank() || runId.isBlank()) return null
            val root = TaskInsuranceStore.rootDir(context.applicationContext.filesDir)
            val now = System.currentTimeMillis()
            val existing = TaskInsuranceStore.load(root, conversationId)
            val resumed = existing?.takeIf {
                TaskInsuranceContinueIntent.isContinue(prompt) && it.runId != runId
            }
            // 插话补充是同一任务的延续：保留原目标与已完成步骤，但不注入恢复上下文
            // （模型已有完整历史与补充指令）。
            val preserved = resumed ?: existing?.takeIf { preserveExisting && it.runId != runId }
            val initial = if (preserved != null) {
                preserved.copy(
                    runId = runId,
                    status = TaskInsuranceStatus.RUNNING,
                    updatedAt = now,
                )
            } else {
                TaskInsuranceCheckpoint(
                    conversationId = conversationId,
                    runId = runId,
                    goal = prompt.trim().take(TaskInsuranceCheckpoint.MAX_GOAL_CHARS),
                    createdAt = now,
                    updatedAt = now,
                )
            }
            if (initial.goal.isBlank()) return null
            TaskInsuranceStore.save(root, initial)
            return TaskInsuranceRecorder(root, initial, resumed)
        }

        /** 入口横幅与详情共用的只读查询；设置关闭时不展示。 */
        fun loadResumable(context: Context, conversationId: String?): TaskInsuranceCheckpoint? {
            if (!isEnabled() || conversationId.isNullOrBlank()) return null
            val root = TaskInsuranceStore.rootDir(context.applicationContext.filesDir)
            return TaskInsuranceStore.load(root, conversationId)
        }

        fun dismiss(context: Context, conversationId: String?) {
            if (conversationId.isNullOrBlank()) return
            val root = TaskInsuranceStore.rootDir(context.applicationContext.filesDir)
            TaskInsuranceStore.clear(root, conversationId)
        }
    }
}
