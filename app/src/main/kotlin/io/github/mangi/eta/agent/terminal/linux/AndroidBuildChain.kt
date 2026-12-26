package io.github.mangi.eta.agent.terminal.linux

/**
* Android 构建链路固定配置（2.0.6）。
*
* 背景：手机上构建曾因 chroot 挂载表缺 `/`（Mount point not found）、Gradle/JDK 版本不配、
* 依赖缓存不全、aapt2 缺失反复试错约 9 分钟。借鉴 AiCode 预打包容器「路径固定、开箱可用」
* 的思路（GPL-3.0，仅思路，未复制代码）：构建默认走 root chroot，工具链路径与版本配对写死，
* 构建前一次预检列清缺项，同一路线失败两次止损，缓存保热走增量。
*/
internal object AndroidBuildChain {
// 固定工具链根目录（chroot 内路径）；所有构建命令只认这一套，不再现找现猜。
const val ROOT = "/opt/next-build"
const val JDK_DIR = "$ROOT/jdk"
const val GRADLE_DIR = "$ROOT/gradle"
const val SDK_DIR = "$ROOT/android-sdk"
const val GRADLE_USER_HOME = "$ROOT/gradle-home"
const val MAVEN_CACHE = "$ROOT/m2repo"
const val AAPT2 = "$SDK_DIR/build-tools/35.0.0/aapt2"

/** 同一构建路线最多失败次数；达到即停，换备用路线或汇报，禁止盲重试。 */
const val MAX_ROUTE_FAILURES = 2

/** 增量构建参数：守护进程 + 并行 + 构建缓存，缓存目录固定保热，不整拷缓存。 */
val INCREMENTAL_ARGS = listOf(
"--daemon", "--parallel", "--build-cache",
"--no-configuration-cache", "--console=plain",
"-Pandroid.aapt2FromMavenOverride=$AAPT2",
)

/**
* Gradle 与 AGP 版本配对：AGP 8.x 不兼容 Gradle 9.6+（InternalProblems 已移除），
* 须用 Gradle 8.14；AGP 9.x 用 Gradle 9.x。返回推荐 Gradle 大版本，null 表示未知组合需预检报告。
*/
fun recommendedGradleMajor(agpVersion: String): Int? {
val major = agpVersion.substringBefore('.').toIntOrNull()?: return null
return when (major) {
in 1..8 -> 8
9 -> 9
else -> null
}
}

/** JDK 版本配对：Kotlin 解析不了 JDK 25 四段版本号，AGP 8.x 构建固定 JDK 21。 */
fun recommendedJdkMajor(agpVersion: String): Int? {
val major = agpVersion.substringBefore('.').toIntOrNull()?: return null
return when (major) {
in 1..8 -> 21
9 -> 25
else -> null
}
}

/** 失败分类：决定止损动作，不再对同一错误盲重试。 */
enum class FailureKind { MOUNT, VERSION_MISMATCH, DEPENDENCY_MISSING, AAPT2_MISSING, OTHER}

fun classifyFailure(output: String): FailureKind = when {
"Mount point not found" in output || "Failed to create directory" in output -> FailureKind.MOUNT
"InternalProblems" in output || "IllegalArgumentException: 25" in output -> FailureKind.VERSION_MISMATCH
"aapt2" in output && ("not found" in output || "No cached version" in output) -> FailureKind.AAPT2_MISSING
"No cached version" in output || "Could not resolve" in output -> FailureKind.DEPENDENCY_MISSING
else -> FailureKind.OTHER
}

/** 同一路线失败达到上限必须止损。 */
fun shouldStopRoute(failuresOnRoute: Int): Boolean = failuresOnRoute >= MAX_ROUTE_FAILURES

/**
* 构建前预检脚本（chroot 内执行）：一次列清挂载、工具链、缓存缺项，
* 输出 NEXT_BUILD_PREFLIGHT_OK 或逐行 MISSING=<项>，缺项补齐后再编译。
*/
fun preflightScript(): String = """
missing=""
grep -q ' / ' /proc/self/mountinfo 2>/dev/null || missing="${'$'}missing mount-root"
[ -x $JDK_DIR/bin/java] || missing="${'$'}missing jdk"
[ -x $GRADLE_DIR/bin/gradle] || missing="${'$'}missing gradle"
[ -d $SDK_DIR/platforms] || missing="${'$'}missing sdk"
[ -x $AAPT2] || missing="${'$'}missing aapt2"
[ -d $GRADLE_USER_HOME/caches] || missing="${'$'}missing gradle-cache"
[ -d $MAVEN_CACHE] || missing="${'$'}missing maven-cache"
if [ -n "${'$'}missing"]; then
for item in ${'$'}missing; do echo "MISSING=${'$'}item"; done
echo "NEXT_BUILD_PREFLIGHT_FAILED"
exit 78
fi
echo "NEXT_BUILD_PREFLIGHT_OK"
""".trimIndent()

/** 固定构建环境变量，构建命令统一注入，不再逐次拼凑。 */
fun environmentExports(): String = listOf(
"export JAVA_HOME=$JDK_DIR",
"export ANDROID_HOME=$SDK_DIR",
"export ANDROID_SDK_ROOT=$SDK_DIR",
"export GRADLE_USER_HOME=$GRADLE_USER_HOME",
"export MOS_MAVEN_CACHE=$MAVEN_CACHE",
"export PATH=$JDK_DIR/bin:$GRADLE_DIR/bin:${'$'}PATH",
).joinToString("\n")

/** 给 Agent 的构建纪律：默认 root chroot、预检先行、失败止损、缓存保热。 */
val AGENT_GUIDANCE: String =
"在手机上构建 Android 工程默认走 root chroot（environment=linux 且后端为 chroot），" +
"不要用 PRoot 构建（慢一倍），PRoot 只作日常终端。工具链路径固定：JDK=$JDK_DIR、Gradle=$GRADLE_DIR、" +
"SDK=$SDK_DIR、GRADLE_USER_HOME=$GRADLE_USER_HOME、Maven 缓存=$MAVEN_CACHE、aapt2=$AAPT2；" +
"禁止现找现猜路径、禁止整拷 Gradle 缓存。构建前先跑预检（查 /proc/self/mountinfo 有 / 挂载、" +
"JDK/Gradle/SDK/aapt2/缓存齐全），缺项一次列清补齐再编译。版本配对：AGP 8.x 用 Gradle 8.14 + JDK 21，" +
"AGP 9.x 用 Gradle 9.x + JDK 25。增量构建带 --daemon --parallel --build-cache，缓存目录固定保热。" +
"失败止损：同一路线失败两次立即停，换备用路线或向用户汇报根因，禁止对同一错误盲重试。" +
"构建临时目录纪律：禁止在共享存储根目录留构建工作目录（如 /storage/emulated/0/buildwork），解压/构建优先用 Linux /tmp 或应用私有目录；必须用共享存储时，脚本用 trap 在退出时删除，成功、失败、取消都要删，只把最终交付物留到用户指定位置，收尾核对临时目录已不存在再汇报。"
}
