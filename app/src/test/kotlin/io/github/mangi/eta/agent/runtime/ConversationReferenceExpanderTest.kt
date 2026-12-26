package io.github.mangi.eta.agent.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationReferenceExpanderTest {
@Test
fun parseExtractsDistinctReferencesWithCap() {
val prompt = "看【引用对话：甲（id=conv-1）】和【引用对话：乙（id=conv-2）】" +
"再看【引用对话：丙（id=conv-3）】【引用对话：甲（id=conv-1）】【引用对话：丁（id=conv-4）】"
val refs = ConversationReferenceExpander.parse(prompt)
assertEquals(listOf("conv-1", "conv-2", "conv-3"), refs.map { it.conversationId})
assertEquals("甲", refs.first().title)
assertTrue(ConversationReferenceExpander.parse("没有引用").isEmpty())
}

@Test
fun formatSectionBoundsLongMessagesAndHandlesEmpty() {
val long = "x".repeat(5_000)
val section = ConversationReferenceExpander.formatSection(
"标题",
listOf("用户" to "问题", "助手" to long),
)
assertTrue(section.contains("最近 2 条"))
assertTrue(section.contains("单条已截断"))
assertTrue(section.length < 2_500)
assertTrue(
ConversationReferenceExpander.formatSection("空", emptyList())
.contains("暂无可读的文本消息"),
)
}

@Test
fun buildRunToolsRespectsDisabledSwitchForAdditionalTools() {
fun tool(name: String) = JSONObject()
.put("type", "function")
.put("function", JSONObject().put("name", name))
val mcpTools = JSONArray().put(tool("mcp_demo_read_12345678")).put(tool("plugin_demo_12345678"))
val disabled = setOf("subagent", "conversation_history", "scheduled_tasks", "mcp_demo_read_12345678")
val tools = AgentRuntimeRunExecutor.buildRunTools(
mcpTools = mcpTools,
subagentAllowed = true,
includeHistoryTool = true,
includeCharacterMemoryTools = false,
isToolEnabled = { it!in disabled},
includeScheduledManageTool = true,
)
val names = (0 until tools.length()).map {
tools.getJSONObject(it).getJSONObject("function").getString("name")
}
assertFalse("subagent" in names)
assertFalse("conversation_history" in names)
assertFalse("scheduled_tasks" in names)
assertFalse("mcp_demo_read_12345678" in names)
// 未被关闭的附加工具仍正常暴露。
assertTrue("subagent_profile" in names)
assertTrue("plugin_demo_12345678" in names)
}
}
