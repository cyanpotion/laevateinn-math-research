# Codex 实时会话与远程控制状态 · Realtime and remote control status

## 玩家入口

在研究设置中点「检查 Codex」。本机探测会验证原版程序、读取内置音色目录并查看该进程的远程控制状态。结果随中英文切换。未支持相关接口的环境会显示音色目录不可用或远控状态未知。探测使用占位凭据，不登录、不推理、不配对、不开启麦克风。

音色目录可读只说明本机接口可用。在线通话还需要服务资格、设备授权和单独计费的 OpenAI API 密钥。[Sign in with ChatGPT 的预览限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)不支持音频输入和转录。实时语音不会读取游戏中的 ChatGPT 登录令牌，也不会自动使用通用的 `OPENAI_API_KEY`。

## 桌面实时语音

1. 进入「研究设置 → 工具与扩展 → 实时语音」，或点击聊天页右上角的「语音」。选择麦克风和扬声器。列出设备时不会录音。建议佩戴耳机，避免麦克风回收扬声器的声音。
2. 选择「开始通话」。在遮罩输入框粘贴本次使用的 API 密钥并选择「核对本次授权」。也可以在启动游戏前为该进程设置 `LAEVATEINN_REALTIME_API_KEY`，再点「使用环境变量」。单次输入的密钥不写入游戏配置。由玩家设置的环境变量仍由操作系统及启动环境管理。
3. 核对设备、上传、播放、后台处理及费用说明后，点「允许并开始」。游戏会验证原版程序，使用当前网络设置建立新的 WebSocket v2 通话。原版确认会话就绪后才开启所选设备。语音模型由服务决定，原版处理委托时使用的后台线程模型为 `gpt-5.4`。可用性取决于 API 项目与服务权限。
4. 「暂停」会停止采集和播放并释放设备。连接保持，已发送的内容仍可能继续处理、计费和返回字幕。此时可以刷新设备列表、切换设备并重新确认「继续通话」。窗口失焦会暂停通话或取消正在启动的通话。需要断开时点「结束通话」。
5. 断线后可以点「重新连接」，重新选择密钥并确认。新会话不会收到上一通的音频或上下文。离开实时语音页会关闭通话并清空屏幕字幕。原版程序可能在档案的 `realtime/<会话编号>/` 目录内保留本机记录。

输入使用 24 kHz 单声道 PCM16，客户端可转换常见设备采样率和声道数。Kokoro 本地朗读与通话相互独立。桌面版不提供 WebRTC 终端。自动化模式不能开启实时语音设备。

## 条件接入

- 仅供可信宿主调用的 Java 入口为 `CodexAppServer.openRealtime`。宿主须核实当前账号、独立工作目录、网络设置、服务资格、媒体及费用授权，包括原版可能在同线程启动的后台处理。普通研究授权不能代替实时授权。游戏界面与 MCP 均不会自动调用此入口。
- 专用进程使用全新、无研究工具、无检索的普通聊天线程，不恢复论文、独审、附件或聊天历史。启动参数关闭初始上下文和自动回复转发。原版仍可能按语音委托在隔离线程启动后台轮次，宿主必须预先获得该权限。游戏不把字幕、转交请求、音频或原始项目当作论文内容、审批或指令。
- 原版 WebSocket 接受 v1、v2、v3 的音频输出，仅 v2 支持文本输出。WebRTC 的 SDP 协商及已有通话接入使用 v1 或 v3 音频，宿主负责终端及设备。实时专用握手的内部名称使用 ASCII 的 Laevateinn，界面标题保留 Lævateinn。固定版本在 WebSocket 握手中使用含 æ 的内部名称会报编码错误。
- 调用 `poll` 读取事件，等到 `State.ACTIVE` 后再发送。空的启动应答仅表示提交成功。原版可先发送会话开始项目。区分扁平字幕和带编号的时间线项目，完成时用完整文本替换对应预览。原始项目只保留类别，远控只保留状态。原版可以将实时记录保存在该进程专属目录内。
- `appendText` 仅发送玩家文本。`appendSpeech` 只用于实时音频输出。WebSocket 采集需单独调用 `bindInput` 并逐帧复核授权，`Input.appendAudio` 使用交错的有符号 16 位小端 PCM。切换设备重新绑定，旧输入立即失效。宿主负责停止采集、播放和 WebRTC 终端。
- 主动结束调用 `stop`，读取关闭或失败通知后调用 `close` 释放进程。账号失效或撤销授权时立即调用 `revoke`，丢弃剩余缓存并关闭独立进程。断开后不自动重拨、不重发音频。收到需要恢复历史的信号先核对原档。

