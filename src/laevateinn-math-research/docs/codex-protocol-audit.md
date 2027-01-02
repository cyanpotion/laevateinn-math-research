# Codex 对话兼容性清单

[0.3.0 并行排期](codex-roadmap.md)覆盖下文所有类别。以下保留修复前行为，用于回归对照。

基线为游戏 [0.2.1 候选代码](https://github.com/cyanpotion/laevateinn-math-research/tree/2fd64e89) 和随包 [Codex 0.180.0](https://github.com/openai/codex/tree/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs)。Paseo 对照使用 71d7d784 的 `packages/server/src/server/agent/providers/codex-app-server-agent.ts`。按协议和源码静态核对，触发条件与实际发生频率分开记录。P0 表示下一版必须交付，P1 表示影响现有能力，P2 表示可选扩展。隔离项需另作产品决定。

## P0 · 0.3.0 两条提问路径一起验收

- 等答型。游戏的模型目录虽然列出 `message_user.request_user_input`，原生默认配置仅允许在 Plan 模式调用。即使消息已抵达游戏，带 ID 的请求仍被回绝。需要启用 Default 模式，对照 Paseo 按题号回送选项或文字，支持多题、取消、失效和原轮继续。请求的 `isBlocking=false` 仍有 RPC 编号，与下一项不同。原生 TUI 有自己的自动解决策略，Paseo 的问题卡等待显式回答。
- 异步型。原生 `request_user_input_async` 需要模型目录明确声明。游戏清空了实验工具。原生把题目放进 `agentMessage` 的 `delivery=async` 与 `questions`，也会标 `phase=final_answer`。旧游戏忽略元数据，可能把问题当最终回复或研究正文。必须隔离消息，允许继续工作，回答作为新的玩家输入交回相应会话，防止跨论文、串号与重复投递。仅通知的 `send_message_to_user_async` 没有问题，同样不能充当最终回复。
- 覆盖普通聊天、题面、论文讲解、研究桌和其他有玩家交互的 Codex 对话。问答不隐含研究条件变更、执行授权和外部发送。独审保持隔离。已结束或失去原授权时，不静默另开计费请求。原始 Responses 直连不使用 App Server。
- 依据见 [原生工具注册](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/spec_plan.rs#L1626-L1701)、[异步提问](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/handlers/request_user_input_async.rs)、[默认模式开关](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/features/src/lib.rs#L2626-L2632)。Paseo 注册新旧提问名，并按题号回传，未见对新版异步题目数组的专门分支。

## 游戏收到的服务端请求

[协议全部 10 项](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/ServerRequest.ts) 与 [游戏读取与回复](https://github.com/cyanpotion/laevateinn-math-research/blob/2fd64e89/src/laevateinn-math-research/src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexStdio.java#L139-L192) 对照。以下为旧版行为。

| 方法 | 游戏回复 | 影响和建议 |
|---|---|---|
| `item/tool/requestUserInput` | -32601 | P0，玩家收不到等答题。Codex 可能把错误转换为空答案 |
| `mcpServer/elicitation/request` | -32601 | P2，外部 MCP 表单、URL 授权流程缺失。游戏 Codex 子进程没有配置外部 MCP |
| `account/chatgptAuthTokens/refresh` | -32601 | 外部令牌托管模式缺失。现用独立提供商，续期属于原账号流程 |
| `attestation/generate` | -32601 | 需要客户端证明的环境未接入。不能伪造证明 |
| `applyPatchApproval` | -32601 | 旧式补丁审批，无兼容处理 |
| `execCommandApproval` | -32601 | 旧式命令审批，无兼容处理 |
| `item/tool/call` | 条件性 -32601 | 未挂载研究工具时不接收。挂载后还会核对轮次、工具和参数，异常可能终止本轮 |
| `item/commandExecution/requestApproval` | decline | 原生命令审批，隔离策略。游戏的工作区命令另有执行链 |
| `item/fileChange/requestApproval` | decline | 原生写文件审批，同上 |
| `item/permissions/requestApproval` | 空权限，仅本轮 | 额外权限默认不给，问答不能代替授权 |

另有 Paseo 兼容的旧名 `tool/requestUserInput`，不计入上面 10 项。其余未知方法走相同兜底。另一个 -32601 位于 `codexaudit/ApprovalSession`，用于审计回放，未看到主链调用。不能仅修改审计类。

## Codex 对游戏请求的错误回复

[原生错误定义](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/error_code.rs)、[输入错误](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/request_processors/turn_processor.rs#L657-L668)、[插话拒绝](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/request_processors/turn_processor.rs#L1386-L1475)。这五类来自对端。旧版 `CodexStdio.requestFrame` 只保留 REJECTED 与一个超长标记。研究诊断可能显示 UNKNOWN。

| 错误码 | 例子 | 游戏丢失的信息与建议 |
|---|---|---|
| -32600 | 无活动轮、预期轮不符、审阅或压缩不可插话，服务退出含 `reason=serverShuttingDown` | P1，忽略 `data.codexErrorInfo.activeTurnNotSteerable`。保留插话草稿，核实送达再重连 |
| -32601 | 对端不认识游戏调用的方法 | P1，提示版本或能力不匹配，保留原输入 |
| -32602 | 参数与输入超长 | P1，仅 `turn/start` 精确匹配固定英文长度提示。忽略 `data.input_error_code`，可能漏掉插话超长 |
| -32603 | 内部失败 | P1，区别本地协议错误与对端内部故障 |
| -32001 | 过载、队列繁忙 | P1，未专门识别。仅有明确未执行证据时才可安全重试 |

`turnTransition` 为原生结束在途请求的结构化原因，勿当成新的错误码。也不要把标准 JSON-RPC 的每种理论错误都计为该版本的实际返回。拒绝诊断只应保留可信枚举，原始错误文本和 data 可能含有私密内容。

### 轮次、HTTP 与断线

- [CodexErrorInfo](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/v2/CodexErrorInfo.ts) 与 JSON-RPC 错误走不同代码。游戏已分类上下文、各级消费上限、限流、认证、模型、策略、沙箱、临时服务异常、回滚和四类连接问题。审阅和压缩的不可插话在轮次错误中能识别，RPC 返回路径丢失。other 或新增类型落入 FAILED。部分失败进入上层账号或限流逻辑，不能只看研究诊断的 default 就判定未处理。
- 连接错误中 401、403、429、5xx 有单独映射，其他有效 HTTP 状态可留数值但缺专门分类。原生 `willRetry` 已支持。消息错序、损坏、队列溢出、写失败和超时仍是独立本地故障，禁止盲重放已执行工具。
- 直连 `inference/ResponseTransport` 单独处理 HTTP、订阅、上下文、模型等异常。旧版 `ResponsesClient` 识别 function_call、message、web_search_call、reasoning，陌生输出类型触发 UNSUPPORTED / unknown_output_item。拒答为 RESTRICTED。该链上不存在 -32601 问答回调。

## 通知、消息与能力缺口

- P1，未消费 `serverRequest/resolved` 和线程状态。可能显示已失效的卡片或误把等待用户当断流。
- P1，`turn/plan/updated`、`item/plan/delta`、`turn/diff/updated` 没有结构化展示。Paseo 还有本地合成的计划确认。游戏允许 plan 消息通过，但没有对应的确认流程。
- P1，模型改路、验证、账号刷新状态、配置和弃用告警缺少专门提示。可能误判实际模型、进度和故障原因。不得展示未脱敏诊断或私有推理。
- P2，线程目标、原生队列、历史回滚、项目与环境切换、技能、插件、远程控制、实时音频等没有完整映射。游戏自有队列和本地 Kokoro 是独立能力。
- 隔离项，`item/commandExecution/outputDelta`、`item/commandExecution/terminalInteraction`、`item/fileChange/outputDelta`、`item/fileChange/patchUpdated`、`item/mcpToolCall/progress` 进入当前轮后会导致 UNEXPECTED_TOOL。原生审批复核显示 approved 也会终止。不能通过放开未知工具修复问答。

### 19 类 ThreadItem 的旧版处理

| 策略 | 类型 |
|---|---|
| 允许通过，具体显示仍有差异 | userMessage、agentMessage、plan、reasoning、contextCompaction |
| 有条件 | webSearch 仅启用检索，dynamicToolCall 仅匹配已挂载研究工具，commandExecution 和 fileChange 仅接受 declined |
| 收到即可能终止此轮 | hookPrompt、functionCallOutput、mcpToolCall、collabAgentToolCall、subAgentActivity、imageView、sleep、imageGeneration、enteredReviewMode、exitedReviewMode |

来源为 [ThreadItem](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/v2/ThreadItem.ts)。上述行为也适用于终态快照。应进一步分离只读展示项与执行能力。尤其要回归 functionCallOutput、sleep、审阅进出标记和单纯状态消息。现有隔离使多数能力在普通对话中不会被声明。

### 通知逐项核对

按 [ServerNotification](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/ServerNotification.ts) 核对 90 项。进入读取队列仅说明可能进一步处理，仍有订阅开关、线程轮次、参数完整性、公开内容和工具策略检查。未进入队列包括合理忽略和缺失能力。

#### 进入读取队列（17 项）

- `account/rateLimits/updated`
- `error`
- `item/started`、`item/autoApprovalReview/completed`、`item/completed`、`item/agentMessage/delta`、`item/commandExecution/outputDelta`、`item/commandExecution/terminalInteraction`、`item/fileChange/outputDelta`、`item/fileChange/patchUpdated`、`item/mcpToolCall/progress`、`item/reasoning/summaryTextDelta`、`item/reasoning/summaryPartAdded`
- `rawResponseItem/completed`
- `thread/tokenUsage/updated`
- `turn/started`、`turn/completed`

#### 未进入读取队列（73 项）

- `account/updated`、`account/gatewayOAuth/changed`、`account/login/completed`
- `app/list/updated`
- `autoApprovalReview/strictReviewRequired`
- `command/exec/outputDelta`
- `configWarning`
- `deprecationNotice`
- `externalAgentConfig/import/progress`、`externalAgentConfig/import/completed`
- `fs/changed`
- `fuzzyFileSearch/sessionUpdated`、`fuzzyFileSearch/sessionCompleted`
- `guardianWarning`
- `hook/started`、`hook/completed`
- `item/autoApprovalReview/started`、`item/plan/delta`、`item/reasoning/textDelta`
- `mcpServer/oauthLogin/completed`、`mcpServer/startupStatus/updated`、`mcpServer/event/stream/notification`
- `model/rerouted`、`model/verification`、`model/safetyBuffering/updated`
- `modelProvider/authRecoveryStarted`、`modelProvider/authRecoveryCompleted`
- `process/outputDelta`、`process/exited`
- `project/changed`
- `rawResponse/completed`
- `remoteControl/status/changed`
- `serverRequest/resolved`
- `skills/changed`
- `thread/started`、`thread/status/changed`、`thread/readState/changed`、`thread/archived`、`thread/deleted`、`thread/unarchived`、`thread/closed`、`thread/reverted`、`thread/name/updated`、`thread/section/changed`、`thread/attachment/updated`、`thread/goal/updated`、`thread/prediction/updated`、`thread/goal/cleared`、`thread/queue/changed`、`thread/project/updated`、`thread/environment/connected`、`thread/environment/disconnected`、`thread/settings/updated`、`thread/sample/textDelta`、`thread/search/partial`、`thread/compacted`、`thread/realtime/started`、`thread/realtime/itemAdded`、`thread/realtime/item/started`、`thread/realtime/item/transcript/delta`、`thread/realtime/item/completed`、`thread/realtime/transcript/delta`、`thread/realtime/transcript/done`、`thread/realtime/outputAudio/delta`、`thread/realtime/sdp`、`thread/realtime/error`、`thread/realtime/closed`
- `turn/diff/updated`、`turn/plan/updated`、`turn/moderationMetadata`
- `warning`
- `windows/worldWritableWarning`
- `windowsSandbox/setupCompleted`
