# Codex 0.180.0 · 协作、等待、扩展与媒体

[English](#collaboration-waits-extensions-and-media) · [原版差异记录](codex-differences.md)

0.3.0 的聊天活动和研究桌能显示以下原生状态。游戏仍按本轮授权运行，独立复核不向研究桌转发这些事件。

| 原版报告 | 游戏处理 |
|---|---|
| `sleep` | 显示等待开始和结束。仅本线程本轮首次出现的有效开始事件能延长断流检测，范围沿用原版的 1 毫秒至 12 小时。等待完成或原生重试后取消这段宽限，保留调用方的超时和中断。 |
| `collabAgentToolCall`、`subAgentActivity` | 显示等待、列表、失败、中断和子代理活动状态。游戏未启用协作。不会采用子代理的回答、转发问题或把文件交给其他线程。发送方与本线程不符，或检测到正在执行或已完成的代理派发、交互或控制操作时，停止本轮。 |
| `hook/started`、`hook/completed`、`hookPrompt` | 区分启动、结束、失败和拦截。游戏未启用钩子，不执行提示或展示输出。 |
| `skills/changed`、`app/list/updated`、`externalAgentConfig/import/progress`、`externalAgentConfig/import/completed` | 提示技能、应用、插件或外部配置发生变化，区分导入进度、结束和失败。不会刷新外部目录、打开链接、安装插件或应用配置。 |
| `imageView`、`imageGeneration` | 只显示通知或失败状态。游戏不读取路径、不下载或解码图片，也不使用生图提示。报告已写入本地图片路径会触发只读隔离检查并停止本轮。普通聊天已获准的附件仍走原有通道。 |

状态使用固定的中英文文案，不成为回复正文、问题、检索证据或执行授权。实时事件与终态快照共用判定，相同编号和状态只显示一次。仅有状态、没有有效最终答案时，本轮仍缺少答复。带 RPC 编号的扩展请求不能冒充通知，未知工具不放行。

## Collaboration, waits, extensions and media

In 0.3.0, chat activity and the research desk show fixed, localized notices from the bundled Codex 0.180.0 process. Independent reviews keep these events private.

- A valid wait in the current thread and turn can extend the idle timer once per item. Codex accepts 1 millisecond to 12 hours. Completion or a native retry clears the extra time. The caller's deadline and interrupts still apply.
- Agent waits, list requests, failures, interruptions and subagent activity can appear as status updates. The game keeps collaboration disabled and never forwards questions, materials or replies between agents. A mismatched sender or an active or successful attempt to dispatch work, send a message or control another agent stops the turn.
- Hook notifications, changes to skills or apps, plugin metadata and external settings imports are informational. The game does not run hook prompts, load these extensions or apply imported settings.
- Image notices never open a path, decode an image, fetch a file or reveal a prompt. A reported local image write stops the turn under the read-only policy. Approved chat attachments follow their existing access rules.

Repeated notices in a terminal snapshot are shown only once. Progress cannot complete a turn, supply search evidence or grant access. Unknown tools and extension RPCs remain blocked.

## 对照与验证 / Verification

- [ThreadItem](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/v2/ThreadItem.ts) · [ServerNotification](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/ServerNotification.ts) · [clock.sleep](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/handlers/sleep.rs)
- [CodexExtensionsTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexExtensionsTest.java) 使用合成标准输入输出、独立账号与论文标识、模拟时钟和双语资源，覆盖上表状态、单独快照、重复事件、越权、错投与独审隔离。没有调用真实账号或外部扩展。
- The tests replay synthetic stdio frames with separate registration and paper identifiers, a simulated clock and both language packs. They exercise the live collector and approval audit without using a real account or invoking extensions.
