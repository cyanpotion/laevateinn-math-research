# 更新日志 · Changelog

## 0.3.0 · 博士来信 / A letter from the doctor

### 新增 · Added

- **EN** Open the Inbox when Dr. Lævateinn has a question. Choose an option, type a reply or come back later. The card tells you whether she needs an answer before she can continue.
- **中文** 看到「博士来信」时，可以选一项、写下自己的答案，或稍后再看。卡片会告诉你，莱雯婷是在等你作答，还是可以继续手头的工作。
- **EN** Follow the plan, see which parts of a file changed and review a proposal before sending your decision. A plan can go into an empty draft for editing.
- **中文** 在本轮活动里看计划进度、文件改动范围和审阅提示。你可以把计划放进空白草稿，改好再发送。

### 改进 · Improved

- **EN** Chat and the research desk now distinguish a busy service, an exhausted allowance, a change of model and a lost connection. Look in the activity feed for tool progress and account notices.
- **中文** 聊天和研究桌会区分服务繁忙、用量耗尽、模型切换与连接中断。在本轮活动里还能查看工具进展和账号提示。
- **EN** Check Codex in Settings now reports local voice support and remote control status without opening the microphone or starting a call.
- **中文** 在设置中「检查 Codex」可查看本机的语音接口和远程控制状态。检查时不会打开麦克风或拨打电话。

### 修复 · Fixed

- **EN** A question or progress message can no longer become the final answer or land in a paper. Late replies stay with the original conversation and cannot overwrite an existing draft.
- **中文** 提问和进度消息不会再被当成最终答复或写进论文。晚到的答案只留给原对话，不会覆盖已有草稿。
- **EN** When a receipt is lost or a queue empties before the game can read it, the game keeps uncertain messages for review and avoids sending them twice.
- **中文** 回执丢失或队列在读取前已被取空时，无法确认送达的消息会留给你核对，避免重复发送。

### 兼容性 · Compatibility

- **EN** Existing profiles, libraries and papers carry over. Back up your profile, library and research folders before upgrading. Answering a question does not change research requirements or grant permission to run commands.
- **中文** 沿用已有档案、书库和论文。升级前请退出游戏，备份档案、书库和研究目录。回答问题不会自动改变研究要求或授予命令执行权。

### 已知问题 · Known issues

- **EN** Pending cards last for the current session. Live calls and external MCP services need a separate integration. The desktop game has no built-in call controls and leaves external servers off by default.
- **中文** 待答卡片仅在本次运行中保留。实时通话和外部 MCP 服务需要另行接入。桌面版没有内置通话终端，默认关闭外部服务。
- **EN** Linux has automated coverage only. Please report any issues. Optional local narration still uses a Chinese voice for English text.
- **中文** Linux 尚未人工验收，欢迎反馈问题。可选本地朗读的英文内容仍使用中文声线。

## 0.2.1 · 从第一眼到第一篇论文 / From the first page to your first paper

### 新增 · Added

- **EN** The new game site has separate English and Simplified Chinese pages. Switch languages without losing your place in the release history.
- **中文** 游戏官网提供独立的简体中文和英文页面。查阅某版更新时切换语言，仍会停在同一版。
- **EN** Look for README.en.txt and EULA.en.md next to the launcher for the English guide and privacy notice. Both Windows and Linux include both languages.
- **中文** 启动器旁新增英文使用指南 README.en.txt 和英文许可与隐私说明 EULA.en.md。Windows 和 Linux 两个包都保留中文原文。

### 改进 · Improved

- **EN** The storefronts use English titles and screenshots on shared pages. The Chinese link at the top opens a complete Chinese introduction, gallery and installation guide.
- **中文** 共用标题的渠道采用英文名和英文实机图。首屏的中文入口可直达中文介绍、画廊和安装说明。

### 修复 · Fixed

- **EN** The source comparison screen now translates the line-number guide, page count, identical files and large changes when you switch languages.
- **中文** 源码对照页的行号说明、页码、相同稿件和大段修改提示现在会随界面语言切换。
- **EN** Each release now links directly to the matching Chinese notes. The website keeps public downloads on the latest published version while the next build is in testing.
- **中文** 每次发版直接链接同版中文日志。新版测试期间，官网继续提供已公开版本的下载，避免链接失效。

### 兼容性 · Compatibility

- **EN** Existing profiles, interface preferences, chat history and papers are preserved. Quit and back up your profile, library and research workspaces before upgrading.
- **中文** 沿用已有档案、界面偏好、对话历史和论文。升级前请退出并备份档案、论文库和研究工作目录。

### 已知问题 · Known issues

- **EN** Linux has automated coverage only. Please report any issues. Optional English speech still uses the Chinese voice and may mispronounce names and formulas.
- **中文** Linux 尚未人工验收，欢迎反馈。可选英文朗读仍使用中文声线，可能读错人名与公式。

