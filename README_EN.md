# Next

Next is a system-level AI Agent for Android: chat, model management, Skills, plugins, subagents, a Linux tool environment, armor prompts and commander mode in one app. Package name `com.Next`; light-first NextAI design; released under GPL-3.0.

## Highlights

- **Chat & models**: Multiple providers (OpenAI-compatible, Anthropic, Gemini, custom) with streaming, reasoning effort, context compaction, model speed test and token usage analytics.
- **Agent tools**: Files & terminal, device state, personal data search, browser, image generation, MCP, native plugins and scheduled tasks.
- **Skills & subagents**: Built-in skills and 8 built-in subagents (bug hunting, code review, test execution, release verification, regression guard), custom templates and parallel dispatch.
- **Commander mode**: Planner model + commander model + worker subagents, with split-planning and orchestration switches.
- **Armor prompts**: Resident frame, clean-room frame, triggers, injectors and refusal retry.
- **Linux tool environment**: Alpine (proot) / Debian (chroot), Python, Node, SSH, APK analysis, plus one-click App build development environment (JDK, Android SDK, Gradle and build tools).
- **UI**: Light-by-default with optional dark, Cupertino vocabulary, 8dp spacing, progressive top blur, IM-style message bubbles and WeChat-style voice input.

## Layout

- `app/src/main/kotlin/com/next/agent/apps/`: Kotlin sources (`ui/`, `agent/`, `data/`)
- `app/src/main/assets/`: built-in skills, armor injectors, Markdown assets
- `signing/`: release signing material (delivered inside the source archive only)
- `build-release.sh`: one-click release build, signing and verification gate
- `docs/`: runtime documentation

## Build

```sh
chmod +x build-release.sh
./build-release.sh          # signed release APK + verification gate
./build-release.sh --bump 1 # bump versionCode first
```

See 《构建环境与复现说明.md》 for the toolchain matrix.

## License

GNU General Public License v3.0 — see [LICENSE](LICENSE).
