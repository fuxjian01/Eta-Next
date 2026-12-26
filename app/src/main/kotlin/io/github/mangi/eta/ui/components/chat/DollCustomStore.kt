package io.github.mangi.eta.ui.components.chat

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Next 形象自助更换（2.1.9 子任务 D）：自定义形象图 / 各状态动画的本地存储与形象包编解码。
 *
 * 存储布局（filesDir/doll_custom/，不申请任何新权限）：
 * - image.png|jpg|webp：形象图（选图 / AI 生图）。存在时各状态默认显示这张图，
 *   单独换过动画的状态播动画；选图/AI 生图会清掉已有自定义动画，保证新图立刻生效。
 * - animations/<状态名小写>.mp4：逐状态自定义动画，优先于形象图与默认素材。
 * - 名字不在这里存：与长按改名同源，读写 AppearanceSettings.dollName。
 *
 * 形象包（zip）：manifest.json（format/version/name）+ 可选 image.* +
 * animations/<状态>.mp4。导入先全量校验落暂存目录、再整体替换，坏包不动现有形象。
 */
internal object DollCustomStore {

    const val PACK_FORMAT = "next-doll-pack"
    const val PACK_VERSION = 1
    const val MAX_IMAGE_BYTES = 12L * 1024 * 1024
    const val MAX_ANIMATION_BYTES = 24L * 1024 * 1024
    const val MAX_PACK_BYTES = 128L * 1024 * 1024
    const val MAX_PACK_ENTRIES = 24
    const val TUTORIAL_ENTRY = "制作教程.md"

    /** 每次自定义形象变更后自增，玩偶覆盖层与设置页据此刷新。 */
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun bumpRevision() {
        _revision.value += 1
    }

    /** 各状态的中文名（设置页逐行展示，顺序即展示顺序）。 */
    val stateLabels: List<Pair<DollState, String>> = listOf(
        DollState.Idle to "待机眨眼",
        DollState.Scratch to "挠头",
        DollState.Breathing to "等待回复",
        DollState.Thinking to "思考",
        DollState.Working to "工作中",
        DollState.Magic to "施展魔法",
        DollState.Frustrated to "任务失败",
        DollState.Success to "任务完成",
        DollState.Sleepy to "犯困",
        DollState.LookAround to "张望",
        DollState.Stretch to "伸懒腰",
        DollState.Magnifier to "放大镜",
        DollState.Spin to "转圈",
        DollState.Heart to "比心",
        DollState.Bow to "鞠躬",
        DollState.Pocket to "掏口袋",
    )

    fun stateKey(state: DollState): String = state.name.lowercase()

    fun stateFromKey(key: String): DollState? =
        DollState.entries.firstOrNull { stateKey(it) == key }

    fun rootDir(context: Context): File = File(context.filesDir, "doll_custom")

    private fun animationsDir(context: Context): File = File(rootDir(context), "animations")

    /** 当前形象图文件（无则 null）。 */
    fun imageFile(context: Context): File? =
        listOf("png", "jpg", "webp")
            .map { File(rootDir(context), "image.$it") }
            .firstOrNull { it.isFile && it.length() > 0 }

    /** 某状态的自定义动画文件（无则 null）。 */
    fun animationFile(context: Context, state: DollState): File? =
        File(animationsDir(context), "${stateKey(state)}.mp4")
            .takeIf { it.isFile && it.length() > 0 }

    fun hasAnyCustom(context: Context): Boolean =
        imageFile(context) != null ||
            DollState.entries.any { animationFile(context, it) != null }

    // ---------- 格式嗅探（纯函数，可单测） ----------

    /** 按文件头识别图片类型，返回扩展名（png/jpg/webp），不认识返回 null。 */
    fun sniffImageExtension(header: ByteArray): String? {
        fun bytes(vararg values: Int): Boolean =
            header.size >= values.size &&
                values.indices.all { header[it] == values[it].toByte() }
        return when {
            bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "png"
            bytes(0xFF, 0xD8, 0xFF) -> "jpg"
            header.size >= 12 &&
                header.copyOfRange(0, 4).decodeToString() == "RIFF" &&
                header.copyOfRange(8, 12).decodeToString() == "WEBP" -> "webp"
            else -> null
        }
    }

    /** MP4 文件头校验：前 4 字节为 box 长度、4..8 为 ftyp。 */
    fun isMp4Header(header: ByteArray): Boolean =
        header.size >= 12 && header.copyOfRange(4, 8).decodeToString() == "ftyp"

