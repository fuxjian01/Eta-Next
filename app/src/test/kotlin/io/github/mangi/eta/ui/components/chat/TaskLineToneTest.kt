package io.github.mangi.eta.ui.components.chat

import androidx.compose.ui.graphics.Color
import io.github.mangi.eta.agent.subagent.SubagentStepSnapshot
import io.github.mangi.eta.agent.tasklist.AgentTaskListToolCatalog
import io.github.mangi.eta.agent.tasklist.TaskListItemSnapshot
import io.github.mangi.eta.agent.tasklist.TaskListItemStatus
import io.github.mangi.eta.agent.tasklist.TaskListSnapshot
import io.github.mangi.eta.ui.components.TaskLineTone
import io.github.mangi.eta.ui.components.taskLineStatusColors
import io.github.mangi.eta.ui.components.taskLineWaitingInk
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** 任务线状态着色的纯逻辑：色值、对比度与各状态枚举到色调的映射。 */
class TaskLineToneTest {

    @Test
    fun paletteUsesNeutralSuccessAndRedFailurePerTheme() {
        // 2026-12-19 定版：成功节点/连线统一天蓝（只染图标与连线），失败红保留。
        val light = taskLineStatusColors(isDark = false)
        assertEquals(Color(0xFF29B6F6), light.success)
        assertEquals(Color(0xFFC23B3B), light.failure)

        val dark = taskLineStatusColors(isDark = true)
        assertEquals(Color(0xFF4FC3F7), dark.success)
        assertEquals(Color(0xFFEE7B72), dark.failure)
    }

    @Test
    fun statusTextColorsMeetContrastOnLightAndDarkSurfaces() {
        val light = taskLineStatusColors(isDark = false)
        // 浅色：失败/等待文字对白底与近白卡片底都应达到小字 4.5:1；
        // 成功色只用于图标与连线（正文成功态走次级墨色），按非文本可见性校验。
        listOf(Color.White, Color(0xFFF7F7F7)).forEach { bg ->
            assertTrue(contrast(light.success, bg) >= 2.0)
            assertTrue(contrast(light.failure, bg) >= 4.5)
            assertTrue(contrast(taskLineWaitingInk(isDark = false), bg) >= 4.5)
        }
        val dark = taskLineStatusColors(isDark = true)
        // 深色：对近黑底与深灰卡片底都应达到小字 4.5:1。
        listOf(Color(0xFF121212), Color(0xFF1C1C1E)).forEach { bg ->
            assertTrue(contrast(dark.success, bg) >= 4.5)
            assertTrue(contrast(dark.failure, bg) >= 4.5)
            assertTrue(contrast(taskLineWaitingInk(isDark = true), bg) >= 4.5)
        }
    }

    @Test
    fun toolStatusMapsToNodeTone() {
        assertEquals(WorkNodeTone.Running, ToolActivityStatusUi.Running.nodeTone())
        assertEquals(WorkNodeTone.Done, ToolActivityStatusUi.Success.nodeTone())
        assertEquals(WorkNodeTone.Failed, ToolActivityStatusUi.Failed.nodeTone())
        // 未知/取消不是成功，按等待灰处理。
        assertEquals(WorkNodeTone.Waiting, ToolActivityStatusUi.Unknown.nodeTone())
        // 插话跳过不是失败，灰色等待态。
        assertEquals(WorkNodeTone.Waiting, ToolActivityStatusUi.Skipped.nodeTone())
    }

    @Test
    fun toolGroupTonePrioritizesRunningThenFailure() {
        fun group(vararg statuses: ToolActivityStatusUi) = AgentWorkStep.ToolGroup(
            toolName = "read_file",
            calls = statuses.mapIndexed { index, status -> tool("t$index", status) },
        )
        assertEquals(
            WorkNodeTone.Running,
            group(ToolActivityStatusUi.Failed, ToolActivityStatusUi.Running).nodeTone(),
        )
        assertEquals(
            WorkNodeTone.Failed,
            group(ToolActivityStatusUi.Success, ToolActivityStatusUi.Failed).nodeTone(),
        )
        assertEquals(WorkNodeTone.Done, group(ToolActivityStatusUi.Success).nodeTone())
        assertEquals(WorkNodeTone.Waiting, group(ToolActivityStatusUi.Unknown).nodeTone())
        assertEquals(
            WorkNodeTone.Waiting,
            group(ToolActivityStatusUi.Skipped, ToolActivityStatusUi.Skipped).nodeTone(),
        )
    }

    @Test
    fun headerToneReflectsAggregateOutcome() {
        val thinkingDone = ThinkingMessageUi(id = "k1", content = "想", isStreaming = false)
        assertEquals(
            TaskLineTone.Running,
            workHeaderTone(listOf(tool("t1", ToolActivityStatusUi.Running)), working = true),
        )
        assertEquals(
            TaskLineTone.Failed,
            workHeaderTone(
                listOf(tool("t1", ToolActivityStatusUi.Success), tool("t2", ToolActivityStatusUi.Failed)),
                working = false,
            ),
        )
        assertEquals(
            TaskLineTone.Success,
            workHeaderTone(listOf(thinkingDone, tool("t1", ToolActivityStatusUi.Success)), working = false),
        )
        assertEquals(
            TaskLineTone.Waiting,
            workHeaderTone(listOf(tool("t1", ToolActivityStatusUi.Unknown)), working = false),
        )
    }

    @Test
    fun subagentStepStatusMapsToNodeTone() {
        fun step(status: String) = SubagentStepSnapshot(
            id = "s1",
            kind = SubagentStepSnapshot.KIND_TOOL,
            status = status,
        )
        assertEquals(WorkNodeTone.Running, step(SubagentStepSnapshot.STATUS_RUNNING).workNodeTone())
        assertEquals(WorkNodeTone.Done, step(SubagentStepSnapshot.STATUS_SUCCESS).workNodeTone())
        assertEquals(WorkNodeTone.Failed, step(SubagentStepSnapshot.STATUS_FAILED).workNodeTone())
        assertEquals(WorkNodeTone.Waiting, step("cancelled").workNodeTone())
    }

    @Test
    fun taskListNodeToneFollowsSnapshotNotToolSuccess() {
        fun taskList(vararg statuses: TaskListItemStatus) = ToolActivityMessageUi(
            id = "task",
            toolName = AgentTaskListToolCatalog.TOOL_NAME,
            status = ToolActivityStatusUi.Success,
            argumentsSummary = "任务清单",
            command = TaskListSnapshot(
                items = statuses.mapIndexed { index, status ->
                    TaskListItemSnapshot(id = "i$index", title = "步骤$index", status = status)
                },
            ).encode(),
        )
        assertEquals(
            WorkNodeTone.Failed,
            taskList(TaskListItemStatus.COMPLETED, TaskListItemStatus.FAILED).nodeTone(),
        )
        assertEquals(WorkNodeTone.Done, taskList(TaskListItemStatus.COMPLETED).nodeTone())
        assertEquals(WorkNodeTone.Waiting, taskList(TaskListItemStatus.PENDING).nodeTone())
    }

    private fun tool(id: String, status: ToolActivityStatusUi) = ToolActivityMessageUi(
        id = id,
        toolName = "read_file",
        status = status,
        argumentsSummary = "read_file",
    )

    private fun contrast(a: Color, b: Color): Double {
        fun luminance(color: Color): Double {
            fun channel(value: Float): Double {
                val v = value.toDouble()
                return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(color.red) +
                0.7152 * channel(color.green) +
                0.0722 * channel(color.blue)
        }
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}
