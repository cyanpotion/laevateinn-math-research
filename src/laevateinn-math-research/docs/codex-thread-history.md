# 原生会话、历史和排队消息 · Native threads, history and queues

## 玩家须知

等待回复结束后，在聊天点「会话」，或在空闲的研究桌点「主笔会话」。

1. **本机聊天。** 选「从历史回滚」，再选一轮核对范围。新对话保留该轮之前的问答，所选问题放入草稿。原对话和原草稿都在历史里。请重新核对附件再发送。
2. **恢复 Codex 会话。** 回到原账号，开启「带上前文」并移除附件。点「恢复会话」后，下一次发送会尝试沿用原生上下文。需要完整的本机历史、可核对的原生记录和匹配的模型、语言、检索、代理及权限。临时聊天、历史有隐私缺口或没有原生绑定时不能恢复原生会话。
3. **原生回滚。** 先清空原生队列。选中要回滚的首轮，核对直至末轮的范围，再确认。聊天会保留旧对话并开出新对话。研究桌只回退主笔的原生上下文，保留论文、工作目录、进度、工具操作和用量记录。
4. **主笔。** 选「核对会话」后，下一次授权研究时会重新核对原账号、论文、角色、模型、工具和研究范围。选「下次新开主笔」可解除关联。本机研究记录保留，独审与单次提案不复用主笔会话。
5. **原生队列。** 可以查看、新增、编辑、排序、移除消息。取回单条时，原输入框须为空。普通聊天会先在本机保存待发文字，再移除队列中的原项。研究桌只复制到当前窗口的草稿，原项须另行移除。核对队列和草稿后手动发送。原版有自动派发机制，游戏在未加载的隔离副本上整理排队项，避免原生进程一次发出剩余消息。

在聊天或研究桌的活动中可以查看原生会话状态。原生归档、删除、回退、关闭、切换项目或会话设置越出授权时，本次会话失效。游戏保留原有完整问答和论文记录。重新打开时按原有历史分享选项，核对账号、聊天、附件和论文后由玩家决定是否发送。不要把未确认的草稿当作未送达的证明。

- **本机队列。** Ctrl+Enter 仍将消息留在本地。原生队列变动后，游戏要先确认原生队列为空，才允许按原授权和检查自动发下一条。若无法判断原生消息是否送达，即使队列后来显示为空，本地后续文字也会转回草稿。请先核对实际送达情况。
- **旧档。** 新版可读聊天存档 v1–v7 和既有论文请求索引。原生绑定使用 v8，有待答题时使用 v9。压缩不改写聊天原文。升级前留存档案副本，回退时先另存新资料，再使用旧备份。详见[来信恢复](codex-inbox.md)。
- **跨账号和论文。** 切号、换书库、换论文和重开均不从其他原生会话导入建议、附件、搜索结果或未完成的回答。撤回本地排队消息不改变原生历史。研究目标的状态仅作提示，不能变更论文要求。

## Player notes

Open **Thread** after a chat finishes, or **Writer** when the research desk is idle.

1. **Roll back local chat** keeps earlier turns in a new conversation and puts the selected question in a draft. The original chat and draft stay in History. Check attachments again before sending.
2. To resume a Codex chat, use the original account, include previous messages and remove attachments. The game checks the native record, model, language, search, proxy and permissions before reuse. Temporary chats and incomplete histories cannot restore native threads.
3. **Roll back in Codex** requires an empty native queue. Review the selected turn and all later turns before confirming. Chat keeps the original conversation. A writer rollback changes only the native context. The manuscript, working files, research progress, tool actions and usage records stay intact.
4. Check the writer thread before approving the next research task. Reuse requires the same account, paper, role, model, tools and research scope. **Start fresh next time** removes the link and keeps local records. Independent reviews use separate threads.
5. **Native queue** lets you add, edit, reorder and remove messages on an isolated copy. Start with an empty draft. Chat saves the draft locally before removing its queue entry. The research desk copies the message into the current window and leaves the original queued until you remove it. Check the queue and draft before sending the message yourself. The game avoids starting a queue that Codex could drain automatically.

