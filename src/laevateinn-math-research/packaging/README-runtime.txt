与莱雯婷博士一起的快乐数学研究时光
Mathematical Days with Dr. Lævateinn

English guide: README.en.txt    |    Terms and privacy: EULA.en.md

版本 0.3.0  ·  {platform} x64
本包使用 Eclipse Temurin JDK {java}，无需另装 Java。
独立原版 Codex App Server　{codex}
免费完整版。随包提供本机 Git 和 TinyTeX 的 pdfLaTeX，无需另装这两项。
Linux 版尚未进行人工验收，欢迎在 https://github.com/cyanpotion/laevateinn-math-research/issues 汇报 Bug。
Linux 需要 glibc、zlib 和 PCRE2 8-bit。
请先阅读同目录 EULA.md。研究可执行本机命令并向外部服务发送材料。工具来源见 licenses/runtime/tool-sources.md。

可选朗读见「更多功能 → 本地语音」。启用后首次下载约 360 MiB，预留 1 GiB。
Linux 安装语音需要 /usr/bin/tar 和 bzip2。非语音功能不依赖模型。

Quick start in English

Optional speech in More → Voice downloads about 360 MiB on first use. Allow 1 GiB of free space.
Linux voice setup requires /usr/bin/tar and bzip2. Speech is off by default.
Extract the whole folder to a writable location and run {launcher}.
Choose English at the opening screen or in Settings. This preference is saved locally.
You can enter a problem, take notes and read PDFs offline. Java, Git and pdfLaTeX are included.
To sign in, open Settings → Accounts → Login. Use Rename to choose a local name.
Sign out keeps the entry. Remove clears it from this device and keeps your papers.
Online research uses your own ChatGPT account and may consume paid usage.
Realtime voice uses a separate OpenAI API key and is billed separately.
Automated research can run commands, access files and use the network with your permissions.
Back up your profile and papers before upgrading. Check all claims and citations yourself.
With chat history on, press Ctrl+S to save a text draft. Check recovered messages before sending.
Linux has not been tested manually. Please report issues on GitHub.

启动研究室

请将整个发行目录放在你可以写入的位置，在发行目录运行 {launcher}。
Windows 可双击 Laevateinn.cmd。要使用金色双环发夹图标，双击 Create-Shortcut.cmd，
再用同目录生成的 Laevateinn.lnk 启动。移动游戏目录后可重新生成快捷方式。
Linux 若未保留执行权限，请在发行目录执行
chmod +x Laevateinn.sh runtime/git/bin/git runtime/texlive/bin/x86_64-linux/pdflatex
chmod +x runtime/java/bin/java runtime/java/lib/jspawnhelper
chmod +x runtime/codex/{codex}/bin/codex runtime/codex/{codex}/bin/codex-code-mode-host runtime/codex/{codex}/bin/codex-exec-server
chmod +x runtime/codex/{codex}/codex-path/rg runtime/codex/{codex}/codex-resources/bwrap runtime/codex/{codex}/codex-resources/voice/bin/codex-voice-host
Windows 的 Java 无法识别某些安装路径字符。遇到这种路径时，启动器会把运行文件临时复制
到系统临时目录并核对摘要，退出后仅清理运行文件副本。请保留约 1.5 GB 临时空间。

阅读、写草稿和查看 PDF 可以离线使用。请准备桌面图形环境和中文系统字体。
开题和保存论文使用随包 Git。
在序章或研究设置切换简体中文和英语。切换界面语言不会改写已有论文。
升级前请备份档案和论文。普通聊天开启历史时可按 Ctrl+S 保存纯文字草稿。
中断的消息可从历史找回，需手动发送。旧版无法读取带恢复草稿的新版聊天记录。

联网前的准备

本版的所有模型调用只使用随包的独立原版 Codex App Server {codex}。
无需另装 Codex。调用模型需要联网并授权本游戏使用 ChatGPT 方案，可能消耗方案用量或额度。
游戏不读取你个人的 Codex 登录。按 F4 进入「研究设置」，点「检查 Codex」可在本机
核对程序和配置。如提示缺少文件或校验失败，请见下文「检查独立原版 Codex」。

新论文的「问莱雯婷」「论文讨论」和自动研究共用开题时的绑定。换号不改变绑定。
旧论文仍可在书架打开阅读。若提示「本篇使用旧版研究通道」，本版保留原稿和原绑定，
不会把旧论文改用 Codex，也不能继续该篇原有的联网研究。

