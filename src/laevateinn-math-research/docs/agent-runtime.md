# 智能体执行方案评估

[设计目录](../README.md) · [订阅](client.md) · [权限](research-desk.md)

**推荐嵌入原版 Codex App Server。** 游戏负责授权、[每步判定](workflow.md)和证据。开发版在独立本地进程中运行只读讨论，每次确认后开启新会话。博士聊天和只读建议可直接使用 Responses。

| 用同一项论文任务比较 | 自研执行层 | 修改 Codex 源码并发行 | 通过 App Server 嵌入原版 |
| --- | --- | --- | --- |
| 订阅 | 自行维护上下文和工具循环 | 分叉也要取得本应用授权 | 游戏负责登录，使用[官方配置](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server) |
| Shell 和文件 | 自建审批、进程隔离、取消与差异合并 | 可深入改动，长期跟进安全补丁 | 复用执行器和审批事件，外层限制可见资料与可写范围 |
| 插话与恢复 | 自建消息队列和恢复协议 | 自行维护改动后的存档兼容 | `turn/steer` 插话，`turn/interrupt` 中断。协议提供 `thread/resume`，桌面讨论尚未接入续作 |
| 持续维护 | 定制灵活，工作量大 | 维护游戏、Rust 分支和沙箱 | 固定验收版本，升级后跑协议回归 |

本机并发验证覆盖进程握手和调度器，尚未测量真实订阅吞吐量。三条路线都要自己验证论文。若[上游接口](https://github.com/openai/codex)无法满足必要能力，再评估是否维护小补丁。

[桌面安装和插话](desktop.md) · [Windows 工具隔离验收](codex-isolation.md)

## 自动研究的设计目标

当前桌面讨论不会自动派发下一轮。请求送达状态不明时，[先在本机核对](desktop.md)，解除阻塞后仍须重新确认发送。以下是接通自动流程需要满足的条件。

1. 游戏绑定论文、授权、规则与原稿摘要、尝试编号和预算。一个工作区一个写入者。任务提前报完成时核实回复及同版文件，缺项续发，第十次后等待人工。分别记录主任务次数、实际模型请求和工具用量。
2. 目标是在隔离副本内让 Codex 编写和执行实验、调用 Git、LaTeX、Lean 和 Comparator。只复制本篇去标识材料。真实仓库管理目录、身份资料、其他论文和发布凭据保持隔离。游戏核对变更与基线后才提交，冲突时保留双方。
3. 官方接法要求给指定 App Server 进程传入访问令牌。按注册隔离状态，刷新后重启并恢复。禁止加载玩家现有登录和个人配置。工具子进程必须另行隔离环境、文件和进程访问，清空环境变量只是其中一步。
4. 盲核使用空白线程和独立只读副本，不能继承协调者的上下文。官方核验、投稿和公开不在自动权限内。并发按资源和账号预算控制，遇到上限不得轮换账号规避。

## 当前验证和启用条件

当前只接受 [Codex CLI 0.180.0 正式版](https://github.com/openai/codex/releases/tag/rust-v0.180.0)。[CodexAppServer.REQUIRED_VERSION](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java) 统一指定版本。按[协议](https://learn.chatgpt.com/docs/app-server)使用本机标准输入输出 JSONL，不开放监听端口。遵守[订阅工具限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)。

- **发送前**，桌面先检查同一注册账号和论文是否有待核对记录。玩家确认后，[核对游戏内程序路径与 SHA-256](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexRuntime.java)，通过后才加锁、[重查并登记请求](../src/main/java/com/xenoamess/cyan_potion/laevateinn/dispatch/DiscussionLedger.java)。锁只保护记录更新。随后不带令牌运行 `--version`，再检查 `initialize` 返回的应用名、版本和 `config/read` 回读的配置。检查失败即停止。登记后未收齐结果的请求可能仍需人工核对。
- **讨论中**，「插话」仅补充当前轮，送达不保证采纳。取消或断线留下的片段只能预览。只有从最新可编辑笔记发起并收到完整回信，才能点「核对英文草稿」。玩家编辑确认时[复查稿件和研究记录](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProposal.java)，通过后另存新版本，阶段不变。桌面暂不支持断线自动续作、自动写稿入库或自动送审。

2026 年 12 月 27 日在 Windows x64 进行无账号验收。

- 从上述官方发行页下载 `codex-package-x86_64-pc-windows-msvc.tar.gz`，核对压缩包与解包后 `bin/codex.exe` 的 SHA-256，均与发行记录一致。主程序摘要为 `1ced3037c27ab68bd7e53e7ef5801293fea743ec7474b6318d2788c8d0bbf9a2`。验证使用隔离副本，未替换系统安装。
- Java 适配器用独立的 `CODEX_HOME`、空工作目录和占位令牌完成 `initialize`、`initialized` 和 `config/read`。配置回读显示只读模式、Shell 和网络搜索等工具关闭、`shell_environment_policy.inherit=none`。真实工具及其后代进程能否接触令牌仍[待隔离验证](codex-isolation.md)。未登录真实账号，未发送推理请求。
- 用该版本的 `app-server generate-json-schema` 生成完整协议和 v2 两份快照，核对线程、轮次、流式事件和审批的字段。[原生验收测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerProbeTest.java)校验两份快照的摘要。运行本模块测试时加 `-Dlaevateinn.codex.executable=<已校验的原生程序绝对路径>` 即可复验。默认测试只使用模拟消息，覆盖版本拒绝、插话、中断、恢复、拒绝审批和未完成回复处理。升级前先审核协议差异，再更新版本常量与测试快照。

同一台 Windows 机器上的 8 个独立 App Server 完成并发握手和配置回读，结束后没有观测到残留的 Codex 子进程。另用 60 篇合成论文验证调度器，设置并发上限为 8 和 60 时分别观测到 8 和 60 个模拟请求同时执行。两项测试均未消耗推理额度。

要复验[八路并发握手](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexParallelProbeTest.java)，运行本模块 JUnit 测试时同时传入 `-Dlaevateinn.codex.parallel=true` 和 `-Dlaevateinn.codex.executable=<已校验的原生程序绝对路径>`。缺少任一参数时跳过此项。测试要求八路调用时间重叠，采样到至少两个并发 Codex 进程，并检查独立目录及进程回收。本机记录的进程采样峰值为 8。采样也可能包括短暂运行的 `--version` 进程，不能据此推算并发推理数。

**Shell、MCP、插件和联网检索在 Codex 讨论中保持关闭。** 本次 Windows 隔离实例的沙箱就绪检查返回 `notConfigured`。`read-only` 无法限定可读文件，`never` 仅关闭审批提问。开放工具前须按[隔离验收清单](codex-isolation.md)实测子进程与后代的凭据、文件和网络隔离，确认审批拒绝后无写入、日志无测试凭据、不同论文互不可见。还须用隔离样稿和测试账号验证完整推理、断线恢复和令牌更新。并行写同名文件时取消甲篇应不影响乙篇，重启后不重复执行。权限不满足时阻塞。
