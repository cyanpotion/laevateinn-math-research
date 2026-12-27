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

收起、唤回和退出

最小化会把研究室留在任务栏。点窗口的 × 收至系统托盘，托盘不可用时改为最小化。
已授权的研究继续运行。可从任务栏恢复窗口，或单击托盘图标，也可右键选「打开研究室」。
在同一 Windows 桌面再次双击同一发行目录的 Laevateinn.cmd，可唤回使用同一默认
玩家档案的研究室。要结束游戏，在主界面点「退出游戏」或在托盘选「保存并退出」。
退出游戏会保留已记住的登录。「账号管理」中的「退出登录」只清除该账号的本机登录。

委托第一篇论文

1. 在「研究设置」填好「我的身份卡」。到「账号管理」点「添加账号」，在游戏内的
   原生输入框填写本机别名，点「保存别名」。点该行「Continue with ChatGPT」，
   先选「复制登录链接」，等提示已复制后粘贴到本机浏览器地址栏打开，
   或选「用默认浏览器打开」。
   核对账号和工作区后再授权本游戏使用 ChatGPT 方案。请勿分享登录链接。
   回到游戏点「选用账号」，在研究设置刷新模型，选择模型和推理强度。
2. 在思维池联网抽题或手录题卡。联网抽题会把预览中的材料发送给模型并消耗用量。
   本机评分需要 Python 3.11 或更高版本。自动研究还需本机 Git 和 pdfLaTeX。
3. 开题后可以直接在研究桌点「自动研究」，委托博士撰写首稿。请先核对资料、账号
   和授权范围。「优化目标」默认 70%，仅用于安排修改，不能保证录用。
4. 研究期间可在本篇插入指令或暂停。需要核定结论、补充来源或处理重试时，
   请查看「研究记录」。第 4 步需核定结论，使用与本篇版本锁一致的本机 Lean 和
   Comparator。Windows 可原生核对受限证明，无需 WSL。上架时请检查跳过和待核验的
   项目。本机检查不代表 Palomar 官方核验。自动研究不会投稿或公开论文。

同时委托多篇新题时，可以在思维池「筛选」后逐张「入队」，也可以到「研究队列」
点「加入筛选结果」。用「编辑队列」调整顺序和目标，点「批量授权」核对每篇题面、
账号和预算。每次最多授权 100 篇，有空位才会建库。暂停递补不停止已委托的论文，
可以打开论文单独暂停。重启后保留本地清单，不会自动续发请求。

可选的 Codex 讨论

先看本说明顶部是否随包提供 Codex。已有时点「研究设置 → 检查 Codex」。
未附带时仍可使用普通讨论和自动研究。需要 Codex 讨论时，可换用附带 Codex 的
同版发行包，或使用本版游戏源码中的安装脚本。发行目录本身不含安装脚本。

补装需要 Python 3.11 或更高版本。进入源码的 src/laevateinn-math-research 目录，
按平台选择一行，把引号内的路径换成含本说明文件的发行目录的绝对路径。
Windows    py -3 -I -B tools/install_codex.py --game-root "D:\Games\Laevateinn"
Linux      python3 -I -B tools/install_codex.py --game-root "$HOME/Games/Laevateinn"
命令会从 GitHub 下载并校验指定版本。离线时在命令末尾追加 --archive 和对应平台
官方原始 .tar.gz 文件的路径。安装器不会覆盖已有版本。完成后点「检查 Codex」。

发布 Zenodo 预印本

在「研究设置 → Zenodo 令牌」选站点、填写本机账号标识。只在独立密码框输入
本站令牌，退出后需重新填写。沙盒也会发送数据，请只用测试稿。
打开最新正式排版的归档稿，确认第 6 步引用核验回执与本版主 PDF 相符。
在「研究记录 → 研究助手」第 3 页点「填写信息」，保存相同站点、本机账号标识
和拟公开的元数据。再点「预印本预检 → 发布核对」，逐项核实并单独确认。
正式站发布会公开归档主 PDF 和元数据。另行导出的署名稿不会随之上传。

更新与换机

先保存工作并确认游戏已退出。将用户主目录的 .laevateinn 档案、全部论文集合
（含隐藏的 .git 目录）和旧发行目录下的 paper_lessons_learned 经验库分别备份。
备份含私人资料，请妥善保管，不要分享使用过的发行目录。

同机换目录安装时，默认档案仍沿用，自选论文目录仍指向原路径。默认论文集合
researches 和经验库不会自动搬到新目录。可在「研究设置 → 切换论文目录」
输入原集合的绝对路径，或先把集合完整复制到新位置再切换。请将经验库一并
恢复到新发行目录下的同名空目录。切换设置不会移动文件。

换机时请保留完整备份，恢复个人资料时排除登录会话和旧机专用设置。
重新选择论文目录，按需重新配置代理及证明环境，核对书架和论文版本后再登录。
如果书架为空，请先核对集合路径，保留原件，暂缓开题或写入。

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