「研究设置 → 网络代理」默认「跟随系统」。如需更改，请先暂停研究，等当前请求结束。
「直接连接」表示不使用代理。「手动设置」只填可信 HTTP 代理的主机和端口，
例如 127.0.0.1:10808。请勿填写用户名、密码或令牌。新开的 Codex 会话使用新设置。
浏览器有自己的网络设置。「测试连接」仅读取公开的登录配置和公钥，不消耗推理额度。

登录、续期和刷新模型目录由游戏单独联网处理。每次正常启动，游戏还会在后台查询
Lean 官方的最新正式版，不上传论文或登录凭据。失败时保留上次记录，已有论文的版本锁不变。
文献跟踪默认关闭。启用前请核对检索词和 DOI，它们可能向 Crossref 或 OpenCitations
透露研究方向。用 Zotero 导入书目时，游戏只向本机的 Zotero 桌面端查询指定分类。
投稿网站和 Zenodo 各自需要登录或授权，详见下文。

开题和离线写稿

在「思维池」选一张新题卡，也可以点「手动指定选题」，首行填题名，换行输入问题。
点「写论文」会建立本篇的本机 Git 仓库并打开「研究对话」。已登录且启动检查通过时，
莱雯婷会直接开始研究，可能消耗方案用量并执行本机命令。请在点击前核对资料、账号和预算，
先阅读下文「主笔的本机工作目录」。已经开过题的卡片点「回到论文」即可查看原进度。

只想离线试写，可在未登录时开题。点「版本与工具 → 稿件操作 → 快速笔记」，
首行写英文标题，换行写正文，保存源码和纯文本 PDF 预览。「正式排版」调用本机 pdfLaTeX。
在「版本与工具」点「查找研究工具」检查本机环境，点「打开论文目录」取稿。
「更多功能 → 操作手册」中可以改绑快捷键。

离线取稿和复编

在「论文 PDF」切到要导出的版号，点「版本与工具」，找到「资料导出」。两种导出都要填写
论文集合以外的新 ZIP 绝对路径。确认前请核对稿件、版号和隐私信息。
「导出原稿快照」保留所选文件的原始内容，可能带有署名。
「重建脱敏包」用本机 pdfLaTeX 重排英文存档，打包源码和无署名 PDF。
请另存报告末尾的整包 SHA-256，供接收方比对。正文和注释仍需自行核对。

收到脱敏包后，在「资料导出」或空书架点「独立复编」，填写原 ZIP 的绝对路径，
核对整包摘要后确认。无需登录或原论文目录。发行包已备好 pdfLaTeX。
逐页通过表示重排后各页在 96 DPI 下图像一致，不核验引文、证明或实验。
原稿快照和 Zenodo 的 research.zip 都不能用于「独立复编」。
公开的 main.pdf 与 research.zip 分开提供。手动复编按包内 README.md
核对源码并在隔离的离线环境操作。使用 MiKTeX 时，先备好格式和字体映射，
若命令缺少 --miktex-disable-maintenance --miktex-disable-diagnose，
请在 pdflatex 后补上，保留其余参数和引号。旧版游戏若无法识别新版脱敏包，请先更新。

收起、唤回和退出

最小化会把研究室留在任务栏。点窗口的 × 收至系统托盘，托盘不可用时改为最小化。
已开始的研究继续运行。可从任务栏恢复窗口，或单击托盘图标，也可右键选「打开研究室」。
在同一 Windows 桌面再次双击同一发行目录的 Laevateinn.cmd，可唤回使用同一默认
玩家档案的研究室。要结束游戏，在主界面点「退出游戏」或在托盘选「保存并退出」。
退出游戏会保留已记住的登录。「账号管理」中对应行的「退出」会尝试撤销该项续期授权并清理本机登录。结果未确认时，请同时核对本机登录记录和远程授权状态。

登录和测试方案连接

在「研究设置」填好「我的身份卡」。在「账号管理」点「登录」，
选「复制登录链接」，等提示已复制后
粘贴到本机浏览器地址栏打开，也可选「用默认浏览器打开」。核对账号和工作区后再授权。
请勿分享登录链接、浏览器回调地址、授权码或令牌。

