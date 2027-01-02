# Codex 工具与审批回执 / Codex tool and approval receipts

## 0.3.0 的权限边界

对照随包 Codex 0.180.0。审计回放和实际标准输入输出通道共用 [NativeToolProtocol](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codexaudit/NativeToolProtocol.java)。[原版请求类型](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/schema/typescript/ServerRequest.ts)定义了两套审批格式。

| 来源 | 处理方式 |
|---|---|
| 原生命令、补丁和额外权限 | 新版命令和补丁答 `decline`。权限答空集合，范围仅本轮。旧版 `execCommandApproval` 与 `applyPatchApproval` 答带 `rejection` 的 `denied`。旧版只提供会话与调用编号，回放需绑定原进程和原轮次，缺失的时间记为 -1 |
| 自动复核、严格复核要求和环境提示 | 复核通过不会授权执行。命令开始和补丁预览可出现在审批以前。进程输出、退出、文件监视和 Windows 沙箱通知只显示固定状态，隐藏内容、路径和诊断 |
| 函数与工具回执 | `functionCallOutput` 只供显示。动态工具须匹配本轮的工作区授权、名称和参数。未注册工具集时答失败。已挂载工具集收到越权请求会结束本轮。未知方法保留 -32601 |
| 重复、暂停与断线 | 同一请求编号的重复帧不会二次执行或回传。同一调用编号换请求编号会收到失败回执。暂停时不发工具结果。工具在本机完成后若回传断线，会保留已执行标志，避免重放 |

原版可用退出码 -1 和耗时 0 表示拒绝，见[原版命令事件](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/events.rs#L544-L570)。原生执行成功、与拒绝矛盾的进程退出、非空终端输入或本轮原生命令及补丁输出仍会触发隔离检查。主笔使用的[本机工作区工具](codex-tool-parity.md)权限不变。审计报告只记录通信证据，不能证明操作系统隔离。回放不执行本机命令。

## Scope in 0.3.0

The live stdio client and offline replay use the same refusal formats for Codex 0.180.0. Both decline native commands and patches. Permission requests receive an empty grant for the current turn. Legacy requests identify the conversation and call. Replay must use the original process and turn.

An automatic review can pass without granting execution rights. Command proposals, patch previews and function results never trigger execution or supply a final answer. Public notices hide paths, command text, terminal contents and diagnostics. A native command can report a refusal with exit code -1 and a duration of zero. Evidence of unauthorized execution still stops the turn.

The writer retains the existing [workspace permissions](codex-tool-parity.md). Duplicate callbacks cannot repeat a tool. Pausing prevents new calls and result delivery. If delivery fails after a local result arrives, the client retains evidence that the tool ran. Review the filesystem and operating system isolation separately.

## 验证 / Verification

- [CodexToolProtocolTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexToolProtocolTest.java) 将合成帧送入实际标准输入输出读取器，并对照离线回放。Synthetic frames cover both approval dialects, notification privacy, replay, cancellation and policy failures.
- [CodexResearchToolsTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexResearchToolsTest.java) 和 [CodexAppServerWorkspaceTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerWorkspaceTest.java) 使用随包原版进程和本机模拟模型端点，核对独立测试目录中的读写、补丁、命令和独审隔离。These headless loopback tests use synthetic input and no live subscription.
