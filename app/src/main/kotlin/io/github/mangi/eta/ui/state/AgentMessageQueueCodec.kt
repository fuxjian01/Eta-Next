package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import io.github.mangi.eta.ui.model.PendingImageUi
import io.github.mangi.eta.ui.model.QueuedMessageStatus
import io.github.mangi.eta.ui.model.QueuedMessageUi
import org.json.JSONArray
import org.json.JSONObject

/**
 * 排队/插话队列的持久化编解码（纯逻辑，可单测）。
 *
 * 进程被杀时尚未发出的排队消息与在途插话不应丢失：按会话存一份 JSON，
 * 冷启动恢复为排队状态等待发出/用户手动发送。图片 dataUrl 体积过大时整条不落盘
 * （宁可只在内存中保留，也不恢复出缺图的半条消息）；文本与文件引用始终落盘。
 */
internal object AgentMessageQueueCodec {

    /** 单条队列 JSON 上限（含图片 dataUrl）；超出整条跳过落盘。 */
    const val MAX_ITEM_CHARS = 2_000_000

    /** 单会话最多持久化的队列条数，超出只保留最早的（与提交顺序一致）。 */
    const val MAX_ITEMS = 20

    fun encode(items: List<QueuedMessageUi>): String? {
        val array = JSONArray()
        items.take(MAX_ITEMS).forEach { item ->
            val json = JSONObject()
                .put("id", item.id)
                .put("content", item.content)
                .put("status", item.status.name)
                .put(
                    "images",
                    JSONArray().also { images ->
                        item.pendingImages.forEach { image ->
                            images.put(
                                JSONObject()
                                    .put("id", image.id)
                                    .put("uri", image.uri)
                                    .put("dataUrl", image.dataUrl)
                                    .put("mimeType", image.mimeType),
                            )
                        }
                    },
                )
                .put(
                    "files",
                    JSONArray().also { files ->
                        item.pendingFileReferences.forEach { file ->
                            files.put(
                                JSONObject()
                                    .put("id", file.id)
                                    .put("displayName", file.reference.displayName)
                                    .put("absolutePath", file.reference.absolutePath)
                                    .put("kind", file.reference.kind.name),
                            )
                        }
                    },
                )
            if (json.toString().length <= MAX_ITEM_CHARS) {
                array.put(json)
            }
        }
        return if (array.length() == 0) null else array.toString()
    }

    fun decode(raw: String?): List<QueuedMessageUi> {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val array = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
        val seenIds = mutableSetOf<String>()
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                val id = json.optString("id").takeIf { it.isNotBlank() } ?: continue
                if (!seenIds.add(id)) continue
                val images = json.optJSONArray("images").toImages()
                val files = json.optJSONArray("files").toFiles()
                val content = json.optString("content")
                if (content.isBlank() && images.isEmpty() && files.isEmpty()) continue
                add(
                    QueuedMessageUi(
                        id = id,
                        content = content,
                        pendingImages = images,
                        pendingFileReferences = files,
                        status = runCatching {
                            QueuedMessageStatus.valueOf(json.optString("status"))
                        }.getOrDefault(QueuedMessageStatus.QUEUED),
                    ),
                )
                if (size >= MAX_ITEMS) break
            }
        }
    }

    private fun JSONArray?.toImages(): List<PendingImageUi> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                val json = optJSONObject(index) ?: continue
                val dataUrl = json.optString("dataUrl")
                if (dataUrl.isBlank()) continue
                add(
                    PendingImageUi(
                        id = json.optString("id").ifBlank { "restored-image-$index" },
                        uri = json.optString("uri"),
                        dataUrl = dataUrl,
                        mimeType = json.optString("mimeType").ifBlank { "image/jpeg" },
                    ),
                )
            }
        }
    }

    private fun JSONArray?.toFiles(): List<PendingFileReferenceUi> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                val json = optJSONObject(index) ?: continue
                val path = json.optString("absolutePath").takeIf { it.isNotBlank() } ?: continue
                add(
                    PendingFileReferenceUi(
                        id = json.optString("id").ifBlank { "restored-file-$index" },
                        reference = AgentFileReference(
                            displayName = json.optString("displayName").ifBlank { path.substringAfterLast('/') },
                            absolutePath = path,
                            kind = runCatching {
                                AgentFileReferenceKind.valueOf(json.optString("kind"))
                            }.getOrDefault(AgentFileReferenceKind.File),
                        ),
                    ),
                )
            }
        }
    }
}
