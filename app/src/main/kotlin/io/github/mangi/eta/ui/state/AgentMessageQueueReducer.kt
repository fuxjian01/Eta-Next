package io.github.mangi.eta.ui.state

import io.github.mangi.eta.ui.model.AgentChatUiState
import io.github.mangi.eta.ui.model.QueuedMessageStatus
import io.github.mangi.eta.ui.model.QueuedMessageUi

/**
 * 会话内排队发送（Queue）与插话发送（Steer）的纯状态转换器。
 *
 * - 运行中默认发送即插话：条目以 [QueuedMessageStatus.STEER_SENDING] 入队并提交运行时，
 *   不中断当前工具执行，运行时在下一个模型回合注入；接纳后移除并转为插话气泡，
 *   被拒（Run 已结束/不可接纳）则退回排队队首，Run 收尾后作为新一轮发出，不丢失。
 * - 长按发送为排队：等当前回合自然结束后按 FIFO 自动发出。
 * - 队列保持提交顺序，允许多条插话同时在途，注入顺序与提交顺序一致；
 *   同 id 重复入队直接去重。插话发送中的条目不可撤回/删除，防止运行时已采纳而界面丢失。
 * - 用户主动点击停止按钮时保留排队队列不自动发出，防止想停下时后续排队指令继续跑起来；
 *   但已在途的插话（用户明确要它生效）收尾后仍优先发出。
 */
internal object AgentMessageQueueReducer {

    fun enqueue(
        state: AgentChatUiState,
        item: QueuedMessageUi,
    ): AgentChatUiState {
        // 同 id 重试/重放只保留第一条，避免同一插话被注入两次。
        val nextQueue = if (state.queuedMessages.any { it.id == item.id }) {
            state.queuedMessages
        } else {
            state.queuedMessages + item
        }
        return state.copy(
            input = "",
            pendingImages = emptyList(),
            pendingFileReferences = emptyList(),
            messageEdit = null,
            quotedMessage = null,
            queuedMessages = nextQueue,
        )
    }

    /** 将条目置顶到排队队首（在途插话之后），用于不支持运行时 Steer（如含图片）时等待当前 Run 结束后优先发送。 */
    fun promoteToQueueHead(
        state: AgentChatUiState,
        id: String,
    ): AgentChatUiState {
        val target = state.queuedMessages.firstOrNull { it.id == id } ?: return state
        if (target.status == QueuedMessageStatus.STEER_SENDING) return state
        val rest = state.queuedMessages.filterNot { it.id == id }
        val sending = rest.filter { it.status == QueuedMessageStatus.STEER_SENDING }
        val queued = rest.filter { it.status != QueuedMessageStatus.STEER_SENDING }
        return state.copy(queuedMessages = sending + target + queued)
    }

    /** 将刚入队且无法立即 Steer 的条目置顶到排队队首（清除草稿，不中断当前运行）。 */
    fun enqueueAtHead(
        state: AgentChatUiState,
        item: QueuedMessageUi,
    ): AgentChatUiState {
        if (state.queuedMessages.any { it.id == item.id }) {
            return state.copy(
                input = "",
                pendingImages = emptyList(),
                pendingFileReferences = emptyList(),
                messageEdit = null,
                quotedMessage = null,
            )
        }
        val normalized = item.copy(status = QueuedMessageStatus.QUEUED)
        val sending = state.queuedMessages.filter { it.status == QueuedMessageStatus.STEER_SENDING }
        val queued = state.queuedMessages.filter { it.status != QueuedMessageStatus.STEER_SENDING }
        return state.copy(
            input = "",
            pendingImages = emptyList(),
            pendingFileReferences = emptyList(),
            messageEdit = null,
            quotedMessage = null,
            queuedMessages = sending + normalized + queued,
        )
    }

    /**
     * 将排队中的指定消息提升为立即插话。
     *
     * - 若当前仍在流式运行（非压缩）：原地标记 [QueuedMessageStatus.STEER_SENDING]（保持提交顺序），
     *   由调用方提交运行时，当前工具不中断、下一模型回合注入。
     * - 若当前已空闲：直接从队列弹出并返回，由调用方立即发起新运行。
     * - 已在插话发送中：原样返回且不重复提交（返回 null 表示无需动作）。
     */
    fun promoteToInterrupt(
        state: AgentChatUiState,
        id: String,
    ): Pair<AgentChatUiState, QueuedMessageUi?> {
        val target = state.queuedMessages.firstOrNull { it.id == id } ?: return state to null
        if (target.status == QueuedMessageStatus.STEER_SENDING) return state to null
        return if (state.isStreaming && !state.isCompacting) {
            val promoted = target.copy(status = QueuedMessageStatus.STEER_SENDING)
            state.copy(
                queuedMessages = state.queuedMessages.map { if (it.id == id) promoted else it },
            ) to promoted
        } else {
            state.copy(
                queuedMessages = state.queuedMessages.filterNot { it.id == id },
            ) to target
        }
    }

