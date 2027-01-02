# Codex 0.180.0 · 协作、等待、扩展与媒体

[English](#collaboration-waits-extensions-and-media) · [原版差异记录](codex-differences.md) · [技能、应用与插件](codex-skills-plugins.md) · [图片](codex-media.md)

## 在「Codex 扩展」中使用多代理

**派遣代理**会把确认框中的任务通过当前账号交给单独的 Codex 线程。每个代理有自己的对话、工作目录和进程。它看不到其他对话和论文文件，不继承研究工具、插件、额外的协作授权或独立审稿材料。派遣和后续消息可能消耗方案用量。

- 选择代理后，运行中的消息作为本轮插话发送，已答复后的消息另开一轮。确认时的轮次已变更，消息会留待重新核对。
- **等待回复**可以随时停止等待。代理仍继续运行。要终止当前工作，请使用中断操作。只有完整、已核对的最终答复才会显示。
- 断线或中断后可以在本次扩展会话内重新连接原线程。重新连接不发送推理请求，不重放之前的任务。重新连接失败时不会悄悄换用别的线程。
- 关闭代理会停止其进程。更换账号、论文、书库或模型，授权失效，或结束扩展会话后，原来的控制句柄失效。即使切回同一个账号也需要重新授权。磁盘上的原生会话文件保留在玩家档案的 `codex-agents` 下。

**允许主会话协作**是另一项授权，默认关闭。开启后，普通聊天和对应论文的主笔可以使用原版 Codex 提供的 `collaboration` 工具。原生子代理可接收该主会话已有的上下文和已批准材料，并额外消耗用量。独立复核保持隔离。关闭主会话协作不会关闭单独派遣的代理。

原版 V2 的子代理由主线程调用 `spawn_agent`、`wait_agent`、`list_agents`、`send_message`、`followup_task` 和 `interrupt_agent` 协调。App Server 不允许客户端向这种子代理直接插话。因此，玩家可直接控制的代理使用独立的 `thread/start` 和 `thread/resume`，不复制主线程，也不从玩家输入解析原生线程编号。主线程不会把子代理的问题投递给玩家或把它的答复直接当作主答。原生协作不自动授予子代理研究工作区动态工具。

## 状态与权限

| 原版报告 | 游戏处理 |
|---|---|
| `sleep`、协作等待 | 只为本轮有效的首次等待延长断流检测。计时等待沿用原版的 1 毫秒至 12 小时。原生协作等待事件不含时长，按随包工具公布的上界 1 小时识别。结束或原生重试会取消宽限，调用方的超时和中断仍生效。 |
| `collabAgentToolCall`、`subAgentActivity` | 显示派发、启动、等待、完成、中断和失败状态。发送方不匹配、跨线程控制和未授权执行会停止本轮。状态卡隐藏代理编号、原始提示和回复。 |
| `hook/started`、`hook/completed`、`hookPrompt` | 区分启动、结束、失败和拦截。状态通知不执行钩子提示或展示输出。 |
| `skills/changed`、`app/list/updated`、`externalAgentConfig/import/progress`、`externalAgentConfig/import/completed` | 显示技能、应用、插件和外部配置变化。列表变化不会扩大已有的选择，也不会触发安装或导入。 |
| `imageView`、`imageGeneration` | 媒体面板单独核验授权。普通通知不打开文件、下载或解码图片。未授权的本地图片写入会停止本轮。 |

状态通知使用固定的双语文案。实时事件和终态快照共用判定，重复的编号和状态只显示一次。状态不能充当最终答复、检索证据或执行授权。

## Collaboration, waits, extensions and media

Open **Codex extensions → Agents** and choose **New agent**. Confirm the text that will go to the selected account. Each agent has its own process, working directory and conversation. It receives only the confirmed task and its own history. Dispatch and follow-ups may consume plan usage.

- **Send message** steers a running turn or starts a follow-up after a reply. If the confirmed turn changes before dispatch, review the message again.
- **Stop waiting** leaves the agent running. **Interrupt turn** stops its current work. Only verified final answers appear in this conversation.
- **Reconnect** restores the same native thread during this extension session. It does not resend a task or start another model request.
- **Close agent** stops the process. Changing the account, paper, library or model, revoking access or ending the extension session retires the old controls. Native conversation files remain under `codex-agents` in the player profile.

**Allow delegation** is a separate opt-in for chat and the corresponding paper's lead writer. Codex may share approved context with its own workers and consume additional plan usage. Independent reviews stay separate. Turning delegation off leaves individually dispatched agents running.

The native V2 protocol reserves direct control of subagents for the parent model. The player panel therefore uses separate app-server threads. Native collaboration does not automatically grant the research workspace tools to workers. Child questions and replies do not become the parent’s input requests or final answer.

Activity notices hide prompts, replies, paths and identifiers. They cannot grant access, complete a turn, install extensions or import media. See [skills, apps and plugins](codex-skills-plugins.md) and [media](codex-media.md) for the separate controls.

## 对照与验证 / Verification

- Codex 0.180.0 [ThreadItem](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/v2/ThreadItem.ts) · [ServerNotification](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/ServerNotification.ts) · [V2 thread input](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/tests/suite/v2/turn_start.rs) · [clock.sleep](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/handlers/sleep.rs)
- [CodexAgentsNativeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAgentsNativeTest.java) 使用随包原版和本机模拟 Responses，验证真实子代理派发、等待、列表、主答隔离和独立代理的原线程恢复。The bundled executable talks only to a loopback model fixture. No real subscription is involved.
- [CodexAgentsTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAgentsTest.java) 和 [CodexExtensionsTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexExtensionsTest.java) 使用合成标准输入输出、模拟时钟及独立注册标识。Synthetic tests cover stale actions, cancellation, registration changes, isolation, idle time, snapshots and bilingual notices.
