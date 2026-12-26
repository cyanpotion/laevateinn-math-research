# Windows 上的 Codex 工具隔离验收

[执行方案](agent-runtime.md) · [权限](research-desk.md) · [订阅](client.md)

**当前保持 Shell 关闭。** 2026 年 12 月 27 日在 Windows x64、系统构建 22631 上，用[官方 0.180.0 正式版](https://github.com/openai/codex/releases/tag/rust-v0.180.0)、独立空目录和占位令牌复核。配置回读为 `read-only`、`never`、`windows=null`，另发 `windowsSandbox/readiness` 得到 `notConfigured`。该结果只描述此次隔离实例。未安装或调整系统沙箱，未登录、推理或执行工具命令。

## 原版能限制什么

- [该版本的沙箱策略](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/protocol/src/protocol.rs#L1296-L1332)中，`read-only` 默认禁网且不给写权限，仍允许读取系统权限可见的文件。空工作目录无法限定可读范围。[审批策略](https://learn.chatgpt.com/docs/agent-approvals-security)中的 `never` 关闭审批提问，沙箱允许的命令仍可运行。当前适配器另行禁用 Shell、统一执行、代码工具、插件、MCP 和网络搜索。
- [Windows 沙箱](https://learn.chatgpt.com/docs/windows/windows-sandbox)有 MXC、`elevated` 和 `unelevated`。MXC 依赖主机支持，优先选择 MXC 仍可能回退。`elevated` 需要管理员批准配置，命令使用低权限身份和防火墙规则。`unelevated` 网络隔离较弱，不能拒读指定路径。游戏应阻止降级到该模式。[就绪状态](https://learn.chatgpt.com/docs/app-server)中的 `ready` 也可能来自旧实现，不能单独用于放行。
- 0.180.0 生成的 `v2/ThreadShellCommandParams.json` 明确说明 `thread/shellCommand` 在沙箱外以完整权限运行。游戏不向模型或游戏 MCP 透传此接口，也不转发任意 `command/exec`、进程启动或配置写入请求。收到命令与文件审批时返回 `decline`，追加权限返回空集合，未知请求拒绝。

## 游戏必须承担的隔离

1. **持有令牌的进程。** 按[官方接入方式](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server)，只给已核验的 App Server 子进程注入 `ACCESS_TOKEN`。安装包来源及摘要由发行流程核对，版本握手只验证兼容性。按注册分隔状态，按论文和尝试分隔工作副本。禁止把令牌写进启动参数、提示词、工作文件、日志或诊断包。换号或刷新时结束旧进程，恢复前核对账号与论文归属。
2. **不受信任的工具。** Windows [默认继承父进程环境](https://learn.microsoft.com/en-us/windows/win32/procthread/environment-variables)。当前回读确认 `shell_environment_policy.inherit=none`、`exclude=["*"]`、无 `set`。这些设置只约束应用该策略的启动路径。开放工具前须用独立低权限身份或独立虚拟机运行工具，显式构造无秘密的环境与可继承句柄清单，隔离游戏及 App Server 的[进程访问权限](https://learn.microsoft.com/en-us/windows/win32/procthread/process-security-and-access-rights)、凭据存储、控制管道和转储。无法验证时保持关闭。
3. **论文与产物。** 只开放本次脱敏输入、只读工具链和独立输出目录，排除其他论文、原仓库、用户目录及 `CODEX_HOME`。检查链接及目录联接的最终目标，工具及后代进程禁止联网。由游戏限时、回收整棵进程树并核对原稿版本和输出差异，再决定是否合入。

## 三项无账号复验

按[执行方案](agent-runtime.md)准备已核验的原生程序。临时目录、JVM 临时路径和独立测试状态均放在 F 盘。

| 用例 | 操作 | 通过条件 |
| --- | --- | --- |
| 版本与配置 | 给 JUnit 设置 `-Dlaevateinn.codex.executable=<原生程序绝对路径>`，运行 [CodexAppServerProbeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerProbeTest.java) | 版本、握手、独立主目录、只读配置、禁用工具及两份协议摘要均匹配，[请求和流重试次数](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/model-provider-info/src/lib.rs#L522-L533)均回读为整数 0 |
| Windows 就绪检查 | 在同配置的独立离线 stdio 会话完成握手和配置回读后，发送一行 `{"id":3,"method":"windowsSandbox/readiness","params":null}` | 仅记录状态。`notConfigured`、`updateRequired`、无响应均阻止启用，不发 `setupStart`。即使 `ready` 也继续核验实现和实际隔离 |
| 拒绝请求与环境检查 | 运行 [CodexAppServerTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerTest.java)，检查模拟审批、弱化沙箱及进程构造测试 | 命令和文件均拒绝，权限为空，弱化沙箱时关闭会话，诊断进程和命令行均无令牌 |

**仍待验证。** 以上测试覆盖协议、配置与模拟拒绝。尚未在真实工具进程及其后代中验证凭据不可见、越界读写和网络被阻断、拒绝后无副作用、取消后无残留进程。开放前须在专用隔离环境中用合成样稿和无价值标记逐项验证，另行验收真实订阅推理和断线行为。
