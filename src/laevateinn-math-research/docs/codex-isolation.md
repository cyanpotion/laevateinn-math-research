# Windows 上的 Codex 工具隔离验收

[执行方案](agent-runtime.md) · [权限](research-desk.md) · [订阅](client.md)

**首版范围。** 所有模型请求只经随包原版 Codex 0.180.0 发出，不提供 Responses 直连切换或故障回退。旧直连稿保留原稿与绑定，仍可在本机查看。账号、模型列表和限额仍有独立的 HTTP 通信。双通道开放和正式对照延期。下文的直连说明和旧版实验只供内部核对。

**App Server 的只读策略只约束原生工具。** 原生 Shell 关闭，手动讨论也没有本机工具。自动研究中，获授权的主笔通过[游戏提供的命令工具](agent-runtime.md#协调轮怎样使用本机工具)以启动游戏的系统用户权限执行命令，可以联网及读写工作目录外该用户有权访问的文件。独立审稿和复核没有 Shell。正式核验另用离线隔离环境。

2026 年 12 月 27 日在 Windows x64、系统构建 22631 上，用[官方 0.180.0 正式版](https://github.com/openai/codex/releases/tag/rust-v0.180.0)、独立空目录和占位令牌复核。配置回读为 `read-only`、`never`、`windows=null`，另发 `windowsSandbox/readiness` 得到 `notConfigured`。该结果只描述此次隔离实例。未安装或调整系统沙箱，未登录、推理或执行工具命令。

## 桌面端实际检查的内容

「研究设置 → 检查 Codex」只探测游戏内的独立安装。发行包已附带原版程序，从源码运行时可按[安装说明](getting-started.md#检查与补装-codex)补装。Windows x64 路径为 `runtime/codex/0.180.0/bin/codex.exe`，Linux x64 路径为 `runtime/codex/0.180.0/bin/codex`。Linux 未实机验收。

1. [桌面启动器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexRuntime.java)检查文件的真实路径和[对应平台的 SHA-256](../src/main/resources/codex-0.180.0.properties)。找不到或不匹配时停止，不从系统 PATH 寻找替代品。该检查覆盖主程序文件，不能证明系统沙箱生效。
2. [进程适配器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)先移除 `ACCESS_TOKEN`，运行 `--version`，要求返回 `codex-cli 0.180.0`。随后以占位令牌启动标准输入输出模式的 App Server。[握手](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java)核对应用名、版本、独立主目录及 `config/read` 返回的配置。
3. 启动前要求工作目录为空，拒绝带有 `config.toml`、`auth.json`、`AGENTS.md` 等预设文件的 Codex 主目录。启动命令指定 `--strict-config` 和 `stdio://`。游戏核对模型服务配置，所有内置 Codex 会话统一使用[原版重试设置](agent-runtime.md#原版-codex-如何重试)，即 `request_max_retries=4` 和 `stream_max_retries=5`。游戏核对原轮次的结果，原版进程可在这一轮内重试。

「检查 Codex」不会发送 `windowsSandbox/readiness`。上面的 `notConfigured` 来自单独诊断。探测成功只表示本地握手和配置符合当前只读会话要求，未测试登录、额度、模型可用性或操作系统隔离，也不会启用 Shell。

## 真实请求的边界

[自动研究](automatic-research.md)调用 Codex 时，与「论文讨论」共用主程序校验和原生只读配置。只有获准的主笔请求会附加命令工具。公开检索按本轮任务单独配置。实际推理使用玩家授权给游戏的注册账号。App Server 的状态目录按用途管理，分别使用 `codex-home`、`profile`、`work` 和 `tmp`。所有新线程都要求 `ephemeral=false`。下表的路径相对于玩家档案，最后一行相对于对应论文目录。原生记录位于各状态目录的 `codex-home/sessions/` 中，可能含稿件、附件、工具结果和敏感对话，请勿随报告分享。主笔工作目录另设在本篇的 `private/workspace/`。

| 用途 | 状态目录 | 令牌与请求 |
| --- | --- | --- |
| 设置里的本机检查 | `probes/<随机编号>` | 只用占位令牌，不发模型请求 |
| 测试方案连接 | `codex-checks/<注册编号>/<请求编号>` | 只发送固定例题，不启用检索 |
| [和莱雯婷聊聊](manual/desk-and-chat.md#让莱雯婷接着上一轮回答) | `chat/<注册编号>/<线程首请求编号>` | 新对话默认「自动搜索」，可按需查公开网页，也可直接回答。每段可单独关闭搜索。发送时固定本轮设置，不自动附论文。带附件发送时只允许[查阅本轮确认的材料](access-inventory.md#聊天附件允许读取什么) |
| 选题抽卡 | `codex-draw/<注册编号>/<请求编号>` | 必须完成公开检索 |
| 未指定论文的投稿助手 | `submission-codex/` | 不随特定论文导出 |
| 本篇主笔、独立复核、中文伴读、研究桌的单独讲解、问莱雯婷、论文讨论、投稿和预印本交流 | 本篇的 `.local/threads/<注册编号>/<线程首请求编号>` | 按论文、账号与授权分开。只有同篇同次授权内的兼容主笔线程可用于连续研究，独立复核和盲核另开线程 |

「问莱雯婷」在第 1 步开题和第 2 步[选刊](venues-desktop.md#在研究桌手动选刊)必须联网检索，第 3 至 7 步不开启检索。「论文讨论」每次单独确认，不检索。送达不明时用讨论记录核对。所有本篇线程的原生记录按轮同步到 `private/codex/`，[导出论文工程](paper-project.md)前再核对，运行目录 `.local/threads/` 不入 ZIP。原生记录不会自动成为新请求的上下文。Windows 版把每个论文进程的 SQLite 数据库和临时文件放在本篇 `.local/threads/db/` 的独立短路径下，以免长路径妨碍数据库初始化。

**长轮次开始前的续期。** 自动研究的主笔和独立复核可能连续检索、改稿几十分钟。原生进程在启动时取得本轮使用的访问令牌。游戏根据登录服务返回的有效期，在下一研究轮开始前判断是否需要续期。对可续期的一小时令牌，剩余时间不足 45 分钟就先尝试续期。较短期限会缩短这段提前量，尽可能让新令牌的前 15 分钟可用。普通问答、模型目录、用量查询仍按原有的一分钟窗口处理。没有续期授权时沿用实际到期时间。

复用空闲主笔前只做本机判断。需要续期时，通过原注册账号为下一轮取得有效授权，重新检查绑定和暂停状态。运行中的请求不因空闲检查被打断。单次研究仍可能超过有效期。服务明确报告已受理后失败时，保留该轮记录，不自动重发。若受理状态不明，先在[研究桌](research-desk.md)核对。

- [StudioProviders](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProviders.java)按开题时固定的通道只装配一种研究服务。首版每次启动前校验原版 Codex。程序缺失、校验失败或检索凭据不足时不会改走直连。已绑定直连的旧稿不能启动自动研究，也不会改绑到 Codex。
- [StudioChannel](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)按[步骤和角色](workflow.md#自动研究的执行顺序)为每次请求设置检索权限。需要检索时，Codex 还须在本轮回答前取得打开公开网页或页内查找的[工具回执](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexWebEvidence.java)。回复中的网址不能代替回执。
- **原生只读配置与游戏工具分开核对。** 游戏在 `thread/start` 提供 `dynamicTools`，仅处理与本轮授权匹配的 `research_tools` 调用。游戏在执行工具和回传结果前分别核对继续执行的权限。暂停后不再启动新工具或回传结果。真实论文库不作为 App Server 的工作目录。游戏另行保存稿件、编译并核验。第 4 步在工作目录里试编 Lean 不等于完成[正式证明检查](local-proof-checks.md)。
- 即使本轮关闭检索，访问推理服务仍需要网络。「检查 Codex」不会登录玩家日常使用的 CLI，也不会读取订阅余量。[原生用量读取接口](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexRateLimits.java)要求另行授权的原生登录和可核对的账号身份，不能把游戏传入的 `ACCESS_TOKEN` 当作该登录。用量读数本身不能授权切号、续发或恢复委托。

## 原版能限制什么

- [该版本的沙箱策略](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/protocol/src/protocol.rs#L1296-L1332)中，`read-only` 默认禁网且不给写权限，仍允许读取系统权限可见的文件。空工作目录无法限定可读范围。[审批策略](https://learn.chatgpt.com/docs/agent-approvals-security)中的 `never` 关闭审批提问，沙箱允许的命令仍可运行。当前适配器另行禁用原生 Shell、统一执行、代码工具、插件和 MCP。只有本轮允许检索时才启用服务端网页搜索。
- [Windows 沙箱](https://learn.chatgpt.com/docs/windows/windows-sandbox)有 MXC、`elevated` 和 `unelevated`。MXC 依赖主机支持，优先选择 MXC 仍可能回退。`elevated` 需要管理员批准配置，命令使用低权限身份和防火墙规则。`unelevated` 网络隔离较弱，不能拒读指定路径。游戏应阻止降级到该模式。[就绪状态](https://learn.chatgpt.com/docs/app-server)中的 `ready` 也可能来自旧实现，不能单独用于放行。
- 0.180.0 生成的 `v2/ThreadShellCommandParams.json` 明确说明 `thread/shellCommand` 在沙箱外以完整权限运行。游戏不向模型或游戏 MCP 透传此接口，也不转发任意 `command/exec`、进程启动或配置写入请求。收到命令与文件审批时返回 `decline`，追加权限返回空集合，未知请求拒绝。

## 游戏如何运行研究命令

### 哪个进程可以联网

**主笔命令、托管网页检索和正式核验各有用途。** 服务端检索按步骤和角色开关。主笔即使在关闭托管检索的步骤，也能让本机命令联网。正式核验则在隔离环境中离线重放，独立审稿、补审、盲核和独立复核均无 Shell。

- 主笔从本篇论文目录下的 `private/workspace/` 开始工作。重启、切换步骤和换账号后，后续主笔仍能看到这里的资料。**请勿在其中存放凭据。** 脚本能访问用户权限内的其他文件并直接向外站发送数据，游戏的工具回传检查无法阻止这种发送。
- 允许网页搜索的轮次，游戏在[原版 Codex](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)启用 `web_search='live'`。内部开发分支在[直连 Responses](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesClient.java)注册 `web_search`。[OpenAI 的网页搜索工具](https://developers.openai.com/api/docs/guides/tools-web-search/)接收查询并返回公开来源。查询可能透露研究方向。搜到来源不代表原件已下载到本篇工作目录，也不代表核验已经通过。
- 第 5、6 步获准的主笔和第 6 步引用盲核者可在各自的请求中按公开期刊 DOI 调用 [`publication_updates`](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/PublicationUpdates.java)。游戏向 Crossref 查更正、撤稿等记录。该入口不能请求任意网址。其他网络操作见[接入清单](access-inventory.md)。

[Windows 普通用户实测](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsAuthorSessionTest.java)在独立测试目录中核对 `cmd`、Git、Python 和 PowerShell 的名称与绝对路径调用、撤权后的进程回收、关闭后保留文件和重新打开。该测试不登录或使用真实稿件。

游戏通过 [PaperWorkspace](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/PaperWorkspace.java) 提供 `list_files`、`search_files`、`read_file`、`read_files`、`write_file`、`apply_patch` 等文件工具，文件路径相对于本篇工作目录。`run_shell` 和 `exec_command` 另由游戏以当前用户权限启动进程，支持绝对路径，不调用 `thread/shellCommand`。撤权会回收命令进程，已写入的内容不会自动回滚。

| 平台 | 主笔的命令 | 正式核验 |
| --- | --- | --- |
| [Windows](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsResearchProcess.java) | 以启动游戏的 Windows 用户身份运行 `cmd.exe`，用 Job Object 管理进程树，仅继承指定管道句柄 | 另建临时 [AppContainer](https://learn.microsoft.com/zh-cn/windows/win32/secauthz/appcontainer-isolation)，核对身份和零网络能力 |
| Linux | 以普通用户身份启动 `/bin/sh`，按进程组回收 | [离线执行](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/LinuxResearchProcess.java)通过 `bubblewrap` 隔离网络与文件 |

**旧版 Windows 验收范围。** [AppContainer 测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsResearchProcessTest.java)曾核对受限进程无法访问相邻私有目录或本机回环服务。旧联网主笔使用 `internetClient`，`run_shell` 和 `exec_command` 访问示例网站都收到 HTTP 200。旧版的回环代理失败和相邻目录访问失败都不能套用到现在的普通用户主笔。详见[权限对照](research-command-permissions.md)。

## 如何核对凭据与文件访问

1. **持有令牌的进程。** 按[官方接入方式](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server)，只给已核验的 App Server 子进程注入 `ACCESS_TOKEN`。安装包来源及摘要由发行流程核对，版本握手只验证兼容性。按注册分隔状态，按论文和请求分隔状态目录。禁止把令牌写进启动参数、提示词、工作文件、日志或诊断包。换号或刷新时须结束旧进程，恢复前核对账号与论文归属。当前桌面不会用新账号接续旧线程。
2. **命令环境。** App Server 回读的 `shell_environment_policy.inherit=none`、`exclude=["*"]` 只约束应用该策略的原生工具。游戏给主笔命令按需提供工具路径、用户目录和代理等环境变量，不传游戏登录令牌。普通用户程序仍可能读取同一用户的配置、缓存和凭据。请在委托前核对[命令权限](research-command-permissions.md)。
3. **论文与产物。** 分篇目录方便继续工作，不提供系统级隔离。主笔可以读写用户权限范围内的其他目录。游戏另行核对稿件版本、候选文件和正式核验结果，不能把主笔目录里的编译产物当作已核验证据。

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

**验证范围。** 上述历史测试覆盖原生协议、配置、模拟拒绝和本机断流重试。复测主笔命令请使用合成样稿和无价值标记，分别检查可见文件、网络连通、取消后的进程残留和已写入的文件。另行核对正式核验的文件与网络隔离。真实订阅推理和断线行为也要单独验收。
