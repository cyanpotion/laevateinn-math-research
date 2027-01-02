# 与莱雯婷交谈

## 开启本地朗读

桌面版打开「更多功能 → 本地语音」，将 `enabled=false` 改成 `enabled=true`，保存后等待安装完成。首次安装从 GitHub 下载约 360 MiB，建议预留 1 GiB 空间。安装成功后播放一句试听，之后可离线合成。Windows 使用系统 tar，Linux x64 需有 `/usr/bin/tar` 和 bzip2。无需另装 Python、显卡驱动或语音服务。

| 设置 | 效果 |
| --- | --- |
| `enabled` | 默认关闭。改回 `false` 就会停播，已下载的模型可复用。 |
| `volume` | 朗读音量 0–100，默认 60。研究室静音与安静时段优先。 |
| `speed` | 语速 60–160，100 是原速。 |
| `room` | 问候和研究室互动。 |
| `research` | 研究桌对玩家的答复。 |

普通对话和单独讲解在回复确认完成后分句朗读，过滤常见的代码、网址、引文编号和数学标记。研究桌不会朗读后台命令和整篇论文。切换对话、离开窗口或发送插话会停播。切换语言不会改写以往的消息。英文也使用相同的中文声线，专名和数学符号可能读错。

语音功能单独在本机 CPU 上运行，不向语音服务发送文字，不额外调用聊天模型。游戏原有的聊天和研究仍使用所选 AI 服务。语音选项位于档案的 `studio/voice.txt`。模型和依赖位于 `voice/kokoro-1.1-2.0.4`。若安装失败，检查网络、磁盘和解压工具。若文件损坏，退出游戏，移走此模型目录后重新开启语音。移除模型前先关闭语音。

## 运行与验收

引擎 MCP 在更多功能页提供桌面操作 `voice_options`，无窗口模式不打开本机设置窗。`voiceEnabled` 和 `voiceInstalling` 表示开关和安装状态。自动化不代替玩家同意下载。

使用 [sherpa-onnx 2.0.4](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.4) 和 [Kokoro 多语言 1.1](https://k2-fsa.github.io/sherpa/onnx/tts/all/Chinese-English/kokoro-multi-lang-v1_1.html) 的 `zf_044`（编号 28）。[下载清单](../src/main/java/com/xenoamess/cyan_potion/laevateinn/KokoroPack.java)固定了文件摘要。游戏包不含模型。

Windows x64 本机实测，4 个 CPU 线程，24 kHz 单声道。预置模型加载约 2.26 秒，中文样句生成 3.04 秒音频用时 0.56–0.66 秒，英文样句生成 2.06 秒音频用时 0.42 秒。数据不含首次下载、等待聊天回复和声卡缓冲。给 Maven 测试传入 `-Dlaevateinn.voice.testPack=<模型及两个 jar 的父目录>`，`StudioVoiceTest` 会启动真实子进程并检查中英文波形。
