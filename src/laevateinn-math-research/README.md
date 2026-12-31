# 《与Lævateinn博士一起的快乐数学研究时光》

本游戏代码采用 [AGPL-3.0-only](../../LICENSE)。独立引擎和第三方组件保留各自许可。

**首版的模型请求只通过随包原版 Codex 0.180.0 发起。** 请在「研究设置」登录 ChatGPT 并核对账号。无需另装 Codex。旧版保存的通道选择不会生效，已经绑定旧通道的论文可以阅读和导出，原绑定保留。

**Mathematical Days with Dr. Lævateinn**

这是一款面向个人研究的本地桌面游戏。你和白发的莱雯婷（Lævateinn）共用一间研究室，能随时打断自动工作的研究智能体，一起查证、写作，在书架上重读保存在自己电脑里的论文。

**[核心原则](docs/design.md#自动研究的核心原则)　正常情况下，玩家应该可以从开题一直放手到论文完成。**

[首版范围与验收](docs/release-scope.md)　Windows 和 Linux 同步支持，首版只在 Windows 测试验收。两个平台的[正式发行包](packaging/README.md)均内置原版 Codex 0.180.0，可在「研究设置 → 检查 Codex」核对。

[首版开发交接](docs/handoff.md)　包含暂停稿的离线复查、研究停滞的处理、代码入口和分版本测试范围。

[设计一致性审查与开工建议](docs/consistency-review.md)　记录了已复现的评分问题，以及开始多篇自动研究前要验证的恢复、订阅和本机形式化流程。

**已有可运行的桌面开发版。** 在仓库根目录用 Temurin 25、Git 和 Maven Wrapper 启动。Windows 运行 `.\scripts\run-laevateinn.ps1`，Linux 运行 `bash scripts/run-laevateinn.sh`。仅在 Windows 测试。联网抽题还需要获准的 ChatGPT 方案。游戏内的选题和审稿评分由内置 Java 评分器完成，无需安装 Python。

**想先离线练习**，请在未登录时进入「思维池 → 手动指定选题」，输入题名和问题，再点「写论文」。到「版本与工具 → 稿件操作 → 快速笔记」写英文草稿。保存后点「论文 PDF」阅读，笔记不会计入已完成论文。**如果游戏记住了登录，点「写论文」就可能直接开始联网研究。**

**想先读已有论文**，按 `Alt+3` 打开「论文书架」。点[「导入文档」](docs/library.md#导入一份或多份-pdf)，在系统窗口选一份或多份本机 PDF，确认选择后游戏立即保存只读副本。要批量收录旧工作区的稿件，点书架上的[「导入旧稿」](docs/getting-started.md#批量导入旧稿)，先看扫描清单。

**整理书架时**，打开论文或直接导入的 PDF，点标题旁的[「改名」](docs/library.md#修改书架名称)。所有版本共用新名称，原文件和论文正文保持不变。要核对现有论文库，从研究桌的「版本与工具」（导入稿为「工具」）点[「检查论文库」](docs/library.md#找不到论文时)。

回到研究室点「研究成就」，可按「起步」「研究」「成果」查看首版 [18 枚成就的解锁条件](docs/career.md#首版成就解锁条件)。首次记录时间按本地时区显示，旧档补录标为「补登」。使用同一玩家档案切换论文库会保留成就。玩家登记的录用、发表和分区只作统计。

**想抽题却还没登录**，在[抽卡页](docs/thought-pool.md#选择卡池)点抽取张数会直接打开「账号管理」。登录后点「思维池」回到刚选的卡池，再选张数。返回时不会自动抽卡。

**使用 ChatGPT**，在「研究设置 → 账号管理」登录并授权。新任务按列表顺序使用首个已启用、已登录、已授权且未因用量暂停的账号。可[拖动排序或逐个禁用](docs/getting-started.md#两个-chatgpt-账号怎样排顺序)，进行中的任务保留原账号。重开游戏后，符合[恢复条件](docs/research-desk.md#暂停重开和核对请求)的研究会自动继续。主动暂停的论文仍会暂停。详见[登录与退出](docs/client.md#开发版登录与退出)。

**本机玩家档案首次使用 OpenAI 额度时**，游戏会显示一页[用量提醒](docs/desktop.md#在游戏内核对授权)。点「继续」会记住选择，点「取消」则不发送。登录、刷新模型和阅读本机资料不会触发提醒。把资料交给其他账号、公开发表或操作期刊网站仍由你另行决定。

**想和莱雯婷聊一个问题**，在研究室点「和莱雯婷聊聊」。在游戏里按 `Enter` 发送，`Shift+Enter` 换行。留在同一段对话里直接追问，换话题时新建对话。发送需授权 ChatGPT 方案。想讨论一篇论文时，从研究桌点[单独讲解](docs/manual/desk-and-chat.md#带着材料聊天)，发送前可核对题面、稿件或 PDF 页。普通聊天不会改动研究任务。[游戏历史](docs/manual/desk-and-chat.md#游戏历史与原生会话)默认开启，以明文保存通过检查的完整问答和公开活动。关闭历史或从历史中删除对话后，Codex 原生会话仍保存在本机。重开游戏后，可从[「历史对话」](docs/manual/desk-and-chat.md#让莱雯婷接着上一轮回答)选择已保存的对话。

**要让莱雯婷写首稿**，先核对账号、用量和[主笔权限](docs/automatic-research.md#确认前核对主笔权限)。在牌库选新题卡，点一次「写论文」。已登录、已确认首次用量提醒且启动检查通过时，莱雯婷会直接发送材料、检索文献、执行本机命令并写稿。到[研究对话](docs/research-desk.md)看进展、插话或暂停。上架后请独立核对证明和引用。游戏不会自动投稿或公开发布。

**想在游戏外继续研究同一篇论文**，先暂停本篇，等本轮结束，在「研究对话」顶部点[「导出论文工程」](docs/paper-project.md)。解压后从 `private/handoff/README.md` 开始。工程含本篇 Git 历史、工作区、各版稿件、已保存的研究对话和本篇全部 Codex 原生记录，请勿直接公开。只取一版或交给别人复编，请看[原稿快照和脱敏包](docs/reproduction.md)。

[离线写第一篇](docs/manual/first-paper.md) · [研究助手](docs/manual/research-tools.md) · [备份与恢复](docs/manual/storage-map.md)

[开发版使用与测试](docs/desktop.md) · [三种智能体方案评估](docs/agent-runtime.md) · [首版限制清单](docs/codex-boundaries.md) · [与原版 Codex 的差异](docs/codex-differences.md) · [工具权限验收](docs/codex-isolation.md) · [公共研究规范包](math_research_public/README.md)

**要同时研究多篇论文**，到「研究设置 → 研究调度」设置并行篇数和新论文每步的轮次。在牌库选题入队，核对整份清单后点[「开始研究」](docs/thought-pool.md#把几张卡交给莱雯婷依次研究)。每篇有独立的对话和本机 Git 仓库。请提前准备本机 TeX、证明检查工具和论文来源。详见[自动研究操作指南](docs/automatic-research.md)。

[本机证明检查](docs/local-proof-checks.md) · [预印本发布与恢复](docs/preprints-desktop.md) · [莱雯婷的笔记](docs/story.md) · [原创配乐和静音](docs/music.md)

下表列出设计范围。真实订阅、整篇论文的形式化复核和外部发布尚未完成端到端验收。书架状态不会代替核验记录、期刊决定或公开发布回执。

| 想看什么 | 设计稿 |
| --- | --- |
| 检测科研工具、一键补齐环境、批量迁移旧项目和连接 Zotero | [第一次打开研究室](docs/getting-started.md) |
| 莱雯婷的造型和表情 | [第二版标准角色图](docs/art/laevateinn-v02.png) |
| 视觉小说、专业研究工作台、桌面悬浮窗与昼夜变化 | [游戏设计与交互](docs/design.md) |
| 日系手绘的欧洲古典大学研究室、固定校园窗景与四季天气、实物入口和快捷键 | [落地窗旁的研究室](docs/studio.md) |
| 窗边的银杏、钟楼与河，还有十段日常小事（含彩蛋内容） | [隐藏彩蛋](docs/little-moments.md) |
| 第一人称雨天序章、莱雯婷没做完的题与主线结局（含剧透） | [从《两份证明》到雨天终章](docs/story.md) |
| 莱雯婷的主题、昼夜与雨天变奏、揭牌和论文完成时的音乐 | [原创配乐《纸和笔都有》](docs/music.md) |
| 设置权限、导入已有论文、直接改 LaTeX、参加多智能体圆桌、查看失败档案 | [研究桌上的共同写作](docs/research-desk.md) |
| 向莱雯婷询问当前论文或导入的 PDF，选择直观解释或逐步推导 | [和莱雯婷聊聊](docs/lecture.md) |
| 全文中文伴读、版本与本地 Git、取文件及完整研究生涯迁移 | [书架与本地论文库](docs/library.md) |
| 按稿件版本一键打包，在干净环境重建论文、实验和证明 | [论文复现包](docs/reproduction.md) |
| 为目标期刊生成投稿包、登记在投进展、自动返修与统计录用情况 | [投稿与返修](docs/submission.md) |
| 选刊费用限制、累计发表支出、引用与 h-index、可选的发表后追踪、年度报告和回忆录 | [学术生涯档案](docs/career.md) |
| 预先填写自己的 Zenodo API Key，选好论文版本后一键公开预印本 | [Zenodo 发布](docs/zenodo.md) |
| 玩家自己的英文署名、Title、机构、通信地址、ORCID 与匿名稿 | [身份卡与署名](docs/identity.md) |
| 莱雯婷的读音、喜好、3 月 14 日生日、首版静态图差分与轻触互动、作息、私人信箱、本地语音、长期记忆、百篇纪念和研究室装修 | [莱雯婷和研究室](docs/companion.md) |
| 查看 CPU、GPU、逐篇用量、实验和智能体进度，限制占用并熄屏研究 | [研究资源面板](docs/resources.md) |
| 订阅、多账号优先级和启停、用量刷新与恢复、分阶段模型与推理强度、并行研究和托盘 | [订阅接入与智能体](docs/client.md) |
| 哪些操作用 Codex，哪些单独联网或在本机完成，登录和用量如何管理 | [游戏接入现状清单](docs/access-inventory.md) |
| Codex 与 Responses 的分工、Paseo 架构参考、后续第三方 API 的接入条件 | [执行架构与多供应商任务清单](docs/research-providers.md) |
| 单抽和连抽只启动一批，合格题卡与 [F 废牌](docs/thought-pool.md#查看和捞回-f-废牌)一同揭晓。另见[九个卡池](docs/thought-pool.md#选择卡池)、手动指定选题、旧题复用与批量开题队列 | [选题抽卡与思维池](docs/thought-pool.md) |
| 每步要交哪些字段和文件、谁核验、失败后怎样重做 | [第 0 至 7 步交付与核验](docs/delivery/README.md) |
| 每步做什么、何时继续、何时由玩家决定 | [从抽到题目到论文上架](docs/workflow.md) |
| 怎样随本机 `math_research` 更新规则、量表和工具 | [动态读取研究规范](docs/rules.md) |
| 逐条记录猜想、有限实验、证明、反例和前作，沿新线索重访旧问题 | [猜想簿](docs/conjectures.md) |
| 跨论文数学知识库、查找可复用引理、追溯引用和证明 | [研究能力与证据](docs/research.md) |

玩家论文默认存放在游戏安装目录的 `researches` 下，位置可改。论文与游戏源码分开管理。游戏经验库固定在游戏安装目录下的 `paper_lessons_learned`。默认读取随游戏分发的 `math_research_public`。使用[规范同步检查器](tools/README.md)核对外部规则的变化。私人库直连仍属设计项。身份卡由玩家在本机填写。