登录成功后依次使用显示名、邮箱或账号标识，点「改名」可自行修改。
「退出」保留账号行，「删除」移除本机账号和凭据，论文与研究历史会保留。
登录后账号默认启用。按住左侧序号拖动排序。新任务使用排在最前的已启用、已授权
且未暂停的账号。点「禁用」保留登录，点「启用」恢复参与。重开后沿用顺序和开关。
已有委托仍归原账号。重新打开游戏后，显示「仅限本次」的账号需要重新登录。

游戏会自动刷新模型目录。在「研究设置」核对首选账号，从下拉列表选择模型和推理强度。
研究室空闲且账号就绪时，可点「测试方案连接」，预览例题、账号和模型。
点「确认发送一次」后才发送例题。测试使用只读会话，不附论文、规范或聊天记录，
不开启搜索或本机命令。Codex 可能在本轮内重试，额外消耗方案用量。
点「停止等待」时，服务可能已经收到请求，仍可能计入用量。

和莱雯婷聊聊

莱雯婷回答时，按 Enter 插话，Ctrl+Enter 排到下一轮，Shift+Enter 换行。
想取回末条排队消息，点「撤回排队」。普通聊天还可按 Alt+Enter 停止本轮再发。
普通聊天的草稿和排队消息只保留到退出游戏。切换对话或账号后请回原对话检查草稿。

在节点图下点「单独讲解这道题」或「单独讲解这版稿件」，读 PDF 时点「单独讲解这一页」。
讲解另开聊天，不会改变研究方向。请先核对稿件或 PDF 及页码。点「直观解释」或「逐步推导」
只会填入问题，仍可修改。每段对话可分别选择模型和推理强度，从下一条消息生效。
带附件发送时，请核对本轮清单。模型会收到文本全文、图片和每份 PDF 的当前页图像，
还可查阅本轮所选 PDF 的其余页面。「仅发本条」和关闭搜索都不会移除附件。
不想分享的文件请先移除。未经许可请勿发送私人稿件。

切换账号会保留本次游戏中的聊天和草稿。换号后若要携带旧问答，请核对预览后点
「确认续聊」。只想发送新问题，可选择「仅发本条」。压缩长对话的前文可能额外消耗
方案用量，完整的本机历史仍可回看。

默认把通过安全检查的完整问答、公开来源、模型、推理强度、前文与搜索开关、
开始和最近更新时间以明文保存在玩家档案的 chat-history/conversations.bin，
不写入论文。问答中引用的附件内容也可能随原文保存。请妥善保管档案和备份。
首次发送前点「本机保存」可改为「临时对话」。临时对话、草稿、生成中的文字只留在内存。
若某条回复未通过安全检查，这一轮和本段此后的内容也只保留到退出游戏。
重开游戏后，从「历史对话」手动打开已保存的问答。游戏不会恢复上次的 Codex 线程。
即使账号没变，首次带上旧问答也要预览并同意。

联网抽题

在思维池选择抽卡，核对预览后再确认。预览中的材料将发送给模型，可能消耗方案用量。
每次确认只启动一批。游戏不拆批、不补抽、不重开整批。「每步轮次」只管论文研究。
网络中断时，原版 Codex 可能在同一轮中重试，额外请求也可能消耗用量。

「单抽」「十连」「三十连」「一百连」的目标依次是 1、10、30、100 张。
四档都收录全部合格题卡。单抽也可能得到 0 张或多张。落选题中有题目内容的，
包括冻结题，以 F 废牌一同揭晓。只有废牌也会揭牌。在「思维池 → F 废牌」
可看题目和落选原因。点「捞回思维池」后仍是 F，保留原判和风险，不改当批合格入池数。
用「评级=F」找已捞回的题，只可逐张手动开题。

等待时点「后台抽卡」返回思维池，可去聊天、研究已有题目或阅读 PDF。
抽卡期间不能更改抽卡设置或另开一批。点「查看抽卡」可回到等待页。
「灵感实录」显示服务进度、检索和公开输出。有些请求会返回可展示的「模型摘要」。
摘要只供查看，不计入题卡审核。游戏核对检索完成记录和检索工具返回的公开网址，
题卡中写出的链接不能代替检索记录。正文开始后点「仅正文」可连续阅读，
点「看全部」恢复完整实录，点「返回动画」继续观看。

后台完成后，回思维池点「查看结果」。退出游戏后本轮结束，重开游戏不会自动重发。
中断后请先核对原账号和本机记录，无法确认结果时保留记录。若预览显示新的请求编号，
确认会另发新请求。只想核对旧请求时请按 Esc 取消。

