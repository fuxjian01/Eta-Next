package io.github.mangi.eta.agent.appknowledge

import android.content.Context
import java.io.File

/**
 * 应用知识运行时存储：内置 assets/app_knowledge/ 下 txt + 用户知识文件
 * （filesDir/app_knowledge/<id>.txt，成功路径自动记录/手动编辑，后者覆盖内置）。
 * 主目录写失败时自动换备用目录 noBackupFilesDir/app_knowledge 并在读取时一并合并
 * （按文件修改时间新者覆盖旧者），失败原因以人话返回，绝不静默吞掉。
 * 进程内缓存，记录成功后失效重读；读取失败一律降级为空知识，不阻断任务。
 */
internal object AppKnowledgeStore {
    private const val ASSET_DIR = "app_knowledge"

    @Volatile
    private var cached: List<AppKnowledgeEntry>? = null

    /** 记录结果：成功带落盘文件，失败带人话原因（供工具回执直接展示）。 */
    data class RecordOutcome(val file: File?, val reason: String = "")

    fun userDir(context: Context): File =
        File(appContextOf(context).filesDir, ASSET_DIR)

    /** applicationContext 拿不到时回退传入 context 本身，绝不因空指针丢目录。 */
    private fun appContextOf(context: Context): Context =
        runCatching { context.applicationContext }.getOrNull() ?: context

    /** 用户知识候选目录：主目录优先，备用目录兜底（主目录被占用/无权限时）。永不抛。 */
    fun userDirs(context: Context): List<File> {
        val appContext = appContextOf(context)
        return listOfNotNull(
            runCatching { appContext.filesDir?.let { File(it, ASSET_DIR) } }.getOrNull(),
            runCatching { appContext.noBackupFilesDir?.let { File(it, ASSET_DIR) } }.getOrNull(),
        ).distinctBy { it.absolutePath }
    }

    fun userFile(context: Context, appId: String): File =
        File(userDir(context), fileName(appId))

    private fun fileName(appId: String): String =
        "${appId.replace(Regex("[^A-Za-z0-9_-]"), "_")}.txt"

    /** 永不抛：读取失败降级为空知识由调用方人话回执，不逃逸成裸 TOOL_ERROR。 */
    fun entries(context: Context): List<AppKnowledgeEntry> {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: runCatching { load(appContextOf(context)) }
                .getOrDefault(emptyList())
                .also { cached = it }
        }
    }

    fun invalidate() {
        synchronized(this) { cached = null }
    }

    fun match(context: Context, goal: String, limit: Int = 3): List<AppKnowledgeMatcher.Match> =
        runCatching { AppKnowledgeMatcher.match(entries(context), goal, limit) }
            .getOrDefault(emptyList())

    /** 按本轮 prompt 匹配并生成提示词注入文本；无命中返回空串（不占上下文）。 */
    fun promptContextFor(context: Context, prompt: String): String =
        runCatching { AppKnowledgeDirect.promptContext(match(context, prompt, limit = 2)) }
            .getOrDefault("")

    fun find(context: Context, app: String): AppKnowledgeEntry? {
        val needle = app.trim()
        if (needle.isBlank()) return null
        val all = entries(context)
        return all.firstOrNull {
            it.id.equals(needle, ignoreCase = true) ||
                it.packageName.equals(needle, ignoreCase = true) ||
                it.name == needle ||
                it.aliases.any { alias -> alias.equals(needle, ignoreCase = true) }
        } ?: match(context, needle, limit = 1).firstOrNull()?.entry
    }

    /**
     * 记录一次成功直达/复跑到用户知识文件并覆盖内置；主目录失败自动换备用目录，
     * 全部失败返回人话原因。未知应用（知识库外）也可记录：调用方传齐 id/name/package。
     */
    fun recordSuccess(
        context: Context,
        entry: AppKnowledgeEntry,
        routeId: String,
        title: String,
        deeplinkTemplate: String?,
        pathSteps: List<String>,
        note: String,
    ): RecordOutcome = try {
        recordSuccessInternal(context, entry, routeId, title, deeplinkTemplate, pathSteps, note)
    } catch (throwable: Throwable) {
        // serialize/合并等环节异常也转人话原因，绝不逃逸成裸 TOOL_ERROR。
        RecordOutcome(null, AppKnowledgeDirect.humanReason(throwable))
    }

    private fun recordSuccessInternal(
        context: Context,
        entry: AppKnowledgeEntry,
        routeId: String,
        title: String,
        deeplinkTemplate: String?,
        pathSteps: List<String>,
        note: String,
    ): RecordOutcome {
        val updated = AppKnowledgeDirect.recordSuccess(
            entry = entry,
            routeId = routeId,
            title = title,
            deeplinkTemplate = deeplinkTemplate,
            pathSteps = pathSteps,
            note = note,
        )
        val content = AppKnowledgeParser.serialize(updated)
        val dirs = userDirs(context)
        if (dirs.isEmpty()) {
            // 原先目录为空时静默返回泛化失败，看不出是上下文/目录问题。
            return RecordOutcome(
                null,
                "拿不到应用私有目录（filesDir/noBackupFilesDir 均为空），" +
                    "知识文件无处落盘；请重启应用后重试",
            )
        }
        val reasons = mutableListOf<String>()
        for (dir in dirs) {
            val outcome = AppKnowledgeFileWriter.write(
                dir = dir,
                fileName = fileName(updated.id),
                content = content,
                expectedId = updated.id,
            )
            if (outcome.file != null) {
                invalidate()
                return RecordOutcome(outcome.file)
            }
            reasons += "${dir.absolutePath}：${outcome.reason}"
        }
        return RecordOutcome(
            file = null,
            reason = "已尝试 ${dirs.size} 个目录均写入失败（" +
                reasons.filter { it.isNotBlank() }.distinct().joinToString("；") + "）",
        )
    }

    private fun load(context: Context): List<AppKnowledgeEntry> {
        val builtin = runCatching {
            context.assets.list(ASSET_DIR).orEmpty()
                .filter { it.endsWith(".txt") }
                .mapNotNull { name ->
                    runCatching {
                        context.assets.open("$ASSET_DIR/$name").bufferedReader().use { it.readText() }
                    }.getOrNull()?.let { AppKnowledgeParser.parse(it) }
                }
        }.getOrDefault(emptyList())
        // 主/备用目录都读，按修改时间升序合并：新记录覆盖旧记录与内置。
        val userFiles = userDirs(context).flatMap { dir ->
            runCatching {
                dir.listFiles { file -> file.isFile && file.name.endsWith(".txt") }
                    .orEmpty().toList()
            }.getOrDefault(emptyList())
        }.sortedBy { it.lastModified() }
        val user = userFiles.mapNotNull { file ->
            runCatching { file.readText() }.getOrNull()
                ?.let { AppKnowledgeParser.parse(it, AppKnowledgeEntry.SOURCE_USER) }
        }
        return AppKnowledgeMatcher.merge(builtin, user)
    }
}
