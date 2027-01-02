# 0.1.3 · 把没说完的话留到明天

2027 年 1 月 2 日发布。[GitHub Release](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.3) · [itch.io](https://xenoamess.itch.io/laevateinn-math-research) · [双语实机图](README.md) · [操作手册](../../src/laevateinn-math-research/docs/manual/desk-and-chat.md)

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
| 验收边界 | 本轮未使用真实在线订阅、未做 Linux 人工游玩、未以正式 Steam 客户端安装。真实线上服务、托盘升级和 Steam 发放仍需另行核对。 |

### 渠道验证

本次按[发行手册](../release-channels.md)的 0.1.3 例外，先公开 GitHub 和 itch.io。两者来自 [4996031f](https://github.com/cyanpotion/laevateinn-math-research/commit/4996031f4bf9e621e03c79872610f9b00d19349f)，通过[六项构建与测试](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53255253928)和[发行草稿验证](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53257592003)。

- GitHub 于北京时间 14:13 公开，共 9 个附件。两个匿名下载包均与 [ARCHIVES.sha256](https://github.com/cyanpotion/laevateinn-math-research/releases/download/v0.1.3/ARCHIVES.sha256) 匹配。Windows 启动文件在 `windows/` 下，Linux 在 `linux/` 下。
- itch.io 使用 Butler 15.32.0 发布。页面保持免费，标注简体中文和英语。两个匿名下载的 ZIP 均在根目录启动。共核对 7,275 个 Windows 文件和 6,880 个 Linux 文件，含各自的清单。原包要求的 41 个 Linux 可执行文件均保留执行权限。平台重打包会改变压缩包哈希，并为部分共享库和脚本补上执行位。

| itch.io 渠道 | 上传 ID | 构建 ID | 本次公开 ZIP 的 SHA-256 |
| --- | --- | --- | --- |
| windows-x64 | 22412436 | 3039125 | `f5b578ac93aa811397aaafbcb5ef84bfb79028a89afb021e7ce6c1aecfe0c596` |
| linux-x64 | 22412476 | 3039147 | `726526c4ba977a4c5f5ed752b83feaafe1fe3f4b3f19ba52737444ddbf8904c4` |

Steam 已生成 Windows、Linux 两份 depot 上传包。待分配正式免费 AppID 后，按[商店资料](steam-materials.md)核对界面语言、云存档与 AI 披露，再完成客户端安装、游玩、升级、回退和审核。尚未上传或发行，测试 AppID 未参与本次发布。

回滚时使用 [0.1.2](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.2) 归档和升级前档案。itch.io 已保留隐藏的 0.1.2 原上传项。

**0.2.0 计划**　Kokoro 本地实时语音、更多博士表情和角色互动。现有预告片的中文配音属于宣传素材。
