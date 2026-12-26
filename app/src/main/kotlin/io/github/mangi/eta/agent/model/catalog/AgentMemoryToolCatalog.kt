package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.data.repository.AgentMemoryStore
import org.json.JSONArray
import org.json.JSONObject

/** 声明持久记忆的有界读取与原子局部更新工具。 */
internal object AgentMemoryToolCatalog {
    fun appendTo(tools: JSONArray, writable: Boolean = true, structured: Boolean = true) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "memory_get",
                    description = "Read persistent cross-conversation memory from MEMORY.md. Only a few relevant points are auto-injected each turn, so call this with query to recall details on a topic, answer what is remembered, or refresh after a conflict. Prefer query over reading the whole file.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "query",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", 500)
                                        .put("description", "Optional case-insensitive text to search for in the full memory file."),
                                )
                                .put(
                                    "start_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "1-based first line for paged reading when query is omitted; default 1."),
                                )
                                .put(
                                    "max_chars",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", AgentMemoryStore.MIN_READ_CHARS)
                                        .put("maximum", AgentMemoryStore.MAX_READ_CHARS)
                                        .put("description", "Maximum returned characters; default 12000, maximum 32000."),
                                ),
                        ),
                ),
            )
        if (!writable) return
        tools
            .put(
                AgentToolSchema.function(
                    name = "memory_write",
                    description = "Atomically update persistent MEMORY.md. Prefer mode=remember to store one durable point (fact/preference/habit/error/decision/project) with a short key; remembering the same category+key supersedes the old value and keeps a trace, which is how user corrections overwrite stale memory. Use mode=forget with key or query to delete points. replace_range/append/clear edit raw Markdown. Never store secrets, credentials, verification codes, chat transcripts, or transient requests. Pass the revision from the most recent memory result or the session snapshot.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "mode",
                                    JSONObject()
                                        .put("type", "string")
                                        .put(
                                            "enum",
                                            JSONArray().apply {
                                                if (structured) {
                                                    put("remember")
                                                    put("forget")
                                                }
                                                put("replace_range")
                                                put("append")
                                                put("clear")
                                            },
                                        )
                                        .put("description", "remember stores one categorized point (category+key+content); forget deletes by key or content query; replace_range edits inclusive 1-based lines; append adds a distinct section; clear removes all memory."),
                                )
                                .put(
                                    "revision",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("minLength", 64)
                                        .put("maxLength", 64)
                                        .put("description", "Exact SHA-256 revision from the most recent memory_write or memory_get result, or the session memory snapshot."),
                                )
                                .put(
                                    "start_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "Required for replace_range; inclusive 1-based first line."),
                                )
                                .put(
                                    "end_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "Required for replace_range; inclusive 1-based last line."),
                                )
                                .put(
                                    "content",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", AgentMemoryStore.MAX_WRITE_CONTENT_CHARS)
                                        .put("description", "Replacement or appended Markdown, at most 3500 characters. Empty content deletes a replace_range."),
                                )
                                .apply {
                                    if (structured) {
                                        put(
                                            "category",
                                            JSONObject()
                                                .put("type", "string")
                                                .put(
                                                    "enum",
                                                    JSONArray()
                                                        .put("事实").put("偏好").put("习惯")
                                                        .put("错误日志").put("决策").put("项目"),
                                                )
                                                .put("description", "remember: point category. forget: optional category filter."),
                                        )
                                        put(
                                            "key",
                                            JSONObject()
                                                .put("type", "string")
                                                .put("maxLength", 40)
                                                .put("description", "Short stable key within the category, e.g. 称呼. Same category+key overwrites the old point; forget deletes by key."),
                                        )
                                    }
                                },
                        )
                        .put("required", JSONArray().put("mode").put("revision")),
                ),
            )
    }
}