    /**
     * 插话被运行时拒绝/不可达时退回排队：置于排队队首（其他在途插话之后），
     * Run 收尾后优先作为新一轮发出，消息不丢失、相对顺序不乱。
     */
    fun demoteSteerToQueueHead(
        state: AgentChatUiState,
        id: String,
    ): AgentChatUiState {
        val target = state.queuedMessages.firstOrNull { it.id == id } ?: return state
        if (target.status != QueuedMessageStatus.STEER_SENDING) return state
        val rest = state.queuedMessages.filterNot { it.id == id }
        val sending = rest.filter { it.status == QueuedMessageStatus.STEER_SENDING }
        val queued = rest.filter { it.status != QueuedMessageStatus.STEER_SENDING }
        return state.copy(
            queuedMessages = sending + target.copy(status = QueuedMessageStatus.QUEUED) + queued,
        )
    }

    /**
     * 将排队中的消息撤回输入框继续编辑；若输入框已有未发送草稿则保留并合并，不覆盖用户正在输入的内容。
     * 插话发送中的条目不可撤回（运行时可能已采纳，撤回会造成界面与模型上下文不一致）。
     */
    fun recallToDraft(
        state: AgentChatUiState,
        currentInputText: String,
        id: String,
    ): AgentChatUiState? {
        val target = state.queuedMessages.firstOrNull { it.id == id } ?: return null
        if (target.status == QueuedMessageStatus.STEER_SENDING) return null
        val rest = state.queuedMessages.filterNot { it.id == id }
        val mergedInput = when {
            currentInputText.isBlank() -> target.content
            target.content.isBlank() -> currentInputText
            else -> currentInputText.trimEnd() + "\n" + target.content
        }
        val mergedImages = (state.pendingImages + target.pendingImages).distinctBy { it.id }
        val mergedFiles = (state.pendingFileReferences + target.pendingFileReferences).distinctBy { it.id }
        return state.copy(
            input = mergedInput,
            pendingImages = mergedImages,
            pendingFileReferences = mergedFiles,
            queuedMessages = rest,
            inputSyncVersion = state.inputSyncVersion + 1,
            focusInputOnSync = true,
        )
    }

    fun remove(
        state: AgentChatUiState,
        id: String,
    ): AgentChatUiState {
        val target = state.queuedMessages.firstOrNull { it.id == id } ?: return state
        // 插话发送中不可删除；接纳确认后由调用方走 [removeAcceptedSteer]。
        if (target.status == QueuedMessageStatus.STEER_SENDING) return state
        return state.copy(
            queuedMessages = state.queuedMessages.filterNot { it.id == id },
        )
    }

    /** 插话已被运行时接纳：移除条目（消息已转为插话气泡并持久化），重复确认无副作用。 */
    fun removeAcceptedSteer(
        state: AgentChatUiState,
        id: String,
    ): AgentChatUiState {
        if (state.queuedMessages.none { it.id == id }) return state
        return state.copy(
            queuedMessages = state.queuedMessages.filterNot { it.id == id },
        )
    }

    /** 用户停止 Run 时把在途插话降回排队（保留内容，不自动发出）。 */
    fun clearInterruptFlags(state: AgentChatUiState): AgentChatUiState {
        if (state.queuedMessages.none { it.immediateInterrupt }) return state
        return state.copy(
            queuedMessages = state.queuedMessages.map {
                if (it.immediateInterrupt) it.copy(status = QueuedMessageStatus.QUEUED) else it
            },
        )
    }

    /**
     * 当前运行收尾后决定是否自动弹出下一条排队消息：
     * - 仍有在途插话未确认（IPC 丢失/Run 抢先结束）时优先弹出它作为新一轮发出，即使本次因取消结束，
     *   保证插话不丢失；多条在途时按提交顺序逐条弹出。
     * - 用户主动点击停止按钮（[stoppedByUser]）时，保留剩余排队队列，不自动发出。
     * - 其余情况（正常结束）弹出队首第一条消息自动发出。
     */
    fun pollNextToSendAfterRun(
        state: AgentChatUiState,
        stoppedByUser: Boolean,
    ): Pair<AgentChatUiState, QueuedMessageUi?> {
        val sending = state.queuedMessages.firstOrNull {
            it.status == QueuedMessageStatus.STEER_SENDING
        }
        if (sending != null) {
            return state.copy(
                queuedMessages = state.queuedMessages.filterNot { it.id == sending.id },
            ) to sending.copy(status = QueuedMessageStatus.QUEUED)
        }
        val first = state.queuedMessages.firstOrNull() ?: return state to null
        if (stoppedByUser) return state to null
        return state.copy(queuedMessages = state.queuedMessages.drop(1)) to first
    }

    /**
     * 冷启动恢复持久化队列：与内存现有条目按 id 去重合并（内存优先），
     * 恢复出的在途插话降为排队（IPC 结果未知；若当时已被接纳，调用方应先按插话气泡内容过滤），
     * 保持原提交顺序排在现有条目之前。
     */
    fun mergeRestored(
        state: AgentChatUiState,
        restored: List<QueuedMessageUi>,
    ): AgentChatUiState {
        val existingIds = state.queuedMessages.mapTo(mutableSetOf()) { it.id }
        val incoming = restored
            .filter { existingIds.add(it.id) }
            .map { it.copy(status = QueuedMessageStatus.QUEUED) }
        if (incoming.isEmpty()) return state
        return state.copy(queuedMessages = incoming + state.queuedMessages)
    }
}
