package io.github.mangi.eta.ui.components.chat

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 形象包校验：好包能导入，坏包（穿越/未知条目/坏文件头/版本太新）必须拦下。 */
class DollCustomStoreTest {

    private val pngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4,
    )
    private val mp4Bytes = byteArrayOf(
        0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(),
        'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(),
        'm'.code.toByte(), 0, 0, 0, 0,
    )

    private fun packBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun readPack(bytes: ByteArray): Pair<String, File> {
        val staging = Files.createTempDirectory("doll-pack-test").toFile()
        val name = DollPackCodec.readPack(ByteArrayInputStream(bytes), staging)
        return name to staging
    }

    private fun expectReject(bytes: ByteArray) {
        val staging = Files.createTempDirectory("doll-pack-bad").toFile()
        try {
            DollPackCodec.readPack(ByteArrayInputStream(bytes), staging)
            fail("坏包应被拒绝")
        } catch (expected: DollPackException) {
            // 人话报错即可
            assertTrue(expected.message!!.isNotBlank())
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test
    fun `valid pack imports name image and animations`() {
        val (name, staging) = readPack(
            packBytes(
                listOf(
                    "manifest.json" to DollCustomStore.manifestJson("小哆啦")
                        .toByteArray(Charsets.UTF_8),
                    "image.png" to pngBytes,
                    "animations/idle.mp4" to mp4Bytes,
                    "animations/working.mp4" to mp4Bytes,
                ),
            ),
        )
        assertEquals("小哆啦", name)
        assertTrue(File(staging, "image.png").isFile)
        assertTrue(File(staging, "animations/idle.mp4").isFile)
        assertTrue(File(staging, "animations/working.mp4").isFile)
        // manifest 不进正式目录
        assertFalse(File(staging, "manifest.json").exists())
        staging.deleteRecursively()
    }

    @Test
    fun `pack without image but with animations is accepted`() {
        val (name, staging) = readPack(
            packBytes(
                listOf(
                    "manifest.json" to DollCustomStore.manifestJson("")
                        .toByteArray(Charsets.UTF_8),
                    "animations/thinking.mp4" to mp4Bytes,
                ),
            ),
        )
        assertEquals("", name)
        assertNull(DollPackCodec.imageIn(staging))
        staging.deleteRecursively()
    }

    @Test
    fun `path traversal and unknown entries are rejected`() {
        val manifest = DollCustomStore.manifestJson("x").toByteArray(Charsets.UTF_8)
        expectReject(packBytes(listOf("manifest.json" to manifest, "../evil.png" to pngBytes)))
        expectReject(
            packBytes(
                listOf("manifest.json" to manifest, "animations/../../evil.mp4" to mp4Bytes),
            ),
        )
        expectReject(packBytes(listOf("manifest.json" to manifest, "readme.txt" to pngBytes)))
        expectReject(
            packBytes(
                listOf("manifest.json" to manifest, "animations/unknown.mp4" to mp4Bytes),
            ),
        )
    }

    @Test
    fun `missing or foreign manifest is rejected`() {
        expectReject(packBytes(listOf("image.png" to pngBytes)))
        expectReject(
            packBytes(
                listOf(
                    "manifest.json" to """{"format":"other","version":1,"name":"x"}"""
                        .toByteArray(Charsets.UTF_8),
                    "image.png" to pngBytes,
                ),
            ),
        )
        expectReject(
            packBytes(
                listOf(
                    "manifest.json" to
                        """{"format":"next-doll-pack","version":99,"name":"x"}"""
                            .toByteArray(Charsets.UTF_8),
                    "image.png" to pngBytes,
                ),
            ),
        )
    }

    @Test
    fun `bad headers and empty pack are rejected`() {
        val manifest = DollCustomStore.manifestJson("x").toByteArray(Charsets.UTF_8)
        // 扩展名 png 但内容不是图片
        expectReject(packBytes(listOf("manifest.json" to manifest, "image.png" to mp4Bytes)))
        // 动画不是 MP4
        expectReject(
            packBytes(
                listOf("manifest.json" to manifest, "animations/idle.mp4" to pngBytes),
            ),
        )
        // 只有 manifest、没有图片也没有动画
        expectReject(packBytes(listOf("manifest.json" to manifest)))
        // 不是 zip
        expectReject("not a zip".toByteArray(Charsets.UTF_8))
    }

    @Test
    fun `header sniffing`() {
        assertEquals("png", DollCustomStore.sniffImageExtension(pngBytes))
        assertEquals(
            "jpg",
            DollCustomStore.sniffImageExtension(
                byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0),
            ),
        )
        assertEquals(
            "webp",
            DollCustomStore.sniffImageExtension(
                "RIFFxxxxWEBP".toByteArray(Charsets.US_ASCII),
            ),
        )
        assertNull(DollCustomStore.sniffImageExtension(mp4Bytes))
        assertTrue(DollCustomStore.isMp4Header(mp4Bytes))
        assertFalse(DollCustomStore.isMp4Header(pngBytes))
    }

    @Test
    fun `manifest name escaping round trips and truncates`() {
        val json = DollCustomStore.manifestJson("a\"b\\c")
        assertEquals("a\"b\\c", DollPackCodec.parseManifest(json))
        val long = DollCustomStore.manifestJson("一二三四五六七八九十甲乙丙丁")
        assertEquals(12, DollPackCodec.parseManifest(long).length)
    }

    @Test
    fun `every doll state has a label and pack key`() {
        assertEquals(DollState.entries.size, DollCustomStore.stateLabels.size)
        DollState.entries.forEach { state ->
            assertEquals(state, DollCustomStore.stateFromKey(DollCustomStore.stateKey(state)))
        }
    }
}
