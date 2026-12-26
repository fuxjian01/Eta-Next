package io.github.mangi.eta.agent.terminal.linux

/**
* 确定性构建编排器（2.0.6）：模型只下发构建任务（项目路径/版本/签名/目标），
* 软件层状态机自动执行 预检→环境固定→编译→对齐签名→门禁校验→产物落盘，
* 全程不调模型。失败按预置规则自动处置（补依赖、换版本配对、清缓存重试上限），
* 处置不了才停下回结构化日志摘要。进度写状态文件，模型只收最终结果表，省 token。
*/
internal object BuildOrchestrator {
enum class Stage(val label: String) {
PREFLIGHT("预检"), ENVIRONMENT("环境固定"), COMPILE("编译"),
ALIGN_SIGN("对齐签名"), GATE("门禁校验"), DELIVER("产物落盘"),
}

data class Task(
val projectPath: String,
val gradleTask: String = ":app:assembleRelease",
val versionName: String = "",
val signingEnvFile: String = "signing/Next.keystore.env",
val outputDir: String = "/workspace/build-output",
)

/** 失败自动处置规则：返回处置动作名，null 表示处置不了、停下汇报。 */
fun disposition(kind: AndroidBuildChain.FailureKind, attempt: Int): String? {
if (AndroidBuildChain.shouldStopRoute(attempt)) return null
return when (kind) {
AndroidBuildChain.FailureKind.MOUNT -> "rebind-rootfs"
AndroidBuildChain.FailureKind.VERSION_MISMATCH -> "switch-version-pairing"
AndroidBuildChain.FailureKind.DEPENDENCY_MISSING -> "fetch-dependencies-online"
AndroidBuildChain.FailureKind.AAPT2_MISSING -> "pin-aapt2-override"
AndroidBuildChain.FailureKind.OTHER -> if (attempt == 0) "clean-cache-retry" else null
}
}

private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

/**
* 生成完整构建脚本：单进程内跑完全链路，阶段进度写.next-build-state，
* 结果表写.next-build-result.md，模型只读结果表验收，不参与过程。
*/
fun script(task: Task): String {
val args = AndroidBuildChain.INCREMENTAL_ARGS.joinToString(" ")
return """
set -u
PROJECT=${quote(task.projectPath)}
OUT=${quote(task.outputDir)}
STATE="${'$'}PROJECT/.next-build-state"
RESULT="${'$'}PROJECT/.next-build-result.md"
mkdir -p "${'$'}OUT"
stage() { echo "${'$'}1" > "${'$'}STATE"; echo "[build] ${'$'}1";}
fail() {
stage "FAILED:${'$'}1"
{
echo "| 阶段 | 结果 |"
echo "|---|---|"
echo "| ${'$'}1 | 失败 |"
echo "| 原因 | ${'$'}2 |"
echo "| 处置 | 已按预置规则处置仍失败，停下汇报 |"
} > "${'$'}RESULT"
echo "NEXT_BUILD_FAILED stage=${'$'}1 reason=${'$'}2"
exit 1
}
cd "${'$'}PROJECT" || fail PREFLIGHT "项目路径不存在"
stage PREFLIGHT
${AndroidBuildChain.preflightScript().replace("exit 78", "fail PREFLIGHT \"预检缺项见上\"")}
stage ENVIRONMENT
${AndroidBuildChain.environmentExports()}
[ -f ${quote(task.signingEnvFile)}] && set -a &&. ${quote(task.signingEnvFile)} && set +a
stage COMPILE
attempt=0
while:; do
if ${AndroidBuildChain.GRADLE_DIR}/bin/gradle ${task.gradleTask} $args > /tmp/next-build-compile.log 2>&1; then
break
fi
attempt=${'$'}((attempt + 1))
if [ "${'$'}attempt" -ge ${AndroidBuildChain.MAX_ROUTE_FAILURES}]; then
tail -n 30 /tmp/next-build-compile.log
fail COMPILE "编译失败已达重试上限"
fi
# 预置处置：清构建缓存重试一次，不整拷缓存、不盲重试
rm -rf "${'$'}PROJECT/.gradle" "${'$'}PROJECT/app/build"
echo "[build] 编译失败，清缓存重试 ${'$'}attempt"
done
APK=${'$'}(ls -t app/build/outputs/apk/release/*.apk 2>/dev/null | head -1)
[ -n "${'$'}APK"] || fail COMPILE "未产出 APK"
stage ALIGN_SIGN
${AndroidBuildChain.SDK_DIR}/build-tools/35.0.0/zipalign -f 4 "${'$'}APK" "${'$'}OUT/aligned.apk" || fail ALIGN_SIGN "zipalign 失败"
stage GATE
${AndroidBuildChain.SDK_DIR}/build-tools/35.0.0/apksigner verify --print-certs "${'$'}OUT/aligned.apk" > /tmp/next-build-gate.log 2>&1 || fail GATE "验签失败"
${AndroidBuildChain.SDK_DIR}/build-tools/35.0.0/zipalign -c 4 "${'$'}OUT/aligned.apk" || fail GATE "对齐校验失败"
stage DELIVER
FINAL="${'$'}OUT/${'$'}(basename "${'$'}APK")"
cp "${'$'}OUT/aligned.apk" "${'$'}FINAL"
{
echo "| 阶段 | 结果 |"
echo "|---|---|"
echo "| 预检 | 通过 |"
echo "| 编译 | 通过（重试 ${'$'}attempt 次） |"
echo "| 对齐签名 | 通过 |"
echo "| 门禁校验 | 通过 |"
echo "| 产物 | ${'$'}FINAL |"
} > "${'$'}RESULT"
stage DONE
echo "NEXT_BUILD_OK apk=${'$'}FINAL"
""".trimIndent()
}

val AGENT_GUIDANCE: String =
"构建 Android 工程用 terminal action=build 下发任务（project_path 必填，可选 gradle_task/version_name），" +
"软件层自动跑预检→环境固定→编译→对齐签名→门禁→落盘，全程不要逐步发命令、不要轮询日志；" +
"收到完成通知后用 action=build_status 读一次结果表验收。token 只用于布置任务和验收。"
}
