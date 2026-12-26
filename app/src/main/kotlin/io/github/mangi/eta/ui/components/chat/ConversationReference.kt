package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.AgentFileReferencePromptCodec
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ConversationReferenceInfo
import io.github.mangi.eta.ui.model.UserMessageUi
import io.github.mangi.eta.ui.state.AgentConversationStore
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
* 引用对话：显示与存储分离。
*
* 存储/发送协议保持不变，草稿与已发送消息正文里仍是纯文本标记
* `【引用对话：标题（id=id）】`，模型看到的字节与旧版一致。
* 展示层（输入框 OutputTransformation / 用户气泡 AnnotatedString）按 id 查
* [LocalConversationReferenceIndex] 显示当前标题：改名自动跟随、重名靠 id 区分、
* 索引里查不到即已删除（灰色）。索引未提供（null，如助手浮层）时回退标记内嵌标题，
* 不误判为已删除。
*/
internal data class ParsedConversationReference(
val range: IntRange,
val embeddedTitle: String,
val conversationId: String,
)

internal data class DisplayedConversationReference(
val parsed: ParsedConversationReference,
val displayText: String,
val deleted: Boolean,
/** 展示文本（标记被替换为标题后）中的区间，供输入框点按命中判断。 */
val transformedRange: IntRange,
)

/** id 不含空白与收尾括号，避免标题里的括号把标记提前截断。 */
private val ConversationReferenceRegex = Regex("【引用对话：(.+?)（id=([^\\s）】]+)）】")

internal fun parseConversationReferences(text: String): List<ParsedConversationReference> =
ConversationReferenceRegex.findAll(text).map { match ->
ParsedConversationReference(
range = match.range,
embeddedTitle = match.groupValues[1],
conversationId = match.groupValues[2],
)
}.toList()

/** 插入标记：标题里的换行与收尾符会破坏协议，写入前抹平；展示标题以索引为准。 */
internal fun formatConversationReference(title: String, conversationId: String): String {
val safeTitle = title
.replace(Regex("""[\r\n]+"""), " ")
.replace("】", "】".let { "」"})
.trim()
.ifBlank { conversationId}
return "【引用对话：$safeTitle（id=$conversationId）】"
}

private const val MaxReferenceTitleChars = 20

internal fun truncateReferenceTitle(title: String): String =
if (title.length <= MaxReferenceTitleChars + 1) {
title
} else {
title.take(MaxReferenceTitleChars).trimEnd() + "…"
}

internal fun displayedConversationReferences(
text: String,
index: Map<String, ConversationReferenceInfo>?,
deletedLabel: String,
): List<DisplayedConversationReference> {
var shift = 0
return parseConversationReferences(text).map { parsed ->
val info = index?.get(parsed.conversationId)
val deleted = index!= null && info == null
val displayText = when {
deleted -> deletedLabel
info!= null -> truncateReferenceTitle(info.title)
else -> truncateReferenceTitle(parsed.embeddedTitle)
}
val transformedStart = parsed.range.first - shift
shift += (parsed.range.last + 1 - parsed.range.first) - displayText.length
DisplayedConversationReference(
parsed = parsed,
displayText = displayText,
deleted = deleted,
transformedRange = transformedStart until transformedStart + displayText.length,
)
}
}

/** 摘要/预览片段里把标记还原为标题，避免露出 conversationId。 */
internal fun stripConversationReferences(text: String): String =
ConversationReferenceRegex.replace(text) { it.groupValues[1]}

