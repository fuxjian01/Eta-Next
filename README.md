# Next

Next 是运行在 Android 设备上的系统级 AI Agent：对话、模型管理、Skills、插件、子代理、Linux 工具环境、破甲提示词与分工模式一体化。应用包名 `com.Next`，采用浅色为主的 NextAI 视觉，遵循 GPL-3.0 开源协议。

## 核心能力

- **对话与模型**：多服务商（OpenAI 兼容、Anthropic、Gemini、自定义）与多模型切换，支持流式输出、推理深度调节、上下文压缩、模型测速与用量统计。
- **Agent 工具**：文件与终端、设备状态、个性化数据检索、浏览器、图像生成、MCP、原生插件与定时任务。
- **Skills 与子代理**：内置技能与 8 个内置子代理（含缺陷定位、代码审查、测试执行、发布验证与回归防护），支持自定义模板与并行派发。
- **分工模式**：规划模型 + 指挥官模型 + 子代理工人，支持规划层与指挥官编排开关。
- **破甲提示词**：常驻帧、净室帧、触发词、注入器与拒答重投。
- **Linux 工具环境**：Alpine（proot）/ Debian（chroot）双发行版，支持 Python、Node、SSH、APK 分析以及一键安装 App 构建开发环境（JDK、Android SDK、Gradle 与构建工具）。
- **个性化界面**：浅色默认 + 深色可选、Cupertino 语汇、8dp 间距体系、顶部渐进模糊、多款 IM 风格对话气泡与微信同款语音输入。

## 目录结构

- `app/src/main/kotlin/com/next/agent/apps/`：Kotlin 源码（`ui/` 界面、`agent/` 运行时与工具、`data/` 数据层）
- `app/src/main/assets/`：内置技能、破甲注入器、Markdown 渲染资源
- `signing/`：release 签名材料（仅源码交付内保存，不入公开仓库）
- `build-release.sh`：一键 release 构建、签名与验签门禁
- `docs/`：运行时分模块说明

## 构建

```sh
chmod +x build-release.sh
./build-release.sh          # 输出签名 release APK 并执行验签门禁
./build-release.sh --bump 1 # 先递增 versionCode 再构建
```

构建环境与版本矩阵见《构建环境与复现说明.md》。

## 许可

本项目依据 GNU General Public License v3.0 发布，全文见 [LICENSE](LICENSE)。
