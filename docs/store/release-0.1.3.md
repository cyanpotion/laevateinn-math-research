# 0.1.3 候选版 · 把没说完的话留到明天

2027 年 1 月 2 日整理，尚未发布。公开下载仍为 [0.1.2](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.2)。[双语实机图](README.md) · [操作手册](../../src/laevateinn-math-research/docs/manual/desk-and-chat.md)

## 给玩家的更新说明

- **换一种语言讨论**　在序章或研究设置里切换简体中文与英语。博士会优先按你的语言偏好讲解、汇报进度和讨论研究，也可以直接请她换一种语言。切换界面保留旧对话、论文和引文原文。自动写稿仍使用独立的英文稿件规范。
- **读懂再保存**　研究预算、模型、日程、筛选、队列和研究助手等表单可用英语编辑。切换语言保留原有数据格式和你写下的文字。部分技术说明、外部资料和历史报告仍可能出现中文。
- **找回未完成的对话**　普通聊天和单独讲解开启历史后，按 `Ctrl+S` 保存文字草稿。继续编辑后请再次保存。中断的请求和排队文字可从历史找回，核对内容、重新选择材料后手动发送。临时对话、敏感内容和带附件的消息不参与这项恢复。
- **看见等待时间**　长任务会显示已用时间和距最近一次更新的时长。遇到长命令时，可以据此决定继续等待或主动停止。计时不自动终止任务。
- **核对研究依据**　研究说明可以用其他语言提交。仍检查 JSON 字段与格式、逐字引用、证据及各步骤的证明要求。模型和工具可能出错，结论仍需独立复核。

### 升级前

退出游戏，备份玩家档案 `.laevateinn`、论文库及其隐藏 Git 历史、工作目录和研究经验。把新版解压到新的可写文件夹。新版可读旧聊天记录。保存恢复草稿后，聊天历史可能使用 v7 格式，0.1.2 无法读取。回退时使用升级前的档案备份，另行保留新增的稿件。

### English release notes

Switch between English and Simplified Chinese and edit research settings in either language. Ask the doctor to explain a step in another language. Automated manuscripts keep their own English writing rules. Quotations, evidence and proof checks still apply.

With history on, press Ctrl+S to save a text draft in chat or a paper explanation. Review interrupted and queued text before sending it again. Reattach files yourself. Long tasks now show elapsed time and the time since the last update.

Back up your profile and paper library before upgrading. Version 0.1.2 cannot open chat history containing new recovery drafts. Restore your backup before downgrading. Linux has not been tested manually. [Bug reports are welcome](https://github.com/cyanpotion/laevateinn-math-research/issues).

## 发行核对记录

| 检查 | 本轮结果 |
| --- | --- |
| Windows x64 离线实机和无窗口 | 两种语言各走完 31 项 MCP 检查，包含题卡、两版稿件、阅读进度、重启和独立 Git 历史。六张商店原图来自独立 Windows 档案。 |
| Windows 随包启动器 | 真实窗口和无窗口各完成首次启动 56 个事件及重启 10 个事件。自动化使用手录示例，无真实订阅、外部投稿或公开发表。 |
| 从 0.1.2 升级 | 旧端采用与 GitHub Release 摘要一致的归档。无窗口验证覆盖保存失败、备份还原、回退、第三版写入和再次打开，共 52 个事件、16 张阅读截图。聊天草稿兼容另做自动化测试。 |
| 发行输入 | Windows、Linux x64 使用 Eclipse Temurin JDK 25、Git、pdfLaTeX、Codex 0.180.0 和字体。两种语言均含界面和表单词典。包体验收后修订了中文规则页一句说明，重新构建并校验两平台文件。 |
| 验收边界 | 本轮未使用真实在线订阅、未做 Linux 人工游玩、未以正式 Steam 客户端安装。真实线上服务、托盘升级和平台发放仍需在正式发行时核对。 |

### 三渠道发行前

按[三渠道发行手册](../release-channels.md)对同一份提交操作。以下事项保留到正式发行窗口。

- [ ] 核对远端构建、锁定提交、两平台归档、对应源码与 SHA-256。核对随包许可、工具来源及同版本标签链接，建立 GitHub Release 草稿。
- [ ] itch.io 保持免费。使用[中文](store-copy.zh-CN.md)和[英文](store-copy.en.md)文案、双语截图、实际 AI 使用披露和 Linux 提示。回下载并核对两份归档。
- [ ] Steam 使用正式免费应用，开发者与发行商均为 XenoAmess。按[商店资料](steam-materials.md)核对两种界面语言、云存档和 AI 披露。完成审核、客户端安装、升级与回退验收。测试 AppID 不参与发行。
- [ ] 汇总同版下载、构建及客户端验收记录，完成渠道核验后同步发布。

**0.2.0 计划**　Kokoro 本地实时语音、更多博士表情和角色互动。现有预告片的中文配音属于宣传素材。
