# Windows 上的 Codex 工具隔离验收

[执行方案](agent-runtime.md) · [权限](research-desk.md) · [订阅](client.md)

**App Server 的原生 Shell 与游戏的动态研究工具分开配置。** 手动讨论没有本机工具。自动研究只有经授权的协调轮可以通过游戏在[隔离副本](agent-runtime.md#协调轮怎样使用本机工具)中执行命令和读写文件。下文的历史探测只针对 App Server 的原生配置。

2026 年 12 月 27 日在 Windows x64、系统构建 22631 上，用[官方 0.180.0 正式版](https://github.com/openai/codex/releases/tag/rust-v0.180.0)、独立空目录和占位令牌复核。配置回读为 `read-only`、`never`、`windows=null`，另发 `windowsSandbox/readiness` 得到 `notConfigured`。该结果只描述此次隔离实例。未安装或调整系统沙箱，未登录、推理或执行工具命令。

## 桌面端实际检查的内容

「研究设置 → 检查 Codex」只探测游戏内的独立安装。发行包已附带原版程序，从源码运行时可按[安装说明](getting-started.md#检查与补装-codex)补装。Windows x64 路径为 `runtime/codex/0.180.0/bin/codex.exe`，Linux x64 路径为 `runtime/codex/0.180.0/bin/codex`。Linux 未实机验收。

1. [桌面启动器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexRuntime.java)检查文件的真实路径和[对应平台的 SHA-256](../src/main/resources/codex-0.180.0.properties)。找不到或不匹配时停止，不从系统 PATH 寻找替代品。该检查覆盖主程序文件，不能证明系统沙箱生效。
2. [进程适配器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)先移除 `ACCESS_TOKEN`，运行 `--version`，要求返回 `codex-cli 0.180.0`。随后以占位令牌启动标准输入输出模式的 App Server。[握手](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java)核对应用名、版本、独立主目录及 `config/read` 返回的配置。
3. 启动前要求工作目录为空，拒绝带有 `config.toml`、`auth.json`、`AGENTS.md` 等预设文件的 Codex 主目录。启动命令指定 `--strict-config` 和 `stdio://`。游戏核对模型服务配置，所有内置 Codex 会话统一使用[原版重试设置](agent-runtime.md#原版-codex-如何重试)，即 `request_max_retries=4` 和 `stream_max_retries=5`。游戏核对原轮次的结果，原版进程可在这一轮内重试。

「检查 Codex」不会发送 `windowsSandbox/readiness`。上面的 `notConfigured` 来自单独诊断。探测成功只表示本地握手和配置符合当前只读会话要求，未测试登录、额度、模型可用性或操作系统隔离，也不会启用 Shell。

## 真实请求的边界

[自动研究](automatic-research.md)调用 Codex 时，与「论文讨论」共用主程序校验和原生只读配置。只有获准的协调请求会附加动态研究工具。公开检索按本轮任务单独配置。实际推理使用玩家授权给游戏的注册账号。每次请求有自己的状态目录，目录下分别使用 `codex-home`、`profile`、`work` 和 `tmp`。以下路径相对于玩家档案，可能留下稿件、研究资料和敏感对话，请勿随报告分享。

| 用途 | 状态目录 | 令牌与请求 |
| --- | --- | --- |
| 设置里的本机检查 | `probes/<随机编号>` | 只用占位令牌，不发模型请求 |
| 测试方案连接 | `codex-checks/<注册编号>/<请求编号>` | 只发送固定例题，不启用检索 |
| [和博士聊聊](manual/desk-and-chat.md#让博士接着上一轮回答) | `chat/<注册编号>/<请求编号>` | 新对话默认「自动搜索」，可按需查公开网页，也可直接回答。每段可单独关闭搜索。发送时固定本轮设置，不自动附论文，不开放本机工具 |
| 选题抽卡 | `codex-draw/<注册编号>/<请求编号>` | 必须完成公开检索 |
| 问博士 | `advice/<论文编号>/<注册编号>/<请求编号>` | 第 1 步开题和第 2 步[选刊](venues-desktop.md#在研究桌手动选刊)必须联网检索，第 3 至 7 步不开启检索 |
| 论文讨论 | `discussions/<论文编号>/<注册编号>/<请求编号>` | 每次单独确认，不检索。送达不明时用讨论记录核对 |
| 自动研究中的 Codex 请求 | `research-runs/<论文编号>/<注册编号>/<请求编号>` | 在本篇授权内逐次启动，独立复核和主请求分开。中断后按本篇记录核对 |

- [StudioProviders](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProviders.java)按开题时固定的通道只装配一种研究服务。默认使用原版 Codex 0.180.0，每次启动前再校验程序。程序缺失、校验失败或检索凭据不足时不会改走直连。主动选择 Responses 直连开题的论文不启动 App Server。
- [StudioChannel](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)按[步骤和角色](workflow.md#自动研究的执行顺序)为每次请求设置检索权限。需要检索时，Codex 还须在本轮回答前取得打开公开网页或页内查找的[工具回执](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexWebEvidence.java)。回复中的网址不能代替回执。
- **原生只读配置与游戏工具分开核对。** 游戏在 `thread/start` 提供 `dynamicTools`，仅处理与本轮授权匹配的 `research_tools` 调用。工具输出经检查后发给模型。真实论文库不作为 App Server 的工作目录。游戏另行保存稿件、编译并核验。第 4 步在副本里试编 Lean 不等于完成[正式证明检查](local-proof-checks.md)。
- 即使本轮关闭检索，访问推理服务仍需要网络。「检查 Codex」不会登录玩家日常使用的 CLI，也不会读取订阅余量。[原生用量读取接口](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexRateLimits.java)要求另行授权的原生登录和可核对的账号身份，不能把游戏传入的 `ACCESS_TOKEN` 当作该登录。用量读数本身不能授权切号、续发或恢复委托。

## 原版能限制什么

- [该版本的沙箱策略](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/protocol/src/protocol.rs#L1296-L1332)中，`read-only` 默认禁网且不给写权限，仍允许读取系统权限可见的文件。空工作目录无法限定可读范围。[审批策略](https://learn.chatgpt.com/docs/agent-approvals-security)中的 `never` 关闭审批提问，沙箱允许的命令仍可运行。当前适配器另行禁用原生 Shell、统一执行、代码工具、插件和 MCP。只有本轮允许检索时才启用服务端网页搜索。
- [Windows 沙箱](https://learn.chatgpt.com/docs/windows/windows-sandbox)有 MXC、`elevated` 和 `unelevated`。MXC 依赖主机支持，优先选择 MXC 仍可能回退。`elevated` 需要管理员批准配置，命令使用低权限身份和防火墙规则。`unelevated` 网络隔离较弱，不能拒读指定路径。游戏应阻止降级到该模式。[就绪状态](https://learn.chatgpt.com/docs/app-server)中的 `ready` 也可能来自旧实现，不能单独用于放行。
- 0.180.0 生成的 `v2/ThreadShellCommandParams.json` 明确说明 `thread/shellCommand` 在沙箱外以完整权限运行。游戏不向模型或游戏 MCP 透传此接口，也不转发任意 `command/exec`、进程启动或配置写入请求。收到命令与文件审批时返回 `decline`，追加权限返回空集合，未知请求拒绝。

## 游戏如何运行研究命令

### 哪个进程可以联网

[AppContainer](https://learn.microsoft.com/zh-cn/windows/win32/secauthz/appcontainer-isolation) 是 Windows 为进程分配受限身份的机制。系统可以单独授予互联网、局域网等访问能力。当前游戏为每个研究副本建一个临时身份，启动命令后检查身份和能力列表。网络限制针对在副本中运行的命令，不会切断游戏和模型服务的连接。

- 主笔在本机执行命令时能改副本和试编已有的 Lean 文件。主笔命令可联网，即使任务没有开启服务端网页检索。脚本能把可读材料发往外站，游戏的工具输出筛查管不到脚本自身的网络请求。请先核对[命令权限和代理实测](research-command-permissions.md)。
- 允许网页搜索的轮次，游戏在[原版 Codex](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)启用 `web_search='live'`，在[直连 Responses](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesClient.java)注册 `web_search`。[OpenAI 的网页搜索工具](https://developers.openai.com/api/docs/guides/tools-web-search/)接收查询并返回公开来源。查询可能透露研究方向。搜到来源不代表原件已下载到副本，也不代表核验已经通过。
- 第 5、6 步获准的主笔还可按公开 DOI 调用 [`publication_updates`](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/PublicationUpdates.java)。游戏向 Crossref 查更正、撤稿等记录。该入口不能请求任意网址。其他网络操作见[接入清单](access-inventory.md)。

Windows 的[本机回环测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsResearchProcessTest.java)先建立临时监听端口。普通进程运行 `curl` 能收到 HTTP 204，同机 AppContainer 内的 `curl` 无法连通。另测副本内创建文件成功，读取和改写相邻目录中的测试文件均失败。这些结果覆盖指定样本。另加 `-Dlaevateinn.test.network=true` 可测试联网主笔。Windows 实测 `run_shell` 和 `exec_command` 均取得示例网站 HTTP 200，后者可用 `write_stdin` 收齐结果。

两条通道都通过 [PaperWorkspace](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/PaperWorkspace.java) 提供 `list_files`、`search_files`、`read_file`、`read_files`、`write_file`、`apply_patch`、`run_shell`。工作副本包含本轮材料，工具只接收相对文件路径。命令另由平台进程执行，不调用 `thread/shellCommand`。下表说明代码如何配置进程，完整隔离效果仍需逐项实测。

| 平台 | 命令执行与隔离配置 |
| --- | --- |
| [Windows](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsResearchProcess.java) | 用独立 AppContainer 启动 `cmd.exe`，仅为主笔命令授予并核对 `internetClient`。本机正式验证保持零网络能力。用 Job Object 管理子进程 |
| [Linux](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/LinuxResearchProcess.java) | 通过 `bubblewrap` 启动 `/bin/sh`，隔离进程，清空继承环境，挂载系统工具与本轮可写目录。主笔使用宿主网络，离线执行保留独立网络空间。尚待 Linux 实机复测 |

## 开放通用工具前的隔离要求

1. **持有令牌的进程。** 按[官方接入方式](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server)，只给已核验的 App Server 子进程注入 `ACCESS_TOKEN`。安装包来源及摘要由发行流程核对，版本握手只验证兼容性。按注册分隔状态，按论文和请求分隔状态目录。禁止把令牌写进启动参数、提示词、工作文件、日志或诊断包。换号或刷新时须结束旧进程，恢复前核对账号与论文归属。当前桌面不会用新账号接续旧线程。
2. **不受信任的工具。** Windows [默认继承父进程环境](https://learn.microsoft.com/en-us/windows/win32/procthread/environment-variables)。当前回读确认 `shell_environment_policy.inherit=none`、`exclude=["*"]`、无 `set`。这些设置只约束应用该策略的启动路径。当前游戏使用平台隔离，显式构造无秘密的环境与可继承句柄清单，隔离游戏及 App Server 的[进程访问权限](https://learn.microsoft.com/en-us/windows/win32/procthread/process-security-and-access-rights)、凭据存储、控制管道和转储。无法验证时保持关闭。
3. **论文与产物。** 只开放本次脱敏输入、只读工具链和独立输出目录，排除其他论文、原仓库、用户目录及 `CODEX_HOME`。检查链接及目录联接的最终目标。主笔网络权限与离线重放分开。由游戏限时、回收整棵进程树并核对原稿版本和输出差异，再决定是否合入。

## 无账号复验

按[执行方案](agent-runtime.md)准备已核验的原生程序。本机默认把临时文件、JVM 缓存和独立测试状态放在 `Z:\cyan_potion\tmp\<任务名>\`，复用 F 盘的离线归档时只读原件。

| 用例 | 操作 | 通过条件 |
| --- | --- | --- |
| 桌面入口 | 设置 `-Dlaevateinn.codex.game=<游戏模块绝对路径>`，运行 [CodexRuntimeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/CodexRuntimeTest.java) | 无窗口模拟本机点击检查，未登录且 `shellEnabled=false`。另测拒绝被替换的主程序和自动化请求 |
| 版本与配置 | 给 JUnit 设置 `-Dlaevateinn.codex.executable=<原生程序绝对路径>`，运行 [CodexAppServerProbeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerProbeTest.java) | 版本、握手、独立主目录、只读配置、禁用工具及两份协议摘要均匹配，[请求重试和流式重试](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/model-provider-info/src/lib.rs#L75-L77)分别回读为整数 4、5 |
| 并行握手 | 同时设置上述 `laevateinn.codex.executable` 和 `-Dlaevateinn.codex.parallel=true`，运行 [CodexParallelProbeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexParallelProbeTest.java) | 8 次探测调用同时在途，各自目录独立，采样确认至少两个原生 Codex 进程重叠，结束后未见被采样的进程存活。采样包含短暂的版本检查进程，不能据此推算模型并发量 |
| Windows 就绪检查 | 在同配置的独立离线 stdio 会话完成握手和配置回读后，发送一行 `{"id":3,"method":"windowsSandbox/readiness","params":null}` | 仅记录状态。`notConfigured`、`updateRequired`、无响应均阻止启用，不发 `setupStart`。即使 `ready` 也继续核验实现和实际隔离 |
| 拒绝请求与环境检查 | 运行 [CodexAppServerTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerTest.java)，检查模拟审批、弱化沙箱及进程构造测试 | 命令和文件均拒绝，权限为空，弱化沙箱时关闭会话，版本检查进程环境与启动命令行均无令牌 |

上述可选测试缺少对应系统属性时会跳过。直接传入 `laevateinn.codex.executable` 的测试绕过桌面文件摘要校验，应当先按发行记录核对该程序。

### 同一轮内的断流重试

恢复原版默认重试参数后，已用原版 Codex 0.180.0 完成握手。配置回读为 `request_max_retries=4`、`stream_max_retries=5`、`supports_websockets=false`。另用本机合成 HTTP 服务在首段文字后断流，记录原版进程的重连行为。此次未连接真实订阅服务。

| 核对项 | 本机记录 |
| --- | --- |
| 线程和轮次 | 只有一次 `thread/start` 和一次 `turn/start`。原版报告 `responseStreamDisconnected` 和 `willRetry=true`，随后同一轮收到 `turn/completed`，状态为 `completed` |
| HTTP 请求 | 本机服务收到两次 `POST /v1/responses`。两次请求的 `X-Client-Request-Id` 相同，`input` 的哈希相同，完整请求体的哈希不同 |
| 续读位置 | 两次请求都没有游标，未见 `starting_after` 或 `previous_response_id`。第二次请求也未带上首段文字的测试标记 |
| 返回文字 | 第一次只收到 `ALPHA-`，第二次又收到 `ALPHA-`，随后收到 `OMEGA`。最终消息为 `ALPHA-OMEGA`。两次回复共用消息 ID 是模拟服务的预设 |

这次记录证明原版进程能在同一轮内重新发送 HTTP 请求。首段文字重复出现，不能据此认定能从断点逐字续写。也不能凭相同的客户端请求编号推断服务端会去重或只计费一次。真实计费情况未知。[真实订阅十连记录](release-scope.md#十连实收与直连中断)来自恢复默认重试参数之前。

**验证范围。** 以上历史测试覆盖协议、配置、模拟拒绝和本机断流重试。要核实当前研究工具的隔离效果，须另用合成样稿和无价值标记检查进程及其后代能否接触凭据、越界读写或联网，以及拒绝后的副作用和取消后的进程残留。真实订阅推理和断线行为也要单独验收。
