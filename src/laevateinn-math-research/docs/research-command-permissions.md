# 论文主笔的命令权限和工作目录

2026 年 12 月 31 日 · [玩家上手](getting-started.md#把第一稿交给莱雯婷) · [接入清单](access-inventory.md) · [智能体执行方案](agent-runtime.md) · [Windows 工具验收](codex-isolation.md)

**首版只用随包原版 Codex 0.180.0 发起模型请求，工作目录按论文保留。** 开始研究后，主笔可以读写稿件、执行命令、联网查资料、运行 Lean，读到错误后继续修订。游戏不申请管理员权限。请用普通用户启动游戏。

首版不能切换到 Responses 直连，也不会在故障时改走直连。旧直连稿保留原稿和绑定，仍可本机查看。双通道开放和正式对照延期。本文保留的直连测试只供内部核对。

## 什么时候会启动研究

在游戏窗口操作前，先核对首选账号、用量、模型和本篇可发送的材料。**已登录且满足启动条件时，点新题卡的「写论文」会直接从第 1 步开始，点队列的「开始研究」会按调度启动各篇。** 本机档案首次使用 OpenAI 额度会显示[用量提醒](desktop.md#在游戏内核对授权)，点「继续」后这两个入口都不重复提醒。未登录时手动开题只在本机建档。以后从书架或「回到论文」打开原稿，再点本篇的「开始研究」或「继续研究」。

研究过程中，本篇题目、稿件、插话、所选规范、检索和工具结果、审稿与引用资料可能发送给模型，检索和推理可能消耗方案用量。每篇分别核对账号关联、稿件版本和预算，调换账号顺序不会转交已有论文。希望改换账号时，先按[交接流程](automatic-research.md#账号用量暂停后怎样继续同一篇论文)核对。

自动研究的终点是核验并归档到本机书架。**公开发布预印本、正式投稿、付费和删除原稿都需要玩家另行操作。** 这条边界约束游戏的研究流程，主笔命令能访问的文件和网络范围仍取决于系统用户权限。

## 文件存在哪里

```text
<论文集合目录>/                            默认为游戏目录下的 researches/
  paper-<编号>/
    manuscript/                            最近存档
    editions/                              各版稿件
    private/conversation/                  已保存的研究请求与答复
    private/codex/                         本篇全部 Codex 原生记录与请求索引
    .local/threads/                        Codex 本机运行目录，工程 ZIP 不含此目录
    private/workspace/                     本篇主笔工作目录
      request.txt                          当前轮所附材料
      manuscript/main.tex                  工作稿
      lean/                                证明源码和清单
      history/                             换版前留存的工作稿
      previous/                            游戏更新的上版参考和索引
      .workspace-state/                    版本记录和同篇互斥锁
      .author-tmp/                         本篇命令使用的临时目录
  paper-<另一篇编号>/
```

- 目录按需创建。在研究桌点「版本与工具 → 打开论文目录」，进入 `private/workspace/`。下列工作文件均以这里为起点。旧版资料的迁入见[备份对照](manual/storage-map.md#主笔工作目录)。
- 改题名、切步骤、换账号或重启沿用本篇目录。程序会更新 `request.txt`。同版已有工作稿和证明优先保留，未提交的编辑也能在下一轮接着用。自己保存的脚本和笔记请放在自建文件夹里。换版后核对新正文和旧证明，旧验收结论不能自动沿用。
- 主笔可从 `history/commands/step-步骤号/请求号/` 回看本篇之前的命令结果。例如第 4 步试编出错，下一轮可用 `list_files` 找到记录，用 `read_file` 分页查看报错。当前轮同时提供最近一次同版答复、诊断和完整历史的文件偏移。长材料分页，不按轮数丢弃。
- 普通命令、交互命令和补丁试编各自按退出状态和可回传的输出留档。`history/commands/` 不另记命令行、会话编号或键盘输入，程序自己打印的内容仍可能出现。被屏蔽的原文不写入这份命令记录。Codex 原生会话另存，可能包含工具调用参数和结果。强制中止、退出前断电、目录不可写时记录可能缺失，游戏不会为了补日志重跑命令。旧包没有保存的输出无法补录。
- 这些文件可被主笔修改，不作为正式证明或引用核验凭据。独立审稿的阅读工具只开放本轮核准的材料。需要别人复算时，把脚本和依据单独写入相应交付材料。
- 同篇用文件锁避免两个游戏进程同时写入。不同论文可以并行。结束一轮会收回本轮命令会话，保留目录。外部编辑器不受游戏文件锁约束。
- 正式稿、验收证据和已保存的研究指令随论文库保存。进度条目和插话时间在本篇 `private/desk/`，逐次研究对话在 `private/conversation/`。本篇已发送的附件快照随私人论文工程保存到 `private/attachments/`。主笔可在当前研究目标内按组、按页调阅。独立审阅、盲核、补证和终判不开放这个工具。玩家档案另存可恢复任务信息（`desk-resume`）。未发送的草稿仅在本次游戏中按篇保留。Git 不涵盖工作目录和对话，要交接本篇可[导出论文工程](paper-project.md)。

## 主笔能接触什么

**工作目录方便整理稿件，不提供系统级隔离。** 命令拥有启动游戏的系统用户权限，可访问目录外的文件、本机服务和外站。误操作、网页或下载脚本里的恶意指令都可能导致资料外发或丢失。授权允许继续时，工具结果可回传模型。换号续作时，新账号的主笔仍可读取工作目录里的旧文件。不要把凭据或无关私人材料放进工作目录。

主笔通过游戏提供的 `run_shell` 和 `exec_command` 运行命令。第 4 步另有 `run_experiment`，命令、指定脚本、输出和退出状态会交给独立复核并记入本篇研究历史。Windows 使用 `cmd.exe`，Linux 使用 `/bin/sh`。交互命令使用管道。主笔命令已去掉旧版 120 秒时限，可在当前轮次内持续运行，直到退出、取消或撤权。

**命令继承启动游戏的系统用户权限。** 游戏按[指定的变量清单](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/AuthorEnvironment.java)重新构造命令环境，保留 `PATH`、`HOME` 和平台所需的用户配置目录等，将 `TEMP`、`TMP`、`TMPDIR` 指向本篇的 `.author-tmp/`。游戏不给主笔命令传入 Codex 的 `ACCESS_TOKEN`。工具仍可读取当前用户有权访问的配置和凭据。请事先核对该用户能接触哪些资料。

**在本篇研究对话点「暂停」后**，游戏停止新的工具调用和工具结果回传。已启动的命令结束后仍保留通过检查的本机记录。已受理且仍须调用工具或回传结果的轮次按中断计一次。暂停期间仍可给本篇留言。点「继续」时会重新检查本篇状态，已发出的请求仍需核对。队列的「暂停递补」只停止启动下一篇。

重启时，游戏只尝试接续有本机恢复记录、原账号与通道相符、目标未变且可以继续的任务。主动暂停的论文保持暂停。遇到「原请求待核对」，先点「核对原请求」检查回执，避免重复发送和重复计费。确认已中断并排除原因后，再按[中断恢复说明](automatic-research.md#受理后中断怎样恢复)操作。

手动设置无凭据 HTTP 代理后，游戏向命令传入 `http_proxy` 和 `https_proxy`。能否生效取决于工具。「跟随系统」和「直接连接」不复制宿主的代理环境变量。网络代理不会更改推理通道。登录、检索和文献服务各自读取网络配置。需要检索证据的步骤仍要使用 `web_search`，Shell 下载网页不能替代服务返回的检索记录。

独立审稿和复核没有 Shell。正式核验在独立离线环境中重放 Lean 和比较器，Windows 仍用 AppContainer。它们不能防止有用户权限的其他进程篡改宿主工具链。游戏保留原版 Codex，不更改玩家日常 CLI 的权限和配置。

## 引擎 MCP 能操作什么

自动化工具先读取[命令目录](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioCommands.java)和当前 `state.controls`。每次操作后重新读取状态，只用 `nativeOnly=false` 的控件编号或坐标。主笔使用的命令执行工具不向引擎 MCP 开放。

| 操作 | 范围 |
| --- | --- |
| 题卡和队列 | 远程 `press` 选择 `start` 只在本机创建或打开论文，即使已登录也不会启动推理。可以查看队列。批量启动 `queue_start` 和本篇启动 `auto_start` 只接受桌面输入 |
| 研究对话 | `state.deskConversation=true` 时，`desk_graph` 收放节点图，`desk_step_0` 至 `desk_step_7` 定位记录。查看节点改变 `deskStep`，不会改变实际步骤 `step`。用 `desk_latest` 或 End 回到最新，`deskStep` 恢复为 `-1` |
| 引用核验等待玩家 | `state.deskReferenceChoice` 为真时，`desk_reference_retry`、`desk_reference_next` 和 `desk_send` 仅供桌面玩家操作。远程指令不能替玩家选择或解除等待 |
| PDF 和版本 | `reader` 切到 `state.deskPdf=true` 的阅读页，无稿件时 `pages=0`。用 `reader_fit` 适宽、`reader_whole` 看整页、`older` 和 `newer` 切换可读版本、`reader_close` 回对话。通过 `paper_tools` → `manuscript` 查看稿件操作，`manuscript_back` 返回对话 |
| 本篇插话和调度 | 研究对话的输入、引用、移除引用、添加附件、粘贴截图、预览和移除附件、发送、暂停、继续、重试和核对原请求只接受桌面输入。远程 `ui_key` 的 Enter 不能提交玩家草稿。单独的 `instruct` 命令仅在本篇未运行自动研究、处于可编辑的最新笔记且研究尚未结束时记录本地指令。它不会立即发送，之后开始本篇研究时可能带上这些指令 |

状态不含研究对话正文。在研究对话页，已登录、存在输入草稿、附件或引用、打开附件面板、已有指令或进度记录时，MCP 截图会遮挡页面。**不要把截图遮罩当作所有页面的隐私保护。** 其他页面可能显示题目、稿件或 PDF，成功的自动化事件也会保留命令参数。验收请使用独立档案和虚构材料。

相关无窗口测试覆盖[命令发现与导航](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioCommandsTest.java)、[本篇草稿和回执](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioDeskConversationTest.java)、[跨版阅读](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioDeskReadingTest.java)以及[重启接续与未结请求](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioDeskRestartTest.java)。

## 新版 Windows 验收

- 12 月 29 日，`9228843ac` Windows 成品以普通用户运行。`run_shell` 和 `exec_command` 分别通过 `curl -q` 访问 `example.com` 与 `example.org`，使用正常 TLS 校验。四次均返回 HTTP 200 和退出码 0。两种工具也都能读写工作目录外的相邻测试文件。工作目录只负责组织文件，主笔可以访问当前用户能读写的其他位置。
- 两种工具分别启动含嵌套命令在内的三个进程。撤销授权后，即使不继续轮询也不关闭工作区，两组进程均退出，实测耗时 741 和 727 毫秒。尾部写入未执行，原稿仍在。另以[两个独立 JVM](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/AuthorRestartTest.java)确认突然退出后同一篇保留正文与证明草稿，换版归档一次，其他论文不受影响。
- [主笔工作目录测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/AuthorWorkspaceTest.java)在两篇论文中同时运行短命令工具与交互命令工具，各执行 122 秒并正常返回。另一项测试让两种工具分别通过同机回环代理访问合成地址，代理收到两个请求，游戏读回相同正文和退出码 0。未访问外部模型。
- [原版 Codex 工具联测](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/CodexShellJourneyTest.java)使用随包程序、脚本化的模型响应与本机 Lean 4.37.1。先提交类型错误的证明，读到诊断后修复，再开同篇确认修复后的解答仍在。另有独立的旧版隔离测试。
- [内部直连工具联测](../src/test/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesInteractiveJourneyTest.java)使用本机模拟服务与真实命令进程，确认断流续接不重复输入，终止阻塞的读取后可再发命令。
- 上述结果不计入真实订阅整篇验收。Linux 主笔需在 Linux 实机复测。

## Windows 11 对照实测

使用合成目录、公开示例网页和无认证测试代理。未更改系统防火墙、回环豁免、个人 Codex 或真实账号配置。旧版主笔使用 AppContainer。普通命令行和旧版命令环境在进程权限和环境变量两方面都有区别。

| 操作 | 普通用户 | 旧容器 | 增加 `internetClient` |
| --- | --- | --- | --- |
| `curl.exe` 查询 `https://example.com/` 响应头 | HTTP 200 | 超时 | HTTP 200，另测 `example.org` 也返回 200 |
| 通过同一台机器的 HTTP 代理请求 HTTPS | HTTP 200 | 未测 | 超时，curl 退出码 28 |
| `dir /b` 列目录 | 成功 | 拒绝访问 | 拒绝访问 |
| `curl --version` | 8.13.0 | 成功 | 成功。`where curl` 却未找到 |
| Git、Python、Windows PowerShell | Git 2.55.0、Python 3.13.2，PowerShell 计算成功 | 未测 | 按名称未找到。绝对路径下 Python、PowerShell 拒绝访问，Git 因 `/dev/null` 权限失败，退出码 128 |

宿主也找不到 `pwsh`，不能归因于容器。按名称未找到受游戏自设的 `PATH` 影响。即使改成绝对路径，程序还要能访问自身、运行库、用户配置、缓存及临时文件。公网能下载不代表可以安装、调用或持久保存依赖。未实际安装软件。当前主笔直接使用已安装的 Lean，正式核验另行准备。

**时间成本。** Temurin 25 单 JVM，预热 5 次，各测 50 次 `cmd /d /s /c "echo test"`。普通用户平均 32.84 毫秒，重复使用同一离线容器平均 87.93 毫秒。每次新建、运行、回收合计平均 121.33 毫秒，三部分分别为 16.86、78.57、25.90 毫秒。三种方式的总耗时中位数分别为 28.90、86.41、115.19 毫秒。这里包含进程启动和游戏封装，不含文件准备、联网、模型推理或 Lean 编译。不能把论文形式化的全部等待时间归因于容器。