## 0.2.0 · 窗边的声音 / A voice by the window

### 新增 · Added

- 在「更多功能 → 本地语音」开启 Kokoro zf_044。莱雯婷可以读出问候、普通聊天、单独讲解和研究桌的答复。语速和音量可调，日常互动与研究答复可分别关闭。
- 十则窗边书签各有两个可选回应。和博士一起给铅笔折一座纸山，或在雨停前描下两滴水相遇的地方。随时可以换个回答，直接翻页也行。
- Enable Kokoro zf_044 in More → Voice to hear greetings, chats, paper explanations and replies at the research desk. Adjust speed and volume, or turn off room interactions and research replies separately.
- Each of the ten bookmark stories now offers two ways to respond. Fold a paper mountain for a pencil or trace two raindrops as they meet. Try the other reply or turn the page whenever you like.

### 改进 · Improved

- 对话加入 20 种博士表情。普通聊天按当前对话状态和答复开头选取表情，研究桌会提示等待选择、专注研究等状态。表情和书签互动都在本机完成，不消耗模型额度，也不改变研究要求。
- Twenty portraits bring the doctor’s reactions to life. Chat responds to the conversation and the opening of a reply. The desk shows when she’s working or waiting for a decision. Portraits and bookmark choices run locally, use no AI credits and leave research instructions alone.

### 修复 · Fixed

- 补齐英文界面的书签故事、五档好感台词和 3 月 14 日的生日变体。
- The bookmark stories, all five sets of closing lines and the March 14 birthday scene now follow the English language setting.

### 兼容性 · Compatibility

- 可继续使用 0.1.3 档案。升级前退出游戏并备份档案和论文库。朗读默认关闭。首次开启从 GitHub 下载约 360 MiB，建议预留 1 GiB 空间。安装后使用本机 CPU 合成。
- Existing 0.1.3 profiles are supported. Quit and back up your profile and papers before upgrading. Speech is off by default. Enabling it downloads about 360 MiB from GitHub. Allow 1 GiB of free space. Speech then runs offline on your CPU.

### 已知问题 · Known issues

- 朗读在收到完整答复后开始。英文沿用中文声线，数学符号与专名可能误读。Linux 语音安装需要 tar 与 bzip2。Linux 尚未人工验收，欢迎反馈问题。
- Speech starts after a complete reply arrives. English uses the same Chinese voice. Pronunciation of names and mathematical notation may vary. Linux voice setup needs tar and bzip2. Linux has not been tested manually. Bug reports are welcome.

## 0.1.3 · 把没说完的话留到明天 / Pick up where you left off

### 新增 · Added

- 在序章或研究设置切换简体中文和英语，游戏会记住选择。博士会优先用所选语言聊天、讲解论文和汇报进度，你也可以请她换一种语言。
- 在普通聊天或单独讲解中开启历史记录后，按 **Ctrl+S** 保存纯文字草稿。修改后请再次保存。中断或排队的文字可以从历史中找回，核对后由你手动发送。
- Choose English or Simplified Chinese in the prologue or Settings. The doctor follows your preference in conversations, paper explanations and progress reports. You can ask her to switch languages at any time.
- With history on, press **Ctrl+S** to save a text draft in chat or a paper explanation. Save again after editing. You can review interrupted and queued messages before sending them again.

### 改进 · Improved

- 聊天和研究桌显示任务运行时长和距上次更新的时间。预算、日程、模型、筛选、队列和研究助手等表单支持英语编辑。研究报告、系统托盘、退出确认和文件选择跟随语言设置。调整英文长标题、提示和分页。
- Chat and the research desk show elapsed time and time since the last update. Research forms support editing in English. Reports, tray menus, exit prompts and file pickers follow your language preference. Long English titles and prompts fit better.

### 修复 · Fixed

- 研究说明和审稿意见不再因为缺少汉字被退回。格式、评分、引文、证据和证明检查照常执行。修复从存档恢复投稿对话时可能无法继续的问题。
- Reviews and research reports no longer require Chinese characters. Checks on structure, scores, quotations, evidence and proofs still apply. Reopening a saved submission conversation now restores the language preference and lets you continue.

### 兼容性 · Compatibility

- 退出旧版并备份 `.laevateinn`、论文库及其隐藏 Git 历史、工作目录和研究经验，解压到新的可写目录。新版可读旧聊天。**保存恢复草稿后，聊天记录可能使用 v7 格式，0.1.2 无法读取。** 回退前请单独保留新稿件并恢复升级前的备份。
- Back up your profile, paper library including its hidden Git history, workspaces and research notes before upgrading. Extract into a new writable folder. **Version 0.1.2 cannot open v7 chat history containing recovery drafts.** Set aside new work and restore the backup before downgrading.

### 已知问题 · Known issues

