package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.taskinsurance.TaskInsuranceCheckpoint
import io.github.mangi.eta.agent.taskinsurance.TaskInsuranceRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 任务保险续跑入口：崩溃/被杀/停止后回到会话，顶部横幅提示未完成任务。
 * 点「继续任务」等价于用户说「继续」，运行时凭检查点断点续跑；点「忽略」清检查点。
 * 任务运行中或设置关闭时不展示。
 */
@Composable
internal fun TaskInsuranceBanner(
    conversationId: String?,
    isStreaming: Boolean,
    onContinue: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (conversationId.isNullOrBlank() || isStreaming) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dismissed by remember(conversationId) { mutableStateOf(false) }
    val checkpoint by produceState<TaskInsuranceCheckpoint?>(
        initialValue = null,
        conversationId,
        isStreaming,
    ) {
        value = withContext(Dispatchers.IO) {
            TaskInsuranceRecorder.loadResumable(context, conversationId)
                ?.takeIf { it.toolCount > 0 }
        }
    }
    val current = checkpoint ?: return
    if (dismissed) return
    val colors = MiuixTheme.colorScheme
    val continuePrompt = stringResource(R.string.task_insurance_continue_prompt)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = colors.surfaceContainer, cornerRadius = 14.dp)
            .squircleBorder(
                width = 0.5.dp,
                color = colors.outline.copy(alpha = 0.35f),
                cornerRadius = 14.dp,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Shield,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = colors.primary,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.task_insurance_banner_title),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = current.goal,
                fontSize = 11.5.sp,
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.task_insurance_banner_summary,
                    current.completedSteps.size,
                ),
                fontSize = 11.5.sp,
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            text = stringResource(R.string.task_insurance_dismiss),
            onClick = {
                dismissed = true
                scope.launch(Dispatchers.IO) {
                    TaskInsuranceRecorder.dismiss(context, conversationId)
                }
            },
            minHeight = 36.dp,
            textStyle = MiuixTheme.textStyles.body2,
        )
        TextButton(
            text = stringResource(R.string.task_insurance_continue),
            onClick = {
                dismissed = true
                onContinue(continuePrompt)
            },
            colors = ButtonDefaults.textButtonColorsPrimary(),
            minHeight = 36.dp,
            textStyle = MiuixTheme.textStyles.body2,
        )
    }
}