在研究桌跟进论文

选题和审稿评分无需安装 Python。自动研究使用随包 Git 和 pdfLaTeX。
离线开题后想交给莱雯婷继续写，先登录，再到本篇「研究对话」点「开始研究」或「继续研究」。
切换论文后研究仍会继续。左侧可回看进度和回复，点「回到最新」继续跟随。
右侧点节点查看这一步的记录和依据，点「收起节点」扩大对话区。
用底部输入框问进度、讨论想法或提修改建议。Enter 发给本轮主笔，Ctrl+Enter 排队，
Shift+Enter 换行。主笔等待本机命令时可以先回答，再继续读取同一进程的结果。
聊天和附件不会自动改变研究要求。点「查看并确认变更」核对原话、新旧条件和范围，
确认后按新条件复查。若只想讨论，可以点「保留原要求」。
「已记录」表示本机已保存。「本轮已送达」表示 Codex 已收到消息。
出现「已回应」后点「看回应」读答复。
切换论文会保留输入，退出前请另存未发送的草稿。

点「论文 PDF」看稿，左右键翻页，滚轮滚动，Ctrl+滚轮缩放，点「上一版」「下一版」换稿。
阅读中有新版时可继续读当前版。在可继续研究的笔记上点「引用本页提问」带上版号和页码。
要引用一段原文，在「中文伴读」选段，点「返回原页」，再点「引用本段提问」。
写好问题再发送，或点「移除引用」。按 Esc 可从 PDF 回到研究对话。

点「暂停」停止派发后续请求，已发请求仍需核对结果。点「继续」可接着研究。
「等待回复」表示本篇正在处理这一轮。「原请求待核对」时，先确认其他窗口和后台
都已停止处理本篇，再点「核对原请求」。不能确定时选「保持未知」，保留原编号和名额。
确认中断并解决问题后，点研究对话里的「重试本轮」会尝试启动研究，可能再次消耗用量。
重开游戏后，只尝试恢复此前已启动、原账号和设置匹配、仍就绪且没有未结请求的论文。
主动暂停的论文仍保持暂停。

在「版本与工具 → 研究记录」可查「研究历程」和「本步规范」。此页的「恢复研究」和
阻碍表单中的「重试本轮」只更新本机状态。就绪后点「继续研究」再发送请求。
「优化目标」默认 70%，仅用于安排修改，不能保证录用。想单次请教莱雯婷时，
在就绪的最新版笔记上点「版本与工具 → 稿件操作」，选择「问莱雯婷」或「论文讨论」。

第 4 步核对证明时，请使用与本篇版本锁一致的本机 Lean 和
Comparator。Windows 可原生核对受限证明，无需 WSL。上架时请检查跳过和待核验的
项目。本机检查不代表 Palomar 官方核验。自动研究不会投稿或公开论文。

主笔的本机工作目录

主笔在当前系统用户的普通权限下运行本机命令。工作目录不限制访问范围，
命令可以读写该用户有权访问的其他文件，也可能联网发送资料。关闭网页搜索仍需注意这一点。
点「写论文」或「开始研究」前请检查文件权限和敏感资料。请勿以管理员或 root 身份运行游戏。
安装目录下的 research-workspaces 与默认论文集合 researches 同级。
每篇论文直接使用一个子目录 research-workspaces/paper-<id>/。默认库使用论文的
小写 UUID 作为 <id>，旧稿编号不符合该格式时使用编号的 SHA-256 摘要。
外部库的 <id> 是根据集合实际路径和论文编号计算的 SHA-256 摘要，写作 64 个十六进制字符。

关闭游戏或重启后，本篇的草稿、脚本和笔记仍然保留。换号继续同篇时，新主笔也能看到已有文件。
主笔每轮开始时，游戏会刷新 request.txt。稿件版本变化时，若有旧的 manuscript/main.tex，
游戏会先将它移到本篇的 history/ 下，文件名为 main-<UUID>.tex。
previous/ 中的上版证明草稿和定位索引由游戏按需生成和更新，仅供参考。请勿在这里保存修改，
也不要改动 .workspace-state/。请勿把工作目录当作缓存清理或随发行包分享。

账号交接和研究队列

