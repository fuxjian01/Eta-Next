package io.github.mangi.eta.ui.components.chat

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** 跨页面把一段文本追加到当前输入框草稿末尾（会话引用、快捷片段等）。 */
internal object DraftInsertBus {
    private val mutable = MutableSharedFlow<String>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<String> = mutable

    fun insert(text: String) {
        if (text.isNotBlank()) mutable.tryEmit(text)
    }
}

internal data class ConversationRef(val id: String, val title: String)

/** 把一条会话引用放进当前输入框；点击引用标题时通过 [ConversationOpenBus] 跳转。 */
internal object ConversationReferenceBus {
    private val mutable = MutableSharedFlow<ConversationRef>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<ConversationRef> = mutable

    fun insert(reference: ConversationRef) {
        if (reference.id.isNotBlank()) mutable.tryEmit(reference)
    }
}

/** 请求打开某条会话；由根界面收集后执行跳转。 */
internal object ConversationOpenBus {
    private val mutable = MutableSharedFlow<String>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<String> = mutable

    fun open(conversationId: String) {
        if (conversationId.isNotBlank()) mutable.tryEmit(conversationId)
    }
}
