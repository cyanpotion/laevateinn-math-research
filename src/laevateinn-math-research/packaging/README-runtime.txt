与莱雯婷博士一起的快乐数学研究时光
Mathematical Days with Dr. Lævateinn

开发版 {version}  ·  {platform} x64
本包使用 Eclipse Temurin {java}。
原版 Codex App Server　{codex}
未在 Linux 测试验收。

启动研究室

请将整个发行目录放在你可以写入的位置，在发行目录运行 {launcher}。
Windows 可双击 Laevateinn.cmd。Linux 若未保留执行权限，请在发行目录执行
chmod +x runtime/java/bin/java runtime/java/lib/jspawnhelper
如包含 Codex，请同时恢复 runtime/codex/ 对应版本 bin 和 codex-path 目录中程序的执行权限。
Windows 的 Java 无法识别某些安装路径字符。遇到这种路径时，启动器会把运行文件临时复制
到系统临时目录并核对摘要，退出后清理。请保留约 500 MB 临时空间。

阅读、写草稿和查看 PDF 可以离线使用。请准备桌面图形环境和中文系统字体。
开题和保存论文需要本机 Git。进入「选题 · 思维池」后可点「手录琉璃卡」，
首行填写题名，换行输入问题。确认后点「写论文」，进入研究桌。
点「快速笔记」可保存英文标题、正文和纯文本预览。「正式排版」会调用本机 pdfLaTeX。
「工具 → 查找研究工具」可检查本机环境。每篇论文都有独立的本机 Git 仓库。
从书架打开后，点「打开目录」即可取稿。「更多功能 → 操作手册」中可以改绑快捷键。

委托第一篇论文

1. 在「研究设置」填好「我的身份卡」。点「账号管理」，用浏览器登录 ChatGPT，
   授权本客户端使用你的方案，再选用账号。在研究设置刷新模型，选择模型和推理强度。
2. 在思维池联网抽题或手录题卡。联网抽题会把预览中的材料发送给模型并消耗用量。
   本机评分需要 Python 3.11 或更高版本。自动研究还需本机 Git 和 pdfLaTeX。
3. 开题后可以直接在研究桌点「自动研究」，委托博士撰写首稿。请先核对资料、账号
   和授权范围。「优化目标」默认 70%，仅用于安排修改，不能保证录用。
4. 研究期间可在本篇插入指令或暂停。需要核定结论、补充来源或处理重试时，
   请查看「研究记录」。本机 Lean 和 Comparator 需要单独配置证明环境。
   上架时请检查跳过和待核验的项目。本机检查不代表 Palomar 官方核验。
5. 自动研究不会投稿或公开论文。要发布 Zenodo 预印本，从「研究记录 → 研究助手」
   打开「预印本预检」，在「配置令牌」中填本人的令牌，核对拟公开版本后单独确认。
   不要把令牌粘贴进对话、论文或作者表单。

同时委托多篇新题时，可以在思维池「筛选」后逐张「入队」，也可以到「研究队列」
点「加入筛选结果」。用「编辑队列」调整顺序和目标，点「批量授权」核对每篇题面、
账号和预算。每次最多授权 100 篇，有空位才会建库。暂停递补不停止已委托的论文，
可以打开论文单独暂停。重启后保留本地清单，不会自动续发请求。

默认论文在本目录的 researches，共享经验在 paper_lessons_learned。
可在「研究设置」切换论文目录。已有论文不会随设置移动。
个人档案默认在用户主目录下的 .laevateinn，含个人资料和研究记录。
换机或更新前请单独备份个人资料。请勿将使用过的目录直接分享给其他人。

文件核对与来源

SHA256SUMS 列出初始文件摘要，licenses/dependencies.tsv 索引随包依赖及许可。
本游戏许可见 LICENSE，Cyan Potion 许可见 licenses/cyan_potion。
游戏源码 https://github.com/xenoamess-s-civilization/xenoamess-s-civilization
窗口与音频使用 LWJGL 原生库。引擎字体 Source Han Sans 的许可见 licenses/font。
app/laevateinn.jar 内的 art/ 包含研究室插画 studio.png 和两张表情图
studio-laugh.png、studio-puzzle.png。序章位于 story/prologue.json。
laevateinn/music/ 中的 theme.wav、question.wav、study.wav、draw.wav、gold.wav 和傍晚钟声 bells.wav
由 Sound 原创录音剪辑制作。
本版未另附独立角色模型。Java 许可与声明见 runtime/java/legal 和 runtime/java/NOTICE。
如附 Codex，原版项目为 https://github.com/openai/codex ，许可见 licenses/codex，
随附组件的声明保留在 runtime/codex 下。