/**
* 编辑防护：标记是不可拆的整体。
* - 部分删除/替换标记（光标贴着标题退格、选区只覆盖一半等）→ 整段移除，不留半截；
* - 在标记内部纯插入 → 挪到标记之后，引用不被打散；
* - 选区完整覆盖标记的删除/替换、标记外的正常编辑 → 不干预（返回 null）。
* 返回修正后的全文与光标位置。
*/
internal fun guardConversationReferenceEdit(original: String, proposed: String): Pair<String, Int>? {
val tokens = parseConversationReferences(original)
if (tokens.isEmpty() || original == proposed) return null
var prefix = 0
val maxPrefix = minOf(original.length, proposed.length)
while (prefix < maxPrefix && original[prefix] == proposed[prefix]) prefix++
var suffix = 0
while (suffix < minOf(original.length, proposed.length) - prefix &&
original[original.length - 1 - suffix] == proposed[proposed.length - 1 - suffix]
) {
suffix++
}
val editStart = prefix
val editEnd = original.length - suffix
val inserted = proposed.substring(prefix, proposed.length - suffix)
val intersecting = tokens.filter { token ->
val tokenEnd = token.range.last + 1
if (editStart == editEnd) {
editStart > token.range.first && editStart < tokenEnd
} else {
editStart < tokenEnd && editEnd > token.range.first
}
}
if (intersecting.isEmpty()) return null
val first = intersecting.first()
val lastEnd = intersecting.last().range.last + 1
if (editStart <= first.range.first && editEnd >= lastEnd) return null
if (inserted.isNotEmpty() && editStart == editEnd) {
// 标记内部打字：把插入挪到标记之后，引用保持完整。
val corrected = original.substring(0, lastEnd) + inserted + original.substring(lastEnd)
return corrected to lastEnd + inserted.length
}
val keepStart = minOf(editStart, first.range.first)
val keepEnd = maxOf(editEnd, lastEnd)
val corrected = original.substring(0, keepStart) + inserted + original.substring(keepEnd)
return corrected to keepStart + inserted.length
}

internal val ConversationReferenceInputTransformation = InputTransformation {
val corrected = guardConversationReferenceEdit(
original = originalText.toString(),
proposed = asCharSequence().toString(),
)?: return@InputTransformation
revertAllChanges()
replace(0, length, corrected.first)
selection = TextRange(corrected.second.coerceIn(0, corrected.first.length))
}

/**
* 输入框展示变换：标记整体替换为当前标题（蓝色下划线），已删除为灰色。
* 全量 replace 使标记成为不可拆单元，光标无法落进标题内部；
* 底层 TextFieldState 文本不变，草稿持久化与发送协议不受影响。
*/
internal fun conversationReferenceOutputTransformation(
index: Map<String, ConversationReferenceInfo>?,
linkColor: Color,
deletedColor: Color,
deletedLabel: String,
): OutputTransformation = OutputTransformation {
val refs = displayedConversationReferences(
text = asCharSequence().toString(),
index = index,
deletedLabel = deletedLabel,
)
if (refs.isEmpty()) return@OutputTransformation
refs.asReversed().forEach { ref ->
replace(ref.parsed.range.first, ref.parsed.range.last + 1, ref.displayText)
}
refs.forEach { ref ->
addStyle(
SpanStyle(
color = if (ref.deleted) deletedColor else linkColor,
textDecoration = TextDecoration.Underline,
),
ref.transformedRange.first,
ref.transformedRange.last + 1,
)
}
}

/** 当前全部会话的引用索引；null 表示宿主未提供（回退内嵌标题，不判删除）。 */
internal val LocalConversationReferenceIndex =
compositionLocalOf<Map<String, ConversationReferenceInfo>?> { null}

/** 点击引用标题请求预览：(conversationId, 标记内嵌标题)。未提供时调用方回退直接跳转。 */
internal val LocalConversationReferencePreview =
staticCompositionLocalOf<((String, String) -> Unit)?> { null}

private data class ReferenceRecentMessage(val isUser: Boolean, val text: String)

