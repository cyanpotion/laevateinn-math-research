# 博士来信与对话恢复 · Inbox and recovery

[English](#reading-a-letter) · [逐项功能验收表](codex-acceptance.md) · [推理通道 / AI routes](codex-direct.md) · [0.3.0 旧版截图 / Earlier screenshots](../../../docs/store/feature-tour.md)

## 收到来信时

在普通聊天、题面、单独讲解、研究桌、手动讨论、投稿和预印本对话中，可以直接在原画面选答案、切换问题、提交或跳过。选「填写回答」打开这一题的编辑器。「博士来信」汇总待处理的卡片。「稍后再看」可暂时收起整张卡。「回看来信」能查看本次运行中读过的通知、问题和已确认的答案。

- 等答题会等你提交或跳过。服务端标记为非阻塞的请求仍按题号回复。原服务已经结束的问题会失效。
- 异步题允许本轮继续。Codex 可以把回答插入仍在运行的原轮。直连只会在本轮下一次获准请求中附上回答，没有下一次请求时请核对原会话的草稿。
- 进度消息可以直接看完关闭。来信、答题和采纳计划都不会替你改研究条件、执行命令或授权对外发送。独立评审保持隔离。
- 含私密字段的问题、执行审批、计划和 MCP 表单需在本机打开完整卡片。私密回答仍需发给相应服务。不要输入密码、验证码、令牌或银行卡资料。自动化不能代答。

## 重开后继续回答

开启游戏历史后，普通对话可在本机保存待答题、选项、当前题号和通过隐私检查的答案草稿。临时聊天、历史有隐私缺口的聊天和含私密字段的问题不保存待答副本。研究桌、手动讨论、投稿和预印本的来信按账号、书库、论文与场景分开保存。手动讨论、投稿和预印本还要核对稿件版次。

重开后选「填入草稿」回到原对话。请核对账号、附件、论文和版次，再编辑并发送。已有草稿或材料不匹配时，卡片会保留。原来的请求、MCP 表单和执行授权不会恢复。送达情况不确定的答案不会自动重发。

**升级前**请退出游戏，备份玩家档案、书库和研究目录。新版能读旧聊天。保存原生线程绑定或待答题后，旧版可能读不了更新的聊天文件。回退前单独保存新资料，并用升级前的副本恢复。

## 如果没有收到答复

查看本轮活动，先区分等待输入、审阅、压缩上下文、工具运行、限流、账号用量与断线。长命令执行期间，收到送达回执只表示服务接收了消息。模型可能要等命令退出后才会继续回答。遇到送达不确定时，请对照原会话再决定是否重发。原生队列可能在查询前已经被取空。

## Reading a letter

You can answer in chat, a topic discussion, a paper explanation, the research desk, a manual discussion or a journal or preprint conversation. Select an option or choose **Write reply**. Move between questions, then send or skip the card. **Inbox** lists pending cards. **Later** closes the editor. **Review** shows notices, questions and confirmed answers from this session.

An asynchronous question lets work continue. Codex can forward the answer to the active turn. Direct mode can include it in the next authorized request in that turn. Questions and updates cannot become paper text. Answering a question or adopting a plan grants no permission to change requirements, run commands or contact anyone.

With local history on, ordinary chats can save pending questions, the selected page and eligible drafts. Temporary chats, incomplete private histories and questions with private fields are excluded. Paper questions stay with the original account, library, paper and activity. Manual discussions, journal and preprint conversations also check the manuscript edition.

After reopening the game, choose **Insert draft** to return to the original conversation. Check the account, materials and edition, then edit and send the draft yourself. The game keeps the card if the draft is occupied or the materials no longer match. Reopening never restores an outstanding server request, a tool approval or an MCP form.

**Before upgrading**, exit the game and back up your profile, library and research folders. Saving native thread bindings or pending questions can make the chat file unreadable in older versions. To roll back, keep new material separately and restore the backup.

The local UI handles the cards. Private answers still go to the relevant service. Keep passwords, tokens and financial information out of the form. If a receipt is missing, check the original thread before resending. A delivery receipt means the server has the message. A running command may still need to finish before the model can answer.

## 验收入口 · Verification

随包 Codex 0.180.0 的 [152 项协议索引](codex-roadmap.md)记录验收归属。[逐项表](codex-acceptance.md)列出普通聊天与研究的支持范围、例外和测试入口。真实订阅与本机合成回环分开记录。

| 组 | 能力与限制 | 回归入口 |
|---|---|---|
| B01 | 两种提问、单向通知、原画面答题、重开与隔离 | CodexLegacyQuestionTest, StudioInlineQuestionsTest, StudioQuestionHistoryTest, StudioQuestionRoutingTest |
| B02 | 请求拒绝、回执丢失、状态切换、草稿和重开 | CodexRpcRecoveryTest, CodexSteerReceiptTest, ResearchAgentTest, StudioInstructionsReopenTest |
| B03 | [模型、验证、用量和凭据边界](codex-model-account.md) | CodexServiceActivityTest, CodexRateLimitsTest, StudioAccountsTest |
| B04 | [计划、审阅、变更与告警](codex-plans.md) | CodexPlansTest, StudioPlansTest, CodexSearchConfigTest |
| B05 | [工具、审批与执行证据](codex-tool-events.md) | CodexApprovalsTest, StudioToolApprovalTest, CodexToolProtocolTest |
| B06 | [外部服务、表单与链接](codex-mcp.md) | CodexMcpServicesTest, StudioMcpSettingsTest, StudioMcpQuestionsTest |
| B07 | [线程、历史与队列](codex-thread-history.md) | CodexConversationTest, StudioThreadPanelTest, CodexThreadHistoryTest |
| B08 | [协作、插件和媒体活动](codex-extensions.md) | StudioExtensionsTest, CodexAgentsNativeTest, CodexHookAndImportTest |
| B09 | [实时会话与远程控制状态](codex-realtime.md) | CodexRealtimeProbeTest, StudioRealtimeAudioTest, StudioRealtimePageTest |
| B10 | [直连与同题对照](codex-direct.md) | ResponseQuestionParityTest, ResponseQuestionsTest, StudioDirectPublicationTest |

### Conditional features

New profiles use the bundled Codex. Choose **AI routes** in Settings to use Responses directly. External MCP servers and optional extensions need separate setup and approval. Checking Codex reads local voice support and remote status without starting a call or remote control. Live audio requires separate access, billing consent and available audio devices. Kokoro narration remains independent. The subscription connection does not provide external token management or client attestation.

### 错误与回执

- JSON-RPC 的请求、方法、参数、内部错误和过载分别处理。轮次切换取消要查看原因。没有活动轮、轮次号变动、审阅和压缩都会影响插话。只有明确拒绝的情况才允许按原轮状态再次尝试。
- 发送后断线、回执错序、队列溢出、超时和子进程退出无法单独证明消息没有送达。保留可核对的内容，不因为没看到回执就再执行一次工具。未知方法仍返回明确错误，未托管的外部令牌和客户端证明也会明确说明不可用。
- 直连和原版回环共用一组模拟题目。真实订阅权限、费用、外部 OAuth 登录、物理麦克风和跨网通话未由该回环验证。
