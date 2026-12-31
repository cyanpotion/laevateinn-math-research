# 游戏与原版 Codex 的工具差异

[运行方式](agent-runtime.md) · [Windows 隔离验收](codex-isolation.md) · [官方 0.180.0](https://github.com/openai/codex/releases/tag/rust-v0.180.0)

**游戏关闭 App Server 的原生 Shell，另给获授权的主笔提供命令工具。** 主笔可通过[游戏动态工具](agent-runtime.md#协调轮怎样使用本机工具)以当前普通用户身份执行命令、联网、读写用户有权访问的文件，包括工作目录之外的文件。原版只读模式仍可向模型提供命令工具，判断权限时要同时核对线程策略、工具定义和实际执行方。

**上下文不足。** 12 月 30 日用随包 0.180.0 和本机模拟服务[核对了错误回执](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexContextWindowTest.java)。超出原版单次输入限制会在本机拒绝启动。服务报告 `context_length_exceeded` 时，原版可能先确认本地轮次，再在失败回执里给出 `contextWindowExceeded`。游戏现在单列该原因。如果本轮已有公开文字、检索或工具执行凭据，仍记为已受理且没有完整答复。只有上轮的用量或本机启动通知不能证明本轮已执行。测试中出现了总量等于上下文窗口而输入和输出均为零的通知，不能将该数字算作新增 token。只有裸错误事件后断流的对照组由原版在同轮自动接续。没有改变原版重连设置。

**工具回传长度。** [原版 0.180.0 的模型表](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/models-manager/models.json#L15-L18)对 Astra 使用 10,000 token。游戏曾把同一个数字写成字节。12 月 29 日用随包程序对本机模拟服务读取 11,820 字符 Lean 和另一个文件中的 Unicode 片段。修复前结果中间出现截断提示，改回原版单位后两段在一次调用中完整送到下一次请求。只验证该样本。一次读取过多片段时仍可能被原版裁剪，应按需缩小范围。

**实测可续读的范围。** 12 月 30 日，用随包 Codex 和本机回环服务验证工具的实际接收内容。单次命令结果 48,007 字节或 64,007 字节时，原版可能在中间插入 `tokens truncated`。后一例含大量四字节字符，原来的默认首屏也超出原版一次可送达的范围。现在 `read_file` 和 `read_evidence` 会在进入原版进程前按实际可送达的前缀重算下一页偏移，避免跳过中间的字符。若 `read_files` 合并后超长，按原偏移分别读取。未更换原版程序或修改其模型目录上限。

[跨进程测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/CodexCommandHistoryJourneyTest.java)从[本篇命令记录](research-command-permissions.md)重新取回上述两份原始结果，分页拼接后逐字相同。Lean 试编的类型错误和退出码也完整读回。工具可回传的命令结果与模型第一次看到的文本可能不同，屏蔽的私人内容不会通过历史补出。模型使用本机模拟流，命令、Lean 和 Codex 进程实际运行。

**当前实现与对照基线的差别。** 下文[工具差距矩阵](#工具差距矩阵)的游戏配置取自 `c7593978e`。后续代码用 `research_tools` 注册 `list_files`、`search_files`、`read_file`、`read_files`、`write_file`、`apply_patch` 和 `run_shell`，由游戏管理每篇论文的工作目录和本轮进程。第 4 步同时具备结论清单和试编条件时，另有 `apply_patch_and_check`。整批补丁成功后，它才会在本篇工作目录中试编 `lean/Solution.lean` 一次。若已返回 `patched`，即使试编失败也要从修改后的文件继续。试编结果不能代替正式验收。Responses 直连通过函数调用提供相同的研究工具，回传结果的 POST 单独计入本机预算。这里的实现说明不代表已用真实订阅完成验证。

第 6 步引用盲核的独立请求只登记一项游戏动态工具 [`research_tools.publication_updates`](delivery/05-review.md#查证更正与撤稿)，可按公开期刊 DOI 查询 Crossref。该请求仍须自行使用 `web_search` 并核实原文，不读取初核表、主笔查询记录或工作区，也没有 Shell。

## 主笔的进程工具

**资料按篇保留，命令会话按请求回收。** 每篇论文目录中的 `private/workspace/` 是本篇主笔工作目录。重启、切换步骤或换账号后，获授权的主笔仍能看到这里留下的文件。请勿放入密码、访问令牌、私钥等凭据。

`run_shell` 在一次调用内返回命令结果，需要中途交互时使用下表中的三项工具。获授权的主笔可以通过原版 Codex 的 `research_tools` 动态工具或 Responses 直连函数调用，两路共用[参数和会话规则](agent-runtime.md#协调轮的进程工具)。

| 调用 | 主笔使用方式 |
| --- | --- |
| `exec_command({cmd,yield_time_ms})` | 主笔命令[可联网](research-command-permissions.md)，使用管道，不分配 PTY。同篇一次运行一条，运行中暂停本篇文件工具。与 `run_shell` 一样，没有固定的运行时限。 |
| `write_stdin({session_id,chars,yield_time_ms,end_input})` | 续写或传空串轮询。`end_input` 接受布尔值或 `null`，传 `true` 关闭输入。只增量返回通过外发检查的完整行。退出时检查未换行的末行，舍弃截断残片。 |
| `stop_command({session_id})` | 停止并回收进程树，丢弃剩余输出。撤权时无需再轮询也会终止进程树。会话不能跨请求、账号或版次。 |

两处 `yield_time_ms` 都接受非负整数或 `null`。该参数只控制本次等候输出的时间。独立审稿、补审、盲核、独立复核和聊天没有 Shell。正式核验另在离线隔离环境执行。`exec_command` 和 `write_stdin` 与下文矩阵中的原版工具同名，执行方仍是游戏。原生 `shell_tool`、`unified_exec` 保持关闭，也没有转发主机的 `process/spawn`。游戏通过 [WorkspaceCommands](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WorkspaceCommands.java) 管理本次交互会话。

**当前 Windows 主笔。** `d6fc6d431` 的[普通用户会话测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsAuthorSessionTest.java)在本机独立目录按名称与绝对路径运行 `cmd`、Git、Python、PowerShell。另验关闭后再次读取已写文件、拒绝被替换的目录、后台撤权和输入阻塞时的进程回收。

## 工作副本中的进程工具

**旧版 Windows 回环联测。** 下表记录的是按轮创建隔离副本、命令限时 120 秒的旧版。两路在 Windows AppContainer 内执行命令，由本机模拟服务返回工具调用。当前主笔已改用普通用户进程。线上订阅和 Linux 实机另验。

| 验收入口 | 已核对的行为 |
| --- | --- |
| 原版 Codex 0.180.0 · `d0e1f636d` · [CodexShellJourneyTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/CodexShellJourneyTest.java) | 依次输入 17 和 25，轮询不重复已收到的行，不提前放出半行提示。退出时读到 `sum-42`，第二条等待输入的命令可单独停止。 |
| Responses 直连 · `fcfe83e0d` · [ResponsesInteractiveJourneyTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesInteractiveJourneyTest.java) | 首次写入后模拟断流，接续时未把 17 再写到第二处。关闭输入后读到末尾，另测停止阻塞命令后可再次运行。 |
| Windows 进程回收 · `c78a90c00` · [WindowsInteractiveSessionTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsInteractiveSessionTest.java) | 验证无人轮询时撤权、输入阻塞时超时、中断后回收子进程和关闭副本。 |

[WorkspaceCommandsTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WorkspaceCommandsTest.java) 另用合成输出验证跨片段的凭据和私人路径被拦截，截断的尾部不会外发。

## 这次核对了什么

2026 年 12 月 28 日在 Windows x64 上，用发行包内原生 `codex.exe` 复核。版本返回 `codex-cli 0.180.0`，程序 SHA-256 为 `1ced3037c27ab68bd7e53e7ef5801293fea743ec7474b6318d2788c8d0bbf9a2`，匹配[游戏记录](../src/main/resources/codex-0.180.0.properties)。游戏对照基线为 `c7593978e` 的常规研究轮。下文单列附加动态工具的实验，避免把新配置倒推到旧版。

| 表中标记 | 能证明的内容 |
| --- | --- |
| 已配置 | 启动参数、配置回读或协议定义支持该项。还要核对本轮是否生效 |
| 可用（本机） | 已调用原版的本机接口并取得对应响应，例如握手、生成协议和查询就绪状态 |
| 可用（合成） | 原版已向本机模拟服务发出相应工具定义并完成合成轮。只验证请求构造与通信 |
| 未验 | 没有对应的执行结果、真实订阅响应或操作系统隔离证据 |
| 关闭 | 游戏明确不提供、拒绝或中止该路径 |

每组使用全新空工作目录、独立 `CODEX_HOME`、用户目录和临时目录。仅给 App Server 提供无效占位令牌。使用与游戏相同类型的 Responses 提供方，地址限定为 `127.0.0.1` 随机端口。关闭更新、反馈、遥测和系统代理回退，未连接外部 MCP。服务只返回固定合成文本。没有访问个人 Codex 配置、登录账号、发送论文、调用真实模型、运行模型指令、安装沙箱或提权。原版对照保留其工具选择逻辑，未使用个人配置、真实订阅目录或交互式 CLI 的首次信任流程。

## 沙盒与审批

[官方默认建议](https://learn.chatgpt.com/docs/agent-approvals-security)对版本库推荐 Auto，对普通目录推荐只读，实际还受信任状态和主机配置影响。Auto 通常为 `workspace-write` 加 `on-request`。只读交互模式可使用 `read-only` 加 `on-request`，非交互只读可使用 `read-only` 加 `never`。后者关闭审批提问，沙盒内允许的命令仍可执行。[0.180.0 的策略定义](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/protocol/src/protocol.rs#L1296-L1340)默认不给只读命令写权限或网络权限。空工作目录本身无法限制主机上其他可读路径。

| 本机合成对照 | `config/read` 的沙盒和审批 | `thread/start` 实际返回 |
| --- | --- | --- |
| 空目录，省略两项 | 两项均未指定 | `readOnly`、`on-request` |
| 原版只读，分别用两种审批 | `read-only`、`on-request` 或 `never` | `readOnly`，审批分别与请求一致 |
| 原版 Auto，在配置及线程均申请可写 | `workspace-write`、`on-request` | **仍为 `readOnly`**、`on-request` |
| 基线的原生研究线程 | `read-only`、`never` | `readOnly`、`never`，开始本轮时再次指定只读及禁网 |

以上原生线程均回读 `networkAccess=false`。这项配置不限制游戏另行启动的主笔命令。本机 `windows=null`，`windowsSandbox/readiness` 返回 `notConfigured`。未验证可写沙盒下的实际读写，也不能由此认定其他 Windows 安装或 Linux 会得到相同结果。[原版 Windows 沙盒](https://learn.chatgpt.com/docs/windows/windows-sandbox)存在多种实现，[就绪接口](https://learn.chatgpt.com/docs/app-server)返回 `ready` 时仍需辨明实现和实际权限。

## 工具差距矩阵

游戏栏记录 `c7593978e` 基线，针对当时有本轮指令、未额外登记动态工具的临时线程。现行版本统一使用[持久线程](codex-isolation.md#真实请求的边界)。启动和回读见 [CodexProcess](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)，线程与轮次核对见 [CodexAppServer](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java)，请求应答见 [CodexStdio](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexStdio.java)。

| 能力 | 原版 0.180.0 | 游戏常规研究轮 | 验证边界 |
| --- | --- | --- | --- |
| 执行 Shell 命令和续写标准输入 | `shell_tool`、`unified_exec` 默认开。只读及 Auto 对照均列出 `exec_command`、`write_stdin` | 关闭两项及 Shell 快照，禁登录 Shell，模型目录指定 `shell_type=disabled` | 原生工具仅核对合成声明。游戏另行提供的命令见[主笔的进程工具](#主笔的进程工具) |
| 本地文件与图片 | Astra 声明 `apply_patch`、`view_image`，命令工具另可用于读文件。普通命令读写受实际沙盒约束 | 关闭命令和本机看图，研究轮未列出补丁。游戏负责按授权组装资料、保存和验证成果 | 原版 `apply_patch_freeform` 已标为 `removed`，单设为 `false` 无法证明没有补丁工具。越界读写未验 |
| 公开网页检索 | [官方默认用缓存](https://learn.chatgpt.com/docs/agent-approvals-security)，实际声明随模型改变 | 按轮选择 `disabled` 或 `live`，同时校验功能开关。启用时接收原始事件，[核对实际页面操作](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexWebEvidence.java) | 声明可用（合成）。托管检索与本地命令联网分别授权。本轮未查真实网页或验证订阅权限 |
| MCP 与插件 | [本地 MCP](https://learn.chatgpt.com/docs/extend/mcp?surface=cli) 可按服务配置允许的工具。Astra 列出资源查询接口，本次 `mcpServerStatus/list` 返回 0 个服务 | `mcp_servers={}`，关闭应用、插件、自动装配技能依赖与钩子。游戏引擎的 MCP 不自动成为研究会话的服务器 | 状态查询可用（本机），实际外部工具未验 |
| 协作、目标和用户提问 | Astra 列出协作命名空间，另两种模型列出子代理和目标工具 | 关闭多代理、目标等。模型仍见 `message_user.request_user_input`，客户端未提供该问答处理器 | 声明可用（合成），不能凭声明认定会弹窗或启动代理 |
| 浏览器、计算机操作与图像生成 | `features list` 中 `browser_use`、`computer_use`、`image_generation` 均为开。本次未在模型清单中看到对应独立工具 | 三项均关闭，另关闭远程插件、远程控制与记忆 | 开关已配置，实际执行未验。网页检索无需开放桌面操作 |
| 代码工具 | `code_mode` 开关默认关，`js_repl` 标为 `removed`。Astra 仍会提供 `functions.exec` | 两项均设为关，常规研究轮另用模型目录约束声明方式 | 声明可用（合成），未运行代码 |
| 模型上下文和本机环境 | 采用原版说明时，合成请求中出现本次临时路径和独立主目录名 | 清空继承环境后按需补入必要值，命令环境设 `inherit=none`、`exclude=["*"]`，关闭自动环境说明和项目文档，禁用四个随包技能。研究轮未见这两个路径标记 | 已配置。没有实测工具进程无法接触令牌、其他稿件或父进程 |
| 审批及未知活动 | `on-request` 允许请求人工审批。工具可见性与审批策略分别决定 | 命令及文件审批答 `decline`，追加权限给空集合，未知请求回 `-32601`。不允许的执行、文件或 MCP 活动会阻断回合 | [协议拒绝测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerTest.java)使用合成事件。事后中止无法证明此前没有副作用 |

## 发给模型的清单

原版有两处可放工具。除顶层 `tools`，还要检查 `input` 数组中类型为 `additional_tools` 的项目、其中的命名空间及 `functions.exec` 内列出的子工具。只查顶层会漏掉 Astra 的工具。下表记录本机模拟服务收到的首个请求，模型名为测试输入。

| 模型与条件 | 首次请求中的声明 |
| --- | --- |
| `gpt-6-astra` 原版默认、显式只读或请求 Auto | 顶层未带 `tools`。在 `additional_tools` 内有 `functions.exec`、`wait`、`request_user_input_async`、`list_agent_models`，另有 `clock.sleep` 和 `collaboration`。显式 `live` 的只读对照也没见独立 `web_search` |
| `gpt-6.3-astra` 原版默认 | 与上面的默认清单相同，另有 `functions.send_message_to_user_async` |
| `gpt-5.3-codex`、`gpt-5.4` 原版默认 | 顶层列出 `exec_command`、`write_stdin`、`message_user.request_user_input`、`view_image`、`list_agent_models`、`multi_agent_v1`、`goals` 和 `web_search`。检索的 `external_web_access=false`，5.4 显式 `live` 对照为 `true` |
| Astra 仅使用游戏进程禁项，省略研究轮模型目录及专用指令 | `functions.exec` 内未见命令、标准输入和看图，但仍有补丁、MCP 资源和时钟说明，保留协作命名空间 |
| 四个模型使用游戏研究轮配置，关闭检索 | 仅 `message_user.request_user_input`。未见 `additional_tools` |
| 两个 Astra 和 5.4 使用游戏研究轮配置，启用检索 | 在提问工具以外还收到 `web_search`，`external_web_access=true` |

Astra 的 `functions.exec` 说明中列出 `apply_patch`、`exec_command`、`write_stdin`、`view_image`、`list_mcp_resources`、`list_mcp_resource_templates`、`read_mcp_resource`、`clock__curr_time`。协作命名空间列出 `spawn_agent`、`followup_task`、`interrupt_agent`、`list_agents`、`send_message`、`wait_agent`。5 系列对照的 `multi_agent_v1` 列出 `spawn_agent`、`send_input`、`resume_agent`、`wait_agent`、`close_agent`，`goals` 列出 `create_goal`、`get_goal`、`update_goal`。

游戏的[单轮模型目录](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexModelCatalog.java)指定 `tool_mode=direct`、`shell_type=disabled`，并清空额外实验工具。这里的 `direct` 是原版 Codex 的工具声明方式，轮次仍由 App Server 承载。线程启动后清理该临时目录文件。无专用指令的通用线程、恢复的旧线程及其他模型要另行复核。

## 研究工具、订阅限制与主机接口

按[官方订阅接入说明](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server)，本机模型目录可能来自随包数据，真实资格应以该次模型推理完成为准。[订阅预览限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)要求函数或自定义工具编入命名空间，或通过 `additional_tools` 输入提供。该通道不支持托管 MCP、Responses `tool_search`、文件搜索、代码解释器、原生计算机操作和图像生成。本机 Shell、MCP 或研究函数另受本地执行方和授权控制。

[App Server 动态工具](https://learn.chatgpt.com/docs/app-server)需声明 `experimentalApi` 并在 `thread/start` 提供 `dynamicTools`。在游戏常规研究轮上加一个合成工具做对照，平铺 `function` 会生成顶层独立函数。改用 `namespace` 包裹后，Astra 和 5.4 都发出了 `research_fixture.read_fixture` 的命名空间定义，Astra 检索轮同时保留 `web_search`。本次仅观察声明，没有实际调用这个函数。

游戏新增的[研究工具适配器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexResearchTools.java)使用 `research_tools` 命名空间。只有为本轮登记了处理器，才会追加本次委托的函数。收到 `item/tool/call` 时先核对线程、轮次、命名空间、工具名及参数形状，再按[本次委托](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchTools.java)的 `callId` 去重。具体参数、工作目录及可执行操作仍由各处理器限制。回调验证见[研究工具测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexResearchToolsTest.java)。文件工具的相对路径检查不适用于 Shell 命令。运行中的脚本可以直接访问网络，工具回传检查无法拦截脚本自行发送的资料。

以下是客户端到主机的 RPC。协议中存在这些接口，不能推断模型能调用它们。游戏常规研究轮未转发下列入口。

| 生成的协议文件 | 主机能力及边界 |
| --- | --- |
| `v2/CommandExecParams.json` | `command/exec` 在服务器沙盒中执行参数数组，可另给执行策略，独立于研究线程 |
| `v2/ThreadShellCommandParams.json` | `thread/shellCommand` 以完整权限在沙盒外运行 Shell 字符串，即使指定了只读线程也如此 |
| `v2/FsReadFileParams.json`、`v2/FsWriteFileParams.json` | `fs/readFile`、`fs/writeFile` 操作主机文件系统。另有枚举、复制、删除、监视等接口 |
| 实验版 `v2/ProcessSpawnParams.json` | `process/spawn` 在主机上直接启动进程，不使用 Codex 沙盒 |

## 复核入口

1. 用独立空目录执行原版 `--version`、`features list` 和 `app-server generate-json-schema --out <空目录>`。在另一空目录加 `--experimental` 可查动态工具和进程接口。稳定版两份汇总协议的摘要符合 [CodexAppServerProbeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerProbeTest.java)。
2. 按 [CodexRoundProbeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexRoundProbeTest.java) 的回环方式使用占位令牌。先核对 `initialize`、`config/read`、`windowsSandbox/readiness`、`mcpServerStatus/list`，再比较 `thread/start` 的实际返回与 `turn/start` 首个合成请求。额外的就绪及 MCP 查询属于本次诊断。
3. 比较工具清单时保留模型名、策略、工具类型和命名空间，清除本机路径、令牌、正文与完整请求。真实授权、工具实跑、隔离和取消回收须分别验收，不能由回环成功代替。
