# MCP 与检索证据 · MCP and search evidence

## 简体中文

随包 Codex 0.180.0 的协议参考包括 [MCP 请求与回复](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/mcp.rs)、[特权审批标记](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/protocol/src/mcp_approval_meta.rs)和[原生请求处理](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/bespoke_event_handling.rs)。

### 连接受信任的服务

1. 选择账号，打开 **研究设置 → 工具与扩展 → MCP 服务**。游戏按账号保存服务，默认列表为空，不导入个人 Codex 配置。独立审稿不接入玩家服务。网页检索另行授权。
2. 选择 **+ HTTP** 或 **+ stdio**。保留表单前三行的字段名，依次填写服务名、地址或程序、允许回合卡片打开的网页域名。服务名可用英文字母、数字、下划线和连字符。网页域名可以留空，多个域名用逗号隔开，只匹配完整域名。
   - HTTP 服务填写 HTTPS 地址，不含用户名、密码、查询参数或片段。只有本机回环地址允许 HTTP。请勿把密钥写进路径。
   - stdio 填写本机可执行文件的绝对路径，Windows 使用 `.exe`。从第四行起每行一个参数，空格无需加引号。参数会保存在玩家档案并出现在进程命令行，不能填入凭据。**启用后检查服务、试用工具或启动已授权的会话都可能运行这个程序。** 它拥有本机用户的权限，请核对程序来源和全部参数。
3. 新增或更换目标后服务停用。核对后启用，选择 **检查服务与工具**。需要 OAuth 时选择 **登录授权**，核对来源后点击 **在浏览器中打开**。游戏等候原生引擎返回与本次登录编号和服务名匹配的成功回执。服务需支持引擎的自动客户端注册方式。
4. 对需要的工具逐项选择 **授权**。无工具授权的服务不会加载进聊天或研究。授权后普通聊天和一般研究可持续调用选定工具，无需每次确认。调用可能发送内容、修改外部资料，服务公开的资源也可能被读取。**试用** 会在确认 JSON 对象参数后实际调用一次工具，可能产生外部影响。
5. 可单独撤销工具、停用、编辑或删除服务。变更会使旧会话失效。更换服务名、地址、程序或参数时需要重新授权。**清除本机登录** 同时清除工具授权并停用服务。若要撤销服务提供方保留的授权，请在提供方的账号设置中处理。

### 登录与回合边界

本机登录使用系统的用户凭据保护功能。只有独立的管理进程在临时目录中使用原生 OAuth 文件，结束或取消后清理。普通会话通过独立进程环境变量使用访问令牌。登录到期时可重新检查服务或登录。游戏逐项核对原生配置中的服务、执行环境、工具清单与授权。不会给整个服务设置自动批准。

- `mcpServer/elicitation/request` 的 `form`、`openai/form` 和 `openaiForm` 可显示扁平表单，包括文字、整数、数值、布尔值、单选、多选、必填和范围校验。默认值不会自动发送。接受才发送填写的字段，拒绝或取消只发送决定。
- `url` 仅显示获准的 HTTPS 来源和可公开的提示。卡片有效时，玩家可点击 **在浏览器中打开**，浏览器会收到完整链接。路径和参数不会进入聊天。完成后需单独确认，确认不会把登录状态改为成功。
- 只有本机玩家可操作相应按钮。表单内容不会作为对话、研究条件或工具审批发送。重复、失效、跨轮、撤权和重试前的卡片不能补答。启动时没有轮次的请求直接取消。未配置的请求会取消，当前会话会提示服务不可用。未支持的表单、特权审批和设备验证不会被自动放行。
- `mcpServer/startupStatus/updated`、`mcpServer/oauthLogin/completed`、`mcpServer/event/stream/notification` 与 `item/mcpToolCall/progress` 只显示固定状态。登录结果要匹配原登录编号，订阅更新要匹配订阅编号，工具进度要有本轮的对应调用。不会显示服务器诊断、工具参数和结果。未获准的 `mcpToolCall` 即使只见于终态快照也会触发隔离。
- `webSearch` 沿用原有检索授权。原生检索开始、界面结果与底层成功事件要对应，研究引用需要可核验的页面操作。普通聊天的检索线索与实际打开页面分开显示。重试只沿用此前已结算且仍能核对的研究页面。MCP 回执、进度或返回的网址不能填补检索证据。

