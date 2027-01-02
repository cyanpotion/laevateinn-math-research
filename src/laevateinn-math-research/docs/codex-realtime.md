# Codex 实时会话与远程控制状态 · Realtime and remote control status

## 玩家入口

在研究设置中点「检查 Codex」。本机探测会验证原版程序、读取内置音色目录并查看该进程的远程控制状态。结果随中英文切换。未支持相关接口的环境会显示音色目录不可用或远控状态未知。探测使用占位凭据，不登录、不推理、不配对、不开启麦克风。

音色目录可读只说明本机接口可用。在线通话仍取决于服务、账号、费用和设备授权。桌面版没有内置实时通话、录音、播放或 WebRTC 终端。游戏现有的 Kokoro 本地朗读与原版实时音频相互独立。

## 条件接入

- 仅供可信宿主调用的 Java 入口为 `CodexAppServer.openRealtime`。宿主须核实当前账号、独立工作目录、网络设置、服务资格、媒体及费用授权，包括原版可能在同线程启动的后台处理。普通研究授权不能代替实时授权。游戏界面与 MCP 均不会自动调用此入口。
- 专用进程使用全新、无研究工具、无检索的普通聊天线程，不恢复论文、独审、附件或聊天历史。启动参数关闭初始上下文和自动回复转发。原版仍可能按语音委托在隔离线程启动后台轮次，宿主必须预先获得该权限。游戏不把字幕、转交请求、音频或原始项目当作论文内容、审批或指令。
- 原版 WebSocket 接受 v1、v2、v3 的音频输出，仅 v2 支持文本输出。WebRTC 的 SDP 协商及已有通话接入使用 v1 或 v3 音频，宿主负责终端及设备。实时专用握手的内部名称使用 ASCII 的 Laevateinn，界面标题保留 Lævateinn。固定版本在 WebSocket 握手中使用含 æ 的内部名称会报编码错误。
- 调用 `poll` 读取事件，等到 `State.ACTIVE` 后再发送。空的启动应答仅表示提交成功。原版可先发送会话开始项目。区分扁平字幕和带编号的时间线项目，完成时用完整文本替换对应预览。原始项目只保留类别，远控只保留状态。原版可以将实时记录保存在该进程专属目录内。
- `appendText` 仅发送玩家文本。`appendSpeech` 只用于实时音频输出。WebSocket 采集需单独调用 `bindInput` 并逐帧复核授权，`Input.appendAudio` 使用交错的有符号 16 位小端 PCM。切换设备重新绑定，旧输入立即失效。宿主负责停止采集、播放和 WebRTC 终端。
- 主动结束调用 `stop`，读取关闭或失败通知后调用 `close` 释放进程。账号失效或撤销授权时立即调用 `revoke`，丢弃剩余缓存并关闭独立进程。断开后不自动重拨、不重发音频。收到需要恢复历史的信号先核对原档。

## 验证范围

对照固定版 [0.180.0 参数与通知](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/realtime.rs)、[实际传输约束](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/realtime_conversation.rs)及[远控字段](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/remote_control.rs)。

`CodexRealtimeTest` 通过模拟 stdio 检查显式授权、设备切换、跨线程或跨会话事件、字幕、音频、SDP、失败和关闭。设置 `laevateinn.codex.executable` 后，`CodexRealtimeProbeTest` 用原版程序和本机回环 WebSocket 实测 v2 启动、双向合成 PCM、字幕及关闭。占位凭据本机探测读到 v1、v2、v3 分别 9、10、26 个音色，远控关闭。`StudioRealtimeTest` 核对双语提示，设置 `laevateinn.codex.game` 后可连同设置页按钮和实际本机探测一起验证。未验证真实订阅、物理设备或外部 WebRTC 连接。

## English

In Settings, select **Check Codex** to read the bundled voice list and the local process's remote control status. This check uses a placeholder credential. It does not request inference, open the microphone, pair a device or enable remote control. A local voice list says nothing about online call eligibility. The desktop game has no built-in realtime call or audio device controls. Local Kokoro narration remains separate.

Trusted hosts can call `CodexAppServer.openRealtime` after obtaining explicit permission for the account, service, costs, media and native background turns. Each session uses a fresh isolated process and chat without research tools or chat history. Wait for `State.ACTIVE` before sending input. WebSocket supports audio on v1–v3 and text output on v2. WebRTC offers and existing calls require v1 or v3 audio. Hosts manage the peer, capture and playback. Use `bindInput` with a separate capture grant each time the device changes. Call `revoke` immediately on withdrawal. For normal shutdown, call `stop`, read the terminal event and call `close`. No automatic redial or audio replay occurs.

The tests cover the pinned native executable with synthetic PCM and transcripts over loopback, simulated stdio including SDP and permission changes, and bilingual status messages. Live subscriptions, physical devices and external WebRTC calls were not tested.
