# 各渠道的中英文展示

2027 年 1 月 2 日核查，0.2.0。中文名为「与莱雯婷博士一起的快乐数学研究时光」，英文名为「Mathematical Days with Dr. Lævateinn」。游戏支持语言、页面内容语言和访问者的偏好是三项独立设置。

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

## 展示方案

1. GitHub 使用一个版本、一组安装包、两个互链的 README。按实际版本标注截图。宣传片保留中文声轨，单独提供中英字幕。用最新发行的稳定链接避免旧版下载长期留在首页。
2. itch.io 继续使用同一个免费项目、原有 URL 和两条 Butler 渠道。建议固定标题同时包含两个名称，首屏显示短双语摘要，封面使用不带文字的原画或易读的双语字标。正文按语言分区，截图按玩法配对，先展示同一题卡和同一篇稿件的两个语言版本。按[官方页面规格](https://itch.io/docs/creators/getting-started)另做 315∶250 的项目卡面，避免用宽横幅裁切。此项为拟议改版，尚未更换在线商品名或图组。
3. 如需打开链接就看到对应语言，可在 [GitHub Pages](https://docs.github.com/en/pages/getting-started-with-github-pages/what-is-github-pages) 设置 `/zh-CN/` 和 `/en/` 两条固定路径。入口优先采用玩家上次明确选择，其次采用浏览器语言，其他语言回退到英文。两页分别设置标题、说明、分享图、画廊和当版更新日志，下载链接指向同一组原包。访客始终可以手动切换。该站点尚未部署，不会改变第三方平台自己的展示逻辑。