「用量详情」显示本机记录和已收到的用量信息。要核对实际用量，请点「管理用量」，
在浏览器的官方页面确认账号和工作区。
若 Codex 只报告限流，请先等待或核对用量。确认原账号用量不足且另一账号有权接手，
可在「账号管理」禁用原账号，再回本篇预览交接。仅凭限流不会自动停用或切换账号。
原账号明确到限且本篇中断后，可在「版本与工具 → 研究记录」点「交接研究」。只读「论文讨论」
中断后若显示「交接讨论」，可在回复页点开。先核对接手账号及发送材料，按 Esc 取消。
确认后用新账号另开请求，会消耗新账号用量。送达不明的请求请先核对，避免重复。

同时委托多篇新题时，可以在思维池「筛选」后逐张「入队」，也可以到「研究队列」
点「加入筛选结果」。用「编辑队列」调整顺序和目标，先核对题目、账号和预算。
点「开始研究」后，游戏按队列顺序和并行设置逐篇开题建库，无需再次确认。
「暂停递补」只影响待开题项。已开始的论文可单独暂停。重启后保留本地清单，
尚未开题的项目需要在队列里重新点「开始研究」。

检查独立原版 Codex

游戏使用发行目录 runtime/codex/{codex} 下的原版 Codex App Server。
如提示「未安装 Codex」或文件校验失败，请检查是否完整解压，并核对文件权限。
必要时将原发行包完整解压到新的可写目录，按下文「更新与换机」保留论文、工作目录和经验库，
再点「研究设置 → 检查 Codex」。恢复前仍可离线阅读和写稿。

帮我投稿

在论文书架打开最新版，点「版本与工具 → 研究记录 → 帮我投稿」。确认对话内容后，随包的 Codex
可根据本篇历史和期刊页面建议下一步。点「打开投稿网站」输入期刊官网的 HTTPS
投稿入口，在独立 Chrome 或 Edge 窗口中亲自登录。先核对期刊政策、作者、文件和声明。
每一步填写、上传或点击都需单独授权。操作可能立即向期刊发送资料。
收到稿号后点「登记回执」。断线时先在网站核实结果，勿重复递交。
点「历史目录」可查看本篇投稿记录的位置。备份时保留工作目录及玩家档案。

发布 Zenodo 预印本

在带归档 PDF 的最新版点「版本与工具 → 研究记录 → 发布预印本」，选择站点、填写本机账号标识。
未配置令牌时会引导你在独立密码框填写。也可从「研究设置 → Zenodo 令牌」配置。
令牌退出后需重新填写。沙盒也会发送数据，请只用测试稿。
核对正式排版和本版第 6 步引用回执，填写公开信息，点「发布核对」，按需添加数据。
正式站将公开 main.pdf、research.zip 和元数据。逐项核实源码、同版证明和数据清单，
确认可以公开后再授权。另行导出的署名稿不会随之上传。中断后先核对原记录。

更新与换机

先保存工作，确认游戏和主笔启动的程序都已退出。分别备份用户主目录的 .laevateinn 档案、
全部论文集合（含隐藏的 .git 目录），以及旧安装目录下的 research-workspaces 工作目录
和 paper_lessons_learned 经验库。备份时保留每篇的子目录名称和隐藏文件。
即使论文集合另选了位置，也请单独备份工作目录。备份含私人资料，请妥善保管。

将新版解压到新的可写目录，保留旧安装目录。首次启动前，把 research-workspaces 和
paper_lessons_learned 分别复制到新安装目录下的同名位置，核对每篇文件是否齐全。
若同名目录已有内容，请保留两份，逐篇核对后再合并，切勿覆盖。
同机更新仍沿用默认档案，自选论文目录仍指向原路径。默认论文集合 researches
不会自动搬迁。可在「研究设置 → 切换论文目录」输入原集合的绝对路径，
或先完整复制集合到新位置再切换。切换设置不会移动文件。
默认库随安装目录一起迁移时，工作目录名称保持不变。外部库的实际路径改变，
或在默认库与外部库之间切换时，同一篇论文的工作目录标识可能改变。
请保留旧目录，核对论文编号和稿件版本后再取用旧稿，避免覆盖新进度。

换机时请保留完整备份，恢复个人资料时排除登录会话和旧机专用设置。
重新选择论文目录，按需重新配置代理及证明环境，核对书架和论文版本后再登录。
如果书架为空，请先核对集合路径，保留原件，暂缓开题或写入。

