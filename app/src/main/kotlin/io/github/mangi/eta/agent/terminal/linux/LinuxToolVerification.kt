package io.github.mangi.eta.agent.terminal.linux

/**
* Linux 工具真验证（2.0.6 审计）：安装标记只证明装过，不证明能跑。
* 每工具一条版本命令 + 功能冒烟，输出落安装日志页可看；失败即假安装，按未就绪处理。
*/
internal object LinuxToolVerification {
/** slug 与 DependencyTarget.slug 对齐。 */
val SMOKE_COMMANDS: Map<String, String> = mapOf(
"base" to "cat /etc/os-release | head -1 && echo BASE_OK",
"base-tools" to "curl --version | head -1 && jq --version && rg --version | head -1 && echo BASE_TOOLS_OK",
"python" to "python3 --version && python3 -c 'print(1+1)' && uv --version",
"node" to "node --version && node -e 'console.log(1+1)' && npm --version",
"ssh" to "ssh -V 2>&1 && echo SSH_OK",
"apk-analysis" to "jadx --version && apktool --version && echo APK_ANALYSIS_OK",
"rea" to "rea --version 2>/dev/null || rea --help 2>/dev/null | head -1; echo REA_OK",
"development" to "cc --version | head -1 && make --version | head -1 && cmake --version | head -1",
"git" to "git --version && git lfs version",
"native-tools" to "r2 -v | head -1 && readelf --version | head -1 && file --version | head -1",
"android-build" to "aapt2 version && apksigner --version && zipalign 2>&1 | head -1; echo ANDROID_BUILD_OK",
)

fun smokeCommand(slug: String): String? = SMOKE_COMMANDS[slug]

val AGENT_GUIDANCE: String =
"判断工具是否真可用不要只看安装标记：用 terminal environment=linux 跑版本命令加功能冒烟" +
"（python3 -c、node -e、jadx --version、git --version、aapt2 version 等），冒烟失败按未安装处理并提示用户重装，不要假装可用。apktool 默认仅 decode，回编译需 android.jar（固定路径 /opt/next-build/android-sdk/platforms/android-35/android.jar）与新版 aapt2，缺失时如实标注仅 decode。REA 的 Ghidra/IDA/Hopper/Kuna 未配置时不要调用对应 provider，改用 jadx/radare2(r2)/capstone 开源替代；doctor healthy=false 多因商业引擎未配置，不代表 REA 全不可用。"
}
