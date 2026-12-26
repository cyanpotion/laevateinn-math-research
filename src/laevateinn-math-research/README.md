# 《与Lævateinn博士一起的快乐数学研究时光》

**Mathematical Days with Dr. Lævateinn**

免费开源的本地桌面游戏，优先满足个人研究使用。你和白发的 Lævateinn 博士共用一间研究室，能随时打断自动工作的研究智能体，一起查证、写作，在书架上重读保存在自己电脑里的论文。

**游戏处于设计阶段。** 已提取可独立使用的[公共研究规范包](math_research_public/README.md)及其评分工具。设计已覆盖第 0 步选题、思维池、第 1 至 7 步写作、人工介入与上架。尚未注册 Maven 模块，尚无可运行的游戏客户端，也没有创建研究数据或接入真实账号。

| 想看什么 | 设计稿 |
| --- | --- |
| 检测科研工具、一键补齐环境、批量迁移旧项目和连接 Zotero | [第一次打开研究室](docs/getting-started.md) |
| 博士的造型和表情 | [第二版标准角色图](docs/art/laevateinn-v02.png) |
| 视觉小说、专业研究工作台、桌面悬浮窗与昼夜变化 | [游戏设计与交互](docs/design.md) |
| 博士为何不肯扔掉初稿，她和导师还有哪道题没做完（含剧透） | [《两份证明》与《第七只信封》](docs/story.md) |
| 设置权限、导入已有论文、直接改 LaTeX、参加多智能体圆桌、查看失败档案 | [研究桌上的共同写作](docs/research-desk.md) |
| 看书、取文件、搬家、恢复旧稿，以及每篇论文独立的本地 Git | [书架与本地论文库](docs/library.md) |
| 为目标期刊生成投稿包、登记在投进展、自动返修与统计录用情况 | [投稿与返修](docs/submission.md) |
| 选刊费用限制、累计发表支出、引用与 h-index、年度报告和回忆录 | [学术生涯档案](docs/career.md) |
| 预先填写自己的 Zenodo API Key，选好论文版本后一键公开预印本 | [Zenodo 发布](docs/zenodo.md) |
| 玩家自己的英文署名、Title、机构、通信地址、ORCID 与匿名稿 | [身份卡与署名](docs/identity.md) |
| 博士的 Live2D 互动、作息、私人信箱、本地语音、长期记忆、百篇纪念和研究室装修 | [博士和研究室](docs/companion.md) |
| 订阅、多账号拖拽排序、用量恢复、分阶段模型与推理强度、并行研究和托盘 | [订阅接入与智能体](docs/client.md) |
| 十连、三十连、一百连，手录琉璃卡、旧题复用与批量开题队列 | [选题抽卡与思维池](docs/thought-pool.md) |
| 每步做什么、何时继续、何时由玩家决定 | [从抽到题目到论文上架](docs/workflow.md) |
| 怎样随本机 `math_research` 更新规则、量表和工具 | [动态读取研究规范](docs/rules.md) |
| 跨论文数学知识库、查找可复用引理、追溯引用和证明 | [研究能力与证据](docs/research.md) |

本目录存游戏设计。未来用户论文默认存放在游戏安装目录的 `researches` 下，位置可改。论文与游戏源码分开管理。游戏经验库固定在游戏安装目录下的 `paper_lessons_learned`。默认读取随游戏分发的 `math_research_public`。可在设置里指定只读私人规范库（本机为 `D:\workspace\math_research`）。两种模式都由玩家自己填写身份卡。
