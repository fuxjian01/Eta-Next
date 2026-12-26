package io.github.mangi.eta.agent.inspect

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/**
 * 混淆映射表（R8/ProGuard mapping.txt）可选导入与类名还原。
 *
 * 最小改动选型：独立 SQLite 文件（不进 Room 主库、无迁移），只索引类名映射
 * （`原始全名 -> 混淆全名:` 行，成员行跳过）。导入流式逐行解析、单事务批量
 * 写入，几十 MB 的 mapping 也不整载内存。透视结果里 class、_class、*_class
 * 值命中混淆名时还原为原始名并保留 `<键>_obfuscated`；find_instances 传
 * 原始名时反查混淆名再检索（见 AppInspectTool）。
 */
internal class ObfuscationMappingStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    data class Info(val entryCount: Int, val sourceName: String, val importedAtMs: Long)

    data class ImportResult(val entryCount: Int, val skippedLines: Int)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE class_map (" +
                "obfuscated TEXT PRIMARY KEY, original TEXT NOT NULL, original_lower TEXT NOT NULL)",
        )
        db.execSQL("CREATE INDEX idx_class_map_original_lower ON class_map(original_lower)")
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS class_map")
        db.execSQL("DROP TABLE IF EXISTS meta")
        onCreate(db)
    }

    /** 流式导入：先清旧表再单事务批量插入，失败回滚保留旧映射。 */
    fun importMapping(input: InputStream, sourceName: String): ImportResult {
        val db = writableDatabase
        var count = 0
        var skipped = 0
        db.beginTransaction()
        try {
            db.delete("class_map", null, null)
            val stmt = db.compileStatement(
                "INSERT OR REPLACE INTO class_map(obfuscated, original, original_lower) VALUES(?,?,?)",
            )
            BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    when (val parsed = parseClassLine(line)) {
                        null -> if (line.isNotBlank() && !line.startsWith(" ") &&
                            !line.startsWith("\t") && !line.startsWith("#")
                        ) {
                            skipped++
                        }
                        else -> {
                            stmt.bindString(1, parsed.second)
                            stmt.bindString(2, parsed.first)
                            stmt.bindString(3, parsed.first.lowercase())
                            stmt.executeInsert()
                            stmt.clearBindings()
                            count++
                        }
                    }
                }
            }
            putMeta(db, KEY_SOURCE, sourceName)
            putMeta(db, KEY_IMPORTED_AT, System.currentTimeMillis().toString())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return ImportResult(count, skipped)
    }

    fun info(): Info {
        val db = readableDatabase
        val count = db.rawQuery("SELECT COUNT(*) FROM class_map", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
        return Info(
            entryCount = count,
            sourceName = getMeta(db, KEY_SOURCE).orEmpty(),
            importedAtMs = getMeta(db, KEY_IMPORTED_AT)?.toLongOrNull() ?: 0L,
        )
    }

    fun clear() {
        val db = writableDatabase
        db.delete("class_map", null, null)
        db.delete("meta", null, null)
    }

    /** 混淆全名 -> 原始全名；未导入/未命中返回 null。 */
    fun originalOf(obfuscated: String): String? {
        if (obfuscated.isBlank()) return null
        return readableDatabase.rawQuery(
            "SELECT original FROM class_map WHERE obfuscated = ? LIMIT 1",
            arrayOf(obfuscated),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }

    /**
     * 原始名检索反查混淆名：全名精确命中优先，其次原始名子串（不区分大小写）。
     * 返回 (原始名, 混淆名) 列表，上限 [limit]。
     */
    fun findByOriginal(query: String, limit: Int = 6): List<Pair<String, String>> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val db = readableDatabase
        val exact = db.rawQuery(
            "SELECT original, obfuscated FROM class_map WHERE original_lower = ? LIMIT ?",
            arrayOf(q.lowercase(), limit.toString()),
        ).use { cursor -> cursor.readPairs() }
        if (exact.isNotEmpty()) return exact
        val like = "%" + q.lowercase().replace("\\", "\\\\").replace("%", "\\%")
            .replace("_", "\\_") + "%"
        return db.rawQuery(
            "SELECT original, obfuscated FROM class_map WHERE original_lower LIKE ? ESCAPE '\\' " +
                "ORDER BY LENGTH(original) LIMIT ?",
            arrayOf(like, limit.toString()),
        ).use { cursor -> cursor.readPairs() }
    }

    /**
     * 就地还原结果 JSON 中的类名：键为 class、_class、*_class 且值命中混淆名时，
     * 值换原始名、原混淆名存入 `<键>_obfuscated`。返回还原条数。
     */
    fun restoreClassNames(root: JSONObject): Int {
        var restored = 0
        lateinit var walkObject: (JSONObject) -> Unit
        fun walkArray(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                when (val elem = arr.opt(i)) {
                    is JSONObject -> walkObject(elem)
                    is JSONArray -> walkArray(elem)
                }
            }
        }
        walkObject = { obj ->
            for (key in obj.keys().asSequence().toList()) {
                when (val value = obj.opt(key)) {
                    is JSONObject -> walkObject(value)
                    is JSONArray -> walkArray(value)
                    is String -> if (isClassKey(key)) {
                        originalOf(value)?.let { original ->
                            if (original != value) {
                                obj.put(key, original)
                                obj.put(key + "_obfuscated", value)
                                restored++
                            }
                        }
                    }
                }
            }
        }
        walkObject(root)
        return restored
    }

    private fun android.database.Cursor.readPairs(): List<Pair<String, String>> =
        buildList {
            while (moveToNext()) add(getString(0) to getString(1))
        }

    private fun putMeta(db: SQLiteDatabase, key: String, value: String) {
        db.insertWithOnConflict(
            "meta",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun getMeta(db: SQLiteDatabase, key: String): String? =
        db.rawQuery("SELECT value FROM meta WHERE key = ? LIMIT 1", arrayOf(key)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    companion object {
        private const val DB_NAME = "app_inspect_mapping.db"
        private const val DB_VERSION = 1
        private const val KEY_SOURCE = "source_name"
        private const val KEY_IMPORTED_AT = "imported_at_ms"

        fun isClassKey(key: String): Boolean {
            val lower = key.lowercase()
            return lower == "class" || lower == "_class" || lower.endsWith("_class")
        }

        /**
         * 解析 mapping.txt 类行：`com.example.Foo -> a.b.c:` 返回 (原始, 混淆)；
         * 成员行（缩进）、注释、空行返回 null。原始名与混淆名相同也保留，
         * 还原时同名跳过不加 _obfuscated。
         */
        fun parseClassLine(line: String): Pair<String, String>? {
            if (line.isEmpty() || line[0] == ' ' || line[0] == '\t' || line[0] == '#') {
                return null
            }
            val arrow = line.indexOf(" -> ")
            if (arrow <= 0) return null
            val original = line.substring(0, arrow).trim()
            var obfuscated = line.substring(arrow + 4).trim()
            if (!obfuscated.endsWith(":")) return null
            obfuscated = obfuscated.dropLast(1).trim()
            if (original.isEmpty() || obfuscated.isEmpty()) return null
            if (original.any { it.isWhitespace() } || obfuscated.any { it.isWhitespace() }) {
                return null
            }
            return original to obfuscated
        }
    }
}
