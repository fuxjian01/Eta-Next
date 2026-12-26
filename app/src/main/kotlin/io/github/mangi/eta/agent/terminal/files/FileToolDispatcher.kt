package io.github.mangi.eta.agent.terminal.files

import io.github.mangi.eta.agent.tool.requiredText
import org.json.JSONObject

internal data class FileToolExecutionResult(
    val content: String,
    val activityPayload: FileActivityPayload? = null,
)

internal object FileToolDispatcher {
    fun execute(backend: FileToolBackend, name: String, args: JSONObject): String =
        executeDetailed(backend, name, args).content

    fun executeDetailed(
        backend: FileToolBackend,
        name: String,
        args: JSONObject,
        contextWindow: Int? = null,
        readCache: FileReadCache = FileReadCache(),
        /**
         * 改文件前快照钩子（文件检查点）：write_file/edit_file 执行前调用，
         * 返回 checkpoint id 时回显到结果 JSON；返回 null 或抛异常都不阻断写入。
         */
        checkpointHook: ((toolName: String, backend: FileToolBackend, path: String) -> String?)? = null,
    ): FileToolExecutionResult {
        val operations = AgentFileOperations(backend, contextWindow = contextWindow, readCache = readCache)
        val path = if (args.has("path")) args.requiredText("path") else ""
        if ("://" in path) throw FileToolException("UNSUPPORTED_FILE_REFERENCE", "请使用已授权的文件系统路径；文档 URI 需先导入，导入路径对应副本")
        val revision = args.optString("expected_revision").takeIf(String::isNotBlank)
        return when (name) {
            "stat_file" -> {
                val raw = operations.statFile(args.requiredText("path"))
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromStatResult(JSONObject(raw)) }.getOrNull(),
                )
            }
            "read_file" -> {
                val raw = operations.readFile(
                    path = args.requiredText("path"),
                    offsetBytes = args.optLong("offset_bytes", 0),
                    maxBytes = if (args.has("max_bytes") && !args.isNull("max_bytes")) args.getInt("max_bytes") else null,
                    startLine = if (args.has("start_line") && !args.isNull("start_line")) args.getInt("start_line") else null,
                    maxLines = if (args.has("max_lines") && !args.isNull("max_lines")) args.getInt("max_lines") else null,
                    expectedRevision = revision,
                    outline = args.optBoolean("outline", false),
                    section = args.optString("section").takeIf(String::isNotBlank),
                    keyword = args.optString("keyword").takeIf(String::isNotBlank),
                    contextLines = args.optInt("context_lines", 20),
                    offsetLine = if (args.has("offset_line") && !args.isNull("offset_line")) args.getInt("offset_line") else null,
                    forceRefresh = args.optBoolean("force_refresh", false),
                )
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromReadResult(JSONObject(raw)) }.getOrNull(),
                )
            }
            "write_file" -> {
                val content = args.requiredText("content")
                val targetPath = args.requiredText("path")
                val checkpointId = snapshotBeforeWrite(checkpointHook, name, backend, targetPath)
                val raw = operations.writeFile(targetPath, content, args.optBoolean("append", false), revision)
                FileToolExecutionResult(
                    content = withCheckpointId(raw, checkpointId),
                    activityPayload = runCatching { FileActivityPayload.fromWriteResult(JSONObject(raw), content) }.getOrNull(),
                )
            }
            "edit_file" -> {
                val targetPath = args.requiredText("path")
                val checkpointId = snapshotBeforeWrite(checkpointHook, name, backend, targetPath)
                val detailed = operations.editFileDetailed(
                    path = targetPath,
                    oldText = args.requiredText("old_text"),
                    newText = args.requiredText("new_text"),
                    replaceAll = args.optBoolean("replace_all", false),
                    expectedRevision = revision,
                )
                detailed.copy(content = withCheckpointId(detailed.content, checkpointId))
            }
            "list_directory" -> {
                val raw = operations.listDirectory(path, args.optBoolean("show_hidden", false), args.optInt("limit", 80), args.optInt("offset", 0), revision)
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromListDirectoryResult(JSONObject(raw)) }.getOrNull(),
                )
            }
            "glob_files" -> {
                val pattern = args.requiredText("pattern")
                val raw = operations.globFiles(path, pattern, args.optInt("limit", 80), args.optString("cursor").takeIf(String::isNotEmpty), args.optBoolean("include_hidden", false))
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromGlobResult(JSONObject(raw), pattern) }.getOrNull(),
                )
            }
            "grep_files" -> {
                val query = args.requiredText("query")
                val glob = args.optString("glob", "**/*")
                val raw = operations.grepFiles(path, query, glob, args.optInt("limit", 50), args.optString("cursor").takeIf(String::isNotEmpty), args.optBoolean("include_hidden", false), args.optBoolean("case_sensitive", true))
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromGrepResult(JSONObject(raw), query, glob) }.getOrNull(),
                )
            }
            else -> throw FileToolException("UNKNOWN_TOOL", "未知文件工具")
        }
    }

    private fun snapshotBeforeWrite(
        checkpointHook: ((String, FileToolBackend, String) -> String?)?,
        toolName: String,
        backend: FileToolBackend,
        path: String,
    ): String? = runCatching { checkpointHook?.invoke(toolName, backend, path) }.getOrNull()

    /** 成功结果回显 checkpoint_id，模型与用户都能据此回滚；失败结果不加。 */
    private fun withCheckpointId(raw: String, checkpointId: String?): String {
        if (checkpointId.isNullOrBlank()) return raw
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
        if (!json.optBoolean("ok", false)) return raw
        return json.put("checkpoint_id", checkpointId).toString()
    }
}
