# 各渠道的中英文展示

[官网](https://cyanpotion.github.io/laevateinn-math-research/) · [中文](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/) · [English](https://cyanpotion.github.io/laevateinn-math-research/en/)\n\n## 改造前基线\n\n2027 年 1 月 2 日核查，0.2.0。中文名为「与莱雯婷博士一起的快乐数学研究时光」，英文名为「Mathematical Days with Dr. Lævateinn」。游戏支持语言、页面内容语言和访问者的偏好是三项独立设置。

| 位置 | 中文和英文访问者看到的内容 | 切换方式 |
| --- | --- | --- |
| 游戏 | 标题使用 `laevateinn.title`，两份词库各有正式名称。游戏界面按设置切换，历史对话和论文保留原文。 | 在序章或研究设置选择，随本地档案保存。 |
| [GitHub 仓库](https://github.com/cyanpotion/laevateinn-math-research) | About 同时列出两个名称。根 README 使用中文主视觉。英文版使用英文实机截图。 | 首页通过 [English](../../README.en.md) 进入英文版，[简体中文](../../README.md) 返回。 |
| [GitHub Releases](https://github.com/cyanpotion/laevateinn-math-research/releases) | 0.1.0 至 0.1.2 的原发布页以中文为主。0.1.3 附英文段落，0.2.0 标题和五节更新说明都有两种语言。 | 同一版本使用同一页。历史版本的双语内容可查[更新日志](../../CHANGELOG.md)。 |
| [itch.io 商店](https://xenoamess.itch.io/laevateinn-math-research) | 标题、分享摘要、封面和横幅为中文。描述与安装说明有两种语言，中文在前。语言栏为 English 和 Chinese (Simplified)。 | 访客阅读同一页。平台的游戏语言标记说明游戏支持哪些语言。 |
| [itch.io Devlog](https://xenoamess.itch.io/laevateinn-math-research/devlog/1956343/020-a-voice-by-the-window) | 标题和正文均为中英合刊。编辑器有独立的文章语言标记，已选英语和简体中文。 | 该字段可用于选择推送读者。两个语言标签共用一篇正文。 |
| Steam | 正式应用尚未发行。当前暂存内容包和公告草稿。 | 正式应用需要分别提交中文、英文的名称、介绍、美术和新闻，平台按 Steam 语言匹配。 |

## 查验记录

- 用 `Accept-Language: zh-CN` 和 `Accept-Language: en-US` 分别读取 GitHub 的仓库 README 与最新 Release。两次均为同一 README 路径和相同对象，0.2.0 的标题及正文一致。GitHub [默认 README 规则](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/about-readmes)与[版本接口](https://docs.github.com/en/rest/releases/releases)没有提供按访客语言选择这两种正文的字段。
- 对 itch.io 的匿名商店请求使用同样的两组语言偏好，两次获取的文案与图片 URL 列表一致。下载原图逐字节比对，封面和横幅都是中文的 [key-art.png](key-art.png)。五张截图对应 [研究桌](screenshots/desk.png)、[版本对照](screenshots/diff.png)、[聊天](screenshots/chat.png)、[论文书架](screenshots/shelf.png)和[题卡](screenshots/tree.png)，均为中文界面。卡片和论文中出现英文原稿不代表英文界面。游戏页没有自动切换到[中英文画廊](README.md)中的英文组。核查范围是本站公开响应和创作者编辑界面，未覆盖所有登录偏好或第三方翻译插件。
- 0.2.0 的标题与内容已从公开 Devlog 回读，比对了标题和所有章节及段落。GitHub 和 itch.io 的游戏包都含同一套中英文界面。包内 README.txt 提供英文快速入门，详细说明及 EULA.md 仍以中文为主。
- [Steam 商店本地化](https://partner.steamgames.com/doc/store/localization)和[活动与公告](https://partner.steamgames.com/doc/marketing/event_tools)有按语言提交的机制。正式应用分配后分别以简体中文和英语核对商店、库、搜索建议、带字图、截图及公告。按[商店准备记录](steam-materials.md)保留实测结果。

## 持续执行的双语展示规范

英文玩家从搜索结果到首次启动都能读懂游戏名、介绍、截图、更新内容和安装说明。中文链接直接打开完整中文版。对只有一个公开标题的渠道，优先使用英文名 **Mathematical Days with Dr. Lævateinn**，把「简体中文」入口放在首屏。中文玩家从这些平台的公共搜索结果进入时也会看到英文标题。这是单一标题的限制。

### 玩家如何进入

| 入口 | 展示规则 | 中文玩家如何访问 |
| --- | --- | --- |
| 游戏网站 | 两份独立 HTML，分别设置页面标题、简介、分享卡、带字图片、实机图、视频、更新日志与下载说明。英文页面只在语言按钮上出现「简体中文」。 | 中文渠道推广链接直达 `/zh-CN/`，英文链接直达 `/en/`，两者均尊重指定语言。 |
| GitHub | About、根 README、Release 标题和首屏改用英文，英文实机图配英文说明。每版只保留一个标签和一套附件。 | 首行链接完整中文 README。Release 直接链接同版中文更新日志。保留旧 README 路径的互链，避免老链接失效。 |
| itch.io | 保留同一项目、原有 URL、关注、评论和两条 Butler 渠道。固定英文名、短描述、英文详情、安装提示和英文截图。共享封面用无字原画或英文字标。按[平台规格](https://itch.io/docs/creators/getting-started)单做 315 × 250 的卡面。 | 首屏链接中文详情、画廊与安装说明。每版 Devlog 的公共标题与摘要用英文，顶部直达同版中文日志，中文页面保留原渠道下载入口。 |
| Steam | 正式 AppID 就绪后使用原生本地化。分别配置名称、介绍、商店和库图片、截图、预告片、新闻。 | 分别用简体中文及英文检查搜索、商店、库、公告与实际启动。参见 [Steam 准备记录](steam-materials.md)。 |

通用网址可由 [GitHub Pages](https://docs.github.com/en/pages/getting-started-with-github-pages/what-is-github-pages) 托管。首次访问按浏览器偏好列表选择第一个支持的语言，中文使用简体中文，其余无匹配者回退英文。玩家主动切换后在此浏览器记住选择。未开脚本或无法使用本地存储时仍可选择固定链接。每版拥有稳定的片段地址，例如 `/en/#v0.1.3`，切换后保留当前版本。对外分享用明确语言的 URL，让聊天软件和搜索引擎即使不执行脚本也能读到正确的标题与摘要。

### 实施和验收顺序

1. 先发布两种语言的页面，检查公开 URL、图片绝对地址、分享预览、安装包和历版日志。随后更新 GitHub 和 itch.io 的公共标题、首页、预告及安装入口。避免中文链接先指向空页。原有历史公告保持原文。
2. 补拍英文界面的预告片，替换视频里的中文字卡，提供英文字幕。补全安装包英文详细说明和条款译文，人工核对条款。首次启动根据系统语言提供默认选项，保留玩家之前的选择。论文正文、引文和已有对话保留原样。
3. 在发版流程中显式记录每条内容的 `en` 和 `zh-CN`，由同一发行提交生成站点、GitHub Release、itch.io Devlog 和 Steam 公告。CI 检查两种语言的标题、同版日志、配图、下载目标与已发布回读。平台无需拆成两个项目。两种语言共用原包和校验值。
4. 发布前分别从平台搜索和直达链接进入，核查手机和桌面首屏、切换后保留版本、语言偏好、分享卡、安装与首次启动。历史安装包的语言覆盖按原版标注。对公告、商店和官网分别验收，不能用游戏支持语言标签代替检查。

### 生成和部署

[生成器](preview/build.py)只读取仓库文件。使用 Python 3.11 或更高版本，在仓库根目录执行以下命令。输出目录须为新目录。

```powershell
python -B docs/store/preview/build.py "$env:TEMP/laevateinn-store-preview"
```

打开输出中的 `index.html` 测试自动选择，也可直接打开 `en/index.html` 和 `zh-CN/index.html`。从 0.2.1 起，更新日志每个小节必须有明确标记的两种语言条目，分别以 `- **EN** ` 和 `- **中文** ` 起行。历史五版继续读取原格式。网页、GitHub、itch.io 和 Steam 使用同一个分语言生成器。构建时校验，站点工作流在正式发版后按最新公开标签生成页面，部署到 GitHub Pages，核对 site.json 中的版本和文件摘要。

0.2.0 样稿用独立的无界面 Chrome 测试了本地文件及回环 HTTP 两种方式，各跑 8 组语言和视口组合（320 至 1366 像素）。检查了英文、简体中文、未支持语言回退、手动切换、偏好记忆、直达链接、图片加载和切换后保留 0.1.3 日志位置。每页均包含 0.1.0 至 0.2.0 的五版更新。测试范围不含线上分享卡、实际手机硬件或第三方平台的自动切换。
