# 《与莱雯婷博士一起的快乐数学研究时光》宣传资料

[Steam 商店物料与新应用迁移](steam-materials.md) · [三渠道发行手册](../release-channels.md)

[功能图册 · 研究桌前后对照](feature-tour.md) · [中文翻页版](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html) · [Illustrated guide](https://cyanpotion.github.io/laevateinn-math-research/en/tour.html)

## 0.3.0 博士来信 · A letter from the doctor

[简体中文截图](screenshots/0.3.0/inbox-zh.png) · [English screenshot](screenshots/0.3.0/inbox-en.png) · [发行核对](release-0.3.0.md) · [Inbox guide](../../src/laevateinn-math-research/docs/codex-inbox.md#reading-a-letter)

两张截图由游戏界面渲染，提问来自本地模拟服务。Both in-game captures use the same scripted question about a tree.

## 双语实机短片 · Fifty rows, one idea

[中文 30 秒](video/seats-30s.zh-CN.mp4) · [English · 30 seconds](video/seats-30s.en.mp4) · [制作说明](video/seats.md)

两版取自 0.2.1 的无窗口 MCP 旅程。游戏界面、画外字卡与片尾标题各自独立，保留同一篇英语示例论文。配乐使用游戏内的 office.ogg。

## 0.2.0 窗边书签 · A voice by the window

[简体中文](../../README.zh-CN.md) · [English](../../README.en.md) · [发行记录](release-0.2.0.md) · [各平台语言展示](localization.md)

| 简体中文 | English |
| --- | --- |
| [![选了歇一会儿，博士也停下了笔](screenshots/0.2.0/bookmark-zh.png)](screenshots/0.2.0/bookmark-zh.png) | [![Choose a reply in A Spoonful of Sugar](screenshots/0.2.0/bookmark-en.png)](screenshots/0.2.0/bookmark-en.png) |

Windows x64 原生窗口截图。英文图是选择前，中文图是选择后。The English screenshot shows the choices. The Chinese screenshot shows the doctor’s response.

## 0.1.3 双语实机对照

[更新说明与发行清单](release-0.1.3.md) · [中文商店文案](store-copy.zh-CN.md) · [English store copy](store-copy.en.md)

第 1 排坐 1 人，第 2 排坐 2 人，坐满前 50 排需要几把椅子？先把问题记在卡片上。再画一份倒过来的座位图，看看拼起来的长方形有多大。

| 简体中文 | English |
| --- | --- |
| [![在思维池记下三角形座位表](screenshots/bilingual/zh-CN-pool.png)](screenshots/bilingual/zh-CN-pool.png) | [![Add a question about triangular rows to the Idea Pool](screenshots/bilingual/en-pool.png)](screenshots/bilingual/en-pool.png) |
| [![和博士聊天，离线写下问题](screenshots/bilingual/zh-CN-chat.png)](screenshots/bilingual/zh-CN-chat.png) | [![Draft a message to the doctor offline](screenshots/bilingual/en-chat.png)](screenshots/bilingual/en-chat.png) |
| [![中文界面下阅读英文笔记](screenshots/bilingual/zh-CN-draft.png)](screenshots/bilingual/zh-CN-draft.png) | [![Read the same second draft in English](screenshots/bilingual/en-draft.png)](screenshots/bilingual/en-draft.png) |

图片为 Windows x64 开发版原生窗口的 1920×1080 PNG。用两份独立档案在引擎中操作并截图，无后期叠字。题卡与笔记为手录示例，论文页是纯文字预览。聊天图展示未登录的草稿界面。以下预告与旧版画廊保留原拍摄版本。

## 《第三片叶子》实机预告片

**[观看 60 秒主片](https://raw.githubusercontent.com/cyanpotion/laevateinn-math-research/master/docs/store/video/third-leaf-60s.mp4)　·　[观看 15 秒短片](https://raw.githubusercontent.com/cyanpotion/laevateinn-math-research/master/docs/store/video/third-leaf-15s.mp4)**

[主片中文字幕](video/third-leaf-60s.zh-CN.srt) · [60s English subtitles](video/third-leaf-60s.en.srt) · [短片中文字幕](video/third-leaf-15s.zh-CN.srt) · [15s English subtitles](video/third-leaf-15s.en.srt)

「每棵树，都恰好有两片叶子吗？」从一道手录题出发，看看第三片叶子怎样改变了一篇稿子。

- 在 Windows 版 0.1.1 的独立演示档案中录制。题卡、输入、原稿对照、单独讲解、书架和选笔均为游戏窗口画面。采用导演稿中的离线剪法，玩家手写两版笔记，问题停留在草稿。未向模型发送问题。
- 镜头推近、剪辑指针、下划线和树形示意是后期讲解标注。画面中出现的英文稿件是笔记预览。
- 玩家独白采用 [Kokoro 中文模型](https://huggingface.co/hexgrad/Kokoro-82M-v1.1-zh)的 [zf_044](https://huggingface.co/onnx-community/Kokoro-82M-v1.1-zh-ONNX/blob/6cc0f0d2ebe369a68b0df87c2b65c1af8c0ac3e3/voices/zf_044.bin) 声线，在本机合成。预告片保留 [0.1.1 的原配乐](https://github.com/cyanpotion/laevateinn-math-research/tree/576e5fc5/src/laevateinn-math-research/src/main/resources/laevateinn/music)。[新版配乐与场景切换](../../src/laevateinn-math-research/docs/music.md)已在 0.1.2 接入。画面里博士的台词留给玩家阅读。[查看桌面端语音性能测试](../benchmarks/kokoro-zh/README.md)。
- 两支预览均为 1920×1080、30 fps、H.264、AAC 立体声，已内嵌简体中文字幕。下方的导演稿和原始字幕保留拍摄前的设计，配合成片使用请选上方字幕。

## 制作资料

[itch.io 与 Steam 上架清单](publishing-checklist.zh-CN.md)

[主视觉原图](key-art.png) · [中文商店文案](store-copy.zh-CN.md) · [导演稿 PDF](trailer.zh-CN.pdf) · [分镜文字稿](trailer.zh-CN.md) · [60 秒字幕](trailer-60.zh-CN.srt) · [15 秒字幕](trailer-15.zh-CN.srt)

## 实机画廊

以下均来自 Windows x64 0.1.1 的独立演示档案。点击图片打开 1920×1080 PNG 原图。

| [![思维池里的手录题卡「树上的叶子」](screenshots/tree.png)](screenshots/tree.png) | [![组合灯会，离散数学方向的主题卡池](screenshots/combinatorics.png)](screenshots/combinatorics.png) |
| :---: | :---: |
| 01　从一张手录题卡开始 | 02　组合灯会，选择下一道题的方向 |
| [![研究桌的选题与节点图](screenshots/desk.png)](screenshots/desk.png) | [![红绿逐行对照两版原稿](screenshots/diff.png)](screenshots/diff.png) |
| 03　研究桌上的第一步 | 04　把「恰好」换成「至少」 |
| [![在游戏中读第二版的英文证明](screenshots/proof.png)](screenshots/proof.png) | [![放着四篇研究笔记的论文书架](screenshots/shelf.png)](screenshots/shelf.png) |
| 05　翻开第二版笔记 | 06　每道题留在自己的书里 |
| [![十套卡牌外观的预览](screenshots/skins.png)](screenshots/skins.png) | [![莱雯婷的笔记中，选择蓝笔或红笔](screenshots/story.png)](screenshots/story.png) |
| 07　给题卡挑一套外观 | 08　两支笔，两条路 |
| [![未登录时的普通聊天草稿页](screenshots/chat.png)](screenshots/chat.png) | [![在研究室轻触莱雯婷后的表情与台词](screenshots/doctor.png)](screenshots/doctor.png) |
| 09　和博士聊聊，离线草稿界面 | 10　研究室里的一句问候 |

## 素材使用说明

- 建议商店首组按 **01、02、03、04、05、06、08** 排列。07 可替换进卡牌主题的宣传。09 为未登录预览，10 带主界面标题，留作开发日志和片尾取景参考。
- 采集版本为 [9e1ada87](https://github.com/cyanpotion/laevateinn-math-research/commit/9e1ada8718ea80629c6758531f9b36f922606609)。使用随包 JDK 和游戏 JAR 启动真实引擎窗口，调节窗口大小后经引擎 MCP 操作并直接保存截图。保留完整界面，没有在截图中叠加宣传文字。题卡与英文笔记为手录样例。预览没有调用真实账号，未在游戏中投稿或发表。
- 顶部主视觉单独以[游戏研究室原画](../../src/laevateinn-math-research/src/main/resources/art/studio.png)为参考，使用 OpenAI 图像生成工具制作，供仓库横幅及宣传排版。它与实机图分开存放。商店图形资产需要按各自版位重新排版。
- 提交商店前复查[商店图像规格](https://partner.steamgames.com/doc/store/assets/standard?l=schinese)、[描述要求](https://partner.steamgames.com/doc/store/page/description?l=schinese)及[预告片指南](https://partner.steamgames.com/doc/store/trailer?l=schinese)。在后台单独填写联网账号要求和适用的 AI 使用披露。此目录为制作资料，未在 Steam 提交页面。