Open chat or research activity to see native thread updates. Archiving, deletion, a revert, closure, a project change or settings outside the approved scope invalidate the current thread. Completed conversations and local paper records remain available. Check the account, conversation, attachments and paper before sending again. A recovered draft may already have reached the service.

- **Local queue.** Ctrl+Enter queues a message locally. After a native queue change, the game checks that the native queue is empty before allowing the usual automatic follow-up. If the native queue contains work or delivery is uncertain, the game returns the follow-up to your draft, even if the queue has since emptied.
- **Saved data.** The game reads chat archive versions 1 through 7 and previous paper request indexes. Native bindings use version 8. Pending questions use version 9. Compaction leaves the original messages intact. Back up your profile before upgrading. To roll back, keep new material separately and restore the backup.
- **Scope.** Changing accounts, libraries or papers and restarting the app do not import suggestions, attachments, search results or incomplete answers from another native session. Recalling a local message leaves native history intact. A native goal cannot change the paper requirements.

## 0.180.0 对照和验证范围

以随包原版的 `app-server generate-ts --experimental`、[请求与通知](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/common.rs)、[原生队列](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/request_processors/thread_queue_processor.rs)、[归档样例](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/tests/suite/v2/thread_archive.rs)为准。下表区分通知兼容和主动操作。

| 路径 | 处理与验证 |
|---|---|
| 恢复和回滚 | `thread/resume`、`thread/turns/list`、`thread/revert` 核对原生文件前缀、角色、工具定义和历史轮次编号。恢复首轮按可核对的累计差额计量，回执缺失或矛盾时保留未知。见 `CodexConversationTest` 和 `StudioThreadPanelTest`。 |
| 队列管理 | `thread/queue/list`、`add`、`update`、`reorder`、`delete` 使用同一份隔离副本。单条取回后重新核对草稿与原会话。见 `CodexConversationTest` 与 `StudioThreadPanelTest`。 |
| 会话和项目 | 同一子进程的 `thread/start` 或 `thread/resume` 回执确定线程、项目、工作目录和模型。按原生线程、目标内部线程、来源轮次、项目及已读修订号过滤。仅显示内置状态文案，隐藏标题、路径、附件标识、目标原文、建议和搜索片段。归档后再取消归档不能复活旧授权。见 `CodexThreadHistoryTest`。 |
| 原生队列 | `thread/queue/changed` 只有线程编号。向同一连接请求 `thread/queue/list` 的首项以判断是否为空。过期回执不能放行更新后的队列。用随包进程向空闲原生队列注入一条合成消息，本机回环服务收到一次请求。随后读取到的空队列不能证明该条消息未发送。两边没有共同的排队标识，因此不按文字合并玩家有意重复发送的消息。见 `CodexThreadHistoryTest` 和 `StudioChatTransportTest`。 |
| 搜索和环境 | 仅在本连接有对应的账号范围搜索请求、或原工作目录的文件搜索会话时接受通知。普通游戏不自动发起这两类原生搜索。界面中的本地聊天搜索仍只查获准保存的记录。环境连接状态不授予工具权限。 |
| 压缩和回退 | 按当前轮及消息项编号合并 `contextCompaction`、旧 `thread/compacted` 与终态快照，无法区分压缩估计和本轮用量时不推算。保留 `threadRollbackFailed` 明确故障分类。见 `CodexThreadHistoryTest`、`CodexAppServerTest` 与随包进程本机回环 `CodexRoundProbeTest`。 |
| 原生文件和旧档 | 兼容 `sessions/YYYY/MM/DD` 和 `archived_sessions`，复用按日期的论文副本和请求索引。来源不唯一、重定向、缩短或内容分叉时不覆盖。旧档升级、换号和重开见 `ProjectCodexTest`、`StudioChatArchiveTest`、`StudioChatRestartTest`、`StudioChatSwitchBoundaryTest`。 |

上述入口使用无窗口合成 stdio、模拟账号和随包二进制本机回环。游戏没有主动切换原生项目、标记原生已读或修改原生目标的入口。恢复操作不会自动重开计费轮次。