**验证。** `CodexMcpServicesTest` 在指定 `laevateinn.codex.executable` 时，用随包程序连接本机 HTTP、stdio、OAuth 和 Responses 模拟端点，核对可见工具、实际调用、登录回调、退出和撤权。`CodexMcpTest` 使用模拟管道核对双方的 JSON 回执。`StudioMcpQuestionsTest` 在无窗口的中英文研究室中点击本机按钮并验证远程点击被拒绝。`CodexSearchConfigTest` 核对随包程序的实际配置，`CodexWebSearchProbeTest` 和 `CodexSettledSearchProbeTest` 复验来源、引用和断线重试。未使用真实外部 MCP 服务或真实账号。

## English

### Connect a trusted server

1. Select an account and open **Settings → Tools & extensions → MCP servers**. Each account starts with an empty list. The game leaves personal Codex settings untouched. Independent review stays isolated. Web search requires separate permission.
2. Choose **+ HTTP** or **+ stdio**. Keep the three field labels and fill in the name, endpoint or program, and optional comma-separated list of exact domains for in-turn links. Names accept ASCII letters, digits, underscores and hyphens.
   - Use HTTPS without user information, query parameters or fragments. HTTP is available on loopback only. Keep credentials out of paths.
   - For stdio, enter an absolute executable path (`.exe` on Windows) and one literal argument per subsequent line. Spaces need no quotes. Arguments are stored in the profile and visible on the command line. Keep secrets out of them. **Checking an enabled server, testing a tool or starting an authorized conversation can run this program with your local user privileges.** Verify the program and every argument.
3. New or replaced destinations start disabled. Enable the server and choose **Check server & tools**. For OAuth, choose **Sign in**, check the origin and select **Open in browser**. The game waits for a successful native callback matching the server and login ID. The service must support automatic client registration.
4. Choose **Allow** for each trusted tool. A server with no allowed tools stays out of chat and research. Ordinary conversations and general research can use selected tools repeatedly without asking again. They can send content, modify external data and access resources exposed by the service. **Try tool** takes a JSON object. **Run once** makes a real call that can have external effects.
5. Revoke tools individually, disable, edit or delete a service. Changes invalidate old sessions. Changing the name, endpoint, executable or arguments resets permission. **Clear local sign-in** removes local credentials and tool grants and disables the server. Revoke any remaining provider-side consent through that provider’s account settings.

### Credentials and turn boundaries

Saved logins use desktop user protection. Only an isolated management session uses a temporary native OAuth file. It removes the file on completion or cancellation. Conversation processes receive the access token through a dedicated environment variable. Check the server again or sign in if authorization expires. The game verifies each effective server, environment, tool list and individual grant.

- Flat forms support text, integers, numbers, booleans and single or multiple choices. Only **Accept** submits entered values. **Decline** and **Cancel** carry no answers. Defaults are never sent automatically.
- URL requests show the approved HTTPS origin. While the card is active, **Open in browser** sends the full address to your browser. The path and parameters stay out of chat. Complete the step before accepting. Accepting a card does not establish a login.
- Only local controls can make these decisions. Expired requests cannot be answered later. Unconfigured requests are cancelled and the player sees an availability notice. Approval requests and device verification require separate capabilities.
- Only fixed server, login and tool status labels reach the activity view. The client checks the original login, subscription and active tool IDs. Unexpected tools remain blocked even when they appear only in a final snapshot.
- MCP results cannot establish that a page was searched or opened. The game checks matching web search events and distinguishes chat references from confirmed page access. Research can retain verified pages from a settled tool round across an interrupted request.

With `laevateinn.codex.executable` set, `CodexMcpServicesTest` exercises the bundled CLI against local HTTP, stdio, OAuth and Responses fixtures. Other checks cover simulated MCP messages, local clicks in both languages without a game window, and web search evidence. No live MCP login or external account was used.
