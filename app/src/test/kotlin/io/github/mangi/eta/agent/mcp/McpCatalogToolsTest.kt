package io.github.mangi.eta.agent.mcp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.model.AgentToolProfile
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.model.McpProtocolMode
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpCatalogToolsTest {
    @Test
    fun exactly64OrdinaryToolsStayDirect() {
        val snapshot = McpRunSnapshot.project(listOf(server("a", "ServerA", 64) to null))
        val exposed = JSONArray().also(snapshot::appendModelTools)
        val executor = McpToolExecutor(snapshot)

        assertFalse(snapshot.usesCatalogMode)
        assertFalse(snapshot.truncated)
        assertEquals(McpRunSnapshot.DIRECT_TOOL_LIMIT, exposed.length())
        assertFalse(executor.contains(McpCatalogTools.SEARCH_TOOL))
        assertFalse(executor.contains(McpCatalogTools.CALL_TOOL))
        executor.close()
    }

    @Test
    fun reaBudgetEdgeDoesNotTruncateOrdinaryTools() {
        val builtin = McpServerSetting(
            id = BuiltinReaMcp.SERVER_ID,
            name = "Local analysis",
            url = "http://127.0.0.1:1/mcp",
            tools = listOf(definition("rea_one")),
            enabledToolNames = setOf("rea_one"),
        )
        // 62 普通 + REA 2 元工具 = 64，仍直展开；63 普通起切目录，普通工具一个不少。
        val direct = McpRunSnapshot.project(listOf(server("a", "ServerA", 62) to null, builtin to null))
        assertFalse(direct.usesCatalogMode)
        assertEquals(64, JSONArray().also(direct::appendModelTools).length())

        val catalog = McpRunSnapshot.project(listOf(server("a", "ServerA", 63) to null, builtin to null))
        assertTrue(catalog.usesCatalogMode)
        assertEquals(63, catalog.ordinaryTools.size)
        assertEquals(4, JSONArray().also(catalog::appendModelTools).length())
    }

    @Test
    fun exceedingLimitSwitchesToCatalogAndTailToolsStayReachable() {
        val calledName = AtomicReference<String>()
        val http = localServer { exchange ->
            val request = JSONObject(exchange.requestBody.readBytes().decodeToString())
            calledName.set(request.getJSONObject("params").getString("name"))
            exchange.respond(
                """{"jsonrpc":"2.0","id":1,"result":{"resultType":"complete","content":[{"type":"text","text":"tail ok"}]}}""",
            )
        }
        try {
            val tail = definition("zip_extract", "Extract zip archive")
            val serverA = server("a", "ServerA", 40, url = http.url())
            val serverB = server("b", "ServerB", 44, url = http.url())
                .copy(
                    tools = (1..43).map { definition("b_tool_$it") } + tail,
                    enabledToolNames = ((1..43).map { "b_tool_$it" } + "zip_extract").toSet(),
                )
            val snapshot = McpRunSnapshot.project(listOf(serverA to null, serverB to null))
            val exposed = JSONArray().also(snapshot::appendModelTools)

            assertTrue(snapshot.usesCatalogMode)
            assertEquals(84, snapshot.ordinaryTools.size)
            assertEquals(
                listOf(McpCatalogTools.SEARCH_TOOL, McpCatalogTools.CALL_TOOL),
                (0 until exposed.length()).map {
                    exposed.getJSONObject(it).getJSONObject("function").getString("name")
                },
            )
            assertTrue(
                exposed.getJSONObject(0).getJSONObject("function").getString("description").contains("84"),
            )

            val routing = RoutingToolExecutor(
                local = AgentModelClient.ToolExecutor { error("不应路由到本地工具") },
                mcp = McpToolExecutor(snapshot),
            )
            try {
                val search = JSONObject(
                    routing.execute(
                        AgentModelClient.ToolCall(
                            "s1",
                            McpCatalogTools.SEARCH_TOOL,
                            JSONObject().put("server", "ServerB").put("query", "zip extract").toString(),
                        ),
                    ).content,
                )
                assertTrue(search.getBoolean("ok"))
                assertEquals(84, search.getInt("total_enabled"))
                assertEquals(1, search.getInt("matched"))
                val entry = search.getJSONArray("tools").getJSONObject(0)
                assertEquals("zip_extract", entry.getString("name"))
                assertTrue(entry.has("input_schema"))

                // 原 64 截断线之后的尾部工具经目录调用真实可达。
                val call = JSONObject(
                    routing.execute(
                        AgentModelClient.ToolCall(
                            "c1",
                            McpCatalogTools.CALL_TOOL,
                            JSONObject()
                                .put("tool", entry.getString("tool"))
                                .put("arguments", JSONObject().put("path", "/tmp/demo.zip"))
                                .toString(),
                        ),
                    ).content,
                )
                assertTrue(call.getBoolean("ok"))
                assertEquals("tail ok", call.getJSONArray("content").getString(0))
                assertEquals("zip_extract", calledName.get())

                // 唯一原始工具名也可直接调用。
                val raw = JSONObject(
                    routing.execute(
                        AgentModelClient.ToolCall(
                            "c2",
                            McpCatalogTools.CALL_TOOL,
                            JSONObject().put("tool", "a_tool_1").toString(),
                        ),
                    ).content,
                )
                assertTrue(raw.getBoolean("ok"))
                assertEquals("a_tool_1", calledName.get())

                // REA 元工具不经普通目录调用。
                val rea = JSONObject(
                    routing.execute(
                        AgentModelClient.ToolCall(
                            "c3",
                            McpCatalogTools.CALL_TOOL,
                            JSONObject().put("tool", ReaMcpCatalog.CALL).toString(),
                        ),
                    ).content,
                )
                assertEquals("UNKNOWN_MCP_TOOL", rea.getString("code"))

                val badArgs = JSONObject(
                    routing.execute(
                        AgentModelClient.ToolCall(
                            "c4",
                            McpCatalogTools.CALL_TOOL,
                            JSONObject().put("tool", "a_tool_1").put("arguments", "not-object").toString(),
                        ),
                    ).content,
                )
                assertEquals("INVALID_ARGUMENT", badArgs.getString("code"))
            } finally {
                routing.close()
            }
        } finally {
            http.stop(0)
        }
    }

    @Test
    fun ambiguousRawNameRequiresServerDisambiguation() {
        val shared = { id: String, name: String ->
            server(id, name, 40).copy(
                tools = (1..39).map { definition("${id}_tool_$it") } + definition("shared_ping"),
                enabledToolNames = ((1..39).map { "${id}_tool_$it" } + "shared_ping").toSet(),
            )
        }
        val snapshot = McpRunSnapshot.project(listOf(shared("a", "ServerA") to null, shared("b", "ServerB") to null))
        val executor = McpToolExecutor(snapshot)
        try {
            val ambiguous = JSONObject(
                executor.execute(
                    AgentModelClient.ToolCall(
                        "c1",
                        McpCatalogTools.CALL_TOOL,
                        JSONObject().put("tool", "shared_ping").toString(),
                    ),
                ).content,
            )
            assertFalse(ambiguous.getBoolean("ok"))
            assertEquals("AMBIGUOUS_MCP_TOOL", ambiguous.getString("code"))
            assertEquals(2, ambiguous.getJSONArray("candidates").length())

            val matched = McpCatalogTools.resolveTarget(snapshot, "shared_ping", "ServerB")
            assertTrue(matched is McpCatalogTools.Resolution.Matched)
            assertEquals("ServerB", (matched as McpCatalogTools.Resolution.Matched).tool.server.name)
        } finally {
            executor.close()
        }
    }

    @Test
    fun safetyLimitTruncatesAt4096AndMarksSnapshot() {
        val snapshot = McpRunSnapshot.project(
            listOf(server("a", "ServerA", McpRunSnapshot.MAX_SNAPSHOT_TOOLS + 5) to null),
        )
        assertEquals(McpRunSnapshot.MAX_SNAPSHOT_TOOLS, snapshot.ordinaryTools.size)
        assertTrue(snapshot.truncated)
        assertTrue(snapshot.usesCatalogMode)
    }

    @Test
    fun catalogMetaToolsFollowMcpProfileFiltering() {
        assertTrue(isMcpToolName(McpCatalogTools.SEARCH_TOOL))
        assertTrue(isMcpToolName(McpCatalogTools.CALL_TOOL))
        assertTrue(AgentToolProfile.ALL.isToolAllowed(McpCatalogTools.CALL_TOOL))
        assertFalse(AgentToolProfile.FOCUS_DEV.isToolAllowed(McpCatalogTools.SEARCH_TOOL))
        assertFalse(AgentToolProfile.FOCUS_DEV.isToolAllowed(McpCatalogTools.CALL_TOOL))
        assertFalse(AgentToolProfile.PURE_CHAT.isToolAllowed(McpCatalogTools.CALL_TOOL))
    }

    private fun definition(name: String, description: String = "") =
        McpToolDefinition(
            name,
            description = description,
            inputSchemaJson = """{"type":"object","properties":{"path":{"type":"string"}}}""",
        )

    private fun server(
        id: String,
        name: String,
        toolCount: Int,
        url: String = "http://127.0.0.1:1/mcp",
    ): McpServerSetting {
        val tools = (1..toolCount).map { definition("${id}_tool_$it") }
        return McpServerSetting(
            id = id,
            name = name,
            url = url,
            lastProtocolVersion = McpProtocolMode.LATEST,
            tools = tools,
            enabledToolNames = tools.mapTo(linkedSetOf()) { it.name },
        )
    }

    private fun localServer(handler: (HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp", handler)
            start()
        }

    private fun HttpServer.url(): String = "http://127.0.0.1:${address.port}/mcp"

    private fun HttpExchange.respond(body: String) {
        responseHeaders.set("Content-Type", "application/json")
        val bytes = body.toByteArray()
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
