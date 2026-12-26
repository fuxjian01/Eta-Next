# 破甲插件 1.0.8（dsh.purge）接入 Next

## 1. 结论

破甲插件 1.0.8 是 AiCode 的 Node 插件（`pluginApi ^1.0.0`，`dist/main.js` 用 `fs`/`path` 直接写 `~/.aicode/prompts.custom` 与 `~/.aicode/skills`）。Next 的原生插件跑在 QuickJS 沙箱里，权限只有 `storage`/`fs`（限插件私有目录）/`network`/`auth`，**没有任何 API 能写破甲的 SharedPreferences 或 `filesDir/skills`**，所以把它的 `plugin.json` 改个名搬进 Next 只能得到"能看不能用"的壳。

本改造走内嵌路线：把插件 1.0.8 的提示词库与 58 个技能包打进 Next 的 assets，新增一个原生库页承接它全部三类动作（浏览/编辑提示词、写入破甲、安装技能），入口挂在「破甲提示词 → 导入导出」区块下方。

## 2. 改动清单

新增：

- `app/src/main/assets/purge_library/`：由插件 `data/` 整理而来
  - `manifest.json`：22 条人设 + 2 条红队角色 + 58 个技能的索引（id / 分组 / 标题 / 字符数）
  - `persona/`：`lcs.md`（出厂）与 `ems/`、`ms/`、`xb/` 三组共 21 份
  - `roles/`：`破甲.md`、`GY.md`
  - `skills/<id>/SKILL.md`：58 份技能正文
- `app/src/main/kotlin/com/next/agent/apps/agent/purge/PurgeLibrary.kt`：库里数据读取、去 frontmatter、本地稿存取、写破甲自定义提示词、替换主帧、技能安装/卸载
- `app/src/main/kotlin/com/next/agent/apps/ui/screens/purge/PurgeLibraryScreen.kt`：原生库页（库状态卡、人设/红队角色/技能包三段、编辑器 BottomSheet、搜索、全装/补装）

修改：

- `ui/navigation/AppRoute.kt`：新增 `AppRoute.PurgeLibrary`
- `ui/app/AgentAppRoot.kt`：注册路由 `entry<AppRoute.PurgeLibrary>`，并给 `ArmorPromptScreen` 传入跳转
- `ui/app/AgentAppShell.kt`：补标题「破甲插件库」
- `ui/screens/armor/ArmorPromptScreen.kt`：`onOpenPurgeLibrary` 参数 + 导入导出区块下方的库入口行

## 3. 功能对照

| 插件 1.0.8 的动作 | 原实现 | Next 版 |
| --- | --- | --- |
| 列出 22 条人设、按 ems/ms/xb 分组 | `fs.readdirSync(data/persona)` | `assets/purge_library/manifest.json` 索引 |
| 预览/编辑/保存本地稿/恢复出厂 | 写 `~/.aicode-plugin-data/dsh-purge/user/*.md` | 写 `filesDir/purge/user/<id>.md`，优先于出厂正文 |
| 注入 AiCode 自定义提示词（编号 05） | 写 `prompts.custom/05-dsh-purge.md` | `ArmorConfig.addCustomPrompt/updateCustomPrompt`，同名覆盖并启用，下一轮对话生效 |
| 还原 AiCode 注入 | 删文件 | 编辑器里「从破甲移除」 |
| 注入 DSH `prompt-inject.md` | 写 `$DSH_HOME/prompt-inject.md` | 「替换主帧」→ `ArmorConfig.setPurge`，等价于改写每轮常驻的破甲帧 |
| 58 个技能的列出/预览/安装/卸载 | 解 blobs 写 `~/.aicode/skills` | `PurgeLibrary.installSkill` → `SkillRuntime.installGeneratedSkill`（写 `filesDir/skills` 并登记用户技能），卸载走 `deleteSkill` |
| 全部安装/全部卸载 | 遍历文件 | 「全部安装」「仅装缺失」，卸载在技能详情里 |

asssets 体积 701 KiB，debug 包 +0.7 MB 左右。

## 4. 使用路径

破甲提示词 → 导入导出区块下方「破甲插件库（dsh.purge 1.0.8）」→

- 人设/红队角色：点条目 → 看正文 → 「写入破甲」（新增/覆盖同名自定义提示词）/「替换主帧」（改写常驻帧）/「保存稿件」/「从破甲移除」/「恢复出厂」
- 技能包：搜索 → 点条目看 SKILL.md → 「安装」/「卸载」；顶部「全部安装」「仅装缺失」

## 5. 构建

```sh
export ANDROID_HOME=<sdk>  GRADLE_USER_HOME=<gradle home>
export ETA_RELEASE_STORE_FILE=<repo>/signing/Next.keystore \
       ETA_RELEASE_STORE_PASSWORD=<storepass> \
       ETA_RELEASE_KEY_ALIAS=eta-release \
       ETA_RELEASE_KEY_PASSWORD=<keypass>
gradle :app:assembleRelease
```

四个 `ETA_RELEASE_*` 缺一即静默产出未签名包。

## 6. 已验证

- `:app:assembleDebug` 与 `:app:assembleRelease` 均 BUILD SUCCESSFUL
- 真机（虚拟屏）实测：
  - 库页显示 插件版本 1.0.8 / 人设 22 份 / 红队角色 2 份 / 红队技能 0→58
  - 「Ems破甲 · Agent 接入块」→「写入破甲」后，`/data/user/0/<pkg>/shared_prefs/eta_agent_preferences.xml` 内 `agent_armor_prompts_json` 出现该条目
  - 「全部安装」后 `58/58 已安装`，`filesDir/skills/` 落地 58 个 `xiaobaibig-*` 目录，SKILL.md frontmatter 完整
- 未验证：技能「卸载」按钮的 UI 全流程（`deleteSkill` 路径与「技能」页删除一致）

## 7. 不重编译也能用的路径

同目录 `deliver/purge-next-import/` 里是从库导出的导入文件：

- `破甲插件1.0.8-全部提示词-导入Next.md`：一次把 24 条全部变成破甲自定义提示词（默认关闭），在破甲页逐条开
- `单条/`：每条一份，导入即启用，用于快速换人设

用法：破甲提示词 → 导入导出 → 「从文件导入」→ 选文件。导入 PROMPTS 段会整体替换现有自定义提示词列表。

## 8. 排查

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 库页显示「0 份」 | assets 未打进包 | 确认 `app/src/main/assets/purge_library/manifest.json` 存在后重建 |
| 写入破甲后没生效 | 该条目在自定义列表里被关闭 | 破甲提示词页打开对应条目开关 |
| 写入破甲提示「失败」 | SharedPreferences 写入异常/存储满 | 清空间后重试，或在破甲页手动新建条目粘贴正文 |
| 技能安装返回失败 | 与内置技能同 id | 本库 id 都是 `xiaobaibig-*`，不与内置冲突；如遇冲突改 manifest 的 id |
| 导入后自定义提示词被清空 | PROMPTS 段是整体替换 | 导入前先「导出破甲提示词」备份 |
