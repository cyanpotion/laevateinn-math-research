# Plans, changes and review in 0.3.0

## Reading a plan

The activity view shows the number of completed steps and the total. `[ ]` means pending, `[>]` means in progress and `[x]` means complete. A streaming preview can change. The completed plan takes precedence.

When a player-facing turn ends with a proposal or unfinished checklist, open **Inbox → Review plan**. **Later** keeps the card. **Decline** dismisses it. **Adopt as draft** and **Suggest changes** put a quoted copy in the original conversation's empty composer when available. Review or edit it before sending. Existing drafts are preserved. Check the original account, chat, materials and paper if insertion is unavailable.

These choices do not start a paid turn, change research requirements, answer a tool request, authorize commands or apply patches. Independent reviewers receive no plan cards. A plan alone cannot complete a research stage or replace an answer.

## Public activity

The change summary shows the file count, additions, removals and each changed block's old and new starting lines. File numbers refer to positions in the current aggregate diff. Review markers show when a review starts and ends. The game keeps paths, file contents, raw review details and private reasoning out of this view. Configuration warnings can include a line and column. Other notices identify the affected service, conversation or turn.

# 0.3.0 的计划、修改和审阅

## 核对计划

活动记录中，完成数和总步数显示在计划开头。`[ ]` 表示待办，`[>]` 表示正在进行，`[x]` 表示完成。流式草稿可能继续变化，以收到的完整计划为准。

玩家参与的轮次结束后，如有拟议计划或尚未完成的步骤，可从**博士来信**打开**核对计划**。选**稍后再看**会保留卡片，选**不采用**会关闭卡片。**采用为草稿**和**建议修改**会将计划作为引文放入原对话的空白输入框，核对或编辑后再自行发送。已有草稿会保留。如无法放入，请核对原账号、会话、材料、书库和论文。

选择计划不会另开付费轮次、改变研究要求、回答工具提问、授权命令或应用补丁。独立审阅不接收计划卡。只有计划的轮次不能据此算作研究完成或正式答复。

## 可见范围

差异摘要显示本轮汇总的文件数、增删行数，以及各处改动前后的起始行号。文件按本次差异中的顺序编号。审阅只显示进入与退出状态。配置警告可显示行列位置，其他提示标明服务、会话或当前轮次。活动中不展示原始文件路径、文件内容、原始审阅详情、私有推理或未经处理的诊断。

## 协议与复验

随包 [Codex 0.180.0](https://github.com/openai/codex/tree/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs) 的 `app-server-protocol/schema/typescript/v2` 和 `app-server/src/bespoke_event_handling.rs` 区分清单与拟议计划。Paseo 71d7d784 的 `codex-app-server-agent.ts` 在本地生成确认请求。游戏保留原生 Default 模式，只在玩家参与时开启 `tools.update_plan.enabled`。采用后由玩家另行发送草稿，避免把计划选择当成执行许可。

| 输入 | 游戏行为 | 复验入口 |
|---|---|---|
| `turn/plan/updated`、`item/plan/delta`、`plan` | 步骤进度、整行预览、完整定稿。终态去重，重试和插话后不再采用旧计划。矛盾或隐私检查未通过的定稿不生成确认卡 | `CodexPlansTest`、`StudioPlansTest` |
| `turn/diff/updated`、`enteredReviewMode`、`exitedReviewMode` | 每次按汇总差异重新统计，不累加旧快照。进出审阅仅更新状态 | `CodexPlansTest` |
| `warning`、`configWarning`、`deprecationNotice`、`turn/moderationMetadata` | 显示已知类别和有效数字位置，不转发自由文本、路径或审核载荷 | `CodexPlansTest` |
| `reasoning`、`item/reasoning/summaryTextDelta`、`item/reasoning/summaryPartAdded`、`item/reasoning/textDelta` | 只显示经过筛选的公开摘要段落。私有增量不进事件队列，忽略原始推理内容 | `CodexChatActivityTest`、`CodexPlansTest`、`CodexAppServerWorkspaceTest` |
| `config/read`、检索工具声明 | 读取顶层 `web_search`，授权时要求 `live`，其余要求 `disabled`。移除引发每轮弃用提示的旧开关并拒绝旧键覆写 | `CodexSearchConfigTest`、`CodexWebSearchProbeTest`、`CodexSettledSearchProbeTest` |

无窗口界面测试使用合成账号和本地控件事件，检查中英文、草稿保留、跨会话与书库隔离、MCP 截图遮罩和远程操作拒绝。指定 `laevateinn.codex.executable` 时，原生回环用例让随包 CLI 收到合成 `update_plan` 调用，再返回普通答复。全过程无真实订阅请求。
