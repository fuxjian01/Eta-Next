package io.github.mangi.eta.ui.components.chat

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.deliverable.DeliverableFormat
import io.github.mangi.eta.agent.deliverable.DeliverablePayload
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 对话中的交付文件卡片：名称/类型/大小 + 打开/分享（系统 Intent）。
 * 与生图卡片同级展示在对话流，不折叠进工作过程。
 */
@Composable
internal fun DeliverableMessageCard(
    message: ToolActivityMessageUi,
    assistantOverlay: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val payload = remember(message.command) { DeliverablePayload.decode(message.command) }
    val surfaceBg = MiuixTheme.colorScheme.surfaceContainerHigh
    val titleColor = MiuixTheme.colorScheme.onSurface
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val failed = message.status == ToolActivityStatusUi.Failed ||
        message.status == ToolActivityStatusUi.Skipped ||
        payload?.errorMessage != null
    val running = message.status == ToolActivityStatusUi.Running
    val displayName = payload?.fileName?.takeIf { it.isNotBlank() }
        ?: payload?.title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.deliverable_card_default_name)
    val meta = when {
        running -> stringResource(R.string.deliverable_card_generating, payload?.formatLabel ?: "")
        failed -> payload?.errorMessage ?: message.resultSummary
            ?: stringResource(R.string.deliverable_card_failed)
        payload != null -> listOf(
            payload.formatLabel,
            DeliverablePayload.formatByteSize(payload.bytes),
            payload.displayPath,
        ).filter { it.isNotBlank() }.joinToString(" · ")
        else -> message.resultSummary.orEmpty()
    }
    val canOpen = !running && !failed && !payload?.uri.isNullOrBlank()

    fun openFile() {
        val uri = payload?.uri?.takeIf { it.isNotBlank() } ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uri), payload.mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, R.string.deliverable_card_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun shareFile() {
        val uri = payload?.uri?.takeIf { it.isNotBlank() } ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = payload.mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
            putExtra(Intent.EXTRA_TITLE, displayName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(
                Intent.createChooser(send, context.getString(R.string.deliverable_card_share_title)),
            )
        }.onFailure {
            Toast.makeText(context, R.string.deliverable_card_share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (assistantOverlay) 14.dp else 20.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = if (assistantOverlay) 276.dp else 324.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(surfaceBg)
                .then(if (canOpen) Modifier.clickable { openFile() } else Modifier)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = deliverableIcon(payload?.format, failed),
                    contentDescription = null,
                    tint = titleColor,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = titleColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            fontSize = 11.sp,
                            color = summaryColor,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (canOpen) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DeliverableActionChip(
                        icon = Icons.Rounded.OpenInNew,
                        label = stringResource(R.string.deliverable_card_open),
                        onClick = ::openFile,
                    )
                    DeliverableActionChip(
                        icon = Icons.Rounded.Share,
                        label = stringResource(R.string.deliverable_card_share),
                        onClick = ::shareFile,
                    )
                }
            }
        }
    }
}

@Composable
private fun DeliverableActionChip(icon: ImageVector, label: String, onClick: () -> Unit) {
    val titleColor = MiuixTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = titleColor, modifier = Modifier.size(15.dp))
        Text(text = label, fontSize = 12.sp, color = titleColor)
    }
}

private fun deliverableIcon(format: String?, failed: Boolean): ImageVector = when {
    failed -> Icons.Rounded.ErrorOutline
    else -> when (DeliverableFormat.from(format)) {
        DeliverableFormat.Pdf -> Icons.Rounded.PictureAsPdf
        DeliverableFormat.Csv, DeliverableFormat.Excel -> Icons.Rounded.TableChart
        DeliverableFormat.Html -> Icons.Rounded.Language
        DeliverableFormat.Image -> Icons.Rounded.Image
        else -> Icons.Rounded.Description
    }
}
