package io.github.mangi.eta.agent.device

import android.net.Uri
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.core.AgentLogger
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AgentFileReferenceGatewayTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun appReadableFilesAndDirectoriesNeverAskForRoot() {
        val file = temporaryFolder.newFile("report.txt").apply { writeText("ordinary file") }
        val gateway = AgentFileReferenceGateway(rootAvailable = { false }) {
            error("普通路径不应执行 Root 校验")
        }
        val result = gateway.resolveAbsolutePath(file.absolutePath, AgentFileReferenceKind.File)
            as AgentFileReferenceGateway.Resolution.Success
        assertEquals(file.canonicalPath, result.reference.absolutePath)
        assertFailure(
            AgentFileReferenceGateway.Error.TypeMismatch,
            gateway.resolveAbsolutePath(file.absolutePath, AgentFileReferenceKind.Directory),
        )
        assertTrue(gateway.resolveAbsolutePath(temporaryFolder.root.path) is AgentFileReferenceGateway.Resolution.Success)
        assertFailure(
            AgentFileReferenceGateway.Error.PathNotFound,
            gateway.resolveAbsolutePath(File(temporaryFolder.root, "missing").path),
        )
    }

    @Test
    fun documentWithNoFilesystemPathIsImportedIntoPersistentWorkspace() {
        val context = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://cloud.example/document/report")
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream("授权内容".toByteArray()))
        val gateway = AgentFileReferenceGateway(context, NoOpLogger, rootAvailable = { false })

        val result = gateway.resolveDocumentUri(uri, AgentFileReferenceKind.File)
            as AgentFileReferenceGateway.Resolution.Success
        val imported = File(result.reference.absolutePath)
        assertTrue(imported.path.startsWith(File(context.filesDir, "terminal-user/workspace/imports").path + "/"))
        assertEquals("授权内容", imported.readText())
        imported.parentFile?.deleteRecursively()
    }

    @Test
    fun importNamesCannotEscapeTheirPrivateDirectory() {
        assertEquals(".._.._secret_name", AgentFileReferenceGateway.safeImportName("../../secret\nname"))
        assertEquals("imported-file", AgentFileReferenceGateway.safeImportName(".."))
    }

    @Test
    fun mapPrimaryStorageDocument_acceptsPrimaryVolumeOnly() {
        assertEquals(
            "/storage/emulated/0/Download/report.txt",
            AgentFileReferenceGateway.mapPrimaryStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "primary:Download/report.txt",
            ),
        )
        assertEquals(
            "/storage/emulated/0",
            AgentFileReferenceGateway.mapPrimaryStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "primary:",
            ),
        )
        assertNull(
            AgentFileReferenceGateway.mapPrimaryStorageDocument(
                "com.android.providers.downloads.documents",
                "primary:Download/report.txt",
            )
        )
        assertNull(
            AgentFileReferenceGateway.mapPrimaryStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "1234-5678:report.txt",
            )
        )
    }

    @Test
    fun mapPrimaryStorageDocument_rejectsTraversalAndControlCharacters() {
        assertNull(
            AgentFileReferenceGateway.mapPrimaryStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "primary:Download/../secret",
            )
        )
        assertNull(
            AgentFileReferenceGateway.mapPrimaryStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "primary:Download/bad\nname",
            )
        )
    }

    @Test
    fun resolveAbsolutePath_returnsCanonicalFileAndDirectory() {
        val fileGateway = AgentFileReferenceGateway(rootAvailable = { true }) {
            success("file\n/storage/emulated/0/Download/report.txt")
        }
        val directoryGateway = AgentFileReferenceGateway(rootAvailable = { true }) {
            success("directory\n/data/local/tmp/project")
        }

        assertEquals(
            AgentFileReferenceGateway.Resolution.Success(
                AgentFileReference(
                    displayName = "report.txt",
                    absolutePath = "/storage/emulated/0/Download/report.txt",
                    kind = AgentFileReferenceKind.File,
                )
            ),
            fileGateway.resolveAbsolutePath(
                "/storage/emulated/0/Download/report.txt",
                AgentFileReferenceKind.File,
            ),
        )
        assertEquals(
            AgentFileReferenceGateway.Resolution.Success(
                AgentFileReference(
                    displayName = "project",
                    absolutePath = "/data/local/tmp/project",
                    kind = AgentFileReferenceKind.Directory,
                )
            ),
            directoryGateway.resolveAbsolutePath("/data/local/tmp/project"),
        )
    }

    @Test
    fun resolveAbsolutePath_mapsRootAndFilesystemFailures() {
        assertFailure(
            expected = AgentFileReferenceGateway.Error.RootUnavailable,
            result = AgentFileReferenceGateway(rootAvailable = { true }) {
                BoundedRootCommandExecutor.Result.failed("ROOT_UNAVAILABLE")
            }.resolveAbsolutePath("/data/local/tmp/file"),
        )
        assertFailure(
            expected = AgentFileReferenceGateway.Error.RootUnavailable,
            result = AgentFileReferenceGateway(rootAvailable = { true }) { failed(exitCode = 20) }
                .resolveAbsolutePath("/data/local/tmp/file"),
        )
        assertFailure(
            expected = AgentFileReferenceGateway.Error.UnsupportedFileType,
            result = AgentFileReferenceGateway(rootAvailable = { true }) { failed(exitCode = 23) }
                .resolveAbsolutePath("/data/local/tmp/socket"),
        )
        assertFailure(
            expected = AgentFileReferenceGateway.Error.PathNotFound,
            result = AgentFileReferenceGateway(rootAvailable = { true }) { failed(exitCode = 21) }
                .resolveAbsolutePath("/data/local/tmp/missing"),
        )
        assertFailure(
            expected = AgentFileReferenceGateway.Error.ValidationTimedOut,
            result = AgentFileReferenceGateway(rootAvailable = { true }) {
                failed(exitCode = -2, timedOut = true)
            }.resolveAbsolutePath("/data/local/tmp/file"),
        )
        assertEquals(
            AgentFileReferenceGateway.Resolution.Success(
                AgentFileReference(
                    displayName = "secret",
                    absolutePath = "/data/adb/secret",
                    kind = AgentFileReferenceKind.File,
                )
            ),
            AgentFileReferenceGateway(rootAvailable = { true }) {
                success("file\n/data/adb/secret")
            }.resolveAbsolutePath("/data/adb/secret"),
        )
    }

    @Test
    fun resolveAbsolutePath_rejectsInvalidInputAndTypeMismatch() {
        var executed = false
        val invalidGateway = AgentFileReferenceGateway(rootAvailable = { true }) {
            executed = true
            success("file\n/data/local/tmp/file")
        }
        assertFailure(
            expected = AgentFileReferenceGateway.Error.InvalidPath,
            result = invalidGateway.resolveAbsolutePath("relative/path"),
        )
        assertFailure(
            expected = AgentFileReferenceGateway.Error.InvalidPath,
            result = invalidGateway.resolveAbsolutePath("/data/local/tmp/bad\npath"),
        )
        assertFalse(executed)

        assertFailure(
            expected = AgentFileReferenceGateway.Error.TypeMismatch,
            result = AgentFileReferenceGateway(rootAvailable = { true }) {
                success("directory\n/data/local/tmp/project")
            }.resolveAbsolutePath("/data/local/tmp/project", AgentFileReferenceKind.File),
        )
    }

    @Test
    fun resolveAbsolutePath_shellQuotesUntrustedPath() {
        var command = ""
        val path = "/data/local/tmp/a'\$(touch pwned)"
        val gateway = AgentFileReferenceGateway(rootAvailable = { true }) { captured ->
            command = captured
            success("file\n$path")
        }

        val result = gateway.resolveAbsolutePath(path)

        assertTrue(result is AgentFileReferenceGateway.Resolution.Success)
        assertTrue(command.contains("'/data/local/tmp/a'\\''\$(touch pwned)'"))
    }

    @Test
    fun resolveDocumentUri_usesLocalPathResolvedFromMediaDocument() {
        val uri = Uri.parse(
            "content://com.android.providers.media.documents/document/image%3A24708"
        )
        val gateway = AgentFileReferenceGateway(
            rootAvailable = { true },
            resolveDocumentPath = { selectedUri ->
                assertEquals(uri, selectedUri)
                "/storage/emulated/0/Pictures/Screenshots/example.jpg"
            },
            executeRootCommand = {
                success("file\n/storage/emulated/0/Pictures/Screenshots/example.jpg")
            },
        )

        assertEquals(
            AgentFileReferenceGateway.Resolution.Success(
                AgentFileReference(
                    displayName = "example.jpg",
                    absolutePath = "/storage/emulated/0/Pictures/Screenshots/example.jpg",
                    kind = AgentFileReferenceKind.File,
                )
            ),
            gateway.resolveDocumentUri(uri, AgentFileReferenceKind.File),
        )
    }

    @Test
    fun resolveDocumentUri_rejectsProviderWithoutLocalPath() {
        val gateway = AgentFileReferenceGateway(
            rootAvailable = { true },
            resolveDocumentPath = { null },
            executeRootCommand = { error("不应执行 Root 校验") },
        )

        assertFailure(
            expected = AgentFileReferenceGateway.Error.UnsupportedDocumentProvider,
            result = gateway.resolveDocumentUri(
                Uri.parse("content://cloud.example/document/remote%3A1"),
                AgentFileReferenceKind.File,
            ),
        )
    }

    @Test
    fun mapExternalStorageDocument_mapsRemovableVolumeAndRejectsTraversal() {
        assertEquals(
            "/storage/1234-ABCD/Download/report.apk",
            AgentFileReferenceGateway.mapExternalStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "1234-ABCD:Download/report.apk",
            ),
        )
        assertEquals(
            "/storage/1234-ABCD",
            AgentFileReferenceGateway.mapExternalStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "1234-ABCD:",
            ),
        )
        assertNull(
            AgentFileReferenceGateway.mapExternalStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "1234-ABCD:Download/../secret",
            ),
        )
        assertNull(
            AgentFileReferenceGateway.mapExternalStorageDocument(
                AgentFileReferenceGateway.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                "../../etc:passwd",
            ),
        )
    }

    @Test
    fun mapDownloadsDocument_onlyAcceptsRawStoragePaths() {
        assertEquals(
            "/storage/emulated/0/Download/app.apk",
            AgentFileReferenceGateway.mapDownloadsDocument(
                "com.android.providers.downloads.documents",
                "raw:/storage/emulated/0/Download/app.apk",
            ),
        )
        assertNull(
            AgentFileReferenceGateway.mapDownloadsDocument(
                "com.android.providers.downloads.documents",
                "raw:/data/data/com.example/secret",
            ),
        )
        assertNull(
            AgentFileReferenceGateway.mapDownloadsDocument(
                "com.android.providers.downloads.documents",
                "raw:/storage/emulated/0/../secret",
            ),
        )
        assertNull(
            AgentFileReferenceGateway.mapDownloadsDocument(
                "com.android.providers.downloads.documents",
                "msf:123",
            ),
        )
    }

    @Test
    fun mediaStoreSharedPath_rejectsTraversalAndOutsideAbsolutePaths() {
        assertEquals(
            "/storage/emulated/0/Download/app.apk",
            AgentFileReferenceGateway.mediaStoreSharedPath("app.apk", "Download/"),
        )
        assertEquals(
            "/storage/emulated/0/app.apk",
            AgentFileReferenceGateway.mediaStoreSharedPath("app.apk", ""),
        )
        assertNull(AgentFileReferenceGateway.mediaStoreSharedPath("../secret", "Download/"))
        assertNull(AgentFileReferenceGateway.mediaStoreSharedPath("a/b.apk", "Download/"))
        assertNull(AgentFileReferenceGateway.mediaStoreSharedPath("app.apk", "/data/data/com.example/"))
        assertNull(AgentFileReferenceGateway.mediaStoreSharedPath("app.apk", "Download/../../secret/"))
    }

    @Test
    fun safeImportName_truncatesEmojiWithoutSplittingSurrogatePairs() {
        val name = "😀".repeat(80) + ".apk"
        val safe = AgentFileReferenceGateway.safeImportName(name)
        assertTrue(safe.endsWith(".apk"))
        assertTrue(safe.toByteArray(Charsets.UTF_8).size <= 180)
        // 不应出现孤代理：每个高代理后必须跟低代理。
        var index = 0
        while (index < safe.length) {
            val char = safe[index]
            if (char.isHighSurrogate()) {
                assertTrue(index + 1 < safe.length && safe[index + 1].isLowSurrogate())
                index += 2
            } else {
                assertFalse(char.isLowSurrogate())
                index += 1
            }
        }
        assertEquals("report.apk", AgentFileReferenceGateway.safeImportName("report .apk"))
        assertEquals("imported-file", AgentFileReferenceGateway.safeImportName("..."))
    }

    private fun assertFailure(
        expected: AgentFileReferenceGateway.Error,
        result: AgentFileReferenceGateway.Resolution,
    ) {
        assertEquals(expected, (result as AgentFileReferenceGateway.Resolution.Failure).error)
    }

    private fun success(stdout: String) = BoundedRootCommandExecutor.Result(
        exitCode = 0,
        stdout = stdout,
        stderr = "",
        timedOut = false,
        truncated = false,
    )

    private fun failed(
        exitCode: Int,
        timedOut: Boolean = false,
    ) = BoundedRootCommandExecutor.Result(
        exitCode = exitCode,
        stdout = "",
        stderr = "",
        timedOut = timedOut,
        truncated = false,
    )

    private object NoOpLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
