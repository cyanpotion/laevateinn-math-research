# MCP 与检索证据 · MCP and search evidence

## 简体中文

0.3.0 对照随包 Codex 0.180.0 的 [MCP 请求与回复](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/mcp.rs)、[特权审批标记](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/protocol/src/mcp_approval_meta.rs)和[原生请求处理](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/bespoke_event_handling.rs)。

**默认配置。** 游戏给独立 Codex 进程设置并核对 `mcp_servers={}`。不会加载个人 MCP 配置、创建授权或自动打开浏览器。网页检索由本次会话的检索授权单独控制。游戏没有外部服务设置入口。

**有条件支持。** 已配置服务的宿主在 `turn/start` 确认后、收取本轮事件前，调用 `CodexAppServer.mcp` 绑定已核实的服务名、环境、工具名、HTTPS 域名、登录编号与订阅编号。下一轮重新绑定。接收表单还需要本轮的 `questions` 界面和授权复核。独审不能绑定这些服务。

- `mcpServer/elicitation/request` 的 `form`、`openai/form` 和 `openaiForm` 可显示扁平表单，包括文字、整数、数值、布尔值、单选、多选、必填和范围校验。默认值不会自动发送。接受才发送填写的字段，拒绝或取消只发送决定。
- `url` 仅显示获准的 HTTPS 来源和可公开的提示。玩家自行在可信服务中完成操作后可确认。游戏不会转交链接中的路径、参数或令牌，确认动作也不会把登录状态改为成功。
- 只有本机玩家可操作相应按钮。表单内容不会作为对话、研究条件或工具审批发送。重复、失效、跨轮、撤权和重试前的卡片不能补答。启动时没有轮次的请求直接取消。未配置的请求会取消，当前会话会提示服务不可用。未支持的表单、特权审批和设备验证不会被自动放行。
- `mcpServer/startupStatus/updated`、`mcpServer/oauthLogin/completed`、`mcpServer/event/stream/notification` 与 `item/mcpToolCall/progress` 只显示固定状态。登录结果要匹配原登录编号，订阅更新要匹配订阅编号，工具进度要有本轮的对应调用。不会显示服务器诊断、工具参数和结果。未获准的 `mcpToolCall` 即使只见于终态快照也会触发隔离。
- `webSearch` 沿用原有检索授权。原生检索开始、界面结果与底层成功事件要对应，研究引用需要可核验的页面操作。普通聊天的检索线索与实际打开页面分开显示。重试只沿用此前已结算且仍能核对的研究页面。MCP 回执、进度或返回的网址不能填补检索证据。

**验证。** `CodexMcpTest` 使用模拟管道核对双方的 JSON 回执。`StudioMcpQuestionsTest` 在无窗口的中英文研究室中点击本机按钮并验证远程点击被拒绝。`CodexSearchConfigTest` 核对随包程序的实际配置，`CodexWebSearchProbeTest` 和 `CodexSettledSearchProbeTest` 使用随包程序与本机模拟 Responses 端点复验来源、引用和断线重试。未使用真实外部 MCP 服务或真实账号。

## English

The game starts an isolated Codex 0.180.0 process with an empty MCP server list. It checks that setting and leaves personal integrations disconnected. There is no in-game setup for external services. Hosted web search requires separate permission.

A host with an existing connection can bind previously verified servers, environments, tools, HTTPS hosts, login IDs and subscriptions to one acknowledged turn via `CodexAppServer.mcp`. The host must also supply the local question interface and authorization check. Independent review keeps these connections disabled.

- Flat forms support text, integers, numbers, booleans and single or multiple choices. Only **Accept** submits entered values. **Decline** and **Cancel** carry no answers. Defaults are never sent automatically.
- URL requests show the approved HTTPS origin. Complete the step directly with the trusted service before accepting. The game leaves your browser closed and waits for a matching login event before reporting authorization success.
- Only local controls can make these decisions. Expired requests cannot be answered later. Unconfigured requests are cancelled and the player sees an availability notice. Approval requests and device verification require separate capabilities.
- Only fixed server, login and tool status labels reach the activity view. The client checks the original login, subscription and active tool IDs. Unexpected tools remain blocked even when they appear only in a final snapshot.
- MCP results cannot establish that a page was searched or opened. The game checks matching web search events and distinguishes chat references from confirmed page access. Research can retain verified pages from a settled tool round across an interrupted request.

The checks above use simulated MCP messages, local clicks in both languages without a game window, and the bundled Codex executable with a loopback Responses service. No live MCP login or external account was used.
