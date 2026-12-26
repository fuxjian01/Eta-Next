package io.github.mangi.eta.agent.device

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.agent.model.hasUnsupportedControlCharacter
import io.github.mangi.eta.agent.terminal.TerminalPrivateStorage
import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

internal class AgentFileReferenceGateway(
    private val resolveDocumentPath: (Uri) -> String? = { null },
    private val importDocument: ((Uri) -> Resolution)? = null,
    private val rootAvailable: () -> Boolean = { RootAccess.isGranted },
    private val executeRootCommand: (String) -> BoundedRootCommandExecutor.Result,
) {
    constructor(logger: AgentLogger) : this(
        executeRootCommand = { command ->
            BoundedRootCommandExecutor(logger).use { executor ->
                executor.execute(
                    command = command,
                    timeoutMillis = VALIDATION_TIMEOUT_MS,
                    maxOutputBytes = MAX_VALIDATION_OUTPUT_BYTES,
                )
            }
        }
    )

    constructor(
        context: Context,
        logger: AgentLogger,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ) : this(
        resolveDocumentPath = { uri -> queryLocalDocumentPath(context.applicationContext, uri) },
        importDocument = { uri -> importDocumentUri(context.applicationContext, uri) },
        rootAvailable = rootAvailable,
        executeRootCommand = { command ->
            BoundedRootCommandExecutor(logger, rootAvailable).use { executor ->
                executor.execute(
                    command = command,
                    timeoutMillis = VALIDATION_TIMEOUT_MS,
                    maxOutputBytes = MAX_VALIDATION_OUTPUT_BYTES,
                )
            }
        },
    )

    fun resolveDocumentUri(
        uri: Uri,
        expectedKind: AgentFileReferenceKind,
    ): Resolution {
        val documentId = runCatching {
            if (DocumentsContract.isTreeUri(uri)) {
                DocumentsContract.getTreeDocumentId(uri)
            } else {
                DocumentsContract.getDocumentId(uri)
            }
        }.getOrNull()
        val mappedPath = documentId?.let { mapExternalStorageDocument(uri.authority, it) }
            ?: documentId?.let { mapDownloadsDocument(uri.authority, it) }
            ?: resolveDocumentPath(uri)
        val resolved = mappedPath?.let { resolveAbsolutePath(it, expectedKind) }
        if (resolved is Resolution.Success) return resolved
        if (expectedKind == AgentFileReferenceKind.File && uri.scheme == "content") {
            importDocument?.let { return it(uri) }
        }
        return resolved ?: Resolution.Failure(Error.UnsupportedDocumentProvider)
    }

    fun resolveAbsolutePath(
        rawPath: String,
        expectedKind: AgentFileReferenceKind? = null,
    ): Resolution {
        val path = rawPath
        if (
            path.isEmpty() ||
            !path.startsWith('/') ||
            path.hasUnsupportedControlCharacter()
        ) {
            return Resolution.Failure(Error.InvalidPath)
        }
        val localResult = resolveAsApp(path, expectedKind)
        if (localResult is Resolution.Success || !rootAvailable()) return localResult
        if (localResult is Resolution.Failure && localResult.error == Error.TypeMismatch) return localResult
        val result = executeRootCommand(validationCommand(path))
        if (!result.ok) {
            return Resolution.Failure(
                when {
                    result.errorCode in setOf("ROOT_UNAVAILABLE", "ROOT_REQUIRED") -> Error.RootUnavailable
                    result.timedOut -> Error.ValidationTimedOut
                    result.exitCode == EXIT_ROOT_UNAVAILABLE -> Error.RootUnavailable
                    result.exitCode == EXIT_UNSUPPORTED_TYPE -> Error.UnsupportedFileType
                    result.exitCode == EXIT_PATH_NOT_FOUND -> Error.PathNotFound
                    else -> Error.RootUnavailable
                }
            )
        }
        val outputSeparator = result.stdout.indexOf('\n')
        if (outputSeparator <= 0) return Resolution.Failure(Error.InvalidPath)
        val kind = when (result.stdout.substring(0, outputSeparator)) {
            KIND_FILE -> AgentFileReferenceKind.File
            KIND_DIRECTORY -> AgentFileReferenceKind.Directory
            else -> return Resolution.Failure(Error.UnsupportedFileType)
        }
        val canonicalPath = result.stdout.substring(outputSeparator + 1).trimEnd('\n')
        if (
            canonicalPath.isEmpty() ||
            canonicalPath.hasUnsupportedControlCharacter()
        ) {
            return Resolution.Failure(Error.InvalidPath)
        }
        if (expectedKind != null && kind != expectedKind) {
            return Resolution.Failure(Error.TypeMismatch)
        }
        return Resolution.Success(
            AgentFileReference(
                displayName = canonicalPath.substringAfterLast('/').ifBlank { canonicalPath },
                absolutePath = canonicalPath,
                kind = kind,
            )
        )
    }

    private fun resolveAsApp(path: String, expectedKind: AgentFileReferenceKind?): Resolution = try {
        val file = File(path).canonicalFile
        require(!file.path.hasUnsupportedControlCharacter())
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        val kind = when {
            attributes.isRegularFile -> AgentFileReferenceKind.File
            attributes.isDirectory -> AgentFileReferenceKind.Directory
            else -> null
        }
        when {
            kind == null -> Resolution.Failure(Error.UnsupportedFileType)
            expectedKind != null && expectedKind != kind -> Resolution.Failure(Error.TypeMismatch)
            !Files.isReadable(file.toPath()) ||
                (kind == AgentFileReferenceKind.Directory && !Files.isExecutable(file.toPath())) ->
                Resolution.Failure(Error.AccessDenied)
            else -> Resolution.Success(
                AgentFileReference(
                    displayName = file.name.ifBlank { file.path },
                    absolutePath = file.path,
                    kind = kind,
                ),
            )
        }
    } catch (_: IllegalArgumentException) {
        Resolution.Failure(Error.InvalidPath)
    } catch (_: NoSuchFileException) {
        Resolution.Failure(Error.PathNotFound)
    } catch (_: AccessDeniedException) {
        Resolution.Failure(Error.AccessDenied)
    } catch (_: SecurityException) {
        Resolution.Failure(Error.AccessDenied)
    } catch (_: IOException) {
        Resolution.Failure(Error.AccessDenied)
    }

    internal enum class Error {
        UnsupportedDocumentProvider,
        InvalidPath,
        PathNotFound,
        UnsupportedFileType,
        TypeMismatch,
        RootUnavailable,
        AccessDenied,
        ImportFailed,
        InsufficientStorage,
        ValidationTimedOut,
    }

    internal sealed interface Resolution {
        data class Success(val reference: AgentFileReference) : Resolution
        data class Failure(val error: Error) : Resolution
    }

    internal companion object {
        const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"
        const val SHARED_STORAGE_ROOT = "/storage/emulated/0"

        private const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"

        private data class DocumentMetadata(
            val displayName: String?,
            val declaredSize: Long,
        )

        internal fun importDocumentUri(context: Context, uri: Uri): Resolution {
            val workspace = TerminalPrivateStorage.workspace(context.filesDir)
            val importDirectory = File(workspace, "imports/${UUID.randomUUID()}")
            var completed = false
            return try {
                // 部分文档提供方只在回调瞬间放行临时授权；导入前主动持久化一次，失败则继续用现有临时授权。
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                val metadata = documentMetadata(context, uri)
                val displayName = safeImportName(metadata.displayName)
                if (!importDirectory.mkdirs() && !importDirectory.isDirectory) {
                    logImportFailure(context, uri, "mkdirs_failed", null)
                    return Resolution.Failure(Error.ImportFailed)
                }
                val importedFile = File(importDirectory, displayName)
                val failure = copyDocumentToFile(context, uri, importedFile, metadata.declaredSize)
                if (failure != null) {
                    logImportFailure(context, uri, "copy_failed", failure)
                    return when (failure) {
                        is BoundedFileCopy.InsufficientStorageException -> Resolution.Failure(Error.InsufficientStorage)
                        is SecurityException -> Resolution.Failure(Error.AccessDenied)
                        // 来源已被移动/删除或提供方拒绝打开该类型（如 MediaDocumentsProvider 拒开 APK）：
                        // 与「路径不存在或不再可访问」同义，给用户可执行的下一步而非笼统重试。
                        is java.io.FileNotFoundException -> Resolution.Failure(Error.PathNotFound)
                        else -> Resolution.Failure(Error.ImportFailed)
                    }
                }
                completed = true
                Resolution.Success(
                    AgentFileReference(
                        displayName = displayName,
                        absolutePath = importedFile.absolutePath,
                        kind = AgentFileReferenceKind.File,
                    ),
                )
            } catch (_: BoundedFileCopy.InsufficientStorageException) {
                Resolution.Failure(Error.InsufficientStorage)
            } catch (failure: SecurityException) {
                logImportFailure(context, uri, "security_exception", failure)
                Resolution.Failure(Error.AccessDenied)
            } catch (failure: IOException) {
                logImportFailure(context, uri, "io_exception", failure)
                Resolution.Failure(Error.ImportFailed)
            } catch (failure: RuntimeException) {
                logImportFailure(context, uri, "runtime_exception", failure)
                Resolution.Failure(Error.ImportFailed)
            } finally {
                if (!completed) importDirectory.deleteRecursively()
            }
        }

        /** 依次尝试标准输入流与文件描述符两种读取方式，任一成功即返回 null，否则返回最后一个原因。 */
        private fun copyDocumentToFile(
            context: Context,
            uri: Uri,
            target: File,
            declaredBytes: Long,
        ): Throwable? {
            val resolver = context.contentResolver
            val parent = target.parentFile ?: return IOException("Missing import directory")
            var lastFailure: Throwable? = null

            fun copyFrom(open: () -> java.io.InputStream?): Boolean {
                target.delete()
                return try {
                    val input = open() ?: return false
                    val copied = input.use { source ->
                        target.outputStream().use { output ->
                            BoundedFileCopy.copyWithStorageReserve(
                                input = source,
                                output = output,
                                targetDirectory = parent,
                                declaredBytes = declaredBytes,
                            )
                        }
                    }
                    // 提供方中途截断/返回空流时不能把残缺文件当成功导入：声明大小已知且不一致则换下一种读取方式。
                    if (declaredBytes > 0L && copied != declaredBytes) {
                        lastFailure = IOException(
                            "Imported size mismatch declared=$declaredBytes copied=$copied",
                        )
                        return false
                    }
                    true
                } catch (failure: BoundedFileCopy.InsufficientStorageException) {
                    lastFailure = failure
                    false
                } catch (failure: SecurityException) {
                    lastFailure = failure
                    false
                } catch (failure: IOException) {
                    lastFailure = failure
                    false
                } catch (failure: RuntimeException) {
                    lastFailure = failure
                    false
                }
            }

            if (copyFrom { resolver.openInputStream(uri) }) return null
            // 某些第三方文档提供方只实现 openFileDescriptor；若第一次已明确是空间不足则不再重试。
            if (lastFailure is BoundedFileCopy.InsufficientStorageException) return lastFailure
            if (copyFrom {
                    resolver.openFileDescriptor(uri, "r")?.let { descriptor ->
                        ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                    }
                }
            ) return null
            if (lastFailure is BoundedFileCopy.InsufficientStorageException) return lastFailure
            if (copyFrom {
                    resolver.openAssetFileDescriptor(uri, "r")?.let { descriptor ->
                        descriptor.createInputStream()
                    }
                }
            ) return null
            // 部分 ColorOS 文件选择器会返回 MediaDocumentsProvider 的 document:<id> URI，
            // 但该提供方无法直接打开 APK 等非媒体文件；改走 MediaStore.Files 的同 ID 条目读取。
            for (fallbackUri in mediaStoreFallbackUris(uri)) {
                if (copyFrom { resolver.openInputStream(fallbackUri) }) return null
                if (lastFailure is BoundedFileCopy.InsufficientStorageException) return lastFailure
            }
            return lastFailure ?: IOException("Document provider returned no stream")
        }

        private fun logImportFailure(
            context: Context,
            uri: Uri,
            phase: String,
            failure: Throwable?,
        ) {
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
            AndroidAgentLogger.warn(
                "File import failed phase=$phase authority=${uri.authority.orEmpty()} scheme=${uri.scheme.orEmpty()} " +
                    "mime=${mime.ifBlank { "unknown" }} errorType=${failure?.safeLogType().orEmpty()}",
            )
        }

        private fun documentMetadata(context: Context, uri: Uri): DocumentMetadata = try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIndex >= 0 && !cursor.isNull(nameIndex)) cursor.getString(nameIndex) else null
                    val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
                    DocumentMetadata(name, size)
                } else {
                    DocumentMetadata(null, -1L)
                }
            } ?: DocumentMetadata(null, -1L)
        } catch (_: RuntimeException) {
            // 元数据是可选提示；实际读取授权与剩余空间在流式拷贝时实时校验。
            DocumentMetadata(null, -1L)
        }

        internal fun safeImportName(name: String?): String {
            val cleaned = name.orEmpty()
                .map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }
                .joinToString("")
                .trim()
                .takeUnless { it.isBlank() || it == "." || it == ".." }
                ?: return "imported-file"
            // f2fs 文件名上限 255 字节：按 UTF-8 字节截断主体并保留扩展名，避免中文/emoji 长文件名写入失败。
            val dot = cleaned.lastIndexOf('.')
            val extension = if (
                dot in 1 until cleaned.length - 1 && cleaned.length - dot <= 12 &&
                cleaned.substring(0, dot).isNotBlank() &&
                cleaned.substring(0, dot).trimEnd('.', ' ').isNotEmpty()
            ) {
                cleaned.substring(dot)
            } else {
                ""
            }
            val base = (if (extension.isEmpty()) cleaned else cleaned.dropLast(extension.length))
                .trimEnd('.', ' ')
                .ifBlank { "imported-file" }
            val maxBytes = (NAME_MAX_BYTES - extension.toByteArray(Charsets.UTF_8).size).coerceAtLeast(16)
            // 按码点截断，避免把 emoji 等代理对从中间切开产生孤代理（写盘时会被替换成 ? 或直接失败）。
            val truncated = buildString {
                var used = 0
                var index = 0
                while (index < base.length) {
                    val codePoint = Character.codePointAt(base, index)
                    val charCount = Character.charCount(codePoint)
                    val segment = base.substring(index, index + charCount)
                    val bytes = segment.toByteArray(Charsets.UTF_8).size
                    if (used + bytes > maxBytes) break
                    append(segment)
                    used += bytes
                    index += charCount
                }
            }.trimEnd('.', ' ').ifBlank { "imported-file" }
            return truncated + extension
        }

        private const val NAME_MAX_BYTES = 180

        fun mapPrimaryStorageDocument(authority: String?, documentId: String): String? {
            if (authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) return null
            if (documentId.hasUnsupportedControlCharacter()) return null
            val separator = documentId.indexOf(':')
            if (separator < 0 || !documentId.substring(0, separator).equals("primary", ignoreCase = true)) {
                return null
            }
            val relativePath = documentId.substring(separator + 1)
            if (
                relativePath.startsWith('/') ||
                relativePath.split('/').any { it == "." || it == ".." }
            ) {
                return null
            }
            return if (relativePath.isEmpty()) {
                SHARED_STORAGE_ROOT
            } else {
                "$SHARED_STORAGE_ROOT/$relativePath"
            }
        }

        /**
         * 外部存储文档映射：主存储走 [mapPrimaryStorageDocument]，SD 卡/USB 等可移动卷
         * （卷 ID 形如 `1234-ABCD`）映射到 `/storage/<卷ID>/...`。
         * 此前非 primary 卷一律返回 null，文件夹选择 SD 卡目录会直接报「不支持的提供方」。
         */
        internal fun mapExternalStorageDocument(authority: String?, documentId: String): String? {
            mapPrimaryStorageDocument(authority, documentId)?.let { return it }
            if (authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) return null
            if (documentId.hasUnsupportedControlCharacter()) return null
            val separator = documentId.indexOf(':')
            if (separator <= 0) return null
            val volumeId = documentId.substring(0, separator)
            // 卷 ID 只允许字母数字与连字符，拒绝借卷 ID 做路径穿越。
            if (!volumeId.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]*"))) return null
            val relativePath = documentId.substring(separator + 1)
            if (
                relativePath.startsWith('/') ||
                relativePath.split('/').any { it == "." || it == ".." }
            ) {
                return null
            }
            val root = "/storage/$volumeId"
            return if (relativePath.isEmpty()) root else "$root/$relativePath"
        }

        /**
         * DownloadsProvider 文档映射：`raw:/storage/...` 直接还原真实路径（仅限 /storage 下且无穿越段）；
         * `msf:<id>` / 纯数字 ID 由调用方走 MediaStore 查询，这里只处理 raw 形式。
         */
        internal fun mapDownloadsDocument(authority: String?, documentId: String): String? {
            if (authority != DOWNLOADS_DOCUMENTS_AUTHORITY) return null
            if (documentId.hasUnsupportedControlCharacter()) return null
            if (!documentId.startsWith("raw:")) return null
            val path = documentId.removePrefix("raw:")
            if (!path.startsWith("/storage/")) return null
            if (path.split('/').any { it == "." || it == ".." }) return null
            return path
        }

        /**
         * 由 MediaStore 的 display name + relative_path 还原共享存储路径。
         * 名称或相对路径含穿越段、或相对路径是共享存储之外的绝对路径时拒绝，
         * 避免被污染的 MediaStore 记录把引用指向任意文件。
         */
        internal fun mediaStoreSharedPath(displayName: String?, relativePath: String?): String? {
            val name = displayName?.takeIf { it.isNotBlank() } ?: return null
            if (name.contains('/') || name.contains('\\') || name == "." || name == "..") return null
            if (name.hasUnsupportedControlCharacter()) return null
            val relative = relativePath.orEmpty().trim()
            if (relative.hasUnsupportedControlCharacter()) return null
            val directory = when {
                relative.isEmpty() -> SHARED_STORAGE_ROOT
                relative.startsWith("/") -> {
                    val trimmed = relative.trimEnd('/')
                    if (trimmed != SHARED_STORAGE_ROOT && !trimmed.startsWith("$SHARED_STORAGE_ROOT/")) {
                        return null
                    }
                    trimmed
                }
                else -> "$SHARED_STORAGE_ROOT/${relative.trimEnd('/')}"
            }
            if (directory.split('/').any { it == ".." }) return null
            return "$directory/$name"
        }

        private const val DOWNLOADS_DOCUMENTS_AUTHORITY = "com.android.providers.downloads.documents"

        private fun queryLocalDocumentPath(context: Context, uri: Uri): String? {
            // DownloadsProvider 的 msf:<id> 与 MediaDocumentsProvider 同理，用 MediaStore.Files 还原路径。
            if (uri.authority == DOWNLOADS_DOCUMENTS_AUTHORITY) {
                val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                val mediaId = documentId
                    ?.removePrefix("msf:")
                    ?.toLongOrNull()
                if (mediaId != null) {
                    queryMediaStorePathById(context, mediaId)?.let { return it }
                }
            }
            queryDataColumn(context, uri)?.let { return it }
            // ColorOS 文件选择器「最近」列表返回 media.documents/document:<id>，APK 等非媒体类型
            // 无法通过该提供方 openInputStream；先用 MediaStore.Files 把 <id> 还原成真实路径。
            resolveMediaStoreDocumentPath(context, uri)?.let { return it }
            if (
                uri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY &&
                uri.authority != MEDIA_DOCUMENTS_AUTHORITY
            ) {
                return null
            }
            val mediaUri = try {
                MediaStore.getMediaUri(context, uri)
            } catch (_: RuntimeException) {
                null
            } ?: return null
            queryDataColumn(context, mediaUri)?.let { return it }
            return resolveMediaStoreUriPath(context, mediaUri)
        }

        private fun resolveMediaStoreDocumentPath(context: Context, uri: Uri): String? {
            if (uri.authority != MEDIA_DOCUMENTS_AUTHORITY) return null
            val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
            return queryMediaStorePathById(context, mediaDocumentIdToMediaId(documentId) ?: return null)
        }

        private fun resolveMediaStoreUriPath(context: Context, mediaUri: Uri): String? {
            val id = mediaUri.lastPathSegment?.toLongOrNull() ?: return null
            return queryMediaStorePathById(context, id)
        }

        private fun mediaDocumentIdToMediaId(documentId: String): Long? =
            documentId.substringAfter(':', documentId).toLongOrNull()

        private fun mediaStoreFallbackUris(uri: Uri): List<Uri> {
            if (uri.authority != MEDIA_DOCUMENTS_AUTHORITY) return emptyList()
            val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return emptyList()
            val mediaId = mediaDocumentIdToMediaId(documentId) ?: return emptyList()
            return listOf(
                ContentUris.withAppendedId(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), mediaId),
                ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), mediaId),
            )
        }

        private fun queryMediaStorePathById(context: Context, mediaId: Long): String? {
            val projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
            )
            val selection = "${MediaStore.MediaColumns._ID} = ?"
            val args = arrayOf(mediaId.toString())
            val volumes = listOf(MediaStore.VOLUME_EXTERNAL, "external")
            for (volume in volumes) {
                val path = runCatching {
                    context.contentResolver.query(
                        MediaStore.Files.getContentUri(volume),
                        projection,
                        selection,
                        args,
                        null,
                    )?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        mediaStoreSharedPath(cursor.getString(0), cursor.getString(1))
                    }
                }.getOrNull()
                if (!path.isNullOrBlank()) return path
            }
            return null
        }

        @Suppress("DEPRECATION")
        private fun queryDataColumn(context: Context, uri: Uri): String? = try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATA),
                null,
                null,
                null,
            )?.use { cursor ->
                val dataIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (dataIndex >= 0 && cursor.moveToFirst() && !cursor.isNull(dataIndex)) {
                    // 只信任共享存储下的 DATA 路径；提供方返回的私有目录路径不直接引用，
                    // 否则会借 Root 校验把引用指向本不该读到的文件（流式导入仍可走授权读取）。
                    cursor.getString(dataIndex)?.takeIf { path ->
                        path.startsWith("/storage/") &&
                            !path.hasUnsupportedControlCharacter() &&
                            path.split('/').none { it == ".." }
                    }
                } else {
                    null
                }
            }
        } catch (_: RuntimeException) {
            // 文档提供方可以拒绝非标准列；这表示它没有可引用的本地绝对路径。
            null
        }

        private fun validationCommand(path: String): String {
            val quotedPath = shellQuote(path)
            return buildString {
                append("[ \"\$(id -u)\" = 0 ] || exit ").append(EXIT_ROOT_UNAVAILABLE).append("; ")
                append("eta_path=\$(readlink -f ").append(quotedPath).append(" 2>/dev/null) || exit ")
                append(EXIT_PATH_NOT_FOUND).append("; ")
                append("[ -n \"\$eta_path\" ] || exit ").append(EXIT_PATH_NOT_FOUND).append("; ")
                append("if [ -f \"\$eta_path\" ]; then eta_kind=").append(KIND_FILE).append("; ")
                append("elif [ -d \"\$eta_path\" ]; then eta_kind=").append(KIND_DIRECTORY).append("; ")
                append("else exit ").append(EXIT_UNSUPPORTED_TYPE).append("; fi; ")
                append("printf '%s\\n%s' \"\$eta_kind\" \"\$eta_path\"")
            }
        }

        private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        private const val KIND_FILE = "file"
        private const val KIND_DIRECTORY = "directory"
        private const val EXIT_ROOT_UNAVAILABLE = 20
        private const val EXIT_PATH_NOT_FOUND = 21
        private const val EXIT_UNSUPPORTED_TYPE = 23
        private const val VALIDATION_TIMEOUT_MS = 5_000L
        private const val MAX_VALIDATION_OUTPUT_BYTES = 8 * 1024
    }
}
