# 博士来信与对话恢复 · Inbox and recovery in 0.3.0

[实机图解 · 研究桌与普通聊天](../../../docs/store/feature-tour.md) · [Illustrated walkthrough](https://cyanpotion.github.io/laevateinn-math-research/en/tour.html#arrival)

## 收到来信时

在普通聊天、题面讨论、单独讲解和研究桌中，屏幕上的「博士来信」会显示来信数量。点击后查看来源和状态。多题可以前后切换，允许自填时也可以写下自己的答案。「稍后」暂时收起卡片。待答卡仅在本次运行中保留。

- 等答题要等你提交或跳过。即使服务端标记为非阻塞，只要带请求编号，仍按题号回给原请求。原服务已经结束的问题会失效。
- 异步题允许本轮继续。原轮还在运行时，回答会尝试发给原轮。若原轮已结束，符合条件的答案可插入原对话的空白草稿，修改后再发送。重新打开对应论文和书库，核对账号、对话与附件。投稿有独立授权，不借用研究桌草稿。
- 进度消息可以直接看完关闭。来信、答题和采纳计划都不会替你改研究条件、执行命令或授权对外发送。独立评审保持隔离。
- 卡片显示私密字段时，答案仍需发送给相应服务。不要输入密码、验证码、令牌或银行卡资料。卡片只接受本机交互。游戏的自动化状态只提供数量与打开状态，不提供题目或回答。

## 如果没有收到答复

查看本轮活动，先区分等待输入、审阅、压缩上下文、工具运行、限流、账号用量与断线。长命令执行期间，收到送达回执只表示服务接收了消息。模型可能要等命令退出后才会继续回答。遇到送达不确定时，请对照原会话再决定是否重发。原生队列可能在查询前已经被取空。

## Reading a letter

Open **Inbox** in chat, a topic discussion, a paper explanation or the research desk. Check the source and whether work can continue. Pick an option or write your own answer when the card allows it. **Later** keeps the card in this session. **Skip** closes a pending request. If the server already resolved it, the card expires.

An asynchronous question lets work continue. When the original turn has ended, eligible replies can go into an empty draft in the same conversation. Check the account, library, paper and attachments, then edit and send it yourself. Submission requests stay separate. Progress messages and questions never count as paper text. Confirming a plan or answering a question gives no new permission to change requirements, run commands or contact anyone.

The local UI handles the cards. Private answers still go to the relevant service. Keep passwords, tokens and financial information out of the form. If a receipt is missing, check the original thread before resending. A delivery receipt means the server has the message. A running command may still need to finish before the model can answer.

## 验收入口 · Verification

按[协议清单](codex-roadmap.md)复核随包 0.180.0 的实验版 schema。下表列出每组实现范围和复现入口。原版回环使用本机合成服务，录制数据不要求真实订阅。协议对照统计每项的验收归属，未授权能力和条件接入项另列。测试不证明线上模型一定会发问或遵循建议。

| 组 | 能力与限制 | 回归入口 |
|---|---|---|
| B01 | 两种提问、仅通知、取消、迟答、隔离 | CodexQuestionsTest, DoctorChatSteeringJourneyTest, StudioQuestionsTest, StudioQuestionRoutingTest, CodexQuestionChannelsTest |
| B02 | 请求拒绝、回执丢失、状态切换、草稿和重开 | CodexRpcRecoveryTest, CodexSteerReceiptTest, ResearchAgentTest, StudioInstructionsReopenTest |
| B03 | [模型、验证、用量和凭据边界](codex-model-account.md) | CodexServiceActivityTest, CodexRateLimitsTest, StudioAccountsTest |
| B04 | [计划、审阅、变更与告警](codex-plans.md) | CodexPlansTest, StudioPlansTest, CodexSearchConfigTest |
| B05 | [工具、审批与执行证据](codex-tool-events.md) | CodexToolProtocolTest, CodexResearchToolsTest |
| B06 | [受信任服务的表单与链接](codex-mcp.md) | CodexMcpTest, StudioMcpQuestionsTest |
| B07 | [线程、历史与队列](codex-thread-history.md) | CodexThreadHistoryTest, ProjectCodexTest, StudioChatTransportTest |
| B08 | [协作、插件和媒体活动](codex-extensions.md) | CodexExtensionsTest, CodexPhaseTest |
| B09 | [实时会话适配与远程控制状态](codex-realtime.md) | CodexRealtimeTest, CodexRealtimeProbeTest, StudioRealtimeTest |
| B10 | [调试直连对照](codex-differences.md#030-内部直连问答和回执) | ResponseQuestionParityTest, ResponseQuestionsTest, StudioDirectQuestionsTest |

### Conditional features

The desktop uses the bundled Codex by default. Direct Responses access remains a debug option. External MCP servers require a trusted integration. The local settings check reads the voice catalogue and remote status. Live audio needs an explicitly authorized host for the microphone, playback or WebRTC. The game does not start remote control. Local Kokoro narration works independently. The subscription connection does not provide external token management or client attestation. These limits also apply when the service asks for additional access mid-turn.

### 错误与回执

- JSON-RPC 的请求、方法、参数、内部错误和过载分别处理。轮次切换取消要查看原因。没有活动轮、轮次号变动、审阅和压缩都会影响插话。只有明确拒绝的情况才允许按原轮状态再次尝试。
- 发送后断线、回执错序、队列溢出、超时和子进程退出无法单独证明消息没有送达。保留可核对的内容，不因为没看到回执就再执行一次工具。未知方法仍返回明确错误，未托管的外部令牌和客户端证明也会明确说明不可用。
- 直连调试模式和原生回环共用一组模拟题目。真实订阅权限、费用、外部 OAuth 登录、物理麦克风和跨网通话未由该回环验证。