文件核对与来源

SHA256SUMS 列出初始文件摘要，licenses/dependencies.tsv 索引随包依赖及许可。
部分依赖另附源码包和许可，见 licenses/dependencies/SOURCES.md。
同目录下的 SOURCES.tsv 列出各版本的源码地址、运行库与源码包的 SHA-256。
本版游戏程序版权归 XenoAmess 所有，采用 GNU Affero 通用公共许可证第 3 版
（AGPL-3.0-only）。英文全文见发行目录下的 LICENSE 和 app/laevateinn.jar
内的 META-INF/LICENSE，版权声明见同一 JAR 内的 META-INF/NOTICE。
随附第三方组件各自适用其原有许可。
Cyan Potion 许可见 licenses/cyan_potion/LICENSE。
游戏源码见同批 Laevateinn-game-sources.zip，获取方式见下文「游戏和第三方源码附包」。
窗口与音频使用 LWJGL 3.4.3 原生库。各组件的许可和来源见 licenses/lwjgl/SOURCES.md。
本游戏使用 OpenAL Soft 1.25.2。GNU Library General Public License 第 2 版原文、
LWJGL-CI 源码归档及替换说明见 licenses/lwjgl/openal/ 下的 COPYING 和 NOTICE.md。
默认字体为 Adobe Source Han Sans SC Normal 2.000R。
字体许可和来源见 licenses/font/source-han-sans 下的 LICENSE 和 SOURCES.md。
Java 许可与声明见 runtime/java/legal 和 runtime/java/NOTICE。
runtime/java/release 中的 SOURCE_REPO、SOURCE 标明 Java 源码仓库和提交，
BUILD_SOURCE_REPO、BUILD_SOURCE 标明对应的构建脚本仓库和提交。
Codex 原版项目为 https://github.com/openai/codex ，许可见 licenses/codex，
随附组件来源见 licenses/codex/SOURCES.md。语音库的源码地址和摘要见
runtime/codex/{codex}/codex-resources/voice/sources.json。

画面与声音

用解压工具打开 app/laevateinn.jar 可查看以下文件。
- art/ 下有研究室插画 studio.png 和两张表情图 studio-laugh.png、studio-puzzle.png。
  studio-faces.png 是新增的二十格对话头像图集。以上美术由 ImageGen 生成。本版未另附独立角色模型。序章位于 story/prologue.json。
- art/topic-cards/ 下有十张六格选题卡图集，art/topic-cards/discard/ 下有十张同名的 F 牌。
- laevateinn/music/ 下有日常与专注两组共八首 Ogg Vorbis 长曲，以及序章、主题、抽卡、
  金卡和暮钟五个 WAV。随附的游戏源码包 tools/music 下保存制作脚本、提示和无损录音。

窗口和托盘共用 resources/www/icon/laevateinn.png。Windows 快捷方式使用同目录的
laevateinn.ico。两者均取自为本游戏生成的莱雯婷金色双环发夹原图。

要核对画面、图标和声音的制作记录与 SHA-256，请解压同批 Laevateinn-game-sources.zip，
打开 src/laevateinn-math-research/docs/asset-provenance.md。无需登录 GitHub。
也可在仓库 https://github.com/cyanpotion/laevateinn-math-research 可访问时，
按同批 SOURCE-MATERIALS.md 的「游戏提交」查看上述路径。

游戏和第三方源码附包

请在取得同版游戏的发布页或离线介质中查找 SOURCE-MATERIALS.md 和根目录的 SHA256SUMS。
两个平台共用 Laevateinn-game-sources.zip，其中有本版游戏和引擎源码、许可及构建说明。
开发仓库无法访问时也可以通过此附包取得这些文件，详见包内 README.md。
Windows 和 Linux 共用 Temurin-25.0.5.1+2-sources.zip（Java 源码和构建脚本）及
codex-{codex}-voice-sources.zip（九份原生语音库源码及部分构建材料，不含完整 Codex 宿主）。
Linux 另有 codex-{codex}-bwrap-sources.zip，内含源码和重链接脚本，操作见 ZIP 内的 README.md。
这些 ZIP 可另存，无需解压到游戏目录。若缺件或摘要不符，请向提供方索取同批材料。
游戏音频使用的 OpenAL Soft 源码已在本包内，构建与替换见 licenses/lwjgl/openal/NOTICE.md。
