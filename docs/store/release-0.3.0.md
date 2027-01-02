# 0.3.0 · 博士来信 / A letter from the doctor

[GitHub Release](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.3.0) · [itch.io](https://xenoamess.itch.io/laevateinn-math-research) · [Devlog](https://xenoamess.itch.io/laevateinn-math-research/devlog/1957066/030-a-letter-from-the-doctor) · [English](https://cyanpotion.github.io/laevateinn-math-research/en/#v0.3.0) · [简体中文](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/#v0.3.0)

GitHub 和 itch.io 已公开免费完整版。两份 GitHub 安装包经匿名下载复核 SHA-256，两份 itch.io 下载经独立逐文件核对。Steam 两个 depot 已暂存，等待正式 AppID。测试应用未参与上传或发布。

Both desktop packages are free on GitHub and itch.io. Steam packages are staged locally. Steam distribution and Steam client testing are pending. Linux has automated coverage only.

## 游戏验收 · Verification

- [兼容性范围与测试入口](../../src/laevateinn-math-research/docs/codex-inbox.md)覆盖普通对话、题面、论文讲解、研究桌和投稿。随包 Codex 0.180.0 的实验协议共核对 152 项归属。模型是否主动发问由实际服务决定。
- 最终提交的 6 项云端检查全部通过。Windows 四组测试共计 9,219 项，其中 8,787 项通过，432 项跳过。另有随包原版与本机模拟服务测试。未使用真实订阅评估回答质量、费用或外部授权。
- Windows 无窗口及原生窗口分别完成 56 个操作事件和 10 个重启事件。从 0.2.1 升级、回退和重开共核对 52 个事件、16 张阅读器截图。两份安装包分别核对 7,276 个 Windows 文件、6,881 个 Linux 文件。
- [中文](screenshots/0.3.0/inbox-zh.png)与[英文](screenshots/0.3.0/inbox-en.png)来信截图使用游戏界面及本机脚本题目。官网核对 16 个公开文件和 8 组语言、视口条件，含切换后保留版本、安装包链接和 30 秒预告片。itch.io 核对 5 项展示资源和 9 条日志。
- Both Windows journeys and the upgrade and rollback checks passed. The web pages point to the same public builds in both languages. External MCP services and live calls require an authorized host. Loopback testing did not use a paid account or physical audio devices.

## 发行核对

- 2027-01-02T11:55:31Z · [游戏提交](https://github.com/cyanpotion/laevateinn-math-research/commit/31891e85153ff06d8f977752f59d4900ff8f62b7) `31891e85153ff06d8f977752f59d4900ff8f62b7`
- [构建与测试](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53290275079) · [附件校验](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53292695399) · [公开发行](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53293663926)
- Butler 两个频道均为 completed。安装包内附版本清单和校验文件。

| 平台 | Butler Build | Upload | GitHub SHA-256 | itch.io SHA-256 |
|---|---|---|---|---|
| Windows x64 | 3044059 | 22412436 | `542451baf5e36cd63bf8a65966a07183ea369adba61574b31fd0aeec9306020a` | `6bb70f32dd5cea81c49c96e94b59f3c2bcfd99f14f43d6e078a3530615f87a44` |
| Linux x64 | 3044080 | 22412476 | `1d3f24fc9bc56a7e870ca5930208d407780cb7c8aacec603dc5d93df01b13066` | `982898cabb5e237160b339bfb37c171ad029d4f2fa79cc385880f6609a32e21a` |

Steam 压缩包的 SHA-256 分别为 Windows `759b5b63779dc5daf7d023e267c1de5c415cabb48a158074f49de53b3134d192` 和 Linux `4a8b91511c2bc105557c607d3bc01dec7b844789981fc38172ec53bc5d401093`。

回退时请单独保留新增稿件和存档，使用 [0.2.1](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.2.1) 及升级前备份。参见[渠道规则](../release-channels.md)和[双语展示](localization.md)。