    private fun readHeader(file: File, count: Int = 16): ByteArray =
        file.inputStream().use { input ->
            val buffer = ByteArray(count)
            var read = 0
            while (read < count) {
                val n = input.read(buffer, read, count - read)
                if (n < 0) break
                read += n
            }
            buffer.copyOf(read)
        }

    /** 图片文件校验：大小、文件头、能解出尺寸。返回扩展名，失败抛人话异常。 */
    fun validateImageFile(file: File): String {
        if (!file.isFile || file.length() == 0L) throw DollPackException("这张图片是空的，换一张试试")
        if (file.length() > MAX_IMAGE_BYTES) throw DollPackException("图片太大了（超过 12MB），换一张小一点的")
        val extension = sniffImageExtension(readHeader(file))
            ?: throw DollPackException("这不是支持的图片格式，请选 PNG、JPG 或 WebP 图片")
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth < 16 || options.outHeight < 16 ||
            options.outWidth > 8192 || options.outHeight > 8192
        ) {
            throw DollPackException("这张图片读不出来或尺寸不对，换一张试试")
        }
        return extension
    }

    /** 动画文件校验：大小、MP4 文件头、能读出时长与画面尺寸。失败抛人话异常。 */
    fun validateAnimationFile(file: File) {
        if (!file.isFile || file.length() == 0L) throw DollPackException("这个视频是空的，换一个试试")
        if (file.length() > MAX_ANIMATION_BYTES) {
            throw DollPackException("视频太大了（超过 24MB），请压缩或截短后再导入")
        }
        if (!isMp4Header(readHeader(file))) {
            throw DollPackException("只支持 MP4 视频，请先把动画转成 MP4 再导入")
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            if (durationMs < 200 || width <= 0 || height <= 0) {
                throw DollPackException("这个 MP4 读不出来（可能已损坏），换一个试试")
            }
            if (durationMs > 60_000) {
                throw DollPackException("动画太长了（超过 60 秒），请截短后再导入")
            }
        } catch (error: DollPackException) {
            throw error
        } catch (error: Exception) {
            throw DollPackException("这个 MP4 读不出来（可能已损坏），换一个试试")
        } finally {
            runCatching { retriever.release() }
        }
    }

    // ---------- 写入（调用方在 IO 线程） ----------

    private fun copyUriToTemp(context: Context, uri: Uri, maxBytes: Long, tooBig: String): File {
        val temp = File(context.cacheDir, "doll_import_${System.nanoTime()}.tmp")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw DollPackException("打不开这个文件，重新选一次试试")
            input.use { source ->
                temp.outputStream().use { sink -> copyWithLimit(source, sink, maxBytes, tooBig) }
            }
            return temp
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }

    private fun copyWithLimit(
        source: InputStream,
        sink: OutputStream,
        maxBytes: Long,
        tooBigMessage: String,
    ): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = source.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw DollPackException(tooBigMessage)
            sink.write(buffer, 0, n)
        }
        return total
    }

    /** 选图换形象：校验后落盘，并清掉已有自定义动画让新图立刻生效。 */
    fun importImageFromUri(context: Context, uri: Uri) {
        val temp = copyUriToTemp(
            context, uri, MAX_IMAGE_BYTES, "图片太大了（超过 12MB），换一张小一点的",
        )
        try {
            installImageFile(context, temp)
        } finally {
            temp.delete()
        }
    }

    /** AI 生图换形象：校验生成字节后落盘，同样清掉已有自定义动画。 */
    fun importImageBytes(context: Context, bytes: ByteArray) {
        if (bytes.size > MAX_IMAGE_BYTES) throw DollPackException("生成的图片太大了，再生成一次试试")
        val temp = File(context.cacheDir, "doll_ai_${System.nanoTime()}.tmp")
        try {
            temp.writeBytes(bytes)
            installImageFile(context, temp)
        } finally {
            temp.delete()
        }
    }

    private fun installImageFile(context: Context, source: File) {
        val extension = validateImageFile(source)
        val root = rootDir(context).apply { mkdirs() }
        // 先写临时名再改名，避免半截文件被覆盖层读到。
        val staging = File(root, "image.$extension.new")
        source.inputStream().use { input ->
            staging.outputStream().use { output -> input.copyTo(output) }
        }
        listOf("png", "jpg", "webp").forEach { File(root, "image.$it").delete() }
        check(staging.renameTo(File(root, "image.$extension"))) { "形象图保存失败" }
        animationsDir(context).deleteRecursively()
        bumpRevision()
    }

    /** 逐状态导入动画：校验通过才替换该状态，失败不动现有动画。 */
    fun importAnimationFromUri(context: Context, state: DollState, uri: Uri) {
        val temp = copyUriToTemp(
            context, uri, MAX_ANIMATION_BYTES, "视频太大了（超过 24MB），请压缩或截短后再导入",
        )
        try {
            validateAnimationFile(temp)
            val dir = animationsDir(context).apply { mkdirs() }
            val staging = File(dir, "${stateKey(state)}.mp4.new")
            temp.inputStream().use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            val target = File(dir, "${stateKey(state)}.mp4")
            target.delete()
            check(staging.renameTo(target)) { "动画保存失败" }
            bumpRevision()
        } finally {
            temp.delete()
        }
    }

    /** 恢复单个状态默认（删自定义动画；有形象图时回到形象图）。 */
    fun clearAnimation(context: Context, state: DollState) {
        File(animationsDir(context), "${stateKey(state)}.mp4").delete()
        bumpRevision()
    }

    /** 恢复默认形象：清形象图与全部自定义动画（名字由调用方同源清掉）。 */
    fun clearAll(context: Context) {
        rootDir(context).deleteRecursively()
        bumpRevision()
    }

    // ---------- 形象包导入导出 ----------

    /**
     * 导出当前生效形象为形象包：形象图（自定义图，或默认待机静帧）、
     * 每个状态的动画（自定义优先，否则默认素材）、当前名字。
     */
    fun exportPack(context: Context, name: String, output: OutputStream) {
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifestJson(name).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            // 制作教程随包导出，照着换素材再导入即可（导入时忽略此文件）。
            zip.putNextEntry(ZipEntry(TUTORIAL_ENTRY))
            zip.write(tutorialMarkdown(name).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            val customImage = imageFile(context)
            if (customImage != null) {
                zip.putNextEntry(ZipEntry("image.${customImage.extension.lowercase()}"))
                customImage.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            } else {
                zip.putNextEntry(ZipEntry("image.png"))
                context.assets.open(DollState.Idle.posterPath).use { it.copyTo(zip) }
                zip.closeEntry()
            }
            for (state in DollState.entries) {
                zip.putNextEntry(ZipEntry("animations/${stateKey(state)}.mp4"))
                val custom = animationFile(context, state)
                if (custom != null) {
                    custom.inputStream().use { it.copyTo(zip) }
                } else {
                    context.assets.open(state.assetPath).use { it.copyTo(zip) }
                }
                zip.closeEntry()
            }
        }
    }

    /**
     * 导入形象包：白名单条目、全量校验（防路径穿越/超大/坏图坏视频），
     * 全部通过才整体替换现有自定义形象；返回包内名字（调用方写入 dollName）。
     * 任何一步失败都抛人话异常且不改动现有形象。
     */
    fun importPack(context: Context, uri: Uri): String {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw DollPackException("打不开这个文件，重新选一次试试")
        return input.use { importPackFromStream(context, it) }
    }

    internal fun importPackFromStream(context: Context, input: InputStream): String {
        val staging = File(context.cacheDir, "doll_pack_${System.nanoTime()}").apply { mkdirs() }
        try {
            val name = DollPackCodec.readPack(input, staging)
            // 内容级校验（图片可解、视频可播），坏包在此拦下。
            DollPackCodec.imageIn(staging)?.let { validateImageFile(it) }
            DollState.entries.forEach { state ->
                File(File(staging, "animations"), "${stateKey(state)}.mp4")
                    .takeIf { it.isFile }
                    ?.let { validateAnimationFile(it) }
            }
            // 整体替换：旧目录先挪开，新目录就位后删旧；失败尽量还原。
            val root = rootDir(context)
            val backup = File(context.filesDir, "doll_custom_backup_${System.nanoTime()}")
            val hadRoot = root.exists()
            if (hadRoot && !root.renameTo(backup)) {
                throw DollPackException("导入失败：现有形象挪不开，再试一次")
            }
            if (!staging.renameTo(root)) {
                // cache 与 files 可能跨文件系统：回退拷贝。
                val copied = runCatching {
                    staging.copyRecursively(root, overwrite = true)
                    true
                }.getOrDefault(false)
                if (!copied) {
                    root.deleteRecursively()
                    if (hadRoot) backup.renameTo(root)
                    throw DollPackException("导入失败：形象包写不进去，再试一次")
                }
            }
            backup.deleteRecursively()
            bumpRevision()
            return name
        } finally {
            staging.deleteRecursively()
        }
    }

    /** 形象包内制作教程：格式/大小/命名/导入步骤，与校验上限保持一致。 */
    internal fun tutorialMarkdown(name: String): String {
        val states = stateLabels.joinToString("\n") { (state, label) ->
            "| animations/${stateKey(state)}.mp4 | $label |"
        }
        return """
        # Next 形象包制作教程

        这是「${name.ifBlank { "Next" }}」的形象包。把里面的图片/动画换成你自己的，
        重新打包成 zip，再到 Next「设置 → 外观与主题 → 更换形象 → 导入形象包」导入即可。

        ## 包里有什么

        | 文件 | 说明 |
        | --- | --- |
        | manifest.json | 说明文件（名字在这里改，format/version 不要动） |
        | image.png（或 .jpg/.webp） | 形象图，各状态没单独动画时显示它 |
        | animations/*.mp4 | 每个状态的动画，优先于形象图 |
        | 制作教程.md | 本文件，导入时自动忽略，可删 |

        ## 动画视频要求

        - 格式：MP4（H.264 编码最稳），只认 MP4，MOV/WebM/GIF 请先转 MP4。
        - 尺寸：1:1 正方形，推荐 720×720；主体居中、四周留少量边距（圆圈会裁边）。
        - 时长：推荐 3 秒、首尾无缝循环；太长会显得拖沓。
        - 背景：纯白背景（与圆圈底色一致，边缘不露馅）；不要文字、水印、边框。
        - 声音：无声即可，带音轨也会被忽略。
        - 大小：单个动画不超过 24MB，整包不超过 128MB；超了先压缩/截短。
        - 动作：起止姿势一致才能无缝循环；待机类动作幅度小一点，不吵。

        ## 形象图要求

        - 格式：PNG / JPG / WebP；1:1 正方形，推荐 720×720 以上。
        - 大小：不超过 12MB；纯白背景、主体居中占画面约 85%。

        ## 状态动画对照表

        | 文件 | 状态 |
        | --- | --- |
        $states

        不想换的状态可以删掉对应 mp4，导入后该状态回落默认素材；
        也可以只留 image 图片、删光 animations，全部状态显示同一张图。

        ## 重新打包

        1. 保持上面的文件名与 animations 文件夹结构不变，不要多套一层文件夹。
        2. manifest.json 里 name 改成你想要的名字（最多 12 字）。
        3. 全选文件压成 zip（不要用 rar/7z），在 Next 里导入这个 zip。
        4. 导入会先全量校验，坏包不会动现有形象；想留备份先导出一份旧包。
        """.trimIndent() + "\n"
    }

    internal fun manifestJson(name: String): String =
        """{"format":"$PACK_FORMAT","version":$PACK_VERSION,"name":"${escapeJson(name.trim().take(12))}"}"""

    private fun escapeJson(value: String): String = buildString {
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
            }
        }
    }
}

