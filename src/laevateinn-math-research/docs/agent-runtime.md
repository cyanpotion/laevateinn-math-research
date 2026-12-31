# 智能体执行方案评估

[设计目录](../README.md) · [订阅](client.md) · [权限](research-desk.md)

按功能、步骤和凭据查阅[游戏接入现状清单](access-inventory.md)。

**首版只用随包原版 Codex App Server 0.180.0 发起模型请求。** 玩家不能切换到 Responses 直连，程序或请求失败时也不会回退到直连。双通道开放和正式对照延期。下面保留的直连实现与对照数据只供内部开发和核对旧记录。

游戏负责调度研究，在本机编译、复算、检查和保存稿件。授权自动研究后，主笔可以从[本篇工作目录](#协调轮怎样使用本机工具)启动 Shell。**命令以启动游戏的系统用户权限运行，可以联网，也能在该用户权限范围内读写工作目录外的文件。** 要委托一篇论文，请看[自动研究操作指南](automatic-research.md)。

| 用同一项论文任务比较 | 自研执行层 | 修改 Codex 源码并发行 | 通过 App Server 嵌入原版 |
| --- | --- | --- | --- |
| 订阅 | 自行维护上下文和工具循环 | 分叉也要取得本应用授权 | 游戏负责登录，使用[官方配置](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server) |
| Shell 和文件 | 自建审批、进程隔离、取消与差异合并 | 可深入改动，长期跟进安全补丁 | 游戏提供文件工具，按当前用户权限运行命令。Codex 原生命令与文件审批仍拒绝，公开检索单独控制 |
| 插话与恢复 | 自建消息队列和恢复协议 | 自行维护改动后的存档兼容 | `turn/steer` 插话，`turn/interrupt` 中断。协议提供 `thread/resume`，桌面讨论尚未接入续作 |
| 持续维护 | 定制灵活，工作量大 | 维护游戏、Rust 分支和沙箱 | 固定验收版本，升级后跑协议回归 |

本机并发验证覆盖进程握手和调度器，尚未测量真实订阅吞吐量。三条路线都要自己验证论文。若[上游接口](https://github.com/openai/codex)无法满足必要能力，再评估是否维护小补丁。

## 为什么有两条调用路径

| 项目记录 | 当时的目标和决定 |
| --- | --- |
| `68980375f` 初稿、`05d690e84` 首次接入 | 用玩家授予游戏的 ChatGPT 方案权限直接请求 Responses，支持流式回答和检索校验。玩家无需另配开发者密钥。 |
| `f557dcd5f` 三种执行方案评估 | 计划让原版 App Server 在单篇隔离副本中运行实验和工具，复用审批、插话、中断和续作。这样可以减少自建工具循环和维护 Codex 分支的工作。首个本机探测已经关闭了工具和网页检索。 |
| `5d38af300` 只读会话、`feb32cd73` 桌面接入 | 接入只读讨论和插话。早期实现把检索任务交给游戏直连。 |
| `9cf1a4be4` 按能力选路 | 自动研究共用获准的执行接口，普通聊天、抽题与手动入口分别接入。 |
| 旧版双通道设置 | 两条通道都能按请求要求公开检索。旧版允许按功能选通道，开题时固定本篇选择。 |
| 首版 | 仅开放原版 Codex。保留旧稿绑定与内部直连实现。 |

**内部对照。** 直连时由游戏组织请求、接收流式回复并处理取消。原版 Codex 支持向进行中的论文讨论和协调会话插话，游戏还需管理安装、进程退出和协议兼容。两条通道都使用玩家在游戏里授权的账号，不能据此推断有额外额度或性能收益。

**研究任务的检索证据。** 对必须检索的研究请求，游戏要收到 Codex 在同轮打开公开网页或页内查找的工具完成事件和原始成功状态，只有搜索词或结果列表不够。内部直连测试中，游戏核对检索完成状态及工具来源或引用注记。详见[怎样认定检索证据](research-providers.md#怎样认定检索证据)。两条通道都须另行核对来源原文和论文主张。

## 哪些请求使用 Codex

[研究设置](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioSettingsPage.java)显示原版 Codex 版本。所有推理都需账号授权和联网。游戏另用 HTTP 登录、读取订阅模型列表和核对限额。[网络代理设置](#研究请求如何使用代理)控制连接方式，选择「直接连接」仍通过 Codex 推理。

旧版[推理通道设置](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioExecutionPage.java)曾分别设置聊天、抽卡、新论文和方案测试。内部调试只用 `profile/execution/debug-modes.tsv`，原 `profile/execution/modes.tsv` 被忽略，保留原样。

**单篇和队列开题都使用 Codex。** 未记录通道的旧研究稿首次打开时补记 Codex。研究桌显示「旧版研究通道」时，表示本篇已绑定直连。原稿及记录仍可查阅，不会改绑，也不能用本篇发起问莱雯婷、论文讨论、中文伴读或自动研究。[自动研究](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)按[调度器的要求](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)控制每次检索，换步、交接账号或修改设置均不改变本篇通道。

| 入口 | 模型请求 | 能否改变论文 |
| --- | --- | --- |
| [和莱雯婷聊聊](manual/desk-and-chat.md#让莱雯婷接着上一轮回答) | 默认参考同一对话中连续、完整且通过检查的问答，可切到「仅发本条」。新对话默认「自动搜索」，允许按需查公开网页。不自动附论文，只有随消息发送附件时可[读取本轮材料](access-inventory.md#聊天附件允许读取什么) | 只在聊天页显示，不写稿、不改变研究指令 |
| [思维池抽题](thought-pool.md#确认一次抽卡请求) | 游戏每批只启动一次。Codex 只发一次 `turn/start`，允许[原版内部重试](#原版-codex-如何重试)。须完成公开检索 | 本机收录全部合格题卡。待核题和 [F 废牌](thought-pool.md#查看和捞回-f-废牌)一起揭晓，不为凑数补抽。玩家选卡后才能开题 |
| 问莱雯婷 | 本篇通道，按预览发送资料，不可插话。第 1 步开题和第 2 步[选刊](venues-desktop.md#在研究桌手动选刊)必须联网检索，第 3 至 7 步不检索 | 建议供核对。采纳英文草稿需单独确认，不推进步骤 |
| 论文讨论 | 本篇通道，每次确认另开只读请求，不检索。可尝试插话 | 完整草稿可另行采纳，不计入自动轮次 |
| [中文伴读](access-inventory.md#中文伴读会发送什么) | 可用的研究稿与导入稿都经 Codex 发送，使用当前账号默认模型和推理强度，每段另开只读请求，不检索、不可插话 | 译注保存在玩家档案，原生会话随本篇归档。不改稿、不开题、不占研究轮次。[每段请求占用研究预算](#中文伴读怎样计次和停止) |
| 自动研究的协调者（主笔） | 本篇通道，可按授权使用本机工具。第 1、2、3 步及第 6 步引用初核和对照须检索。第 5 步审稿和第 6 步补审按需检索。第 4、7 步关闭托管检索，主笔命令仍可联网 | 游戏核对本轮结果和本机材料，可写稿、编译、归档或进入下一步 |
| 第 5 步独立审稿、第 6 步独立补审 | 本篇通道，另开请求并单独计入预算，须自行检索 | 本机工具仅限只读[同版稿件和可用的证明材料](delivery/05-review.md#审稿和补审能查哪些材料)。只交报告，不能改稿或执行命令 |
| 第 6 步引用盲核 | 本篇通道，另开请求并单独计入预算。须自行检索网页、核实原文 | 本机工具仅限按公开标识[查书目、DOI 首次跳转、更正与撤稿](delivery/05-review.md#查证更正与撤稿)。不读初核表、主笔查询记录或工作区，不能改稿或执行命令 |
| 验收后的独立复核 | 本篇通道，另开请求并单独计入预算，不检索 | 不使用本机工具，只交报告，游戏再核对 |
| 测试方案连接 | 在[首次额度提醒](desktop.md#在游戏内核对授权)后用 Codex 只读会话发送固定例题，不检索 | 不附论文，不改稿 |

[安装 Codex](getting-started.md)后可在「研究设置 → 检查 Codex」做本地探测。若主程序摘要、版本或配置核验失败，就停下核对。不会调用系统 PATH 中的其他版本，也不会把该请求自动改发到另一个通道。

**普通聊天默认开启[游戏历史](manual/desk-and-chat.md#游戏历史与原生会话)。** 游戏历史保存已完成的安全问答和公开活动，跳过未通过检查的问答、草稿和未完成的回复。首次问答完成前可切换为「历史关闭」。无论开关如何，Codex 原生记录都会保留在本机。聊天档案 `chat-history/conversations.bin` 是本机明文，和论文库分开。共享同一玩家档案的账号能够查看历史。重启只读档，不恢复旧登录授权或 Codex 线程。新版按本机账号登记核对接收方。对于已接收全部可回放前文的账号，聊天档案只记录其本机注册 UUID 的单向摘要，不记 UUID 原文、别名、账号详情或凭据。重开游戏后，核对为同一注册时可直接续聊。旧档缺少标记、来源被隔离、换号或选过「仅发本条」后留下不同账号的混合历史时，若不能确认接收方已收到全部可用前文，仍需核对共享范围。取消会保留草稿。参见[保存与重开验收](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioChatRestartTest.java)。

 [StudioDialogue](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioDialogue.java)按对话隔离问答、草稿和可供追问的前文。若某条回复未通过安全检查，游戏保留原文供本机回看，后续追问只能参考它之后的完整问答。中断的半条回复不能充当完整问答。压缩前文可能额外消耗方案用量，不会删除或改写本机历史。

- **原版 Codex。** [聊天通道](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChatTransport.java)核对同一段对话、登录授权、模型、推理强度、搜索和网络设置。相邻两轮均无附件、前文与上轮一致且原线程可用时，只把新问题交给同一线程，由原版按需压缩上下文。不满足条件时新开持久线程，先用 `thread/inject_items` 按原来的用户与助手角色载入获准问答，再次检查授权后用 `turn/start` 发送新问题。旧的工具调用、推理和压缩状态不随之恢复。载入失败时保留原对话，停止发送。「仅发本条」不会沿用含旧问答的线程。游戏不读取玩家个人 Codex 的对话历史。
- **内部 Responses 直连。** [ChatTurns](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ChatTurns.java)按角色和先后顺序组织消息。[ChatCompaction](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/ChatCompaction.java)按模型的上下文窗口和压缩阈值估算空间。需要时，用同一登录和模型分批整理获准的前文，尽量保留近期问答的原文。摘要请求不使用检索或本机工具。摘要未通过检查或无法缩短前文时停止，不用未经核验的摘要继续提问。

- **搜索与来源。** 游戏按发送时本段对话的「自动搜索」开关执行。开启后模型也可以直接回答，聊天无需提交研究任务要求的检索证据。点「来源 N」可查看本轮服务回传并经游戏筛选的公开网址。游戏不从回复正文提取来源，也不把来源列表自动附到下次请求。正文中的链接仍可能随前文发送。原版 Codex 还可能把引用放在最终消息的 `url_citation` 中。只在聊天开启搜索、同一次尝试中检索成功且最终消息编号和正文一致时，才把这些公开链接列为来源。原生重试清空前次记录。论文研究仍按各步骤要求核对网页，聊天里的引用不能替代研究证据。
- **读长回复。** 用滚轮或 `Page Up`、`Page Down` 翻看。向上翻时，[聊天页](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChatTranscript.java)保留阅读位置。滚回末尾或点右下角的向下箭头，页面继续跟随新文字。回复收齐后，点「复制」取得原文，保留公式标记和反斜线。
- **停止回复。** 「收起」后仍会接收回复。「停止」会中断本机等待，已显示的片段只供回看。若输入框里已有下一问，先处理草稿再点「取回问题」。游戏不会自动重发。
- **切换对话或登录。** 各段对话保留自己的模型、推理强度、草稿和历史。调整模型只影响后续发送。切换论文集合、论文或版本不清空聊天。若无法确认当前账号已收到即将附带的全部旧问答，游戏先[展示待发的问答和新消息](manual/desk-and-chat.md#哪些内容会随追问发送)，由玩家点「确认续聊」。
- **账号到限或登录变化。** 游戏暂停受限账号的发送，保留草稿和已完成问答。用量暂停或登录变化前还在等待的回复即使随后到达，也不会加入历史。

## 原版 Codex 如何重试

[游戏启动配置](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)对所有内置 Codex 0.180.0 会话统一使用[原版默认值](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/model-provider-info/src/lib.rs#L75-L77)。聊天、抽卡、论文研究、中文伴读和方案连接测试都采用这组设置。

| 配置 | 作用 |
| --- | --- |
| `request_max_retries=4` | [原版请求策略](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/model-provider-info/src/lib.rs#L514-L520)允许对 HTTP 5xx 和部分传输故障最多重试 4 次，HTTP 429 不在此列 |
| `stream_max_retries=5` | 回复流遇到可恢复的错误时，原版按[流式重试规则](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/responses_retry.rs#L177-L206)处理，流式重试上限设为 5 次 |

[原版的轮次执行代码](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/session/turn.rs#L2123-L2128)可以在同一轮中再次请求模型。两项设置分别作用于不同环节，不能相加得出本轮的 POST 总数。一次 `turn/start` 可能对应多次模型 POST，产生额外用量。重试后不保证从断开的字句接写，也不能保证多次尝试只计费一次。游戏按任务登记的[本机请求数](#本机预算和中断记录)无法反推出实际 POST 次数或费用。

**写稿过程中断怎样保留网页？** 在原版 0.180.0 的[本机回环试验](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexSettledSearchProbeTest.java)中，模型先检索、打开网页、调用本机工具，随后在下一次请求中断流。原版接续时还带着先前的工具结果。旧游戏收到重试信号后清空了所有网页。`c29f55d5e` 起，游戏在同一轮保留先前已核实的网页。网页动作要有相符的服务端状态和界面完成事件，同一工具轮还得有能对上的新增用量回执。

中断前刚打开的网页可能也出现在下次请求中，光凭这个现象不能认定页面已核实。只有工具执行记录、重复用量、没有用量或网页记录冲突时都不能沿用。玩家插话或上下文压缩后重新核对。聊天和抽卡各自的采信条件保持不变。

**每批抽卡只启动一轮。** 原版在当前轮内部重试时，游戏仍等待同一线程、同一轮的结果。收到终止状态、取消或超时后，游戏不再发第二个 `turn/start`，也不另开一批。

## 直连如何接续

**以下是内部开发分支和历史回环记录。** 首版未开放直连推理。[旧版直连抽卡](#直连抽卡如何接续)的重试也只用于内部核对。

**临时 HTTP 5xx 和回复流中断分别计数。** 聊天、抽卡、测试连接、论文讨论、自动研究、独立复核和中文伴读都遵循下表。首次发送不算重试。回传工具结果会发起下一次生成，两项次数都从头计算。每次额外发送都可能消耗方案额度。

| [直连传输层](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponseTransport.java)遇到的情况 | 本轮如何继续 | 等待时间 |
| --- | --- | --- |
| 服务返回可重试的 HTTP 5xx，如临时 503 | 原样重发当前请求体，最多重试 **4 次**。不占流接续次数。若当前请求已带接续材料或工具结果，一并保留 | 优先采用有效的 `Retry-After`。否则依次等待 200、400、800、1,600 毫秒。等待达到或超过流空闲时限就停止 |
| 接收响应头或正文时断线、流停滞、缺少完成事件，或收到可恢复的 [`response.failed`](#十二组原版回环对照) | 每次生成最多接续 **5 次**。每开始一次流接续，HTTP 5xx 的 4 次重试额度重新计算 | 依次等待 250、500、1,000、2,000、4,000 毫秒 |

例如，[本机回环测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponseReceiptTest.java)先收到 4 次 503，第 5 次 POST 显示部分文字后断流。接续又遇到 4 次 503，随后还有 4 次断流，第 14 次 POST 才取得完整答复。全程共 8 次 HTTP 重试和 5 次流接续。只看一个计数无法推算本轮发送总数。

**何时停止。** 等待后[复核本轮授权](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/Advisor.java)。取消、授权失效、HTTP 429、明确的额度或权限拒绝、事件冲突或只收到 `[DONE]` 时停止。检索未核实、答复未通过本机验收也不会触发传输重试。

**传回已有进度。** [接续请求](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponseContinuation.java)保留原任务和已回传的工具结果。若有可用的公开草稿或已完成检索的公开网址，游戏将它们作为临时线索追加到 `input`，请模型按原要求交回完整答复。没有可用进度时沿用原输入。模型可能改写草稿，最终检索证据仍须在恢复后的响应中核验。

**核对完成事件。** 收到并核验完整的 [`response.completed` 事件](https://developers.openai.com/api/docs/guides/streaming-responses)后，游戏结束本次读取，不等 HTTP 连接关闭，也不再处理尾部事件。单独的 `response.output_text.done` 或工具提议不能确认整份答复完成。只有完整响应中的工具调用通过授权和参数检查后才能在本机执行。回传结果途中断线时，游戏复用已有结果，不因重连再次执行该操作。

[ChatGPT 方案的 HTTP 通道](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)使用 `stream=true`、`store=false`。HTTP 重试和流接续都会发起新的 `POST /v1/responses`，无法按事件序号续读原响应。默认沿用客户端请求编号，纳入[本机预算](#本机预算和中断记录)的自动研究和中文伴读每次另取编号。退出游戏后不会在后台重发。

**首版仍独立刷新模型目录。** 游戏使用 `GET /v1/models`，不发起推理。手动刷新和后台轮询都按单次查询计数。临时 HTTP 5xx 最多重试 4 次，传输中断最多重连 5 次。途中重连不会重置 HTTP 重试次数，等待和请求共用[原有的 5 秒时限](../src/test/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponseTransportTimeoutTest.java)。

### 十二组原版回环对照

在 Windows 上使用随包原版 Codex 0.180.0 和游戏直连，分别向本机模拟服务发送合成问题。首个 POST 均返回 HTTP 200 事件流，按表注入错误。若客户端再次请求，第二个 POST 返回成功。两路的错误帧一致，成功帧按各自协议提供完整回答。表中数字包含首次 POST。没有访问真实账号或消耗订阅额度。

| 首次响应中的事件 | 组数 | 原版 POST 数和结果 | 直连 POST 数和结果 |
| --- | ---: | --- | --- |
| `response.failed` 的 `response.error` 分别为 `code=null` 且 `type=invalid_request_error` 并带文字消息、空对象、未知码且 `param` 为对象 | 3 | 各 2 次，成功 | 各 2 次，成功 |
| 顶层 `type=error` 通知含 `error.code=server_error`，随后正常结束但缺完成帧，或正文中途断开 | 2 | 各 2 次，成功 | 各 2 次，成功 |
| 同样的 `server_error` 通知之后，原流继续返回完整答复 | 1 | 1 次，成功 | 1 次，成功 |
| `response.failed` 内含 `response.error.code=server_error`，原流后面仍有完整答复 | 1 | 2 次，成功 | 2 次，成功 |
| `server_is_overloaded` 无等待提示。失败帧后结束、通知后结束、通知后继续返回完整答复 | 3 | 各 1 次，停止 | 各 1 次，停止 |
| `invalid_prompt`。失败帧后结束、通知后继续返回完整答复 | 2 | 各 1 次，停止 | 各 1 次，停止 |

**同一错误码要看事件类型。** 原版分别处理[错误通知](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/codex-api/src/sse/responses.rs#L426-L430)和[失败事件](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/codex-api/src/sse/responses.rs#L491-L495)。像表中 `server_error` 这样不带状态码的[普通通知](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/codex-api/src/sse/responses_error.rs#L32-L52)允许继续读原流。通知本身不触发重发，随后断流或缺少完成事件时才按中断处理。[`response.failed`](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/codex-api/src/sse/responses_error.rs#L55-L93)结束当前流，按 `response.error` 决定是否另发请求。[明确拒绝](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/codex-api/src/error.rs#L140-L256)会停止。直连先核对响应编号、事件序号、状态与错误对象。缺少嵌套错误的失败帧、裸 `error` 对象及 `response.error` 事件均不能触发接续，见[直连回归用例](../src/test/java/com/xenoamess/cyan_potion/laevateinn/inference/ChatTurnsTest.java)。

**仍有差异。** 这 12 组只比较 POST 次数和成败。原版[请求退避带随机浮动](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/codex-client/src/retry.rs#L22-L52)，还可能[从 WebSocket 切到 HTTPS](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/responses_retry.rs#L177-L206)。游戏直连使用 HTTP，连接中断计入流接续。直连还会阻止编号冲突或错误结构不合规的帧触发重试，并按任务核对授权、预算和检索证据。实际等待时长、诊断提示和计费仍可能不同。

### 服务繁忙与等待时间

原版 Codex 0.180.0 的[错误事件解码](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/codex-api/src/sse/responses_error.rs#L25-L93)和[等待时间解析](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/http-client/src/retry_after.rs#L17-L45)给出两种容量错误的接续条件。直连在共享传输层处理，聊天、抽卡和论文工具均适用。

* 仅 `server_is_overloaded` 与 `policy_capacity_unavailable` 采用服务指定的等待时间。失败帧只读 `response.error.headers`，独立错误通知先读 `error.headers`，无有效值再读事件的 `headers`。读取 `Retry-After` 的非负整数秒或 HTTP 日期，过期按零秒。错误文案不决定重连。
* 对这两类错误，流内没有有效提示时停止。Flex 不可用、拒绝、授权失效及额度不足都不会因这个提示多发请求。HTTP 503 先走原有 HTTP 重试。用完后，仅当错误对象里有对应容量码且 HTTP 响应头有合法建议时，才按同轮流接续规则继续。每次接续前再次核对授权。流式草稿和刚才看过的网页仍只作线索。
* 12 月 30 日用随包原版和本机合成服务跑 15 场。两类容量错误提示 1 秒时，第二次 POST 实测相隔 1,007 至 1,021 毫秒。连续繁忙且每次有提示时共 6 次 POST。连续 5 个携带建议的 503 后第 6 次成功，应用只收到 1 次原版重连通知。未用这些数字推断真实订阅的扣量。
* 旧直连把三种服务繁忙都记为 `BUSY`，没有保存原始提示。旧账无法判定某次中断能否按新逻辑继续。不会据此自动重发历史委托。

### 直连抽卡如何接续

内部直连测试模拟一次授权一批，账号、模型、选题方向、目标张数 `count` 和本批请求编号保持不变。模型须重新交回完整的候选清单。游戏只审核最后一份经核验的完整答复，不拼接不同尝试的候选，也不按已显示的候选数扣减目标张数。各次服务端编号见[抽卡回执与恢复条件](access-inventory.md#抽卡请求与恢复边界)。

## 研究请求如何使用代理

[研究设置 → 网络代理](desktop.md#网络代理)在本机玩家档案的 `network/proxy.tsv` 保存连接方式。首次默认跟随系统，也可选择直接连接或手动 HTTP 代理。[NetworkProxy](../src/main/java/com/xenoamess/cyan_potion/laevateinn/network/NetworkProxy.java)只向本次会话的客户端提供路由，不改写系统或全局 JVM 设置。手动地址只接受无凭据的主机和端口，通过 HTTP CONNECT 连接 HTTPS 服务。设置损坏会阻止这些外部请求，其他窗口已改动的设置不能被旧表单直接覆盖。

- **游戏内授权与模型目录。** [Advisor](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/Advisor.java)把同一个选择器交给账号管理和模型目录客户端。内部直连测试也沿用这一设置。保存后从下一次请求生效。跟随系统时，Java 客户端若无法取得有效路由或首选是 SOCKS，就停止请求。系统浏览器自行决定如何联网。[登录回调](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/LoopbackLogin.java)只监听本机 `127.0.0.1`，游戏的回环连接绕过代理。
- **原版 Codex。** 新开的会话通过 [CodexNetwork](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexNetwork.java)固定启动时的路由。跟随系统时启用 `features.respect_system_proxy`，手动模式通过子进程的 `HTTPS_PROXY` 提供代理地址，`NO_PROXY` 排除回环地址。网络代理选择「直接连接」时，关闭系统代理并让所有目的地址绕过代理。[子进程配置](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)不复制宿主的代理环境变量。切换代理不会给 Codex 新增检索、Shell 或文件权限。
- **主笔命令。** 手动 HTTP 代理通过 `http_proxy` 和 `https_proxy` 交给支持这些变量的程序。选择「跟随系统」或「直接连接」时，游戏不给命令设置这两个变量。程序仍可按自己的配置联网。代理设置无法限制脚本向哪些地址发送材料。
- **测试与权限。** [连接测试](../src/main/java/com/xenoamess/cyan_potion/laevateinn/network/NetworkCheck.java)只请求固定的两份公开资源，不跟随重定向，不附带令牌、Cookie 或客户端证书。结果不能验证账号、推理权限或 Codex 进程连通性。游戏 MCP 能用 `press` 打开 `network` 页面，[本机专用控件](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioNetworkTest.java)拒绝远程切换、编辑或发起测试。修改代理也不替代玩家对发送材料的授权。

## 自动研究如何写入论文

1. 在「研究桌 → 研究记录 → 自动研究」核对预览，确认从当前步到本篇上架的委托。新任务按[账号优先级](client.md#多账号与用量恢复)使用首个可用账号。游戏绑定注册账号、当前登录、模型、推理强度、优化目标和稿件版本。调序或禁用不转移已有委托。账号到限或授权失效时停止，不自动换号重发。换号须逐篇重新授权，退出后也须重新授权。
2. [ResearchScheduler](../src/main/java/com/xenoamess/cyan_potion/laevateinn/scheduler/ResearchScheduler.java)按论文预留轮次，同一篇串行处理。[新档默认值](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioSchedule.java)中「并行论文」和「每步轮次」均为「不限」。原来保存的设置继续生效。在「研究设置 → 研究调度」可以调整。每轮可能有多个模型请求，每次发送前另查[本机预算](#本机预算和中断记录)。
3. [ResearchInstructions](../src/main/java/com/xenoamess/cyan_potion/laevateinn/orchestration/ResearchInstructions.java)按步骤和角色读取随游戏提供的 `math_research_public`，组装题面、授权范围内的本版材料和指令。需要独立评审时，先开单独请求，只给冻结稿与复核要求。评审交表后，协调者才收到该份报告。独立性指上下文隔离，不保证评审来自不同模型或不同账号。
4. [ResearchAgent](../src/main/java/com/xenoamess/cyan_potion/laevateinn/researchagent/ResearchAgent.java)为每次自动研究的 Codex 请求绑定当时的登录，同篇主笔在本次授权内可复用兼容会话，独立评审另开请求。同一注册重新登录后，排队中的旧请求不能借新登录发稿。「插入指令」先记入本篇，只有本篇正在运行的主 Codex 会话会尝试通过 `turn/steer` 即时接收。其他情况由下一轮读取。独立复核人不接收插话。依据旧指令或旧稿作答的结果不能直接推进。
5. [ResearchPilot](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)解析主答复、核对独立结论并交给各步验收。游戏依据[本步证据与回复文案](workflow.md)决定推进、继续或停下等待玩家。中断后恢复的是本机研究进度，桌面没有接入 `thread/resume` 自动续接旧会话。原请求是否受理不明时，先在「核对请求」处理，不能直接重发。

**跨账号交接**由[本机交接面板](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioHandoff.java)发起。原版 [App Server](https://learn.chatgpt.com/docs/app-server) 可读回线程或基于旧历史创建分支。游戏为每次委托分配独立的账号目录和请求编号。交接时，用新登录启动新会话，不读取其他账号的数据库、复制 `CODEX_HOME` 或沿用旧的线程标识。 **换号后本篇工作目录仍在，接手的主笔能读取原来留下的资料。** 交接前请核对目录内容。

- 自动研究从已保存的本步进度重建输入。保留已计次数、作者指令和稿件。若本轮含独立复核，接手时按当前规范重新执行。未完成的流式内容不构成审稿或证明证据。
- 只读讨论从内存取得玩家确认的材料、补充说明和可见回复片段，另行预览。确认后重读本步规范。原账号或接手账号仍有同篇未结讨论时不发送。
- 本机确认前后都会复查登录和稿件。绑定按论文更新，启动前失败会尝试还原原关联。已提交但送达不明的请求保留核对入口，不能直接再发。自动化不能操作交接按钮，交接页截图也会遮蔽。

**暂停单篇研究**后，游戏停止派发本篇的新请求。[研究工具](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexResearchTools.java)在执行前和回传前分别检查本轮能否继续。暂停后不再启动新工具，也不再回传结果或错误。已启动的命令结束后保留可共享的本机记录。若本轮已经受理，仍需调用工具或回传结果才能完成，就按中断计一次。

若只有暂停、停止或恢复操作，稿件、原登录和规范仍匹配，已发主请求返回的完整结论可留作核对。快速暂停再恢复也不会自动采纳提案或重新激活旧请求。核对本轮记录后[重新授权](automatic-research.md#受理后中断怎样恢复)才能继续委托。

**账号用量暂停**会阻止原委托继续执行。游戏在确认队列、派发请求和交回答复时核对同一玩家档案中其他窗口记录的暂停状态。派发前首次核对就发现暂停时，游戏不会预留新的本机预算。若模型已完成请求，交回时才发现暂停，保留已取得的实际用量，本轮按受理后中断处理。

## 协调轮怎样使用本机工具

### 主笔的连续工作

**一篇论文一个工作目录。** 主笔在本篇论文目录的 `private/workspace/` 里读写笔记、脚本、下载材料和试算结果。切换步骤、重启游戏或换账号后仍保留这些资料。`request.txt` 由游戏按本轮授权更新，请将要留给下一轮的笔记另存文件。

**不要把密码、访问令牌、私钥或其他凭据放入工作目录。** 文件工具按相对路径操作本篇材料。Shell 以启动游戏的用户身份运行，能按系统权限读写其他论文、个人目录等位置，也能把读到的内容直接发往外站。工具回传检查只处理交给模型的结果，无法拦截脚本自己的网络请求。

从 `aa11ae5bd` 起，[原版 Codex 通道](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProvider.java)在同篇、同一授权内为带研究工具的阶段交付保留主笔线程。模型、推理强度、搜索、证明清单模式和工具定义兼容时，新一轮用 `turn/start` 接着工作。新指令和工具授权按本轮绑定，插话、用量和受理状态按请求编号核对。主笔仍可能看到本次委托此前的内容和工具返回。当前稿件、工具读到的文件和本机验证结果优先于旧对话。

主笔和独立复核的原生会话都随[本篇工程](paper-project.md)归档，各自使用独立线程。独立盲审不能继承主笔对话或工具权限。撤销授权、网络设置变化、换号、结束委托或退出都会阻断旧线程的使用。下次获准后从本机稿件、本篇工作目录、[阶段历史](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/StageHistory.java)及回执继续。游戏没有给整篇论文永久绑定一个远端线程编号。随包原版加本机模拟服务核对了两轮对话、工具换绑和轮间盲审隔离，详见[主笔测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProviderTest.java)。

**单篇委托、批量委托和交接研究都要先核对授权。** 协调者负责本轮的研究及修订。原版 Codex 通过游戏提供以下工具。独立审稿、补审、盲核、独立复核、选题抽卡、聊天和手动论文讨论不获得这组工具。是否需要公开检索另由任务决定。

| 工具 | 可操作的范围 | 发回模型的内容 |
| --- | --- | --- |
| `read_file` | 读取本篇工作目录内的 UTF-8 文件，可按位置分段。本轮材料在 `request.txt` | 所读片段或访问失败提示 |
| `read_files` | 一次读取多份文件或多个片段，各项沿用 `read_file` 参数 | 按请求顺序返回字符串数组。每项每页最多 12,288 个 Unicode 码点，单独给出续读位置。若单项或拼接内容未通过外发检查，整批不回传原文。超出本机传输缓冲时提示分批读取 |
| `write_file` | 在本篇工作目录中创建或替换 UTF-8 文件 | 写入结果或失败提示 |
| `apply_patch` | 一次新增或按唯一上下文修改多份文件，每个路径出现一次，不移动或删除 | 全批应用成功或未应用提示 |
| `list_files` | 查看本篇工作目录内可访问的文件 | 相对路径及截断提示 |
| `search_files` | 按字面量查找文本 | 路径、行号和匹配片段 |
| `run_shell` | 在本篇工作目录以启动游戏的用户身份运行命令，Windows 使用 `cmd.exe`，Linux 使用 `/bin/sh` | 等待结束后返回退出码、输出及可能的截断标记。无法运行时返回提示 |
| `run_experiment` | 第 4 步主笔提交计算实验，命令沿用主笔权限 | 完整的命令、指定脚本、输出与退出码可供独立复核，记入本篇研究记录。非零退出码也可留作失败证据 |

**审稿和补审另有一项只读工具。** 第 5 步审稿和第 6 步补审时，主笔与独立审稿人可用 `research_tools.read_evidence` 分页核对同版正文、带物理页码的 PDF 文字层和构建摘要。文字层无法确认视觉版面。有同版 Lean 核验记录时另附结论映射、题面、解答和执行记录。这个只读接口不能更改冻结材料。独立审稿人只能使用这一项本机工具，不接触主笔工作区或历史。主笔的按需检索不能替代独立审稿人的检索记录。

[PaperWorkspace](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/PaperWorkspace.java)按本轮授权准备文件和工具。第 4 至 6 步续做时，游戏在主笔的 `request.txt` 中写入当前材料和本篇同一步、同账号、同通道的[获准历史](automatic-research.md#莱雯婷怎样找到上次的诊断)，包括第 5 步主笔修稿反馈和实际取得的公开检索来源。游戏从本地记录边界计算最近一轮的起点，以 Unicode 码点给出 `offset`。模型可直接跳到最近的答复和核验意见，再查阅相关旧记录，无须为了翻完旧页而消耗一轮。核定全文仍需核对当前稿件及本步要求的全部证据。第 4、6 步的最终独立复核只取当前版全文、本轮主笔原答和程序原始证据，分别附同版证明或本轮盲核原答。

命令产生的文件不会整目录合并到论文库。游戏另行检查候选材料，命令成功也不能代替正式的编译、证明重放或引用核验。请勿向模型提供个人信息或无权外发的材料。

- **原版 Codex** 通过[动态工具](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexResearchTools.java)在 `thread/start` 注册 `research_tools`，游戏处理 `item/tool/call`，在授权仍允许继续时回传结果。App Server 自带的 Shell 和统一执行仍关闭。原版工具的对照见[工具差异](codex-tool-parity.md)。
- **内部 Responses 直连** 通过[函数调用](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesClient.java)使用同一组工具。游戏把工具结果作为 `function_call_output` 放在后续请求中发送给模型。

### 协调轮的进程工具

`run_shell({command})` 启动后关闭标准输入，等命令结束再一次返回结果。需要查看运行中的输出、追加输入或主动停止时，主笔可按下表操作。命令由游戏启动，App Server 原生 Shell 和 `unified_exec` 仍关闭。

| 调用 | 用法 |
| --- | --- |
| `exec_command({cmd,yield_time_ms})` | 在本篇工作目录执行 `cmd` 中的命令。返回 `session_id=…` 时，保留该编号继续读写。返回 `exit=…` 时，命令已结束，等号后为退出码。 |
| `write_stdin({session_id,chars,yield_time_ms,end_input})` | 按原样写入 UTF-8 文本 `chars`，需自行加换行。传 `chars=""` 可轮询。`end_input` 可传布尔值或 `null`。仅 `true` 会在写完后关闭输入。关闭后仍可用空串轮询。 |
| `stop_command({session_id})` | 停止命令及其子进程，回收后返回 `stopped`，丢弃未取出的输出。要保留最后的结果，请先关闭输入并轮询到 `exit`。 |

**`run_shell` 和 `exec_command` 均已取消旧版 120 秒时限。** `yield_time_ms` 只控制这次等候输出的时间，可传非负整数或 `null`。传 `null` 时启动默认等 10 秒，续写或轮询默认等 1 秒。等待结束后命令可以继续运行，输出被截断时标记 `truncated`。

主笔命令的代理选择见[研究请求如何使用代理](#研究请求如何使用代理)。命令通过普通管道收发，不分配伪终端（PTY）。运行中只回传通过外发检查的新增完整行。若程序只打印了半行提示，轮询时可能暂时看不到。没有换行符的末行在退出时检查后返回，截断留下的残片不会发出。命中隐私检查后，该命令后续输出也会被拦下。

同一篇论文的主笔一次只运行一条命令。读到 `exit` 或停止命令后，才能再用本篇的文件工具或启动下一条命令。游戏收取草稿前会先关闭未结束的命令。撤销授权时，即使主笔不再轮询，游戏也会终止进程树。主笔可沿用对话线程，`session_id` 仅在当前协调请求、账号和稿件版次内有效。独立审稿、补审、盲核、独立复核和聊天均无 Shell。正式核验由游戏在隔离的离线环境执行固定命令。

[Windows 普通用户会话测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsAuthorSessionTest.java)覆盖按名称及绝对路径调用 `cmd`、Git、Python 和 PowerShell，以及关闭后保留文件、撤销授权时回收进程。[旧版双路联测](codex-tool-parity.md#工作副本中的进程工具)使用 AppContainer 和本机模拟服务，不能用来判断当前主笔的文件及网络权限。

## 本机预算和中断记录

[StudioBudget](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioBudget.java)在每次自动研究或中文伴读调用前检查全室和本篇的同时请求数、累计请求数、活跃时间。研究主请求、独立复核和每段翻译分别计数，两个范围都允许才能发出。每个范围按本机请求区间合计活跃时长，重叠时间只计一次。手动讨论、抽题、本机编译和证明不占这份预算。

[BudgetLog](../src/main/java/com/xenoamess/cyan_potion/laevateinn/budget/BudgetLog.java)把限额和请求记录保存到玩家档案 `research-budget/requests.bin`。调用前先记为结果未知，结束时再写入结果。已登记的未受理、失败或未知请求仍占累计预算。中途退出只计到最后一次保存的时间，重启不清空用量。记录不可安全读写或其他窗口持有写锁时，停止新的派发。

原版 Codex 的内部重试与工具往返由随包客户端管理，不另占本机请求次数。

**内部直连与旧账目。** 在直连的自动研究和中文伴读中，[直连适配器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResponsesResearchProvider.java)把预算记录的随机请求编号写入对应 POST 的 `X-Client-Request-Id`。主请求、独立复核、每段翻译、回传工具结果、HTTP 重试和流接续的每次发送，都要先核对授权和预算，分别取号、单独记账。工具回传和这两种重试不另占步骤轮次。编号仅供排查，不能据此找回响应或授权重发。旧版记录保留原编号。

**内部直连在 HTTP 重试或流接续前先结算上一笔。** [StudioToolPosts](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioToolPosts.java)把已确认受理后中断的请求记为失败，无法确认受理的记为结果未知。后一次发送成功不会改写前一笔。若本机预算不允许再次派发，游戏停止接续。

| 自动研究中断位置 | 工作流如何记录 |
| --- | --- |
| 首次调用就因预算或记录问题被拦下 | 未受理，释放预留轮次，等待玩家处理 |
| 已收到独立报告，随后协调者调用被拦下 | 受理后中断，消耗一轮。独立报告不能单独推进 |
| 已发出，无法确定服务是否受理 | 保留待核对请求。预算账中的「结果未知」不足以确定是否受理，须另行核对工作流记录 |

从 `112cc4ea4` 起，直连研究的重连记录会注明前一笔请求。回传工具结果另计，不标成重连。链上已有受理记录时不能手动释放该轮名额。没有受理回执的尝试仍显示未知，旧记录不会凭时间相邻补链。首次写入关联会将该预算档案升至 V2，旧版程序无法读取升级后的账本。回滚前保留对应版本的档案备份。

达到上限会拦住后续调用。Codex 完成等待按获准的剩余活跃时间计算。运行中的请求可能跨过上限。内部直连测试在发送前检查剩余时间，成功的请求按实际返回值记录输入与输出 token。原版 Codex 依本轮会话、轮次和用量事件核对实际增量，不能确认的计数保留为未知。到「更多功能 → 研究状态」查看[用量记录和预算设置](automatic-research.md#给自动研究设置本机预算)。本机次数不能用来推算订阅余额。

### 中文伴读怎样计次和停止

在「更多功能 → 研究状态 → 研究预算」设限。先从书架打开论文，即可设置本篇额度，**导入 PDF 也可单独设限**。同一论文编号的各版本共用额度。没打开论文时只能改全室限额。「用量记录」按全室或当前论文列出最近 20 次请求，翻译标为「中文伴读」。离线重读、手动修订、在首次用量提醒时取消都不计次。

**按所选范围逐段派发。** [伴读通道](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioReadingChannel.java)按段落顺序逐段申请预算，不提前占完整批次的额度。每段首次发送和主动重译分别计次。例如全室仅剩 2 次，前两段分别派发后，第三段需等预算调整后重新启动翻译。原版 Codex 的[单轮内部重试](#原版-codex-如何重试)仍可能额外消耗方案用量。

**只处理本次选定的原文。** [伴读程序](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioReading.java)在发送前复核 PDF 摘要，只发送本次准备的原文。每段发送前和保存前都会检查阅读位置及 PDF、`paper.json` 的文件标识、大小和修改时间。论文、账号授权及关联、模型、推理强度、通道、代理或预算设置变化时，本次操作可能停止。若收到回复后复查授权失败，本段不采用，已登记的用量保留。

**中断后先核对。** 翻译期间点「取消」或按 `Esc`，游戏会尝试中断当前请求并停止后续发送，已保存的段落保留。本轮结束后若送达不明，游戏不会自动重发，请先核对账号用量。继续前检查尚未保存的段落，再点「翻译全文」，避免重复消耗。

**收到回复不保证译注已保存。** [本机提取](../src/main/java/com/xenoamess/cyan_potion/laevateinn/sources/ReadingPassages.java)最多处理 2,000 段，每段原文最多 1,600 个 UTF-16 代码单元。[译文与讲解](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioTranslation.java)必须同时返回。译文、讲解和修订已取消固定字数上限，本版译注档案按实际可用内存读写。回复格式错误、可用内存不足或同一段已在其他窗口更新时，保存会停止。请以伴读页的已保存段数为准，并回原页核对公式、量词和引文。

## 本机能执行什么

- **写稿和归档**由 [Notebook](../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/Notebook.java)管理。游戏把英文段落、分节和允许的数学表达式转换为[固定 TeX 稿件](../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/ArticleSource.java)，调用[本机 pdfLaTeX](../src/main/java/com/xenoamess/cyan_potion/laevateinn/texbuild/TexCompiler.java)，关闭 Shell escape，保存构建结果和本篇本地 Git 记录。工作目录里的 Shell 实验不会改变正式稿件的构建方式。
- **第 4 步生成候选。** [ProofStage](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofStage.java)在源码模式下接收与正文行号对应的 `claims`，从本篇工作目录读取 `lean/Challenge.lean` 和 `lean/Solution.lean`。证明写在 Lean 文件中。完整清单可以直接填在答复中，也可分轮写进 `lean/claims.json`，最后用 `@lean/claims.json` 选用。若本轮取得非空源码或结论清单草稿，[ProofScratch](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/ProofScratch.java)可在玩家档案中暂存。后续获授权的同账号、同通道、同篇同版协调轮能从工作目录读取并续写。第 5 或第 6 步换稿后，[RevisionProof](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/RevisionProof.java)核对紧邻上版的第 4 步通过记录及同账号、同通道的独立复核请求，再供主笔[参考上版草稿](delivery/04-proof.md#改稿后怎样复用证明)。原账号触限时，玩家也可在[交接研究](automatic-research.md#账号用量暂停后怎样继续同一篇论文)预览并选择附带本版草稿。新账号已有草稿时不覆盖。这里的交接选项只管游戏暂存的草稿，本篇工作目录里的文件仍对接手主笔可见。游戏核对两份文件的声明及清单对应关系，通过后把未验证的候选保存到本篇 Git。游戏只自动启用当前玩家档案、论文库和稿件对应的完整候选。手动启用、玩家标注、原件改动或来源冲突时，保留原件，按[人工接管说明](claims-desktop.md#更换证明候选)核对。
- **旧版结构化候选的分批续写。** 此段只适用于使用 `declarations` 或 `proofBatch` 的旧格式。已有未核定候选且预留版本与规则相符时，下一轮把清单码、起始序号、原文和证明位置发给模型。未写项和遗漏提示优先，余量内再列最近暂存项的正文位置。续写优先提交空 `claims` 和 `proofBatch`，后者只含 `key`、`start` 和连续的 `items`。每项只接收 `statement`、`proof`，声明名从本机清单按顺序补入。如果起点的推导仍有缺口，协议允许在 `INCOMPLETE` 下用正确的清单码和起点提交空 `items` 并说明缺口。此时不写暂存、不签发凭据，下轮仍从同一项开始。提交非空证明也仅代表候选，语法检查无法判断推导是否已经闭合。模型看不到本机保存的证明和标注。主程序按完整目标排序检查本轮与前段，拒绝跳号、覆盖和混交。分批草稿只存入本机 `proof-batches`，按论文库、论文、版本、规范和清单内容隔离，重开时重新检查。仅玩家可在[校对暂存](claims-desktop.md#校对暂存的证明)修改单项证明，更新前核对当前工作流、原始清单和已读前段。修改清单或前段命题要重交完整 `claims` 和 `declarations`。非末批若有某一项的声明或证明超出受限语法，本机重新检查并暂存它之前连续合格的部分。进度与首个错误位置一起记入本地报告，下轮优先补这一项。清单码、起点、格式或编号引用出错时整批拒绝。末批按整批核对，缺少全文完成语义或未通过整份检查时保留此前的进度，重交末段。
- **正式核验。** 实际通过须用[匹配的本机工具链](local-proof-checks.md)重放 Lean 与 Comparator。正式核验使用独立的离线隔离环境，Windows 原生路径也在 AppContainer 中执行，不沿用主笔的命令进程和可写编译产物。还须回读本版自动候选或人工核定记录、清单和规范，核对逐项目标的交集，再由独立模型对照全文、协调答复、证明和执行证据。可修正的问题退回第 4 步续做。
- **第 5、6 步修订。** [ReviewStage](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReviewStage.java)使用[内置 Java 评分器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/review/ReviewScorer.java)核对原始评分脚本的摘要和量表，再复算综合分。两步只有协调者可以随修订稿附 `proofDraft`。新版编译和回读成功后，再核对第 4 步规范摘要、修订稿行号和全部声明。除旧档已跳过形式化的情形，修稿后会回第 4 步重新核验全文，取得独立复核意见再回原步骤。协调者修稿和补验分别计入各步轮次。末轮正式改稿且须补验时按[续组条件](automatic-research.md#第-56-步修稿后怎样继续)处理。旧分数不能计入新版的两轮独立审稿。
- **本机发现换版。** 手动保存不调用模型。第 5、6 步就绪后，[ResearchRun.reproveIfChanged](../src/main/java/com/xenoamess/cyan_potion/laevateinn/workflow/ResearchRun.java)比对当前稿和本题最近一次通过第 4 步的稿件。继续委托时，[ResearchPilot](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)若发现换版，会在派发前记下换版和返回步骤。该记录不占轮次，也不生成审稿表或引用核验表。补验通过后，原步骤从本组最后一次已结算的轮次之后继续。
- **第 6 步复核。** [ReferenceStage](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceStage.java)需要补审时按第 5 步的两种角色重读规范，占用第 6 步轮次。审稿依据齐备或已明确跳过审稿后，再全量初核、独立盲核和裁决。短引须在本版[已登记的来源 PDF](sources-desktop.md)中核对。若核验失败且能读出书目，[本机来源检查](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceStageSources.java)按书目编号查登记、权限、原件版本、文字层和歧义。查出缺件时暂停，不把本机路径或原文片段带进操作提示。材料可读取仍需逐条核实引文。
- **委托范围**不包含直接修改原项目、加载玩家的 MCP 或插件、Palomar 官方核验、投稿、付款或公开预印本。普通用户命令仍有可能改动目录外文件，详见[命令权限与验收](codex-isolation.md#游戏如何运行研究命令)。

## 从记录查明停下的原因

自动研究进度和判定保存在本篇 `research/workflow/state.json`。模型交回的 `gaps` 排在前面，调度器追加本地核验缺口，并在 [StepReport](../src/main/java/com/xenoamess/cyan_potion/laevateinn/workflow/StepReport.java) 中记录末尾的本机条数 `localGapCount`。旧记录未标明来源时不推断。[研究决策](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioReview.java)和[研究历程](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioTimeline.java)仅将可识别的本机诊断转为具体操作提示。预算、拒绝与中断提示只核对本次新增的已知原因，避免把历史待办或模型原话当作本次系统故障。

自动启用记录、人工核定清单和来源登记在玩家档案中，实际重放记录、独立审稿、引用审计分别存于本篇 `research/proofs/`、`research/reviews/`、`references/`。回执须与当次会话、稿件和材料相符。保留[论文集合和玩家档案](manual/storage-map.md)才能完整核对。

## 当前验证和启用条件

当前只接受 [Codex CLI 0.180.0 正式版](https://github.com/openai/codex/releases/tag/rust-v0.180.0)。[CodexAppServer.REQUIRED_VERSION](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java) 统一指定版本。按[协议](https://learn.chatgpt.com/docs/app-server)使用本机标准输入输出 JSONL，不开放监听端口。相关说明见[订阅工具限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)。

- **手动 Codex 讨论发送前**，桌面先检查同一注册账号和论文是否有待核对记录。玩家确认后，[核对游戏内程序路径与 SHA-256](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexRuntime.java)，通过后才加锁、[重查并登记请求](../src/main/java/com/xenoamess/cyan_potion/laevateinn/dispatch/DiscussionLedger.java)。锁只保护记录更新。随后不带令牌运行 `--version`，再检查 `initialize` 返回的应用名、版本和 `config/read` 回读的配置。检查失败即停止。登记后未收齐结果的请求可能仍需人工核对。
- **使用 Codex 讨论时**，「插话」仅补充当前轮，送达不保证采纳。发送稿件或插话前会重新核对原登录和其他窗口记录的用量暂停状态。点「取消」会尝试中断当前轮并关闭本机进程。若插话还在等待确认，游戏直接关闭该进程，无法确认服务端是否已中断。取消或断线留下的片段只能预览。若重新打开讨论时提示上轮送达不明，按[桌面说明](desktop.md)填写 `已核对` 只会解除该讨论的阻塞，不影响自动研究的请求记录。
- **采纳手动讨论的草稿。** 只有从最新可编辑笔记发起并收到完整回信，才能点「核对英文草稿」。玩家编辑确认时[复查稿件和研究记录](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProposal.java)，通过后另存新版本，阶段不变。

**所有线程都保留本机记录。** [CodexAppServer](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java) 在每次 `thread/start` 显式传 `ephemeral=false`。返回的 `thread.ephemeral` 必须是布尔值 `false`，缺失、类型错误或值不符时停止，不发送 `turn/start`。`cli_auth_credentials_store='ephemeral'` 只控制登录凭据，保持原设置。各类会话的保存位置见[真实请求的边界](codex-isolation.md#真实请求的边界)。

**每轮的模型和工具。** 对带有本轮指令的会话，游戏在隔离的 `CODEX_HOME` 创建只含所选模型的[临时目录文件](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexModelCatalog.java)，在 `thread/start` 返回或报错后清理。`tool_mode=direct` 控制原版 Codex 怎样描述工具，推理仍由原版 Codex 执行。是否允许托管搜索另按本轮授权决定。

12 月 28 日在 Windows 用原版 0.180.0 连接本机合成服务。未指定上述模型配置时，关闭检索的 Astra 聊天也出现了额外开发工具说明。修复后，[原生请求测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexRoundProbeTest.java)核对 `gpt-6-astra` 和 `gpt-6.3-astra` 只收到本轮指令和确认的输入。独立五轮聊天核对了前文、草稿、切段、换号取消与「仅发本条」。原版仍会列出提问工具，客户端拒绝此调用。开启检索的对照轮保留 `web_search`。

**本机核对范围。** [配置测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexSearchConfigTest.java)核对 `web_search` 与功能开关是否符合本次授权。允许检索时只接受 `live`，其余请求须为 `disabled`，均拒绝 `cached`。[检索协议测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexWebSearchProbeTest.java)给原版进程提供本机合成响应，用于检查公开页面事件能否成为证据。[目录隔离测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexHomeIsolationProbeTest.java)核对合成的个人配置、缓存、请求目录和进程退出。以上均不能证明真实订阅可用或检索覆盖完整。

以下为 2026 年 12 月 27 日 Windows x64 无账号验证记录，其中的握手使用禁用检索的配置。

- 从上述官方发行页下载 `codex-package-x86_64-pc-windows-msvc.tar.gz`，核对压缩包与解包后 `bin/codex.exe` 的 SHA-256，均与发行记录一致。主程序摘要为 `1ced3037c27ab68bd7e53e7ef5801293fea743ec7474b6318d2788c8d0bbf9a2`。验证使用隔离副本，未替换系统安装。
- Java 适配器用独立的 `CODEX_HOME`、空工作目录和占位令牌完成 `initialize`、`initialized` 和 `config/read`。配置回读显示只读模式、Shell 和网络搜索等工具关闭、`shell_environment_policy.inherit=none`。真实工具及其后代进程能否接触令牌仍[待隔离验证](codex-isolation.md)。未登录真实账号，未发送推理请求。
- 用该版本的 `app-server generate-json-schema` 生成完整协议和 v2 两份快照，核对线程、轮次、流式事件和审批的字段。[原生验收测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServerProbeTest.java)校验两份快照的摘要。运行本模块测试时加 `-Dlaevateinn.codex.executable=<已校验的原生程序绝对路径>` 即可复验。默认测试只使用模拟消息，覆盖版本拒绝、插话、中断、恢复、拒绝审批和未完成回复处理。升级前先审核协议差异，再更新版本常量与测试快照。

同一台 Windows 机器上的 8 个独立 App Server 完成并发握手和配置回读，结束后没有观测到残留的 Codex 子进程。另用 60 篇合成论文验证调度器，设置并发上限为 8 和 60 时分别观测到 8 和 60 个模拟请求同时执行。两项测试均未消耗推理额度。

要复验[八路并发握手](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexParallelProbeTest.java)，运行本模块 JUnit 测试时同时传入 `-Dlaevateinn.codex.parallel=true` 和 `-Dlaevateinn.codex.executable=<已校验的原生程序绝对路径>`。缺少任一参数时跳过此项。测试要求八路调用时间重叠，采样到至少两个并发 Codex 进程，并检查独立目录及进程回收。本机记录的进程采样峰值为 8。采样也可能包括短暂运行的 `--version` 进程，不能据此推算并发推理数。

**上述检查针对 App Server 原生配置。** 原生 Shell、MCP 和插件仍关闭。自动研究的动态工具由游戏以当前用户权限运行主笔命令。服务端网页检索与本机工具分开授权。上述 Windows 实例的 `notConfigured`、线程的 `read-only` 和审批策略 `never` 都不限制游戏启动的主笔命令。进程、文件、网络和凭据的复核范围见[隔离验收清单](codex-isolation.md)。

首版仅按 Codex 路径进行真实订阅验收。双通道正式对照延期，过往[同题实测](harness-comparison.md)保留供核对。Linux 桌面和完整证明环境仍待实机验收。还须用隔离样稿和测试账号验证完整推理、断线恢复和令牌更新。并行写同名文件时取消甲篇应不影响乙篇，重启后不应重复执行。App Server 原生工具、游戏主笔命令与离线正式核验需分别验收。
