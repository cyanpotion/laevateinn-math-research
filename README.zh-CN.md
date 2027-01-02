**简体中文** · [English](README.md) · [中文官网](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/) · [历版更新](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/#notes) · [功能图册](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html)

![与莱雯婷博士一起的快乐数学研究时光](docs/store/key-art.png)

<div align="center">

# 与莱雯婷博士一起的快乐数学研究时光

*Mathematical Days with Dr. Lævateinn*

**[下载 Windows x64 完整版](https://github.com/cyanpotion/laevateinn-math-research/releases/latest/download/Laevateinn-windows-x64.zip)　·　[下载 Linux x64 完整版](https://github.com/cyanpotion/laevateinn-math-research/releases/latest/download/Laevateinn-linux-x64.tar.gz)**

[观看《五十排座位，一种巧思》30 秒实机短片](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/#trailer)　·　[观看《第三片叶子》60 秒预告片](https://raw.githubusercontent.com/cyanpotion/laevateinn-math-research/master/docs/store/video/third-leaf-60s.mp4)　·　[15 秒短片](https://raw.githubusercontent.com/cyanpotion/laevateinn-math-research/master/docs/store/video/third-leaf-15s.mp4)

[itch.io 免费下载](https://xenoamess.itch.io/laevateinn-math-research)　·　[最新更新说明与校验文件](https://github.com/cyanpotion/laevateinn-math-research/releases/latest)　·　[第一篇论文怎么写](src/laevateinn-math-research/docs/manual/first-paper.md)　·　[实机画廊](docs/store/README.md)

</div>

**[English](README.md) / 简体中文**　[中英文实机对照](docs/store/README.md) · [更新日志 · Changelog](CHANGELOG.md) · [0.3.0 发行记录](docs/store/release-0.3.0.md) · [English overview](docs/store/store-copy.en.md)

Bring Dr. Lævateinn a conjecture. Try to break it, fix the proof, and put the two drafts side by side. Switch between English and Simplified Chinese in the prologue or research settings. Save a text draft with Ctrl+S when chat history is on.

**一款可以和博士一起写论文的数学研究模拟游戏。** 从思维池里挑一道题，或者带着自己的猜想来。找反例、翻文献、改证明，把几次推倒重来的草稿收进自己的论文书架。今天只想读几页书，也可以打开一篇 PDF，让莱雯婷陪你读到看不懂的那一行。

## 你能画出第三片叶子吗？

把点和线画成一棵树，只连着一条边的点叫作叶子。一条小路有两片叶子，弯来绕去也还是两片。**每棵至少有两个顶点的有限树，都恰好有两片叶子吗？**

[![手录题卡「树上的叶子」，右下角可以从这道题开始写论文](docs/store/screenshots/tree.png)](docs/store/screenshots/tree.png)

<details>
<summary>只用四个点就能推翻猜想。点开看画法。</summary>

在纸上画一个中心点，再从它出发，向三个方向各连一个新点。三个端点都是叶子。

把「恰好」换成「至少」，猜想就成立了。取一条最长的简单路径。若端点还有别的邻点，邻点在路径外就能把路延长，在路径上就会形成环。两种情况都不可能，所以两端都是叶子。

</details>

## 选一道值得惦记的题

在九个卡池里挑研究方向，从「几何茶会」逛到「组合灯会」。翻开题卡，读一读它的来由和难点。喜欢的留下，几道都舍不得放下的，可以排进研究队列。

[![组合灯会，选择离散数学方向](docs/store/screenshots/combinatorics.png)](docs/store/screenshots/combinatorics.png)

## 等一下，我想到了一个反例

点「写论文」，从开题和初稿走到选刊、修改、形式化、审稿和引用核验。你可以让莱雯婷继续研究，也可以随时插话。**问进度不会改题。** 想正式换个条件，先看原话、修改前后的条件和影响范围，再决定是否采纳。

| [![研究桌上的题目与研究节点](docs/store/screenshots/desk.png)](docs/store/screenshots/desk.png) | [![随时另开一段普通聊天](docs/store/screenshots/chat.png)](docs/store/screenshots/chat.png) |
| :---: | :---: |
| 点节点，看看这一步还缺什么 | 另开聊天，单独讲一道题或一页稿件 |

**对话操作**　回复中按 `Enter` 插话，`Ctrl+Enter` 排到下一轮，`Shift+Enter` 换行。普通聊天和单独讲解里还可以按 `Alt+Enter` 停止本轮再发。

**窗边书签 · 0.2.0**　没想好下一行怎么写时，翻一张书签。给铅笔折个山谷，替莱雯婷藏好一个句号，或陪她等下一滴雨。

| [![一勺糖，歇一会儿](docs/store/screenshots/0.2.0/bookmark-zh.png)](docs/store/screenshots/0.2.0/bookmark-zh.png) | [![A spoonful of sugar](docs/store/screenshots/0.2.0/bookmark-en.png)](docs/store/screenshots/0.2.0/bookmark-en.png) |
| --- | --- |
| 十则书签故事，每页两个选择 | Choose a reply, try another, or just turn the page. |

**[本地朗读](src/laevateinn-math-research/docs/voice.md)**　可在「更多功能 → 本地语音」开启轻柔的 Kokoro zf_044 声线。默认关闭，首次使用需下载约 360 MiB。

**草稿恢复**　普通聊天与单独讲解开启历史后，按 `Ctrl+S` 保存文字草稿。中断或排队的纯文字消息可从历史找回，核对后手动发送。临时对话、附件和未主动保存的输入不会随草稿恢复。升级前请备份档案和论文库，0.1.2 无法读取带有新恢复草稿的聊天存档。

## 博士来信

「先画几棵小树，还是直接检查证明？」打开**博士来信**，选一个方向，或者点「稍后再看」，先把手里的图画完。卡片会告诉你，莱雯婷是否在等你的答案。聊聊另一种思路，研究要求仍由你另行确认。

[![和莱雯婷商量如何检查证明](docs/store/screenshots/0.3.0/inbox-zh.png)](docs/store/screenshots/0.3.0/inbox-zh.png)

[怎样回信和保留草稿](src/laevateinn-math-research/docs/codex-inbox.md) · 0.3.0 游戏界面截图，提问使用本地测试脚本。

## 留下改错的那一页

第一版写着 *exactly two*，第二版变成了 *at least two*。点「对比前版原稿」，看看为了改这两个词，你补上了怎样的证明。旧稿仍留在书架里，随时可以翻回去。

| [![红绿两栏对照两版原稿](docs/store/screenshots/diff.png)](docs/store/screenshots/diff.png) | [![第二版研究笔记中的叶子定理及证明](docs/store/screenshots/proof.png)](docs/store/screenshots/proof.png) |
| :---: | :---: |
| 从猜想到反例 | 在 PDF 里读第二版证明 |

## 写累了，就把笔放一放

点一下窗外的钟楼，看看别的季节。翻开莱雯婷的绿色笔记本，听她讲一张画着四片叶子的纸。等你回来，刚才的题还在。

[![绿色笔记本里的「铅笔写的那份」，选择蓝笔或红笔](docs/store/screenshots/story.png)](docs/store/screenshots/story.png)

以上为 Windows 版 0.1.1 实机截图。题目和两版笔记为手录示例，点击画面可看原图。

## 开始游玩

选一个平台包，完整解压到可写的新目录。从 GitHub 下载后，Windows 双击 `windows/Laevateinn.cmd`，Linux 在图形桌面运行 `./linux/Laevateinn.sh`。从 itch.io 下载的 ZIP 将 `Laevateinn.cmd` 或 `Laevateinn.sh` 放在解压目录顶层。升级前备份玩家档案与论文库，先退出旧版。Linux 版尚未进行人工验收，欢迎[汇报 Bug](https://github.com/cyanpotion/laevateinn-math-research/issues)。

**itch 客户端**　同时安装了游戏和《研究室手记》时，打开「资源库 → 已安装」，点 Windows 或 Linux 游戏包旁的「启动」。客户端会把手记 PDF 放在单独的目录。旧版若提示选择 Windows 脚本，请选 `Laevateinn.cmd`。

- **语言 / Language**　序章右上角或「研究设置」页点击 **English** 切换为英语。点击 **简体中文** 切回，选择随本地档案保存。过往对话和论文保留原文。
- **English**　Select **English** in the top right of the prologue or under **研究设置** (Settings). The game remembers your choice. Existing conversations and papers keep their original text.
- **离线**　可以体验研究室、手动选题和阅读本地 PDF。游戏内置 Eclipse Temurin JDK 25、原版 Codex 0.180.0、Git、pdfLaTeX、字体和运行库。无需另装 Git 或 LaTeX 就能开题、保存与排版。
- **联网**　聊天、抽卡和自动研究需登录并授权 ChatGPT，可能消耗方案用量。形式化和实验可能另需 Lean、Python 等工具。
- **研究前**　阅读[使用与隐私说明](src/laevateinn-math-research/packaging/EULA.md)，核对发送的材料与[本机命令权限](src/laevateinn-math-research/docs/research-command-permissions.md)。请自行复核模型给出的论证和引用。向期刊投稿或公开预印本需另行确认。

[环境准备](src/laevateinn-math-research/docs/getting-started.md) · [玩家手册](src/laevateinn-math-research/docs/manual/desk-and-chat.md) · [游戏说明](src/laevateinn-math-research/README.md) · [宣传资料](docs/store/README.md) · [《第三片叶子》导演稿 PDF](docs/store/trailer.zh-CN.pdf)

## 从源码开发

[![Build](https://github.com/cyanpotion/laevateinn-math-research/actions/workflows/build.yml/badge.svg)](https://github.com/cyanpotion/laevateinn-math-research/actions/workflows/build.yml)　[AGPL-3.0-only](LICENSE)

使用 Git、Temurin JDK 25、Node.js 和 Python 3.11+。设置 JAVA_HOME 并将其 bin 目录加入 PATH。

```sh
git clone --recurse-submodules https://github.com/cyanpotion/laevateinn-math-research.git
cd laevateinn-math-research
```

Windows PowerShell 下运行 `./scripts/build-laevateinn.ps1` 做完整游戏测试，随后用 `./scripts/run-laevateinn.ps1 -SkipBuild` 启动。Linux 下用 `bash scripts/run-laevateinn.sh` 构建并启动。开发模式使用独立的玩家目录，避免用真实论文做自动化测试。

[游戏设计](src/laevateinn-math-research/docs/design.md) · [开发交接](src/laevateinn-math-research/docs/handoff.md) · [引擎联调](docs/engine-submodule.md) · [打包与验收](src/laevateinn-math-research/packaging/README.md) · [发布流程](docs/release.md) · [贡献者授权](CLA.md)

Copyright (C) XenoAmess. 游戏自有代码采用 GNU Affero General Public License version 3 only。Cyan Potion 引擎、素材和第三方组件按各自许可提供，详见[发行许可](src/laevateinn-math-research/docs/distribution-license.md)。
