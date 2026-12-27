# 智能体执行方案评估

[设计目录](../README.md) · [订阅](client.md) · [权限](research-desk.md)

**桌面开发版由游戏调度研究，按任务调用 Responses 或原版 Codex App Server 0.180.0。** 游戏可以在本机编译、复算、检查和保存稿件。Codex 没有通用 Shell 权限，不能直接操作论文目录。要委托一篇论文，请看[自动研究操作指南](automatic-research.md)。

| 用同一项论文任务比较 | 自研执行层 | 修改 Codex 源码并发行 | 通过 App Server 嵌入原版 |
| --- | --- | --- | --- |
| 订阅 | 自行维护上下文和工具循环 | 分叉也要取得本应用授权 | 游戏负责登录，使用[官方配置](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server) |
| Shell 和文件 | 自建审批、进程隔离、取消与差异合并 | 可深入改动，长期跟进安全补丁 | 可接收审批事件。当前拒绝工具执行，由游戏核对并写入本篇 |
| 插话与恢复 | 自建消息队列和恢复协议 | 自行维护改动后的存档兼容 | `turn/steer` 插话，`turn/interrupt` 中断。协议提供 `thread/resume`，桌面讨论尚未接入续作 |
| 持续维护 | 定制灵活，工作量大 | 维护游戏、Rust 分支和沙箱 | 固定验收版本，升级后跑协议回归 |

