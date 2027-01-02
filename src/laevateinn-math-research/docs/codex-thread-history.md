# 原生会话、历史和排队消息 · Native threads, history and queues

## 玩家须知

在聊天或研究桌的活动中可以查看原生会话状态。原生归档、删除、回退、关闭、切换项目或会话设置越出授权时，本次会话失效。游戏保留原有完整问答和论文记录。重新打开时按原有历史分享选项，核对账号、聊天、附件和论文后由玩家决定是否发送。不要把未确认的草稿当作未送达的证明。

- **排队。** Ctrl+Enter 仍将消息留在本地。原生队列变动后，只有原生端明确返回队列为空，游戏才允许按原来的授权和检查自动发下一条。原生端可能在会话空闲时自动发出排队项。若查询时已无法判断该项是否送达，即使队列后来显示为空，游戏也会把本地后续文字转回草稿。请先核对实际送达情况。游戏不代替玩家启动、改写或删除原生排队项。
- **旧档。** 沿用聊天存档 v1–v7 和既有论文请求索引。原生状态提示仅在本次会话显示，压缩不改写原文。升级前留存原有档案副本。回到 0.2.1 可继续读取原有问答和 v7 恢复草稿。临时会话、附件和含隐私缺口的历史仍沿用原有保存规则。
- **跨账号和论文。** 切号、换书库、换论文和重开均不从其他原生会话导入建议、附件、搜索结果或未完成的回答。撤回本地排队消息不改变原生历史。研究目标的状态仅作提示，不能变更论文要求。

## Player notes

Open chat or research activity to see native thread updates. Archiving, deletion, a revert, closure, a project change or settings outside the approved scope invalidate the current thread. Completed conversations and local paper records remain available. Check the account, conversation, attachments and paper before sending again. A recovered draft may already have reached the service.

- **Queue.** Ctrl+Enter still queues a message locally. After a native queue change, only a confirmed empty queue permits the usual local checks and automatic follow-up. Codex can send a queued message automatically when a thread becomes idle. If the native queue contains work or delivery is uncertain, the game returns the follow-up to your draft, even if the queue has since emptied. It never starts, edits or removes native queue entries for you.
- **Saved data.** Chat archive versions 1 through 7 and paper request indexes stay compatible. Thread status updates are shown live. Compaction leaves the original messages intact. Keep a copy of your profile before upgrading. Version 0.2.1 can read the same chat records and version 7 recovery drafts. Existing privacy rules for temporary chats, attachments and private passages still apply.
- **Scope.** Changing accounts, libraries or papers and restarting the app do not import suggestions, attachments, search results or incomplete answers from another native session. Recalling a local message leaves native history intact. A native goal cannot change the paper requirements.

## 0.180.0 对照和验证范围

以随包原版的 `app-server generate-ts --experimental`、[请求与通知](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/common.rs)、[原生队列](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/request_processors/thread_queue_processor.rs)、[归档样例](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/tests/suite/v2/thread_archive.rs)为准。下表区分通知兼容和主动操作。

| 路径 | 处理与验证 |
|---|---|
| 会话和项目 | 同一子进程的 `thread/start` 或 `thread/resume` 回执确定线程、项目、工作目录和模型。按原生线程、目标内部线程、来源轮次、项目及已读修订号过滤。仅显示内置状态文案，隐藏标题、路径、附件标识、目标原文、建议和搜索片段。归档后再取消归档不能复活旧授权。见 `CodexThreadHistoryTest`。 |
| 原生队列 | `thread/queue/changed` 只有线程编号。向同一连接请求 `thread/queue/list` 的首项以判断是否为空。过期回执不能放行更新后的队列。用随包进程向空闲原生队列注入一条合成消息，本机回环服务收到一次请求。随后读取到的空队列不能证明该条消息未发送。两边没有共同的排队标识，因此不按文字合并玩家有意重复发送的消息。见 `CodexThreadHistoryTest` 和 `StudioChatTransportTest`。 |
| 搜索和环境 | 仅在本连接有对应的账号范围搜索请求、或原工作目录的文件搜索会话时接受通知。普通游戏不自动发起这两类原生搜索。界面中的本地聊天搜索仍只查获准保存的记录。环境连接状态不授予工具权限。 |
| 压缩和回退 | 按当前轮及消息项编号合并 `contextCompaction`、旧 `thread/compacted` 与终态快照，无法区分压缩估计和本轮用量时不推算。保留 `threadRollbackFailed` 明确故障分类。见 `CodexThreadHistoryTest`、`CodexAppServerTest` 与随包进程本机回环 `CodexRoundProbeTest`。 |
| 原生文件和旧档 | 兼容 `sessions/YYYY/MM/DD` 和 `archived_sessions`，复用按日期的论文副本和请求索引。来源不唯一、重定向、缩短或内容分叉时不覆盖。旧档升级、换号和重开见 `ProjectCodexTest`、`StudioChatArchiveTest`、`StudioChatRestartTest`、`StudioChatSwitchBoundaryTest`。 |

覆盖无窗口合成 stdio、模拟账号和随包二进制本机回环。没有使用实际订阅。游戏不会主动切换原生项目、标记已读、修改原生目标、调用原生回退或替玩家自动重开计费轮次。
