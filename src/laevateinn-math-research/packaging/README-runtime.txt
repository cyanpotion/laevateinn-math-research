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
首行填写题名，换行输入问题。确认后点「写论文」，再点「写英文草稿」。
「工具」中的「查找研究工具」可检查本机环境。联网研究需另行登录并授权。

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
laevateinn/music/ 中的 theme.wav、question.wav、study.wav、draw.wav 和 gold.wav
由 Sound 原创录音剪辑制作。
本版未另附独立角色模型。Java 许可与声明见 runtime/java/legal 和 runtime/java/NOTICE。
如附 Codex，原版项目为 https://github.com/openai/codex ，许可见 licenses/codex，
随附组件的声明保留在 runtime/codex 下。
