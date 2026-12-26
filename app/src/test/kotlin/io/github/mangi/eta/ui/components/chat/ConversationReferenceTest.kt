package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.ui.model.ConversationReferenceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationReferenceTest {

private val token = formatConversationReference("旧标题", "conv-1")

@Test
fun formatKeepsLegacyProtocolAndSanitizesTitle() {
assertEquals("【引用对话：旧标题（id=conv-1）】", token)
assertEquals(
"【引用对话：a b」（id=conv-1）】",
formatConversationReference("a\nb】", "conv-1"),
)
}

@Test
fun displayResolvesCurrentTitleByIdNotEmbeddedTitle() {
val index = mapOf(
"conv-1" to ConversationReferenceInfo(id = "conv-1", title = "新标题"),
"conv-2" to ConversationReferenceInfo(id = "conv-2", title = "新标题"),
)
val text = "看 $token 和 ${formatConversationReference("旧标题", "conv-2")}"
val displayed = displayedConversationReferences(text, index, "已删除的对话")
assertEquals(2, displayed.size)
assertEquals("新标题", displayed[0].displayText)
assertFalse(displayed[0].deleted)
// 重名靠 id 区分，展示区间落在替换后的文本上。
assertEquals("conv-2", displayed[1].parsed.conversationId)
assertEquals("新标题", textDisplay(text, displayed[1]))
}

@Test
fun displayMarksDeletedOnlyWhenIndexProvided() {
val deleted = displayedConversationReferences(token, emptyMap(), "已删除的对话").single()
assertTrue(deleted.deleted)
assertEquals("已删除的对话", deleted.displayText)
val fallback = displayedConversationReferences(token, null, "已删除的对话").single()
assertFalse(fallback.deleted)
assertEquals("旧标题", fallback.displayText)
}

@Test
fun longTitleIsTruncatedForDisplay() {
val long = "一二三四五六七八九十".repeat(4)
assertEquals(21, truncateReferenceTitle(long).length)
assertTrue(truncateReferenceTitle(long).endsWith("…"))
}

@Test
fun backspaceAfterReferenceRemovesWholeToken() {
val original = "hi $token"
// 光标贴在标题后退格，底层只删掉标记最后一个字，应整段移除。
val proposed = original.dropLast(1)
assertEquals("hi " to 3, guardConversationReferenceEdit(original, proposed))
}

@Test
fun partialSelectionDeleteRemovesWholeToken() {
val original = "a${token}b"
val proposed = "a${token.take(4)}b"
assertEquals("ab" to 1, guardConversationReferenceEdit(original, proposed))
}

@Test
fun typingInsideReferenceMovesInsertionAfterToken() {
val original = token
val insertAt = 5
val proposed = original.substring(0, insertAt) + "x" + original.substring(insertAt)
assertEquals(
"${token}x" to token.length + 1,
guardConversationReferenceEdit(original, proposed),
)
}

@Test
fun editsOutsideOrFullyCoveringTokenAreUntouched() {
val original = "hi $token"
assertNull(guardConversationReferenceEdit(original, "hi! $token"))
assertNull(guardConversationReferenceEdit(original, "hi "))
assertNull(guardConversationReferenceEdit(original, "hi 替换"))
assertNull(guardConversationReferenceEdit("plain", "plain!"))
}

@Test
fun stripReplacesTokenWithEmbeddedTitle() {
assertEquals("看 旧标题 好", stripConversationReferences("看 $token 好"))
}

private fun textDisplay(
original: String,
ref: DisplayedConversationReference,
): String {
val displayed = StringBuilder()
var last = 0
displayedConversationReferences(original, mapOf(
"conv-1" to ConversationReferenceInfo(id = "conv-1", title = "新标题"),
"conv-2" to ConversationReferenceInfo(id = "conv-2", title = "新标题"),
), "已删除的对话").forEach { item ->
displayed.append(original.substring(last, item.parsed.range.first))
displayed.append(item.displayText)
last = item.parsed.range.last + 1
}
displayed.append(original.substring(last))
return displayed.substring(ref.transformedRange.first, ref.transformedRange.last + 1)
}
}