- 临时对话、敏感信息和带附件的消息不参与草稿恢复。部分技术说明和外部资料可能仍为中文。切换语言不会改写题目、引文、旧对话和原稿，自动写稿仍遵循独立的英文稿件规范。Linux 尚未人工验收。
- Temporary chats, sensitive messages and attachments are excluded from recovery. Some technical notes and external sources may still be in Chinese. Existing text stays in its original language. Automated manuscripts follow separate English writing rules. Linux has not been tested manually.

[完整改动 · Compare changes](https://github.com/cyanpotion/laevateinn-math-research/compare/v0.1.2...v0.1.3) · [双语实机图 · Screenshots](https://github.com/cyanpotion/laevateinn-math-research/tree/v0.1.3/docs/store)

## 0.1.2 · 研究室的新配乐与内置排版工具 / New music and bundled tools

### 新增 · Added

- Windows 和 Linux 版内置 Git 和 TinyTeX 的 pdfLaTeX，开题、保存和排版无需另外安装这两项工具。
- Windows and Linux now include Git and TinyTeX with pdfLaTeX. Start a project, save revisions and typeset a paper without installing these tools separately.

### 改进 · Improved

- 重做研究室与专注阅读等场景的配乐，公开[音乐生成工程](https://github.com/cyanpotion/laevateinn-math-research/tree/v0.1.2/src/laevateinn-math-research/tools/music)。适配引擎语言资源加载。
- The study and reading room have new music. The music generator is available in the repository. The game now uses the engine's language resource loader.

### 修复 · Fixed

- 改进跨进程锁测试，增加两个平台随包 Git 实际提交和 LaTeX 编译检查。
- Improved cross-process lock tests and added real Git commit and LaTeX compilation checks on both platforms.

### 兼容性 · Compatibility

- 预留 Steam Auto-Cloud 路径。GitHub 与 itch.io 版本仍使用本地存档。升级前备份档案、论文库和工作目录。
- Steam Auto-Cloud paths are reserved. GitHub and itch.io builds still use local saves. Back up your profile, papers and workspace before updating.

### 已知问题 · Known issues

- 部分实验和形式化证明仍需额外工具。Linux 尚未人工验收。
- Some experiments and formal proofs require additional tools. Linux has not been tested manually.

[原始发行说明 · Release notes](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.2)

## 0.1.1 · 等一下，我想到了一个反例 / Wait, I have a counterexample

### 新增 · Added

- 普通聊天和单独讲解支持 Enter 插话、Ctrl+Enter 排队、Shift+Enter 换行、Alt+Enter 停止后再发。可以撤回末条排队消息。
- In chat and paper explanations, use Enter to interject, Ctrl+Enter to queue, Shift+Enter for a new line and Alt+Enter to stop and resend. You can withdraw the last queued message.

### 改进 · Improved

- 讨论、投稿和预印本对话支持插话和编辑下一轮问题。送达回执与实际答复分开显示。排队不授权网站操作。
- Interject or edit a follow-up during discussions, submissions and preprint conversations. Delivery receipts are separate from replies. Queuing never authorizes website actions.

### 修复 · Fixed

- 询问进展、讨论猜想和发送附件不再自动改变研究要求。等待本机长命令时，主笔收到同轮插话确认后可以先回答，再续读原进程。
- Questions and attachments no longer change research requirements automatically. The author can answer an acknowledged interjection while waiting for a command and resume reading the same process.

### 兼容性 · Compatibility

- 持续性变更可先核对原话、新旧条件与范围，再决定是否采用。
- Review the original request, proposed changes and scope before accepting lasting changes.

### 已知问题 · Known issues

- 普通聊天草稿和未发队列只在本次运行中保留。暂停或独审时，研究留言等主笔继续后处理。
- Chat drafts and unsent messages last only for the current session. During pauses and independent reviews, messages await the author’s return.

[原始发行说明 · Release notes](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.1)

## 0.1.0 · 初次见面 / First release

### 新增 · Added

- 在研究室与莱雯婷聊天、阅读 PDF、整理论文书架，或从选题开始写论文。
- Chat with Dr. Lævateinn, read PDFs, organize your bookshelf and develop a paper from a research question.

### 改进 · Improved

- 首版提供离线手动选题和笔记功能。
- The first release supports choosing a question and taking notes offline.

### 修复 · Fixed

- 首个公开版本，没有上一版的修复记录。
- This is the first public release. There are no fixes relative to an earlier public version.

### 兼容性 · Compatibility

- 提供 Windows 和 Linux x64 完整下载。联网研究需要登录自己的 ChatGPT 账号并核对授权和用量。
- Full builds are available for Windows and Linux x64. Online research uses your own ChatGPT account and allowance.

### 已知问题 · Known issues

- 形式化、编译和实验可能需要另外安装 Lean、TeX 等工具。
- Formal verification, typesetting and experiments may require additional tools such as Lean and TeX.

[原始发行说明 · Release notes](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.0)