本机并发验证覆盖进程握手和调度器，尚未测量真实订阅吞吐量。三条路线都要自己验证论文。若[上游接口](https://github.com/openai/codex)无法满足必要能力，再评估是否维护小补丁。

## 哪些请求使用 Codex

[桌面调用逻辑](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)按[调度器发出的检索要求](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)选择通道。两种通道都需要账号授权和联网推理。关闭 Codex 的网络搜索工具不影响游戏通过 Responses 发起公开检索。

| 入口 | 模型请求 | 能否改变论文 |
| --- | --- | --- |
| 博士聊天、请博士提建议 | [Responses](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/Advisor.java)。聊天不检索。「请博士提建议」只在第 1 步要求公开检索 | 建议供核对。采纳英文草稿需单独确认，不推进步骤 |
| Codex 讨论 | 每次确认新开一个只读 App Server 会话，不检索 | 可插话或取消，完整草稿可另行采纳，不计入自动轮次 |
| 思维池抽题与补抽 | Responses，要求完成公开检索 | 游戏按规则审核并收卡，玩家选卡后才能开题 |
| 自动研究第 1、2、3、6 步 | Responses，要求公开检索。第 6 步独立盲核和补审也走此通道 | 核对本轮结果和本机材料，可写稿、编译、归档或进入下一步 |
| 自动研究第 4、5、7 步 | 授权时发现游戏内已安装 Codex 就使用原版 App Server，否则用不带检索的 Responses | 同样由游戏验收。独立审稿人只能交报告 |

[安装 Codex](getting-started.md)后可在「研究设置 → 检查 Codex」做本地探测。已选定 Codex 的请求若主程序摘要、版本或配置核验失败，就停下核对。不会调用系统 PATH 中的其他版本，也不会把该请求自动改发到另一个通道。

## 自动研究如何写入论文

1. 在「研究桌 → 研究记录 → 自动研究」核对预览，确认从当前步到本篇上架的委托。游戏绑定注册账号、当前登录、模型、推理强度、优化目标和稿件版本。账号到限或授权变化时停止，不能按账号优先级自动换号重发。退出后须重新授权。
2. [ResearchScheduler](../src/main/java/com/xenoamess/cyan_potion/laevateinn/scheduler/ResearchScheduler.java)按论文预留轮次，同一篇串行处理。默认并行 2 篇，每步每组 10 轮。在「研究设置 → 研究调度」可以调整。每轮可能有多个模型请求，实际用量须另行核对。
3. [ResearchInstructions](../src/main/java/com/xenoamess/cyan_potion/laevateinn/orchestration/ResearchInstructions.java)按步骤和角色读取随游戏提供的 `math_research_public`，组装题面、授权范围内的本版材料和指令。需要独立评审时，先开单独请求，只给冻结稿与复核要求。评审交表后，协调者才收到该份报告。独立性指上下文隔离，不保证评审来自不同模型或不同账号。
4. [ResearchAgent](../src/main/java/com/xenoamess/cyan_potion/laevateinn/researchagent/ResearchAgent.java)为每次 Codex 请求启动独立进程和新会话。自动研究的「插入指令」先记入本篇，有正在运行的主 Codex 会话时尝试 `turn/steer`。其他情况下一轮读取。独立复核人不接收插话。依据旧指令或旧稿作答的结果不能直接推进。
5. [ResearchPilot](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)解析主答复、核对独立结论并交给各步验收。游戏依据[本步证据与回复文案](workflow.md)决定推进、继续或停下等待玩家。中断后恢复的是本机研究进度，桌面没有接入 `thread/resume` 自动续接旧会话。原请求是否受理不明时，先在「核对请求」处理，不能直接重发。

## 本机能执行什么

- **写稿和归档**由 [Notebook](../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/Notebook.java)管理。游戏把英文段落、分节和允许的数学表达式转换为[固定 TeX 稿件](../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/ArticleSource.java)，调用[本机 pdfLaTeX](../src/main/java/com/xenoamess/cyan_potion/laevateinn/texbuild/TexCompiler.java)，关闭 Shell escape，保存构建结果和本篇本地 Git 记录。不能提交任意 TeX 工程、命令行或实验脚本让 Codex 执行。
- **评分和证明**使用指定工具。第 5 步由[本机评分器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/review/ReviewScorer.java)核验公共脚本后用 Python 复算。第 4 步按[本机形式化要求](local-proof-checks.md)重放已准备好的 Lean 与 Comparator 材料，须玩家核定清单和准备证明环境。第 6 步原文短引要能在本版[已登记来源 PDF](sources-desktop.md)中核对。
- **授权边界**不包含任意 Shell、自由读写项目、加载玩家的 MCP 或插件、Palomar 官方核验、投稿、付款或公开预印本。要开放实验代码执行，仍需[单独的进程和文件隔离验收](codex-isolation.md)。

## 当前验证和启用条件

当前只接受 [Codex CLI 0.180.0 正式版](https://github.com/openai/codex/releases/tag/rust-v0.180.0)。[CodexAppServer.REQUIRED_VERSION](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java) 统一指定版本。按[协议](https://learn.chatgpt.com/docs/app-server)使用本机标准输入输出 JSONL，不开放监听端口。遵守[订阅工具限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)。

- **手动 Codex 讨论发送前**，桌面先检查同一注册账号和论文是否有待核对记录。玩家确认后，[核对游戏内程序路径与 SHA-256](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexRuntime.java)，通过后才加锁、[重查并登记请求](../src/main/java/com/xenoamess/cyan_potion/laevateinn/dispatch/DiscussionLedger.java)。锁只保护记录更新。随后不带令牌运行 `--version`，再检查 `initialize` 返回的应用名、版本和 `config/read` 回读的配置。检查失败即停止。登记后未收齐结果的请求可能仍需人工核对。
- **手动讨论中**，「插话」仅补充当前轮，送达不保证采纳。取消或断线留下的片段只能预览。只有从最新可编辑笔记发起并收到完整回信，才能点「核对英文草稿」。玩家编辑确认时[复查稿件和研究记录](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProposal.java)，通过后另存新版本，阶段不变。若重新打开讨论时提示上轮送达不明，按[桌面说明](desktop.md)填写 `已核对` 只会解除该讨论的阻塞，不影响自动研究的请求记录。

2026 年 12 月 27 日在 Windows x64 进行无账号验收。

- 从上述官方发行页下载 `codex-package-x86_64-pc-windows-msvc.tar.gz`，核对压缩包与解包后 `bin/codex.exe` 的 SHA-256，均与发行记录一致。主程序摘要为 `1ced3037c27ab68bd7e53e7ef5801293fea743ec7474b6318d2788c8d0bbf9a2`。验证使用隔离副本，未替换系统安装。
- Java 适配器用独立的 `CODEX_HOME`、空工作目录和占位令牌完成 `initialize`、`initialized` 和 `config/read`。配置回读显示只读模式、Shell 和网络搜索等工具关闭、`shell_environment_policy.inherit=none`。真实工具及其后代进程能否接触令牌仍[待隔离验证](codex-isolation.md)。未登录真实账号，未发送推理请求。
- 用该版本的 `app-server generate-json-schema` 生成完整协议和 v2 两份快照，核对线程、轮次、流式事件和审批的字段。[原生验收测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerProbeTest.java)校验两份快照的摘要。运行本模块测试时加 `-Dlaevateinn.codex.executable=<已校验的原生程序绝对路径>` 即可复验。默认测试只使用模拟消息，覆盖版本拒绝、插话、中断、恢复、拒绝审批和未完成回复处理。升级前先审核协议差异，再更新版本常量与测试快照。

同一台 Windows 机器上的 8 个独立 App Server 完成并发握手和配置回读，结束后没有观测到残留的 Codex 子进程。另用 60 篇合成论文验证调度器，设置并发上限为 8 和 60 时分别观测到 8 和 60 个模拟请求同时执行。两项测试均未消耗推理额度。

要复验[八路并发握手](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexParallelProbeTest.java)，运行本模块 JUnit 测试时同时传入 `-Dlaevateinn.codex.parallel=true` 和 `-Dlaevateinn.codex.executable=<已校验的原生程序绝对路径>`。缺少任一参数时跳过此项。测试要求八路调用时间重叠，采样到至少两个并发 Codex 进程，并检查独立目录及进程回收。本机记录的进程采样峰值为 8。采样也可能包括短暂运行的 `--version` 进程，不能据此推算并发推理数。

**手动与自动 Codex 会话均关闭 Shell、MCP、插件和联网检索。** 本次 Windows 隔离实例的沙箱就绪检查返回 `notConfigured`。`read-only` 无法限定可读文件，`never` 仅关闭审批提问。开放工具前须按[隔离验收清单](codex-isolation.md)实测子进程与后代的凭据、文件和网络隔离，确认审批拒绝后无写入、日志无测试凭据、不同论文互不可见。

自动研究做过本机分项测试，尚未用真实订阅走完七步联网流程。Linux 桌面和完整证明环境仍待实机验收。还须用隔离样稿和测试账号验证完整推理、断线恢复和令牌更新。并行写同名文件时取消甲篇应不影响乙篇，重启后不应重复执行。未通过隔离验收前保持工具关闭。