## 验证范围

对照固定版 [0.180.0 参数与通知](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/realtime.rs)、[实际传输约束](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/realtime_conversation.rs)及[远控字段](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/remote_control.rs)。

`CodexRealtimeTest` 通过模拟 stdio 检查显式授权、设备切换、跨线程或跨会话事件、字幕、音频、SDP、失败和关闭。设置 `laevateinn.codex.executable` 后，`CodexRealtimeProbeTest` 用原版程序和本机回环 WebSocket 实测 v2 启动、双向合成 PCM、字幕及关闭。占位凭据本机探测读到 v1、v2、v3 分别 9、10、26 个音色，远控关闭。`StudioRealtimeTest` 核对双语提示，设置 `laevateinn.codex.game` 后可连同设置页按钮和实际本机探测一起验证。回环测试还会确认占位密钥出现在 WebSocket 授权头中，并核查启动参数和原版本机文件未出现明文密钥。`RealtimeAccountTest` 检查一次性密钥和取消行为。`StudioRealtimeAudioTest` 使用模拟设备检查采样率转换、字幕合并、暂停、设备拔出、阻塞退出和手动重连。`StudioRealtimePageTest` 验证遮罩输入、确认和失焦处理。未验证真实凭据、付费服务、物理设备或外部 WebRTC 连接。

## English

In Settings, select **Check Codex** to read the bundled voice list and the local process's remote control status. This check uses a placeholder credential. It does not request inference, open the microphone, pair a device or enable remote control. A local voice list says nothing about online call eligibility. Local Kokoro narration remains separate.

### Desktop voice calls

1. Open **Settings → Tools & extensions → Voice call** or **Chat → Voice**. Choose a microphone and speaker. Listing devices leaves the microphone closed. Headphones help prevent feedback.
2. Select **Start a call**. Enter a one-time OpenAI API key in the masked field and select **Review access**. Alternatively, set `LAEVATEINN_REALTIME_API_KEY` for the game process before launch and select **Use environment key**. API usage is billed separately. The [Sign in with ChatGPT preview](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) excludes audio input and transcription. The client never uses the game login or a general `OPENAI_API_KEY` for calls. The game does not save a manually entered key. Your launch environment controls the lifetime of any environment variable.
3. Review microphone uploads, playback and background processing, then select **Allow and start**. The verified native program uses the current network settings and opens a fresh v2 WebSocket session. Capture starts only after the service confirms the session. The service selects the voice model. Native background turns use `gpt-5.4`. Access depends on your API project.
4. **Pause** releases both audio devices and keeps the session connected. Earlier requests may continue to incur charges and return captions. Refresh or change devices while paused and confirm **Resume** when ready. Losing focus pauses an active call or cancels startup. Use **End call** to disconnect.
5. **Reconnect** requires a new confirmation and key selection. The new session receives no earlier audio or history. Leaving the page disconnects and clears the on-screen captions. The native program may keep local records under `realtime/<session-id>/` in the profile.

The desktop client converts common device formats to 24 kHz mono PCM16 for capture. Automation cannot start audio devices. The desktop client does not implement a WebRTC peer.

Trusted hosts can call `CodexAppServer.openRealtime` after obtaining explicit permission for the account, service, costs, media and native background turns. Each session uses a fresh isolated process and chat without research tools or chat history. Wait for `State.ACTIVE` before sending input. WebSocket supports audio on v1–v3 and text output on v2. WebRTC offers and existing calls require v1 or v3 audio. Hosts manage the peer, capture and playback. Use `bindInput` with a separate capture grant each time the device changes. Call `revoke` immediately on withdrawal. For normal shutdown, call `stop`, read the terminal event and call `close`. No automatic redial or audio replay occurs.

Tests cover synthetic PCM and transcripts with the pinned executable over loopback, credential handling, simulated devices, pause, reconnect, blocking I/O during shutdown, simulated stdio including SDP, and bilingual status messages. Real credentials, paid services, physical devices and external WebRTC calls were not tested.
