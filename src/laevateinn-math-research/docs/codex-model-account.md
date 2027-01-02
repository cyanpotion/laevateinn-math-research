# Codex 模型、用量与账号 · Models, usage and accounts

## 0.3.0 玩家说明

- 打开聊天的「本轮活动」可查看服务改用模型、访问验证、安全缓冲和授权恢复提示。只展示可辨认的公开模型名称。未识别的别名只显示改路提示。模型选择偏好保持不变。独立评审的内容不会发到主笔的活动中。
- 最近请求用量和模型上下文窗口都以 token 为单位。同一轮可能包含多次请求。用量账本仍按已核实的累计差额计算。余额和重置时间以服务提供的信息为准。
- 登录状态通知只说明原生服务的变化。在游戏的账号管理中核对订阅授权。账号变化后，旧连接停止接收无法确定归属的用量读数。限流与用量用尽分开处理，限流本身不会停用账号。
- 游戏使用自己的订阅授权流程。账号用量报告列出本连接的限制。要求客户端证明或外部托管令牌的服务可能无法使用。不要把令牌或登录链接粘贴进聊天。

## Player guide

Open the activity log for this turn to see model changes, access checks, safety buffering and authorization recovery. The log shows recognizable public model names and hides private aliases. A routing change leaves your preferred model intact.

The log compares the latest request’s token count with the model context window. A turn can involve several requests. The ledger uses verified changes in cumulative counts. Check your plan provider for the remaining balance.

Use Accounts to verify your subscription. Native sign-in notices cannot switch your game account. After an account change, the old connection stops accepting unattributed meter readings. Rate limiting alone will not pause your account.

The usage report lists the connection’s limits. Services requiring client attestation or externally managed tokens may be unavailable. Keep credentials and sign-in links out of chat.

## Codex 0.180.0 对照与复验

按[服务端通知](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/ServerNotification.ts)与[轮次错误](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/v2/CodexErrorInfo.ts)核对。以下为本机无窗口模拟结果，包含合成 stdio 消息、OAuth 回环和双语显示测试，未调用真实订阅。

| 原版接口与模拟输入 | 0.3.0 行为及验证 |
| --- | --- |
| `model/rerouted`、`model/verification`、`model/safetyBuffering/updated`、`modelProvider/authRecoveryStarted`、`modelProvider/authRecoveryCompleted` | 核对已确认线程和轮次。跨轮、跨线程事件不展示。仅显示固定提示和可辨认的模型名。授权恢复完成的通知不代表本轮成功。见 `CodexServiceActivityTest`。 |
| `account/updated`、`account/login/completed`、`account/gatewayOAuth/changed`、`account/rateLimits/updated` | 只在对应连接的已确认轮次显示状态，过滤登录链接、原始诊断和账号标识。模拟原生切号再切回，旧连接的读数仍作废。同一身份的 `workspaceRoutingReady` 保留读数。见 `CodexRateLimitsTest`、`CodexStdioReloginTest`。 |
| `thread/tokenUsage/updated`、`thread/sample/textDelta` | 重复快照不重复入账。窗口无效时不显示。原版采样增量属于独立的 `thread/sample` 请求，游戏未发出这类请求，收到孤立片段直接丢弃。见 `CodexAppServerTest`、`CodexServiceActivityTest`。 |
| `sessionBudgetExceeded`、`usageLimitExceeded`、`apiKeySpendLimitExceeded`、`projectSpendLimitExceeded`、`organizationSpendLimitExceeded`、`gatewaySpendLimitExceeded`、`rateLimitExceeded`、`modelNotFound`、`unauthorized` | 分别提示会话预算、账号用量、四级支出限制、请求速率、模型和授权问题。连接类错误区分 HTTP 401、403、429、5xx 及其他有效状态，保留状态码。消息不授权重发。见 `CodexUsageStopTest`、`StudioChatTransportTest`、`CodexServiceActivityTest`。 |
| [外部令牌刷新](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/external_auth.rs)与[客户端证明](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/attestation.rs) | 原版仅在外部托管模式请求 `account/chatgptAuthTokens/refresh`，证明需显式协商。游戏沿用订阅续期，未建立外部托管登录，声明 `requestAttestation=false`。意外收到刷新或 `attestation/generate` 时按原请求编号返回具体的不可用原因，绝不返回订阅令牌或虚构证明。见 `ChatGptAuthTest`、`ChatGptAccountsTest`、`CodexServiceActivityTest`、`StudioAccountsTest`。 |
