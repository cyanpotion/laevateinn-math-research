# 0.2.0 · 窗边的声音 / A voice by the window

[GitHub Release](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.2.0) · [itch.io](https://xenoamess.itch.io/laevateinn-math-research) · [双语 Devlog](https://xenoamess.itch.io/laevateinn-math-research/devlog/1956343/020-a-voice-by-the-window) · [Changelog](../../CHANGELOG.md) · [English](../../README.en.md)

2027 年 1 月 2 日，GitHub 与 itch.io 已公开免费完整版。Steam 保留同一提交的 Windows 和 Linux 内容包，等待正式 AppID。测试应用未参与上传、送审或发行。

Both desktop builds are free on GitHub and itch.io. Steam packages are staged locally. The game has not launched on Steam. Linux has passed automated checks and still needs hands-on testing.

## 版本和渠道核对

- 游戏 [`a1d8bad8`](https://github.com/cyanpotion/laevateinn-math-research/commit/a1d8bad88f123b80c9df3e6b4e5128261e2bf7eb)，引擎 `76c0f7e6baa3dcf4e9a28be7aa6502c4ba96af26`。使用 Temurin JDK 25.0.5.1+2、Codex 0.180.0、Git 和 TinyTeX。可选语音包按需下载。
- [构建及测试](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53269239346)、[草稿复核](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53273792308)、[渠道核对与发布](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53276143163)。第三组 Windows 测试首次在独立投稿浏览器启动时失败，本机单独复测两项通过，重跑该组通过。
- 独立测试档案下运行中英文无窗口与 Windows 实机流程。最终 Windows 包在两种模式各检查 56 个操作事件及 10 个重启事件。0.1.3 升级与回退使用合成论文，核对 52 个事件及 16 张阅读器截图。语音检查包含实际下载、摘要、安装及中英文非静音波形，未人工试听所有音频设备。
- GitHub 有九份附件。itch.io 经 Butler 发布，匿名下载后检查归档内清单、文件和 Linux 执行权限。两个平台的压缩格式和启动路径不同。下载时可按下表核对本次文件。itch.io 重新打包可能导致外层摘要变化。

| 平台 | Butler 构建 | 上传 ID | GitHub SHA-256 | itch.io ZIP SHA-256 |
| --- | --- | --- | --- | --- |
| Windows x64 | 3041481 | 22412436 | `f16deee55fadd34c86405cffe8ac49fe507f5897ce3ef59da571de2ebad84ca0` | `899a10266f32f2e46c9d4cdff76868857d4f332c84f112524f03ad048239ac99` |
| Linux x64 | 3041496 | 22412476 | `dade7c9339994dafde4ad08eb9f7aaab2686b896d3038de3a64d182c8dc87039` | `162c339b0f95ee1ee462fdfa9f9c1805a72052813ab9154fa11ce78e34505fcf` |

Steam Windows 和 Linux 压缩包的 SHA-256 分别为 `7341bda1ff0986bb86e6e6cfd2926b4ae0be11d0f3be535cc5b801d57a8a975e` 和 `bcf457f4e582e46f327d3d12c798923183ac675eb983e071fc49fc5a850b0bfc`。未生成正式应用的 BuildID 或客户端回执。

需要回退时保留新稿件，使用 [0.1.3](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.3) 及升级前的档案。参阅[发行规则](../release-channels.md)、[双语展示核查](localization.md)与[语音设置](../../src/laevateinn-math-research/docs/voice.md)。
