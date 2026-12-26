package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.review.AnswerReviewReport
import io.github.mangi.eta.agent.review.AnswerReviewStore
import io.github.mangi.eta.ui.components.chat.AnswerReviewSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 回答审查详情（1.3.2）：开关在母选项行；消息内审查结果已以尾注显示在
 * 任务回答下方，这里再展示最近一份报告的原生区块，方便回看。
 */
@Composable
internal fun AnswerReviewSettingsRows() {
    val context = LocalContext.current
    var latest by remember { mutableStateOf<AnswerReviewReport?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        latest = withContext(Dispatchers.IO) {
            AnswerReviewStore.list(AnswerReviewStore.rootDir(context.filesDir))
                .firstOrNull()
        }
        loaded = true
    }
    Text(
        text = "审查结果显示在任务回答下方；纯聊天不审。关掉母开关后不再审查、也不再显示标注。",
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
    when {
        !loaded -> Text(
            text = "正在读取最近审查报告…",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        latest == null -> Text(
            text = "暂无审查报告。完成一次任务类回答后，这里会显示最近一份。",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        latest!!.issues.isEmpty() -> Text(
            text = "最近一次审查通过，未发现问题。",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        else -> AnswerReviewSection(
            report = latest,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}
