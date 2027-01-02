# 桌面版发行说明与平台配置

[0.1.3 清单与更新说明](release-0.1.3.md) · [中文文案](store-copy.zh-CN.md) · [English copy](store-copy.en.md)

## 0.1.3 已发行内容

### 免费桌面版

两平台直接提供完整游戏。离线手动选题、笔记、版本对照和 PDF 排版无须授权模型。无需独立 Demo。安装包包含 Eclipse Temurin JDK 25、Git、本机 pdfLaTeX、Codex 及字体。Lean、Python 等实验工具按需要另备。Linux x64 尚未人工验收，欢迎在 [Issues](https://github.com/cyanpotion/laevateinn-math-research/issues) 报告问题。

- [实机图与预告](README.md)包括 0.1.3 双语截图与 Windows 0.1.1 预告。预告使用 Kokoro 中文 zf_044 和旧配乐。游戏自 0.1.2 起使用[新配乐](../../src/laevateinn-math-research/docs/music.md)，无全程语音。
- [随包许可与隐私说明](../../src/laevateinn-math-research/packaging/EULA.md)说明外部账号、本机权限、用量、数据处理、备份与退出授权。保留 AGPL-3.0-only 及第三方许可，下载入口旁提供[对应源码和校验文件](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.3)。
- itch.io 选择可下载游戏、Windows 和 Linux。自《研究室手记》迁入游戏页起选择 `$0 or Donate`，游戏与试读继续免费，合集按[手记出刊规范](../bulletin.md)单独定价。按[开发者指南](https://itch.io/docs/creators/quality-guidelines)披露 Graphics、Sounds、Text & Dialog、Code。独立下载使用本地档案，升级前先退出并备份主目录 .laevateinn、论文集合（含隐藏 Git 历史）、工作目录和研究经验。

## Steam 内容调查填报依据

[内容调查](https://partner.steamgames.com/doc/gettingstarted/contentsurvey)需结合实际提审版本填写。以下是供后台填报的事实记录，尚未提交。

- 预生成内容包含 ImageGen 制作的研究室、人物和部分卡牌，Sound 生成后编排混音的器乐素材，以及 AI 辅助撰写的代码、文本。见[来源与摘要](../../src/laevateinn-math-research/docs/asset-provenance.md)。
- 实时生成包括普通聊天、抽卡、独立讲解、论文研究、工具调用和修改稿。玩家登录自己的 ChatGPT 方案，联网请求消耗其用量。游戏不出售额度。向审核方披露外部账号流程、额度耗尽时的行为和离线范围，按后台要求提供审核途径。确认自带订阅的处理方式并按实际情况说明内容防护、投诉与处置，未验证的防护不能勾选。
- [自动研究](../../src/laevateinn-math-research/docs/research-command-permissions.md)能以本机用户权限执行命令、读写文件和联网。命令可访问工作目录以外的数据。游戏研究流程在本机归档结束，公开预印本需另行确认。未增加权限弹窗或新锁。

## Steam Auto-Cloud

客户端在 Steam 专用启动项传入 --steam-cloud 时选择独立档案。Windows 使用 %LOCALAPPDATA%/CyanPotion/Laevateinn，Linux 使用 ~/.local/share/CyanPotion/Laevateinn。新的本机论文库默认位于同级 LaevateinnPapers，优先保留已选论文路径。启动参数不会自行启用云服务，也不会搬移已有独立版档案。

1. 在 Steamworks 为本游戏的 AppID 设置 Windows 和 Linux 启动项并加上上述参数。按 [Steam Cloud 文档](https://partner.steamgames.com/doc/features/cloud)设置每用户配额和文件数，并先限开发者测试。
2. 依据[配置表](steam-autocloud.json)录入八条 Auto-Cloud 规则。配置表供逐项核对。每条均使用 WinAppDataLocal 根目录、CyanPotion/Laevateinn 加分组目录、单个精确文件名，不递归。为 Linux 添加到 LinuxHome 的根目录重映射，附加路径 .local/share。验证实际同步日志中的解析路径。
3. 范围仅含剧情、成就、书架完成记录和界面偏好。论文正文、Git、账号、私人聊天、代理、绝对路径、研究工作区及日志不上传。云进度无法还原论文本身，请单独备份。不要对整个玩家目录使用通配符。
4. 通过 SteamPipe 测试分支验证两机恢复、同机换号、跨平台、断网冲突、卸载重装、手选论文库及隐私排除项。确认外部工具停止、客户端正确判定退出后再公开云功能。当前无 Steamworks 后台启用或云端回读结果。

Steam 发布仍需开发者后台权限、AppID、身份与税务资料、Depot 与启动配置、商店资源和审核。按[上架说明](https://partner.steamgames.com/doc/gettingstarted/onboarding)和实际后台时间安排。此次发行渠道为 GitHub 与 itch.io。
