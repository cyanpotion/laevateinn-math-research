# Codex 工具与审批回执 / Codex tool and approval receipts

## 玩家主动开启原生工具

普通对话和研究主笔可在本房间开启原生工具。新会话以 Codex 0.180.0 的 `untrusted`、`user` 策略启动，基础沙箱保持只读且关闭网络。Codex 会自行执行它认定可信的只读命令。需要审批时，请核对工作目录、命令、补丁或网络目标，再决定是否放行。原生命令使用 Codex 的独立工作目录，论文工作区仍由本轮的 `research_tools` 授权管理。Windows 子进程显式传入 `SystemRoot` 供 PowerShell 启动，不继承账号环境。

- 原生命令、终端输入、网络请求和文件修改只回复这一次。游戏不接受会话授权或策略修改。额外权限只回传请求中展示的文件系统和网络权限，有效期至本轮结束。授权目录中的后续补丁可能直接生效。
- 新版补丁请求通过本轮同一项目的开始或更新通知补齐变更内容。缺少预览、出现已识别的凭据格式或范围不清时，只能拒绝或取消。请自行检查其他敏感内容。详情只用于本地预览，公开状态不包含路径、命令或终端输出。
- 发出批准只说明已向 Codex 答复。执行结果另看工具回执。服务器撤回请求、补丁变化、重试、结束或断线都会使待办失效。关闭开关会终止已开启此能力的原生进程。切换回来不会恢复旧审批。

| 请求 | 批准 | 拒绝 | 取消 |
|---|---|---|---|
| 新版命令或文件修改 | `accept` | `decline` | `cancel` |
| 旧版命令或补丁 | `approved` | `denied` 携带 `rejection` | `abort` |
| 请求额外权限 | `scope=turn` 并附明确权限 | 本轮空权限 | 本轮空权限，原版无单独取消值 |

## 默认行为与离线回放

对照随包 Codex 0.180.0。审计回放和实际标准输入输出通道共用 [NativeToolProtocol](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codexaudit/NativeToolProtocol.java)。[原版请求类型](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/ServerRequest.ts)定义了两套审批格式。

| 来源 | 处理方式 |
|---|---|
| 原生命令、补丁和额外权限 | 新版命令和补丁答 `decline`。权限答空集合，范围仅本轮。旧版 `execCommandApproval` 与 `applyPatchApproval` 答带 `rejection` 的 `denied`。旧版只提供会话与调用编号，回放需绑定原进程和原轮次，缺失的时间记为 -1 |
| 自动复核、严格复核要求和环境提示 | 复核通过不会授权执行。命令开始和补丁预览可出现在审批以前。进程输出、退出、文件监视和 Windows 沙箱通知只显示固定状态，隐藏内容、路径和诊断 |
| 函数与工具回执 | `functionCallOutput` 只供显示。动态工具须匹配本轮的工作区授权、名称和参数。未注册工具集时答失败。已挂载工具集收到越权请求会结束本轮。未知方法保留 -32601 |
| 重复、暂停与断线 | 同一请求编号的重复帧不会二次执行或回传。同一调用编号换请求编号会收到失败回执。暂停时不发工具结果。工具在本机完成后若回传断线，会保留已执行标志，避免重放 |

原版可用退出码 -1 和耗时 0 表示拒绝，见[原版命令事件](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/events.rs#L544-L570)。缺少相符授权的执行回执、与拒绝矛盾的进程退出和未获许可的终端输入输出仍会触发隔离检查。主笔使用的[本机工作区工具](codex-tool-parity.md)权限不变。离线回放沿用默认拒绝模式，不执行本机命令。审计报告只记录通信证据，不能证明操作系统隔离。

## Player approvals and default behavior

In ordinary chat and lead-author sessions, players can enable native tools for the current room. The stock client uses `untrusted` with `user` review. The base sandbox stays read-only with networking disabled. Codex can run trusted reads without prompting. Native tools use the separate Codex working directory. Delegated paper tools retain their existing grants.

Check the actual command, destination or patch in the local review panel. Approval applies once. Explicit permission grants cover only the requested rights for the current turn. Codex can apply later patches inside a granted directory without a new request. Both declining and cancelling a permission request return an empty grant. The game never approves session-wide rules. The reply receipt and execution result are separate.

Missing previews, recognized credentials and ambiguous scopes disable approval. Check for other sensitive data yourself. A changed patch, resolved request, retry, disconnect or end of turn expires pending approvals. Turning native tools off retires the enabled process. Independent reviewers and default sessions keep the refusal behavior used by offline replay. Legacy requests identify the conversation and call. Replay must use the original process and turn.

An automatic review can pass without granting execution rights. Command proposals, patch previews and function results never trigger execution or supply a final answer. Public notices hide paths, command text, terminal contents and diagnostics. A native command can report a refusal with exit code -1 and a duration of zero. Evidence of unauthorized execution still stops the turn.

The writer retains the existing [workspace permissions](codex-tool-parity.md). Duplicate callbacks cannot repeat a tool. Pausing prevents new calls and result delivery. If delivery fails after a local result arrives, the client retains evidence that the tool ran. Review the filesystem and operating system isolation separately.

## 验证 / Verification

- [CodexApprovalsTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexApprovalsTest.java) 覆盖两套审批、授权撤销、隐藏凭据、回执与提案归属。随包进程接本地模拟模型，验证聊天补丁、主笔命令的批准与拒绝、本轮目录授权和授权内补丁。The stock process talks to a local synthetic model and uses temporary files. No subscription or external model is involved.

- [CodexToolProtocolTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexToolProtocolTest.java) 将合成帧送入实际标准输入输出读取器，并对照离线回放。Synthetic frames cover both approval dialects, notification privacy, replay, cancellation and policy failures.
- [CodexResearchToolsTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexResearchToolsTest.java) 和 [CodexAppServerWorkspaceTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerWorkspaceTest.java) 使用随包原版进程和本机模拟模型端点，核对独立测试目录中的读写、补丁、命令和独审隔离。These headless loopback tests use synthetic input and no live subscription.