/**
* 引用预览底部抽屉：全称标题、更新时间、最近几条消息与「跳转对话」。
* 已删除（info 为 null）只展示删除提示，无跳转入口；点抽屉外关闭。
*/
@Composable
internal fun ConversationReferencePreviewSheet(
show: Boolean,
info: ConversationReferenceInfo?,
embeddedTitle: String,
onDismiss: () -> Unit,
onJump: (String) -> Unit,
) {
val context = LocalContext.current
var recent by remember { mutableStateOf<List<ReferenceRecentMessage>>(emptyList())}
LaunchedEffect(show, info?.id) {
if (!show || info == null) return@LaunchedEffect
recent = emptyList()
// 内存中卸载的会话只剩最后一条，预览时按需从库里补最近几条；失败回退索引摘要。
recent = runCatching {
AgentConversationStore.loadRecentMessages(context, info.id).messages
.mapNotNull { message ->
when (message) {
is UserMessageUi -> ReferenceRecentMessage(
isUser = true,
text = stripConversationReferences(
AgentFileReferencePromptCodec.parse(message.content).request,
),
)
is AgentMessageUi -> ReferenceRecentMessage(
isUser = false,
text = stripConversationReferences(message.content),
)
else -> null
}
}
.filter { it.text.isNotBlank()}
.takeLast(3)
.map { it.copy(text = it.text.trim().take(240))}
}.getOrDefault(emptyList())
}

GlassBottomSheet(
show = show,
backdrop = currentGlassOverlayBackdrop(),
progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
title = stringResource(R.string.chat_conversation_ref_preview_title),
onDismissRequest = onDismiss,
) { innerPadding ->
var entered by remember { mutableStateOf(false)}
LaunchedEffect(show) { entered = show}
val alpha by animateFloatAsState(
targetValue = if (entered) 1f else 0f,
animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
label = "conversation_ref_preview_alpha",
)
val offsetY by animateDpAsState(
targetValue = if (entered) 0.dp else 16.dp,
animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
label = "conversation_ref_preview_offset",
)
val density = LocalDensity.current
val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp()} * 0.72f
Column(
modifier = Modifier
.fillMaxWidth()
.heightIn(max = maxSheetHeight)
.verticalScroll(rememberScrollState())
.padding(innerPadding)
.navigationBarsPadding()
.padding(horizontal = 20.dp, vertical = 4.dp)
.graphicsLayer {
this.alpha = alpha
translationY = offsetY.toPx()
},
) {
Text(
text = info?.title?: stringResource(R.string.chat_conversation_ref_deleted),
style = MiuixTheme.textStyles.title3.copy(fontWeight = FontWeight.SemiBold),
color = if (info == null) {
MiuixTheme.colorScheme.onSurfaceVariantSummary
} else {
MiuixTheme.colorScheme.onSurface
},
)
if (info!= null && info.updatedAtMillis > 0L) {
Spacer(modifier = Modifier.height(4.dp))
Text(
text = stringResource(
R.string.chat_conversation_ref_updated,
formatMessageTimestamp(info.updatedAtMillis),
),
style = MiuixTheme.textStyles.footnote1,
color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
)
}
Spacer(modifier = Modifier.height(16.dp))
if (info == null) {
Text(
text = stringResource(R.string.chat_conversation_ref_deleted_hint),
style = MiuixTheme.textStyles.body2,
color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
)
if (embeddedTitle.isNotBlank()) {
Spacer(modifier = Modifier.height(8.dp))
Text(
text = embeddedTitle,
style = MiuixTheme.textStyles.body2,
color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
maxLines = 2,
overflow = TextOverflow.Ellipsis,
)
}
} else {
Text(
text = stringResource(R.string.chat_conversation_ref_recent),
style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
)
Spacer(modifier = Modifier.height(8.dp))
Column(
modifier = Modifier
.fillMaxWidth()
.squircleSurface(
color = MiuixTheme.colorScheme.surfaceContainer,
cornerRadius = 16.dp,
)
.padding(horizontal = 16.dp, vertical = 12.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
val messages = recent.ifEmpty {
info.preview.takeIf { it.isNotBlank()}
?.let { listOf(ReferenceRecentMessage(isUser = false, text = it))}
.orEmpty()
}
if (messages.isEmpty()) {
Text(
text = stringResource(R.string.chat_conversation_ref_empty),
style = MiuixTheme.textStyles.body2,
color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
)
} else {
messages.forEachIndexed { index, message ->
if (index > 0) {
HorizontalDivider(
thickness = 0.5.dp,
color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.55f),
)
}
Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
Text(
text = stringResource(
if (message.isUser) {
R.string.chat_conversation_ref_role_you
} else {
R.string.chat_conversation_ref_role_assistant
},
),
style = MiuixTheme.textStyles.footnote2.copy(
fontWeight = FontWeight.Medium,
),
color = MiuixTheme.colorScheme.primary,
)
Text(
text = message.text,
style = MiuixTheme.textStyles.body2,
color = MiuixTheme.colorScheme.onSurface,
maxLines = 4,
overflow = TextOverflow.Ellipsis,
)
}
}
}
}
Spacer(modifier = Modifier.height(16.dp))
Box(
modifier = Modifier
.fillMaxWidth()
.height(48.dp)
.clip(RoundedCornerShape(16.dp))
.background(MiuixTheme.colorScheme.primary)
.clickable(role = Role.Button) { onJump(info.id)},
contentAlignment = Alignment.Center,
) {
Text(
text = stringResource(R.string.chat_conversation_ref_jump),
style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.Medium),
color = MiuixTheme.colorScheme.onPrimary,
)
}
}
Spacer(modifier = Modifier.height(20.dp))
}
}
}
