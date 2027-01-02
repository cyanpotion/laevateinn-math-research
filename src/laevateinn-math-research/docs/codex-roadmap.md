# Codex 与 Paseo 兼容性版本排期

**当前源码**　[逐项功能验收表](codex-acceptance.md)按普通聊天和论文研究分别列出完整支持、条件支持、明确不支持和未实现。复验时将通知、请求、主动操作和真实服务分开。新增阅读室的范围见[阅读验收表](reading-acceptance.md)。

## 已发行基线

2027 年 1 月 2 日，[0.3.0 博士来信](../../../docs/store/release-0.3.0.md)已在 GitHub 和 itch.io 统一发行。Steam 两个 depot 已暂存。十个批次共用一个公开标签，均按[完整清单](codex-protocol-audit.md)与[原版对照](codex-differences.md)核对。[0.3.0 当时的支持范围](https://github.com/cyanpotion/laevateinn-math-research/blob/v0.3.0/src/laevateinn-math-research/docs/codex-inbox.md)保留原始入口与限制。下文保留验收标准，后续升级随包 Codex 时沿用。

## 0.3.0 并行工作与验收条件

| 内部批次 | 交付目标 | 通过条件 |
|---|---|---|
| B01 问答 · P0 | 博士主动提问 | 同版完成等答题、异步题和单向进展通知。覆盖普通聊天、题面、单独讲解、研究桌、手动讨论、投稿和预印本。支持新旧 RPC 名、数字和字符串编号、选项、自由回答、多题、稍后、跳过、不重复发送、请求失效和异步晚答。通知不得当最终答案。两种语言实测。独审隔离，问答不改变研究要求 |
| B02 恢复 · P1 | 请求拒绝、插话与断线恢复 | 识别下表五类 RPC 错误、输入过长、服务退出、预期轮不符、无活动轮、审阅或压缩中不可插话。识别请求取消原因和原生重试。错序、截断、队列溢出、超时、服务退出均保留可恢复草稿。只有明确未执行才重试。无重复工具、写稿、抽卡或账单。验证仅通知与仅终态快照 |
| B03 模型 · P1 | 模型、用量与认证 | 模型改路和验证、登录和授权恢复、令牌刷新、证明能力、上下文用量、账号及各级消费上限。模拟令牌轮换、切号、失效与无证明环境。区分 401、403、429、5xx 和其他 HTTP 状态。外部凭据只用受支持接口，无证明时说明受限，不伪造或记录明文 |
| B04 计划 · P1 | 计划和修改可见性 | 计划增量、进度、变更对照、进出审阅及 Paseo 的计划确认交互。区分接受计划、回答问题、研究要求变更和执行许可。配置、弃用及审核告警可定位。只展示公开摘要，验证私有推理和未脱敏诊断不会进入界面、MCP 或历史 |
| B05 工具 · P1 | 工具结果、权限与进程 | 新旧审批、补丁、权限、动态工具、函数结果、终端交互、进程退出、沙箱及文件活动。审计回放与实际通道同测。只读状态不应误杀研究。覆盖未知工具、隔离拒绝、暂停和重复回执。不得新增本机操作限制或借问答扩大执行权限 |
| B06 MCP · P1 | MCP 交互与检索证据 | 表单、URL 请求、授权完成、启动状态及工具进度。受支持服务允许明确接受、拒绝或取消，未配置时明确说明。检索授权、来源、重试后证据及引用保持一致。验证无外部 MCP 时正常运行 |
| B07 历史 · P2 | 线程、历史、项目与队列 | 按账号、书库、论文、线程核对归档、已读、撤回、恢复、附件、搜索、环境、设置、目标、预测和压缩。原生队列与游戏队列去重。旧档升级与回滚，换论文、重开、断线和晚答不串线 |
| B08 扩展 · P2 | 协作、扩展与媒体消息 | 区分多代理活动、等待、钩子、技能、应用、插件、外部配置、看图和生图状态。可识别消息不导致整轮失败。未启用能力给出清晰状态。验证子代理不能把问题或材料投给错误的论文、账号或独审 |
| B09 实时 · P2 | 实时会话 | 原生实时启动、项目、字幕、双向音频、SDP、失败、关闭和远程控制状态。校验主动开启、权限撤销、设备切换、断流和不支持的环境。与本地 Kokoro 各自独立，默认不打开麦克风和远程控制 |
| B10 直连 · P2 | Responses 直连与全量复验 | 同题复验直连与原生，覆盖 function_call、message、web_search_call、reasoning、refusal、流错误、未知输出、订阅路由和参数不支持、HTTP 状态和用量。对直连单独验证提问能力与降级。执行下表全部案例，发布支持范围、剩余差异与双语升级指引 |

### 合并与发版规则

1. 对每一项明确区分已支持并回归、补接入、条件接入和明确拒绝。已支持项也有复验批次。协议可表示某项操作，不等于产品应自动授予权限。未知方法保留明确兜底，未启用能力不能冒充成功。
2. 每组记录原版版本、复现输入、原版行为、游戏行为、自动化或人工证据、例外原因及剩余影响。合成用例不接触真实订阅。真实服务验收按对应账号和费用授权执行。未完成的条目保留开放状态。不能以未实现的占位符代替验收，不能提前发布。
3. 每次更新原版时与下方清单重新对照，新增条目先指定负责人和验收批次。统一发行按[三渠道规范](../../../docs/release-channels.md)，正式 AppID 就绪前暂存 Steam。
4. [旧版后续计划](post-release.md)中的直连开放和同题对照以本表为准。实验黑板、换装、段落锁定、跨论文调度和新的表现类功能排在这批兼容性工作之后再评估。历史上已搁置或取消的事项不因本表自动重启。

### 汇合顺序

- 先稳定问答路由和失败恢复，共享一个读写通道。所有功能采用同一线程、轮次和授权判断。
- 模型、计划、工具、MCP、历史、扩展、实时、直连并行接入。核对通知归属、独审隔离和同一条消息只处理一次。
- 以 0.2.1 作为升级基线，执行两端实机协议对照、Windows 原生和无窗口旅程、Linux 自动构建、双语物料检查。统一一份 0.3.0 变更日志。

## 逐项索引

随包 Codex 0.180.0。下表包含 10 种服务端请求、90 种通知、19 种消息、5 种 RPC 错误和 28 种具名轮次错误。共 152 项，按类型和名字分别计数。旧名、异步消息字段、HTTP、直连和审计回放在上表明确安排。每行批次为主要验收归属，不妨碍更早补齐。

| 内部批次 | 协议类型 | 项目 |
|---|---|---|
| B01 问答 | request | `item/tool/requestUserInput` |
| B01 问答 | notification | `serverRequest/resolved` |
| B01 问答 | item | `userMessage`、`agentMessage` |
| B02 恢复 | notification | `error`、`thread/status/changed`、`turn/started`、`turn/completed`、`item/started`、`item/completed`、`rawResponseItem/completed`、`rawResponse/completed`、`item/agentMessage/delta` |
| B02 恢复 | rpc | `-32600`、`-32601`、`-32602`、`-32603`、`-32001` |
| B02 恢复 | error | `contextWindowExceeded`、`flexUnavailable`、`serverOverloaded`、`policyCapacityUnavailable`、`httpConnectionFailed`、`responseStreamConnectionFailed`、`internalServerError`、`badRequest`、`responseStreamDisconnected`、`responseTooManyFailedAttempts`、`activeTurnNotSteerable`、`other` |
| B03 模型 | request | `account/chatgptAuthTokens/refresh`、`attestation/generate` |
| B03 模型 | notification | `thread/tokenUsage/updated`、`thread/sample/textDelta`、`account/updated`、`account/gatewayOAuth/changed`、`account/rateLimits/updated`、`model/rerouted`、`model/verification`、`modelProvider/authRecoveryStarted`、`modelProvider/authRecoveryCompleted`、`model/safetyBuffering/updated`、`account/login/completed` |
| B03 模型 | error | `sessionBudgetExceeded`、`usageLimitExceeded`、`apiKeySpendLimitExceeded`、`projectSpendLimitExceeded`、`organizationSpendLimitExceeded`、`gatewaySpendLimitExceeded`、`rateLimitExceeded`、`modelNotFound`、`unauthorized` |
| B04 计划 | notification | `turn/diff/updated`、`turn/plan/updated`、`item/plan/delta`、`item/reasoning/summaryTextDelta`、`item/reasoning/summaryPartAdded`、`item/reasoning/textDelta`、`turn/moderationMetadata`、`warning`、`deprecationNotice`、`configWarning` |
| B04 计划 | item | `plan`、`reasoning`、`enteredReviewMode`、`exitedReviewMode` |
| B05 工具 | request | `item/commandExecution/requestApproval`、`item/fileChange/requestApproval`、`item/permissions/requestApproval`、`item/tool/call`、`applyPatchApproval`、`execCommandApproval` |
| B05 工具 | notification | `item/autoApprovalReview/started`、`item/autoApprovalReview/completed`、`autoApprovalReview/strictReviewRequired`、`command/exec/outputDelta`、`process/outputDelta`、`process/exited`、`item/commandExecution/outputDelta`、`item/commandExecution/terminalInteraction`、`item/fileChange/outputDelta`、`item/fileChange/patchUpdated`、`fs/changed`、`guardianWarning`、`windows/worldWritableWarning`、`windowsSandbox/setupCompleted` |
| B05 工具 | item | `functionCallOutput`、`commandExecution`、`fileChange`、`dynamicToolCall` |
| B05 工具 | error | `inferenceHookDenied`、`cyberPolicy`、`bioPolicy`、`misalignmentPolicyViolation`、`tooManyDenials`、`sandboxError` |
| B06 MCP | request | `mcpServer/elicitation/request` |
| B06 MCP | notification | `item/mcpToolCall/progress`、`mcpServer/oauthLogin/completed`、`mcpServer/startupStatus/updated`、`mcpServer/event/stream/notification` |
| B06 MCP | item | `mcpToolCall`、`webSearch` |
| B07 历史 | notification | `thread/started`、`thread/readState/changed`、`thread/archived`、`thread/deleted`、`thread/unarchived`、`thread/closed`、`thread/reverted`、`thread/name/updated`、`thread/section/changed`、`thread/attachment/updated`、`thread/goal/updated`、`thread/prediction/updated`、`thread/goal/cleared`、`thread/queue/changed`、`project/changed`、`thread/project/updated`、`thread/environment/connected`、`thread/environment/disconnected`、`thread/settings/updated`、`thread/search/partial`、`thread/compacted`、`fuzzyFileSearch/sessionUpdated`、`fuzzyFileSearch/sessionCompleted` |
| B07 历史 | item | `contextCompaction` |
| B07 历史 | error | `threadRollbackFailed` |
| B08 扩展 | notification | `skills/changed`、`hook/started`、`hook/completed`、`app/list/updated`、`externalAgentConfig/import/progress`、`externalAgentConfig/import/completed` |
| B08 扩展 | item | `hookPrompt`、`collabAgentToolCall`、`subAgentActivity`、`imageView`、`sleep`、`imageGeneration` |
| B09 实时 | notification | `remoteControl/status/changed`、`thread/realtime/started`、`thread/realtime/itemAdded`、`thread/realtime/item/started`、`thread/realtime/item/transcript/delta`、`thread/realtime/item/completed`、`thread/realtime/transcript/delta`、`thread/realtime/transcript/done`、`thread/realtime/outputAudio/delta`、`thread/realtime/sdp`、`thread/realtime/error`、`thread/realtime/closed` |