internal class DollPackException(message: String) : Exception(message)

/**
 * 形象包 zip 编解码（纯 JVM，可单测）：只认白名单条目，
 * 拒绝路径穿越、未知条目、重复条目与超限体积。
 */
internal object DollPackCodec {

    private val imageEntry = Regex("""image\.(png|jpg|webp)""")
    private val animationEntry = Regex("""animations/([a-z]+)\.mp4""")

    fun imageIn(dir: File): File? =
        listOf("png", "jpg", "webp")
            .map { File(dir, "image.$it") }
            .firstOrNull { it.isFile }

    /**
     * 把形象包解到 [staging]（布局与 doll_custom 一致），返回包内名字。
     * 只做结构与文件头校验；图片/视频内容校验由调用方在替换前完成。
     */
    fun readPack(input: InputStream, staging: File): String {
        staging.mkdirs()
        val animations = File(staging, "animations").apply { mkdirs() }
        val seen = mutableSetOf<String>()
        var totalBytes = 0L
        var entryCount = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount += 1
                if (entryCount > DollCustomStore.MAX_PACK_ENTRIES) throw DollPackException("这不是 Next 形象包（文件太多）")
                val entryName = entry.name.replace('\\', '/')
                if (entry.isDirectory) {
                    if (entryName != "animations/") {
                        throw DollPackException("这不是 Next 形象包（多了不认识的文件夹）")
                    }
                    continue
                }
                if (!seen.add(entryName)) {
                    throw DollPackException("形象包坏了（有重复文件），重新导出一份试试")
                }
                val (target, limit, tooBig) = when {
                    entryName == DollCustomStore.TUTORIAL_ENTRY -> Triple(
                        File(staging, DollCustomStore.TUTORIAL_ENTRY), 256L * 1024,
                        "形象包坏了（教程文件太大）",
                    )
                    entryName == "manifest.json" -> Triple(
                        File(staging, "manifest.json"), 64L * 1024, "形象包坏了（说明文件太大）",
                    )
                    imageEntry.matches(entryName) -> Triple(
                        File(staging, entryName),
                        DollCustomStore.MAX_IMAGE_BYTES,
                        "形象包里的图片太大了（超过 12MB）",
                    )
                    animationEntry.matches(entryName) -> {
                        val key = animationEntry.matchEntire(entryName)!!.groupValues[1]
                        if (DollCustomStore.stateFromKey(key) == null) {
                            throw DollPackException("这不是 Next 形象包（有不认识的动画）")
                        }
                        Triple(
                            File(animations, "$key.mp4"),
                            DollCustomStore.MAX_ANIMATION_BYTES,
                            "形象包里有动画太大了（超过 24MB）",
                        )
                    }
                    else -> throw DollPackException("这不是 Next 形象包（多了不认识的文件）")
                }
                target.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var entryBytes = 0L
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        entryBytes += n
                        totalBytes += n
                        if (entryBytes > limit) throw DollPackException(tooBig)
                        if (totalBytes > DollCustomStore.MAX_PACK_BYTES) {
                            throw DollPackException("形象包太大了（超过 128MB）")
                        }
                        sink.write(buffer, 0, n)
                    }
                }
                zip.closeEntry()
            }
        }
        val manifestFile = File(staging, "manifest.json")
        if (!manifestFile.isFile) {
            throw DollPackException("这不是 Next 形象包（缺说明文件），请导入导出的形象包 zip")
        }
        val name = parseManifest(manifestFile.readText(Charsets.UTF_8))
        // 文件头校验：扩展名与内容对不上也算坏包。
        imageIn(staging)?.let { image ->
            val sniffed = DollCustomStore.sniffImageExtension(readHeader(image))
            if (sniffed != image.extension.lowercase()) {
                throw DollPackException("形象包里的图片坏了，重新导出一份试试")
            }
        }
        animations.listFiles()?.forEach { animation ->
            if (!DollCustomStore.isMp4Header(readHeader(animation))) {
                throw DollPackException("形象包里有动画不是 MP4 或已损坏")
            }
        }
        if (imageIn(staging) == null && animations.listFiles().isNullOrEmpty()) {
            throw DollPackException("形象包里既没有图片也没有动画，换一个试试")
        }
        // manifest 不进正式目录，避免和形象文件混在一起。
        manifestFile.delete()
        File(staging, DollCustomStore.TUTORIAL_ENTRY).delete()
        return name
    }

    /** 解析 manifest 并校验 format/version，返回名字（截断 12 字，与改名同口径）。 */
    fun parseManifest(json: String): String {
        val format = jsonStringField(json, "format")
        if (format != DollCustomStore.PACK_FORMAT) {
            throw DollPackException("这不是 Next 形象包，请导入导出的形象包 zip")
        }
        val version = Regex(""""version"\s*:\s*(\d+)""").find(json)?.groupValues?.get(1)?.toIntOrNull()
        if (version == null || version > DollCustomStore.PACK_VERSION) {
            throw DollPackException("这个形象包版本太新，先升级 Next 再导入")
        }
        return (jsonStringField(json, "name") ?: "").trim().take(12)
    }

    private fun jsonStringField(json: String, field: String): String? {
        val match = Regex(""""$field"\s*:\s*"((?:\\.|[^"\\])*)"""").find(json) ?: return null
        return unescapeJson(match.groupValues[1])
    }

    private fun unescapeJson(value: String): String {
        val result = StringBuilder()
        var i = 0
        while (i < value.length) {
            val char = value[i]
            if (char == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    'n' -> { result.append('\n'); i += 2 }
                    'r' -> { result.append('\r'); i += 2 }
                    't' -> { result.append('\t'); i += 2 }
                    'u' -> {
                        val hex = value.substring(i + 2, minOf(i + 6, value.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) {
                            result.append(code.toChar()); i += 6
                        } else {
                            result.append(next); i += 2
                        }
                    }
                    else -> { result.append(next); i += 2 }
                }
            } else {
                result.append(char); i += 1
            }
        }
        return result.toString()
    }

    private fun readHeader(file: File, count: Int = 16): ByteArray =
        file.inputStream().use { input ->
            val buffer = ByteArray(count)
            var read = 0
            while (read < count) {
                val n = input.read(buffer, read, count - read)
                if (n < 0) break
                read += n
            }
            buffer.copyOf(read)
        }
}
