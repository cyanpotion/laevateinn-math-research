# 游戏接入现状清单　Codex、联网服务与凭据

[游戏目录](../README.md) · [账号操作](client.md) · [自动研究](automatic-research.md) · [提供商扩展计划](research-providers.md) · [同题开题对照](harness-comparison.md)

这份清单说明桌面客户端的玩家入口、后台请求和安装工具。[两条通道的差异](#直连与原版-codex-对照)可用于核对请求、用量和旧记录。真实服务验收另计。

**新档默认使用随包原版 Codex App Server 0.180.0。** [研究设置](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioSettingsPage.java)显示固定版本，可点「检查 Codex」核对程序。玩家可在「推理通道」分别为聊天、抽卡、新论文和方案测试选用 [Responses 直连](codex-direct.md)。程序缺失、校验不通过或请求失败时，游戏不会自动切换通道。玩家使用在游戏里授权的 ChatGPT 方案，无需填写开发者 API Key。

**开题后看研究桌。** 单篇和批量开题都固定本篇通道。未记通道的旧研究笔记首次打开时登记「新论文」偏好，打开归档论文不会补写绑定。已绑定直连的论文可继续使用直连，换号、重启和设置变更都不会改绑。导入 PDF 的伴读使用「新论文」偏好，不给导入稿绑定通道。伴读本身不会补写旧记录，无法核对研究稿的通道时停止。

**谁在联网。** 直连时由游戏向 Responses 服务发出请求。原版模式下，游戏用标准输入输出和本机 `codex app-server` 子进程通信，子进程用 Responses 协议向 `https://api.openai.com/v1` 请求模型。看到 `/v1/responses` 并不意味着游戏切换了通道。账号登录、授权与续期、获取订阅模型列表和核对限额仍有独立的 HTTP 通信。网络代理只改变连接方式。

**哪些操作可能多次发送。** 直连会在[授权范围内重试](agent-runtime.md#直连如何接续)。游戏确认发起一轮后，Codex 仍可按[原版重试规则](agent-runtime.md#原版-codex-如何重试)向模型服务发出多次请求。重试和工具往返可能增加实际方案用量。游戏不会因此另启一轮研究或再抽一批题。

## 游戏能开 Full Access 吗

**当前没有 Full Access 选项。** 「和莱雯婷聊聊」里的搜索开关决定本段对话能否查公开资料。它不会改变模型在本机的文件和命令权限。开发工具中选择的权限也不会传入游戏。

| 谁在操作 | 可以做什么 |
| --- | --- |
| 论文主笔 | 两条通道均可在获准的协调轮使用游戏提供的[研究工具](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/PaperWorkspace.java)修改文件、运行命令、试编 Lean 并查看报错。命令可以联网和读写工作目录以外的文件。游戏另行检查交付并保存版本 |
| 独立评审 | 可核对本轮提供的只读证据，按任务要求查公开资料。不能访问主笔工作目录或运行 Shell |
| 玩家和莱雯婷聊天 | 可按需搜索公开网页，也可关闭搜索。只有随消息发送附件的这一轮可用只读工具 [`read_attachment`](#聊天附件允许读取什么)，不能浏览本机目录、写文件或执行命令 |

游戏为随包 Codex [固定设置](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java) `sandbox_mode='read-only'` 和 `approval_policy='never'`。前者限制原生写入，后者关闭审批提问。原生 Shell 另行关闭。[建立或恢复线程](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java)时若返回的沙箱、网络或审批配置不符，游戏会停止建立该线程。

**以上原生设置不能限制游戏代主笔执行的 Shell 命令。** 在 Windows 和 Linux 上，主笔命令以运行游戏的当前系统用户权限执行。Windows 主笔命令不使用 AppContainer。即使没有启用 `web_search`，命令也能向外站发送该用户有权读取的资料。工具回传检查只能检查发给模型的结果。委托前请先[核对主笔权限](automatic-research.md#确认前核对主笔权限)和[本机代理、工具兼容性与外发风险](research-command-permissions.md)。

**请检查主笔可以接触的文件。** 主笔从本篇论文目录里的 `private/workspace/` 启动命令。脚本、笔记和草稿在切换步骤、重启和换号后仍可见。勿在其中放入登录凭据、密钥或私密材料。游戏每轮更新 `request.txt`。正式稿换版后，下次打开工作目录时会把已有的 `manuscript/main.tex` 移至 `history/`，未提交稿也会保留。游戏还会按需更新 `previous/` 内的对照材料。游戏将已结束命令中通过检查的输出和退出状态保存在 `history/commands/`。记录可能缺失或过期。第 4 步主笔用 `run_experiment` 提交实验时，命令、指定脚本、输出与退出状态还会供独立复核，并记入本篇研究历史。核对及备份方法见[主笔工作目录](manual/storage-map.md#主笔工作目录)。

**研究请求也会在本篇留档。** `private/conversation/` 保存主笔和独立复核者的请求、收到的公开答复和来源等资料。`private/codex/` 另外保留本篇所有 Codex 原生会话和索引，可能包含工具结果及附件内容。游戏不会把这份记录自动附进模型上下文。[导出论文工程](paper-project.md)会一并带走这些资料，请先核对再交给外部助手。

## 按界面查功能

| 认证操作 | 发往哪里 | 发起者 |
| --- | --- | --- |
| 「登录」「授权方案」 | `https://auth.openai.com/api/accounts/authorize` → 本机回调，游戏随后调用 `/api/accounts/oauth/token` 并核验身份 | 玩家可选打开默认浏览器或复制登录链接给同机其他浏览器。游戏负责交换授权码和校验身份 |
| 续期、退出登录 | 同一授权服务的 `/api/accounts/oauth/token` 和 `/api/accounts/oauth/revoke` | 游戏使用相应账号的刷新令牌。Codex 不单独发起浏览器登录 |

| 操作 | 实际执行 | 模型、内容与用量 |
| --- | --- | --- |
| [和莱雯婷聊聊、新对话、追问](manual/desk-and-chat.md#让莱雯婷接着上一轮回答) | 使用聊天偏好，从研究桌进入也一样。新对话默认「自动搜索」，可按对话关闭。打开聊天和选择附件不会发送推理请求 | 发送本条消息、允许参考的前文和[本轮所选的附件](#聊天附件允许读取什么)，不自动附上来源列表。模型与推理强度起初继承账号默认，可按对话调整。无法核对当前账号已接收全部可用前文时，需[确认共享](manual/desk-and-chat.md#哪些内容会随追问发送)。两条通道都可能压缩前文，额外消耗方案用量 |
| [思维池单抽和连抽](thought-pool.md#确认一次抽卡请求) | 按「选题抽卡」偏好使用第 0 步模型，必须检索 | 发送请求编号、目标张数、选题方向与排除条件、排除题目和规范等。单抽、十连、三十连、一百连的目标依次为 1、10、30、100 张。四档均收录全部合格题卡，数量可多可少，也可能为零。已判重复、冻结等有完整题面的落选题可制成 F 废牌。检索失败只登记原因，不评分、不制卡 |
| [旧档待核题](thought-pool.md#继续核查待核题)的「继续核查」 | 点「继续核查」后按「选题抽卡」偏好检索该题 | 先核对账号、原题和上次证据。每次只查这道原题，不补抽。仅查看旧卡或重播批次不会触发核查 |
| 牌库和卡池浏览、灵感实录、回看实录、重播揭牌、查看或捞回 F 废牌、手动指定选题 | **本机** | 左右切换卡池只更新本机展示和选题偏好。提交方向后，选定卡池的方向偏好和玩家补充的要求随检索请求发送。实录读取同一次抽卡的公开输出，重播读取本批快照。捞回废牌保留原判和风险。手动指定选题在本机录入 |
| 论文研究桌「问莱雯婷」 | 使用本篇通道。第 1 步开题和第 2 步选刊必须联网检索，第 3 至 7 步不检索 | 使用账号默认模型与强度，发送核准的题目、问题、稿件或手选摘录及本步规范。[手动选刊](venues-desktop.md#在研究桌手动选刊)使用公共规范时附整张期刊表和逐刊证据，私人规范仅附核准摘录。单次问答不可插话 |
| 论文研究桌「论文讨论」 | 使用本篇通道，不检索 | 使用当前账号的默认模型与强度，发送确认框里的材料和本步规范。登记本次只读请求，Codex 可尝试即时插话 |
| PDF 阅读页「中文伴读」 | **本机**提取文字、重读和修订译文。点翻译后，研究稿使用本篇通道，导入 PDF 使用「新论文」偏好，不检索 | 按当前账号默认模型和推理强度，逐段发送[选定范围的原文](#中文伴读会发送什么)。逐段计入全室和本篇预算 |
| 「交接讨论」 | 用本篇通道另开请求 | 核对接手账号的默认模型与强度、原问题、获准材料、插话和未完成片段。任一方还有本篇待核对的讨论请求时不能交接。确认后重发可能再次计量 |
| 单篇自动研究、研究队列、交接研究 | 用本篇通道按篇独立执行 | 本篇分步设置优先，其次为分步默认和账号默认。主笔能使用[文件工具和联网命令](agent-runtime.md#协调轮怎样使用本机工具)，工具结果可能发给模型。独立审稿、盲核、复核、协调和格式修正分别记账，直连每次工具回传和重试单独记账，Codex 单轮内的工具往返和重试不另外计入本机请求数 |
| [帮我投稿](submission.md#帮我投稿) | 使用本篇通道，无绑定时用「新论文」偏好。按首选可用账号、模型和推理强度发起本轮对话。与主笔分开。没有本机命令和网页搜索 | 请求包含本篇历史、题名、版次、期刊、文件名、当前页面经筛选的控件和本轮输入。模型只接收对话所需的材料。另行核准后，由本机浏览器填写、上传或点击 |
| [发布预印本](zenodo.md)里的对话 | 与投稿对话按同一规则选择通道，按论文分开保存历史。Codex 可在回复中插话，直连可排队发起下一轮。新问题不复用上一轮的网页或发布授权 | 发送本篇预印本对话、版次、可用文件名、预检摘要、站点和拟公开的六项元数据。不会自动附上文件内容、署名表、本机账号别名、路径或 Zenodo 令牌。用户输入的内容也会参与续聊。采纳建议只打开本机草稿，另行确认才由游戏调用 Zenodo |
| 「测试方案连接」 | 按测试偏好或当次选择发送一次例题 | [首次用量提醒](desktop.md#在游戏内核对授权)已确认时直接发送三行四列例题，不附论文、聊天记录或研究规范，不搜索、不运行命令。两条通道都可能在本轮内重试，消耗额外用量 |
| 「检查 Codex」 | **本机** | 用占位值核对固定版本、握手、目录和配置。不会用玩家令牌发例题，不能证明订阅可推理 |
| 改名、排序、启停、修改模型偏好 | **本机设置** | 不发推理。登录与方案授权另走浏览器。可用账号变化会触发后台目录刷新 |
| 「研究设置 → 刷新」及模型目录后台轮询 | 游戏通过 HTTP 读取 `GET /v1/models` | 带该账号的访问令牌，不带稿件，不发起推理。首选和可用后备账号都排队，最多同时查两个。每次查询遇到临时 HTTP 5xx 最多重试 4 次，传输中断最多重连 5 次，等待和请求共用 5 秒。后台约 4 分钟后再查。响应头可能附带限额窗口读数 |
| 「用量详情」和「用量记录」 | **本机** | [用量详情](client.md#用量详情能看到什么)显示计量窗口、本机研究预算累计，并分列本次运行中当前登录的聊天和抽卡用量。「用量记录」只读自动研究与中文伴读共用的预算记录。打开详情不会主动向服务查询账单 |
| 「研究设置 → 管理用量」 | **系统浏览器** | 打开 [ChatGPT 用量设置](https://chatgpt.com/settings/usage)，使用浏览器自己的登录。多浏览器时须核对实际账号与工作区 |
| 「网络代理」测试连接 | **公开 HTTP 请求** | 读登录服务的公开配置与公钥，不提交账号令牌或论文，不测试模型 |

## 聊天附件允许读取什么

**从正在读的材料进入。** 在研究桌点「讲解这份 PDF」或「讲解这版稿件」，当前对话会附上所看版本的 PDF 和当前页码。该版没有 PDF 时取已存档正文。刚开题、有题面但尚未存稿时，「讲解这道题」只带入题面。不会自动读取未保存的编辑内容、待修稿或主笔工作目录。

**问某一页或一段。** 放大阅读时点「讲解这一页」，在中文伴读中点「讲解这一段」。两者都附上 PDF。伴读的「直观解释」「逐步推导」会把原文页码和段号填进问题，译文和批注留在本机。请在[聊天页核对本轮附件](manual/desk-and-chat.md#带着材料聊天)，包括之前手动选择的材料。

从研究室进入空白聊天不会带入论文。「附件」支持从书架勾选多篇，也可一次选择多个本机 PDF、PNG、JPEG 或 UTF-8 文本文件。

**随消息发送什么。** 点发送前请在「已选附件」核对本轮材料。游戏会发送附件清单，包括编号、标题或文件名、类型、页数和当前页码。文字附件发送全文，图片发送图像，PDF 先发送当前页图像。清单不含本机路径。正文、扫描页和图片本身仍可能含有私人信息，请先核对整份文件的分享权限。

**还能读哪几页。** 没有附件时，聊天不提供本机工具。随消息发送附件后，原版 Codex 只能用 [`read_attachment`](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ChatMaterials.java) 读取本轮所选的附件快照。工具只接受附件编号、页码列表和读取格式。编号与页码从 1 开始，超出范围的请求会被拒绝。**发送 PDF 就允许按页查阅整份 PDF**，即使问题只提到一段。可取文字或页图，自动模式在没有可提取文字时返回页图。图片和文本各按一页处理。工具不接受文件路径，也不能访问未选资料。关闭网页搜索不会关闭附件读取。

附件读取结果会发回模型。发送过的内容可能留在独立聊天的[原生会话](manual/desk-and-chat.md#游戏历史与原生会话)里。下一轮未选中该附件时，模型不能再调阅它，但获准携带的旧问答仍可能包含摘录。只想发送新问题时，请同时核对「已选附件」和「带上前文」。

## 中文伴读会发送什么

在「放大阅读 → [中文伴读](library.md#中文伴读)」可在本机看原文、对照已有译注或点「修订译文」。这些操作无需模型授权。伴读操作及发送确认仅在本机窗口开放。加载和阅读期间，游戏 MCP 截图会遮蔽伴读内容，操作命令只允许 `quit`。

1. **选择范围。** 「翻译本段」可重译当前段。「翻译全文」按顺序处理本版还没有译文的可读段落，已有手改译文的段落也会跳过。伴读只提取文字层，不做 OCR。游戏会尝试排除疑似含私人信息的段落。
2. **核对原文和账号。** 点翻译前请确认有权发送所选范围内的每一段，并检查可能漏过的署名、私人资料和提取错误。核对版号、账号、通道、模型、推理强度以及全室和本篇预算。本篇若已关联其他账号，须切回原账号。伴读不会新增或更换论文的账号关联。
3. **开始或取消。** 点击翻译后，每次请求包含翻译与讲解要求、PDF 页码、段号和该段原文。不会附上 PDF 文件、其他段落的上下文、已有译注、手改译文或研究规范。完整一批可能逐段发出全部可读原文。在本档案的首次额度提醒中取消不发请求，开始后取消会保留已保存的段落，已发请求仍可能消耗方案用量。继续前请先[核对用量和未译段落](agent-runtime.md#中文伴读怎样计次和停止)。

**私人译注留在玩家档案。** [伴读记录](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioReadingArchive.java)保存在 `reading-archive/`，按论文集合实际路径、论文编号、版本和 PDF 摘要区分。换集合路径或换版后不会自动套用旧译文。记录用页码、段号和原文摘要定位，分别保存自动译文、批注、手改译文以及阅读模式和段落位置，不另存原文。重译保留手改内容。译注不写入论文 Git，也不作为证明或引文核验依据。译注字段采用可还原的 Base64 编码，请把这部分档案当作私人材料保管。发送给模型的原文片段和自动译文还可能出现在本篇的 Codex 原生记录中，随论文工程导出。

## 抽卡请求与恢复边界

**每次提交只启动一批抽卡。** 游戏不拆批、不补抽、不重新发起整批，也不在中途换号或换通道。同一批可以多次搜索和打开网页。每批的[请求编号](../src/main/java/com/xenoamess/cyan_potion/laevateinn/topics/TopicDraw.java)由游戏生成，随选题要求发送，不能用作服务端的回复、线程或轮次标识。

[选题请求](../src/main/java/com/xenoamess/cyan_potion/laevateinn/topics/TopicPool.java)里的 `count` 是整批目标张数，`focus` 记录选题方向和排除条件。旧批次中可能还有各领域的建议数量 `targets` 和配比 `weights`，两者都不用于新抽卡。回复里的 `candidates` 可以为空，也可能包含落选题和检索失败记录。普通抽卡只揭晓入池卡和 [F 废牌](thought-pool.md#查看和捞回-f-废牌)，不为展示废牌提高 `count` 或另发一批。

[普通抽卡判重](thought-pool.md#普通抽卡怎样查重)看 `overlap`。完成检索后，查到主问已有解记为 `duplicate`，未发现已有解记为 `clear` 并进入评分。检索成功但没有命中也按 `clear` 处理，不能据此保证首创。

未检索或检索失败的单题记为 `search_failed`，在本批 `selection.txt` 中按候选编号登记「检索失败，未评分」。普通抽卡若收到旧式 `uncertain`，也按未完成检索处理，不会产生新待核题。若整批中断且无法确认结果，先[核对请求](thought-pool.md#请求中断后怎样核对)，不能按收录零张处理。

使用 Codex 时，游戏只调用一次 `turn/start`。[原版内部重试](agent-runtime.md#原版-codex-如何重试)可能向模型服务发送多次 POST，产生额外用量。不能保证从中断的文字处继续生成，也不能保证多次尝试只计费一次。一个抽卡编号或一对线程、轮次编号无法证明模型只收到一次请求。

**直连抽卡记录。** 只有本轮仍在运行且授权有效，直连才会在等待后再次请求。临时 HTTP 5xx 重试与[流接续](agent-runtime.md#直连如何接续)分别计数，均沿用原账号、模型、`count` 和 `X-Client-Request-Id`。流接续时，可用的公开文字和已完成检索的公开来源会随原材料一起发给模型，请它交回一份完整 JSON。没有进度就沿用原输入。游戏仅审核最后一份经核验的完整答复。取消、权限变化、HTTP 429、明确拒绝、格式冲突或仅有 `[DONE]` 时停止。

### 抽卡回执里有什么

[抽卡回执](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioDrawRequest.java)主文件位于玩家档案 `draw-requests/<请求编号>`。每条记录有八列，用制表符分隔。识别不到的服务端编号留空，没有可用的事件序号时记为 `-1`。

直连有多次尝试时，主文件记录末次尝试，较早的回执按序号另存。回执中的重连次数合计 HTTP 重试和流接续。例如直连实际重连两次，首次 POST 的回执存为 `<请求编号>.http-1`，第一次重连的回执存为 `<请求编号>.http-2`，第二次重连的回执在无后缀的主文件里。等待重连时取消，没有发出新的 POST，就不增加重连次数。每次重连单独记录服务端编号和事件序号。

| 列 | 字段 | 用途和限制 |
| --- | --- | --- |
| 1 | 客户端请求编号（UUID） | 用本机请求记录里的编号关联本批。直连时，[发送端](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponseTransport.java)还将它写入 `X-Client-Request-Id` 请求头。同一批内接续沿用该编号。可用于[向服务方核对请求](https://developers.openai.com/api/reference/overview)，不能据此推断服务端已去重、已受理或只计费一次 |
| 2、3 | 通道、目标张数 | 本次选择的 `CODEX` 或 `DIRECT`，以及本批的 `count`。实收数另查本机审核报告 |
| 4 | 直连请求 ID | 来自服务端响应头 `x-request-id`。同一批可能有多次 POST，按尝试序号核对各次服务端编号 |
| 5 | 直连响应 ID | 从已核验的响应事件读取 `response.id` 或 `response_id`，用于识别同一份回复 |
| 6 | 直连最后事件序号 | 最近保存的 `sequence_number`，表示本机已核验到的事件位置。写盘可能滞后，不能凭序号判断已完成或推算用量 |
| 7、8 | 原版 Codex 0.180.0 的 `threadId`、`turnId` | [本机进程](../src/main/java/com/xenoamess/cyan_potion/laevateinn/researchagent/ResearchAgent.java)确认的原线程与原轮次编号。二者只用于关联，不能凭编号重新启动生成 |

游戏只把上述元数据写入抽卡回执。回执不含提示词、正文或凭据。Codex 在玩家档案的 `codex-draw/` 下另存原生会话，可能包含题目、检索过程和答复。[迁移检查](../src/main/java/com/xenoamess/cyan_potion/laevateinn/migration/ProfileRecords.java)排除 `draw-requests` 目录及可识别的回执记录。回执保存失败不会丢弃已核验的答复，也不会触发重新生成。

直连在检索或本机审核阶段停止时，另在 `draw-stops/<请求编号>` 写入一份本机终止记录。字段为版本、请求编号、末次尝试的受理标记、阶段、原因代码和关联主回执的校验值。有过接续时还会记录重连次数。只有明确收到受理事件才标为已受理，末次状态不代表此前各次均未送达。记录不含网页、题目、正文或原始报错，不会发给模型。旧档缺少记录、文件损坏或回执不匹配时，界面不会推断原因。两类目录均排除在论文迁移之外。

### 中断后能否接收原结果

点「后台抽卡」只收起进度面板。[中断后](thought-pool.md#请求中断后怎样核对)先确认本轮是否还在运行。Codex 原轮次仍在重试时，可点「查看抽卡」继续跟踪。

| 抽卡通道 | 当前轮次仍在运行时 | 本轮终止或退出游戏后 |
| --- | --- | --- |
| 原版 [Codex App Server 0.180.0](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java) | 抽卡也使用持久线程，`ephemeral=false`。原进程和本机通信仍在，原轮次与授权有效且未超时或取消时，游戏继续等待本轮事件。原版可以在这一轮内重连模型服务 | 本机记录和编号不能恢复已终止的生成。游戏不会调用 `thread/resume` 找回这轮抽卡，也不会另开一轮替代它 |
| 使用 ChatGPT 登录（SIWC）的 [Responses 直连](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesClient.java) | 临时 HTTP 5xx、传输中断或可恢复的[流内失败](agent-runtime.md#十二组原版回环对照)可在本轮内触发新的 POST。通过核验的完整 `response.completed` 事件已足以结束等待，无须等 HTTP 连接关闭 | 不能凭响应编号重新下载结果，重开游戏不会自动重发 |

**直连的事件游标只用于核对。** [OpenAI 后台模式指南](https://developers.openai.com/api/docs/guides/background)说明，启用后台生成和流式传输后，可用响应 ID 和 `starting_after` 从已保存的事件位置续读。[SIWC 对 ChatGPT 方案的限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)要求 HTTP 请求使用 `stream=true`、`store=false`，不支持 `background`，也不能用 `previous_response_id` 传递历史。直连把所需上下文放进新请求的 `input`，无法用后台接口轮询或续读断开的抽卡响应。

**原版 Codex 只在同一轮内核对终帧。** 原版 0.180.0 的[线程参数](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/thread.rs#L124-L129)包含临时线程选项，[终帧](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/turn.rs#L600-L605)携带线程编号和本轮数据，[轮次摘要](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server-protocol/src/protocol/v2/thread_data.rs#L390-L424)可能只含展示信息。

如果缺少答复的 `item/completed`，[游戏](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java)仍可检查原连接上的 `turn/completed`。从这条终帧取回正文并交给本机审核，需要同时满足以下条件。

- 线程和轮次都与原请求匹配，状态为 `completed`，没有错误或取消。
- 只有一条待核对的消息。`itemsView=summary` 下只有一条完整的 `agentMessage`，且编号与先前观察到的消息一致。带有阶段标记时，必须能确认它是最终答复 `final_answer`。
- 在该答复开始前，已经取得本轮可核验的网页检索证据。如果原版报告即将重试（`willRetry=true`），检索证据和答复都须来自最后一次重试通知之后，不能把前一次的网页记录拼到新答复上。

仅有截断的文字、失败或中断的终帧、其他轮次的摘要都不能代替完整结果。

本机已有完整审核记录时可重播揭牌。若无法核实原请求的结果，就保留未确认状态。本批最终失败、取消、超时或退出后，游戏不会重新启动这批抽卡。再次提交抽题方向会用新编号发起独立请求，可能另耗方案用量。

## 第 0 至 7 步逐项核对

下表的第 1 至 7 步专指**自动研究**。手动「问莱雯婷」的检索规则不同。第 0 步是思维池自己的入口。

自动研究预览时，[StudioProviders](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProviders.java) 只向 [ResearchRoutes](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchRoutes.java) 登记本篇选定的通道。表中的检索要求决定模型能使用的网页工具和须交回的证据。主笔用 Shell 访问网站不能替代检索证据。独立复核另开会话，仍用本篇通道。

第 5 步审稿和第 6 步补审时，主笔与独立审稿人都可按需读取[同版正文、PDF 文字层和构建摘要](delivery/05-review.md#审稿和补审能查哪些材料)。同版 Lean 可核验时还可读取结论映射、题面、解答和执行记录。另附第 1 至 4 步匿名轮次与可核实的核验用时，实际费用未知。独立审稿人的本机工具仅限 `read_evidence`，不能读写主笔工作区或运行命令。工具结果可能发给模型。第 6 步引用盲核的本机工具仅限 `publication_updates`，不能读取初核表、主笔查询记录或工作区，也不能运行命令。最终独立复核和选题抽卡不使用本机工具。聊天只可按[本轮授权读取附件](#聊天附件允许读取什么)。

| 步骤 | 哪些请求需要检索 | 哪些工作留在本机 |
| --- | --- | --- |
| 0 选题 | 用 Codex 抽卡，一次提交只启动一批，须核验检索记录 | 用内置 Java 评分器核算档位，核对前作与重复项，处理冻结和入池，统计实际收录张数。收到文字不等于收录 |
| 1 开题 | 协调者检索并对照前作，写初稿和书目。选衍生题后重新走开题 | 撞题时暂停供玩家选择。保存对照、编译、回读稿件和核对引文编号 |
| 2 选刊 | 协调者检索期刊与路线 | 检查政策、费用、名额与首投选择，存档依据 |
| 3 优化 | 每轮协调请求均检索 | 比较改稿、同刊估计、编译与版本证据，判断是否收束 |
| 4 形式化 | 不启用网页检索，主笔提出结论清单及 Lean 候选 | 自动启用来源可核对的本版完整候选，或按人工核定的清单检查。正式证明核验仍在离线隔离环境中运行 Lean 和 Comparator，检查回执后再由独立模型复核全文 |
| 5 审稿 | 独立评审须检索，主笔按需检索 | 内置 Java 评分器复算综合分，核对冻结稿、连续轮次、改稿、构建与证明 |
| 6 补审 | 独立评审须检索，主笔按需检索 | 按第 5 步审稿要求核对本版依据，占用第 6 步轮次 |
| 6 引用初核 | 协调者检索 | 核对本版书目、正文、PDF 和来源，封存初核表 |
| 6 引用盲核、裁决 | 独立盲核与协调对照分别检索，最终独立复核不检索 | 对照、复查、重编。改版后按需要补审、重做初核和盲核 |
| 7 经验与上架 | 不检索 | 查验版本、原文依据、去标识、经验索引及检查表，满足条件后上架 |

**检索证据按入口核对。** [Codex 抽卡](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioCodexDraw.java)和[第 1、2 步通过 Codex 问莱雯婷](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioAdvice.java)都要求本轮有网页核验记录。Codex 抽卡还会核对记录中的网址是否指向公开页面。抽卡还须另行审核候选。要求检索的自动研究请求还须取得[对应通道的来源证据](research-providers.md#怎样认定检索证据)。正文里写一个网址不能替代工具记录，取得页面记录也不能证明每条引文都准确。

自动研究的插话先保存在本篇记录。仅正在运行的 Codex 协调会话尝试 `turn/steer`。独立复核不接收插话，后续主笔会重新读取本篇指令。

**暂停研究。** 游戏停止派发本篇的新请求，阻止新的研究工具调用和工具结果回传。已启动的命令结束后保留可共享的本机记录。若本轮已受理，仍需调用工具或回传结果才能完成，就按中断计一次。核对进度后按[恢复说明](automatic-research.md#受理后中断怎样恢复)重新授权。

## 登录凭据由谁管理

游戏自己完成登录和续期。Codex 在本次模型请求中使用游戏交付的短期凭据，玩家不需要再执行 `codex login`。下表用 `<profile>` 表示游戏本机档案目录。默认是 `<user.home>/.laevateinn`，启动器可以通过 `--profile` 另行指定。它和玩家的 Git 论文集合分开管理。除标明在论文目录中的路径外，下表的相对路径均从档案目录算起。

| 对象 | 用来做什么 | 在哪里，何时失效 |
| --- | --- | --- |
| 内部调试偏好 | 调试版与历史实测曾按功能选择通道，不保存账号或凭据 | [StudioExecution](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioExecution.java) 仅使用 `profile/execution/debug-modes.tsv`，其中 `profile` 代表本机档案目录。旧 `profile/execution/modes.tsv` 被忽略，原文件不迁移、不改写、不删除。论文绑定由 [Notebook](../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/Notebook.java) 另行保留 |
| 本机账号与注册 | 区分账号 UUID、别名、顺序、启停、暂停和绑定的登录主体 | `accounts/roster.json` 与 `accounts/<UUID>/chatgpt-registration.json`。后者含主机、客户端标识和主体摘要。复制这些 JSON 不足以恢复授权 |
| 登录链接与授权码 | 浏览器完成授权，游戏将授权码和 PKCE 校验值交给授权服务换取令牌 | 游戏只在本机 `127.0.0.1` 的随机端口监听 `/auth/callback`。每次等待最多 10 分钟。登录链接和含授权码的回调网址均不应转发 |
| 身份令牌 `id_token` | 登录时验证签发方、签名、受众、时效及 nonce，确认主体 | 校验后不作为模型凭据，也不写入续期档案。重登会核对原注册绑定 |
| 访问令牌 `access_token` | 游戏读取模型目录，交给本轮 Codex 用于推理。方案权限检查实际授予的 `chatgpt.tokens.use.direct` | 保存在游戏会话内存中，使用 Codex 时还会进入本轮子进程环境。取用时若距到期不足 60 秒且有刷新令牌，游戏会尝试续期。没有刷新令牌时可用至到期。已启动的进程不会动态换令牌 |
| 刷新令牌 `refresh_token` | 游戏向授权服务续期。服务返回新刷新令牌时替换旧值，未返回时沿用旧值。退出登录时尝试撤销 | 仅普通桌面开启记住登录。Windows 用当前系统用户的 DPAPI 保护 `accounts/<UUID>/session/renewal.bin`。Linux 用 Secret Service 存凭据，文件只保存关联摘要。无安全存储或无刷新令牌时仅本次有效，不降级存明文 |
| 任务授权与核对记录 | `send-accounts.json` 记录选题或论文与账号的关联。「论文讨论」由 [DiscussionLedger](../src/main/java/com/xenoamess/cyan_potion/laevateinn/dispatch/DiscussionLedger.java) 登记 | `dispatch/<账号 UUID>/paper-<论文编号>.json` 及待核对时的 `.pending` 文件记录请求状态，不保存稿件或凭据。未确认的请求重启后仍需核对 |
| 论文的 Codex 运行目录 | 本篇主笔、独立复核、伴读、建议、讨论以及指定本篇的投稿和预印本交流 | **论文目录**下的 `.local/threads/<注册 UUID>/<线程首请求 UUID>/codex-home/sessions/`。游戏按轮及导出时同步到 `private/codex/`，原生记录与索引随[论文工程](paper-project.md)导出 |
| 其他 Codex 运行目录 | 隔离普通聊天、抽卡、方案测试和程序探测 | 分别使用档案下的 `chat/`、`codex-draw/`、`codex-checks/`、`probes/`。未指定论文的投稿助手使用 `submission-codex/`。这些原生会话保存在玩家档案，不随论文导出 |

- **目录与授权**　游戏重新读取模型目录前向原登录会话取当前访问令牌。退出、同一账号重新登录或用量暂停后，旧请求不能借新授权继续。仅停用新任务时，已经绑定的任务仍可按原授权继续。
- **重开游戏**　游戏用 `accounts/<UUID>/.renewal.lock` 防止两个窗口同时使用同一份续期凭据。重开只恢复本地续期信息，首次取用访问令牌时才联网续期，后台刷新模型目录就可能触发。关窗收进托盘仍可运行，退出游戏释放占用并保留已记住的登录。
- **退出登录**　在账号行点「退出」并确认时，游戏会清理该项本机续期记录。有刷新令牌时，还会先核对授权服务公布的撤销地址，再尝试远程撤销。清理或撤销失败时不能据此断言两端都已失效。
- **续期与重新授权**　确认授权失效时清除失效会话，要求重新登录。普通断网不等于授权失效。令牌轮换且授权范围不变时沿用原登录。重新通过浏览器登录或授权范围变化都会产生新的登录授权，即使账号别名和注册 UUID 相同，也不能沿用原委托。重启恢复账号后，仍要核对旧研究并重新授权。
- **Codex 连续聊天和主笔续写**　借用空闲进程前，游戏只在内存检查启动时的令牌。原登录续期换发令牌、进入可续期的最后一分钟或令牌已失效时，下一轮使用新进程。聊天带回已确认的对话历史，主笔带上本轮准备的同篇材料。原进程内的临时状态不会转给新进程。已经发出的轮次不会为此被中断或补发。原版进程在单轮执行途中仍使用启动时的令牌。
- **原生记录与登录分开**　所有 `thread/start` 都要求 `ephemeral=false`。访问令牌和刷新令牌仍按上表分别保管。关闭[游戏历史](manual/desk-and-chat.md#游戏历史与原生会话)或从历史中删除聊天后，原生记录仍在本机。请妥善保管论文库和玩家档案。
- **进程边界**　游戏从 `runtime/codex/0.180.0/bin/` 取固定版，核对 SHA-256。清理继承环境后，给新启动的 Codex 进程分配独立的 `CODEX_HOME`、工作目录与临时目录。固定服务配置用 `env_key='ACCESS_TOKEN'` 和 `requires_openai_auth=false` 读取游戏交付的凭据。令牌不放命令行，不借用玩家的 `~/.codex/auth.json` 或 `OPENAI_API_KEY`。子进程环境里确实有可用的明文访问令牌，排错不要上传环境转储。`--version` 探测会移除令牌。

## 账号顺序、额度与交接

1. **选账号**　新任务按列表从上往下找首个已启用、已登录、已获方案授权且未暂停的账号。空闲时跟随优先级。重排只影响后续选择，禁用保留登录。已绑定的论文或选题改用另一账号须另行核准。后备账号的目录可独立刷新。
2. **识别到限**　明确的方案或应用限额错误会暂停对应账号。缺读数、窗口显示 0% 或单独一个 HTTP 429 都不足以推断账号已耗尽。恢复账号不会重放已发出的请求。
3. **交接**　先核对可能已送达的请求。自动研究用[交接研究](automatic-research.md#账号用量暂停后怎样继续同一篇论文)，从本机论文版本、证据和进度重新授权未完部分。即使不附带玩家档案中的证明草稿，接手的主笔仍能读取本篇工作目录里已有的文件。手动只读讨论用[交接讨论](client.md#交接论文的只读讨论)，核对可转交的内容，按本篇通道另开请求。旧账号的令牌、私有线程和隐藏推理都不交给新账号。普通聊天可保留历史，换号发送前文需再确认。抽卡不会在同一授权内自动换号。

| 容易混在一起的数值 | 现状 |
| --- | --- |
| 接入 token | 用于身份或授权的凭据，不能按剩余字数理解。令牌到期和方案用量耗尽是两件事 |
| 研究预算中的输入、输出 token | `StudioBudget` 按本机账号登记位累计自动研究和中文伴读的请求。同一登记位换人登录后仍包含旧记录。聊天、抽卡和连接测试不计入研究预算，也可能消耗方案用量 |
| 聊天和抽卡 token | [本次运行的计数](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChatUsage.java)按登记位和当前登录分开保存在内存中。账号卡合计，详情分列。输入、输出只累计服务已报数量，缺报标为未知。重新登录或重启后重新累计 |
| 聊天轮数与抽卡次数 | 聊天按游戏接纳的完整问答计轮。抽卡按回复计次，即使没有收录题卡也可能有用量。游戏[处理抽卡回执](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioDrawRequest.java)时对同一请求只计一次，断线接续和重复快照不会重复累计。回执文件不保存这些 token 计数 |
| Codex 窗口 | 取自模型目录 HTTP 响应的 `x-codex-primary-*`、`x-codex-secondary-*` 等头，或 Codex 的 `account/rateLimits/updated` 通知。样本有效期最多 5 分钟，窗口重置时提前失效 |
| ChatGPT 方案或本应用的余额 | 没有可靠的全量余额读数。即使模型目录成功，也可能没有可展示的窗口。游戏中有 `CodexRateLimits.read` 的实现，桌面轮询没有调用它。要核对真实情况，可从「研究设置 → 管理用量」进入官方页面 |

## 其余联网与本机功能

| 功能 | 接入与发送范围 | 凭据 |
| --- | --- | --- |
| [期刊网站](submission.md#帮我投稿) | 作者提供期刊入口，在独立 Chrome 或 Edge 窗口登录。每步重新检查页面和授权，网页可能即时发送用户填写的内容和主稿 | 期刊登录、验证码和支付由本人在浏览器处理。无需将凭据交给 Codex。浏览器使用独立临时配置，关闭后下次需重新登录 |
| [Zenodo 预印本](zenodo.md) | `sandbox.zenodo.org` 和 `zenodo.org` 分开。测试只读草稿。发布需单独确认，上传同版 `main.pdf`、`research.zip` 和公开元数据 | 在游戏的掩码框输入该站个人访问令牌。按站点和本机账号区分，仅本次会话保留。写入及发布需 `deposit:write`、`deposit:actions`。公开记录与公开文件下载不带 Bearer。重启后恢复发布要重新提供相应令牌 |
| 审稿与引文核验时查证更正与撤稿 | 获准公开检索的主笔可在第 5 步审稿和第 6 步补审、初核及对照时[按公开期刊 DOI 查询更正或撤稿通知](delivery/05-review.md#查证更正与撤稿)。第 6 步引用盲核者可在自己的独立请求中查询。结果可回传所选模型，查过的条目可透露阅读方向 | 游戏代理匿名访问 Crossref，使用固定 HTTPS 接口，不携带账号、密钥或稿件。与文献跟踪分开授权 |
| 第 6 步获取公开原文 | 自动委托可按[受支持的公开书目](automatic-research.md#第-6-步怎样补齐来源原文)访问 `arxiv.org` 的 PDF 与摘要页、`dmtcs.episciences.org` 的文章元数据与 PDF。站点可由文章编号得知查阅对象 | [下载程序](../src/main/java/com/xenoamess/cyan_potion/laevateinn/sources/PublicPreprint.java)使用游戏代理，向相应站点发送公开请求，不附稿件或模型账号令牌 |
| [文献跟踪](career.md#文献跟踪)（仅内部调试） | 普通版隐藏入口，暂停旧档自动查询，保留本机设置和记录。启用原有内部调试配置并获授权后，在研检索词只发给 Crossref，已发表作品的 DOI 按所选来源发给 Crossref 或 OpenCitations。检索词可能暴露研究方向 | 客户端未配置这两家的密钥，不发送 OpenAI 凭据 |
| Zotero 书目 | 只访问本机 `127.0.0.1:23119`，读取指定分类的书目，禁用代理和跳转 | 不使用云端 API Key |
| 启动时核对 Lean 正式版 | 每次正常启动在后台按游戏代理设置查询 `release.lean-lang.org` 和 `api.github.com/repos/leanprover/lean4/releases`。唤回已有窗口和 `--session` 自动化不触发查询 | 仅请求公开发行记录，不发送玩家令牌、存档或论文。两处确认后在玩家档案保存版本号和时间，不下载工具链 |
| 安装原版 Codex | 安装工具从 OpenAI 的 GitHub 发行页获取固定版，或使用离线归档。安装和启动核对摘要 | 不使用 ChatGPT 或 GitHub 令牌。玩家自己的 PATH 中装有 Codex 不等于游戏已安装 |
| 研究室、剧情、皮肤、笔记、论文库、PDF 阅读、本机表单 | 游戏逻辑、本地 Git、PDF 导入检索、TeX 编译、Lean 与 Comparator 重放、审稿复算和投稿登记均有本机路径。将材料选入联网任务是另一步 | 这些本机操作无需模型令牌。此项不涵盖玩家另行安装工具或在外部浏览器访问网站的行为 |

## 从哪里核查或修改

| 问题 | 代码入口 |
| --- | --- |
| 谁接到玩家操作 | [ResearchSession](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResearchSession.java)、[StudioChatTransport](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChatTransport.java)、[StudioHandoff](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioHandoff.java)、[StudioDraw](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioDraw.java)、[StudioPlanCheck](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioPlanCheck.java)、[Advisor](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/Advisor.java) |
| 自动研究怎样选路 | [ResearchPilot](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)、[StudioChannel](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)、[CodexResearchProvider](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProvider.java)、[内部 ResponsesResearchProvider](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResponsesResearchProvider.java) |
| 游戏怎样发 HTTP 请求 | [AdvisorService](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/AdvisorService.java)、[ResponsesClient](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesClient.java)、[ResponseTransport](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponseTransport.java) |
| 原版程序怎样启动 | [安装脚本](../tools/install_codex.py)、[CodexRuntime](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexRuntime.java)、[CodexProcess](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)、[CodexAppServer](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java)、[ResearchAgent](../src/main/java/com/xenoamess/cyan_potion/laevateinn/researchagent/ResearchAgent.java) |
| 谁保存和刷新令牌 | [LoopbackLogin](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/LoopbackLogin.java)、[OpenAiOidc](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/OpenAiOidc.java)、[ChatGptAuth](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/ChatGptAuth.java)、[SessionVault](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/SessionVault.java)、[AccountStore](../src/main/java/com/xenoamess/cyan_potion/laevateinn/accounts/AccountStore.java) |
| 谁选账号、记授权和用量 | [ChatGptAccounts](../src/main/java/com/xenoamess/cyan_potion/laevateinn/accounts/ChatGptAccounts.java)、[StudioConsent](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioConsent.java)、[StudioAccountRefresh](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioAccountRefresh.java)、[UsageWindows](../src/main/java/com/xenoamess/cyan_potion/laevateinn/accounts/UsageWindows.java)、[CodexRateLimits](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexRateLimits.java)、[StudioBudget](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioBudget.java) |
| 其他服务怎样接入 | [ZenodoCredentials](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ZenodoCredentials.java)、[ZenodoApi](../src/main/java/com/xenoamess/cyan_potion/laevateinn/zenodo/ZenodoApi.java)、[PublicLiteratureService](../src/main/java/com/xenoamess/cyan_potion/laevateinn/tracking/PublicLiteratureService.java)、[ZoteroBridge](../src/main/java/com/xenoamess/cyan_potion/laevateinn/bibdesk/ZoteroBridge.java)、[LeanToolchains](../src/main/java/com/xenoamess/cyan_potion/laevateinn/lean/LeanToolchains.java) |

**扩展边界**　自动研究通过 [ResearchProvider](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchProvider.java) 执行本篇固定通道。普通聊天、抽卡及方案测试按各自偏好执行，手动讨论用本篇通道。第三方模型服务、可编辑服务地址和分供应商的密钥管理见[后续任务](research-providers.md#多供应商接入任务清单)。只添加一个自动研究适配器，其他入口仍然走 OpenAI。

## 直连与原版 Codex 对照

[推理通道设置](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioExecutionPage.java)可分别指定聊天、选题抽卡、新论文和方案测试的执行方式。模型请求均需对应账号在游戏内授予 ChatGPT 方案权限。测试时可临时选择本次使用的通道。

| 从哪一层看 | Responses 直连 | 原版 Codex 0.180.0 |
| --- | --- | --- |
| 谁发模型请求 | 游戏的 Java HTTP 客户端 | 游戏启动的本机 `codex app-server` 子进程，游戏通过标准输入输出与它通信 |
| 请求去向 | `POST https://api.openai.com/v1/responses`，流式接收，`store=false` | 子进程的服务地址固定为 `https://api.openai.com/v1`，`wire_api='responses'`。这里的 Responses 指它使用的协议 |
| 谁登录、给谁令牌 | 游戏按本次绑定的账号取得访问令牌，放在 `Authorization: Bearer` 请求头 | 游戏核对同一账号后把访问令牌放入子进程环境变量 `ACCESS_TOKEN`。子进程不接收刷新令牌 |
| 可用能力 | 按任务配置服务端 `web_search`，授权协调轮可调用研究函数。不向在途请求插话 | 按请求启用实时网页检索。授权协调轮可调用游戏提供的动态工具。原生 Shell、原生文件改写和 MCP 仍关闭。只读论文讨论和自动研究的协调会话可尝试即时插话 |
| 会话边界 | 游戏自己管理历史和选定的材料，每次提交本轮输入 | 同一段普通聊天连续追问时，前后两轮都没有附件且授权与设置一致，才可能[沿用同一线程](manual/desk-and-chat.md#长对话怎样继续)。带附件的每一轮单独开线程。同篇自动研究在一次授权内也可[延续主笔线程](agent-runtime.md#主笔的连续工作)。新开的 Codex 进程有独立的运行目录。主笔的文件按论文保留。同一轮内的插话使用当前线程。没有复用个人 Codex 登录或跨号恢复线程 |
| 重试 | [两类重试分别计数](agent-runtime.md#直连如何接续)。每次生成最多接续回复流 5 次。首次发送及每次流接续遇到临时 HTTP 5xx，各可原样重试最多 4 次。每次额外 POST 都可能消耗方案额度 | 所有内置 Codex 会话统一采用[原版重试设置](agent-runtime.md#原版-codex-如何重试)，`request_max_retries=4`、`stream_max_retries=5`。同一轮内可能多次发送模型 POST |

**怎么看调用记录**　要定位一次调用，可核对它是否有原版子进程与 `thread/start`、`turn/start` 等交互。看见 `/v1/responses`、模型名称、设置页的 Codex 版本或用量里的「Codex 窗口」，都不能单独判断是哪条路径。网络代理只改变连接方式。

**再次发送的材料**　HTTP 重试原样发送当前请求体。流接续使用原任务输入和已经回传的工具结果。已收到的公开草稿、已完成检索得到的公开网页线索也可能一并发送。临时线索不能代替最终答复所需的检索证据。自动研究和中文伴读每次重新发送都要先[另取请求编号并登记预算](agent-runtime.md#本机预算和中断记录)，其他直连生成默认沿用原客户端编号。

**聊天、讨论与伴读。** 直连聊天可向同一模型分批发送获准的旧问答来生成摘要，可能额外消耗用量。直连论文讨论也登记请求，不能在回复期间插话。直连伴读遇到临时 HTTP 5xx 时原样重发，流接续时可随原文再次发送本段已生成的临时草稿。

**检索和用量。** 直连抽卡和第 1、2 步的直连「问莱雯婷」检查网页检索调用是否完成。第 2 步还要求从检索记录或引用标注中取得公开来源网址。直连抽卡另行审核候选。直连自动研究提交工具结果时按次登记研究预算。直连响应头也可提供限额窗口读数。

**长对话与断线续接。** 直连每次提交工具结果、断线接续或重新查询模型目录前，都会向原登录会话取当前访问令牌。令牌仍然有效时直接复用。退出、换号再切回、同一账号重新登录或用量暂停后，旧请求不能借新授权继续。仅停用新任务时，已经绑定的任务仍可按原授权继续。续期失败不会为未发出的工具结果另记一笔发送。已受理的请求仍按原回执核对。
