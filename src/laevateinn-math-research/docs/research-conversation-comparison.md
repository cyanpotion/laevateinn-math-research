# 在研究中和莱雯婷说话

**0.1.0 发布后更新。** 以下原版对照中的旧行为以 0.1.0 为界。新版在工作区长命令和长轮询中收到同轮回执就交回会话编号。第 1 到 7 步用生效的研究要求数量校验派发，旧档指令保持原义。玩家聊天、附件和排队不增加该数量。主笔通过 reply_to_player 按消息编号公开回答，只有本篇待答消息可以关联回复。独审不接收这些对话。研究摘要不会自动认领提问。确认持续性变更前，玩家可核对引用原话、前后条件和范围。采用后重新核对旧条件下的在途提案。游戏目前采用逐项确认，尚未实现自动判定受影响的最小证据集合。未答的消息留给后续主笔。若本篇已经结束，不会仅因留言再开研究请求。

2027 年 1 月 1 日 · [原版 Codex 对照清单](codex-differences.md) · [研究桌现行操作](research-desk.md) · [自动研究原则](design.md#自动研究的核心原则)

**建议保留一个可以随意说话的输入框。** 玩家问进度、提猜想、打招呼、要求改稿，甚至在一句话里做几件事，都能直接说。发送方式只决定消息何时交给主笔。研究要求是否变化，要看玩家实际要求和当前任务有什么差别。下表记录 0.1.0 的行为与设计依据，文末保留当时的方案。当前版本的操作和剩余差异见[对照清单](codex-differences.md)。

## 为什么问了进度却没收到回复

1. **命令执行期间没有新输出。** 窗口仍能响应输入。「本轮已送达」只表示 Codex 接收了消息。
2. **接收消息和生成回答有时间差。** 游戏调用 `turn/steer` 后收到目标轮次的确认。此时 [CodexResearchTools](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexResearchTools.java#L238-L255) 还在等游戏工具。主笔的 [run_shell](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WorkspaceCommands.java#L258-L279) 每次读一段输出，再在内部继续读到退出。模型一直取不到这次工具结果，玩家也看不到下一段回复。
3. **结算还有第二个问题。** 研究桌把这句话登记成了新指令。即便模型同轮收到问题并正常交稿，游戏也可能拒绝沿用本轮成果。这条判定在结算时发生，不能解释之前已经持续一小时以上的命令等待。

### 如何回归这条路径

Windows CI 安装并校验与游戏相同的 Codex，使用临时档案、合成账号和本机模拟响应。`SinglePaperSteeringJourneyTest.aProgressQuestionIsAnsweredBeforeTheOriginalSilentCommandIsReleased` 用文件信号让一条命令等待。通过研究桌输入「当前进展如何了」后，测试要求同一轮拿到消息编号和进程编号，答复出现在对话中，且生效要求数量不变。此后才允许命令退出，再续读退出状态与输出，核对只启动过一次、只记一张请求回执。这条测试验证消息通路和执行顺序，在线答复的内容与耗时仍取决于模型和网络。

## 同一句话在三个系统里怎样走

按本机安装的 Paseo 0.22.4 对照[上游同版源码](https://github.com/getpaseo/paseo/tree/v0.22.4)，按游戏随包版本对照 [Codex 0.180.0](https://github.com/openai/codex/releases/tag/rust-v0.180.0)。Paseo 可连接不同版本的 Codex。这里核对的是两边的接口和默认行为，玩家的快捷键、所选模式和实际连接的服务端可能不同。

| 场景 | Codex 原版 | Paseo 接 Codex | 游戏 0.1.0 |
| --- | --- | --- | --- |
| 在原对话按 Enter | 终端默认向活动轮发送 `turn/steer`，空闲时可开新轮 | 默认「引导」，用线程和目标轮次投递，校验回执 | 研究桌先写入 `INSTRUCT`。有匹配的在途主笔才尝试同轮送达。独审不接受插话 |
| 想下轮再说 | 终端默认 Tab 排队 | 默认 Ctrl+Enter 排队。队列存盘，可撤回或提前发送。停止后可保留队列 | 研究桌有待送达的指令，缺少显式的逐条消息队列。现有「研究队列」排的是论文 |
| 想打断当前工作 | 中断与插话是不同操作 | 可以把默认发送改为「中断」。替换轮次时另行清理被中断轮次的已知终端 | 暂停研究会停止后续派发，在途任务还需结算。与停止一条命令、中断后立即处理新话有区别 |
| 插话时正在生成文字 | 可提前结束旧输出，同轮带上新输入继续生成 | 沿用 Codex 的处理，按消息编号和事件更新界面 | 同轮插话和公开进度已有实现，研究结果还要交结构化回执。收到同轮投递确认不足以点亮「已回应」 |
| 插话时正在运行命令 | 原生交互命令可返回进程编号。代码模式可让出前台等待。直接调用外部工具仍需取得结果 | 读取原生进程和输出事件，成功插话本身不会杀进程，也不能使任意外部工具自动变为异步 | 原生 Shell、统一执行和代码模式关闭。游戏的 `exec_command`、试编能返回编号，持久目录下的 `run_shell` 及显式实验仍可能久等 |
| 当前轮结束或不能接收 | 终端区分无活动轮、轮次变化和不支持插话 | 明确不可插话且允许替换时可中断并另起一轮。无法确认是否已接收的错误另行处理 | 按本篇记录和主笔回执显示待送达或待核对。对有副作用的研究要保留防重复执行机制 |
| 消息与回复怎样关联 | 支持客户端消息编号，轮次编号标识一次运行 | 传入消息编号并关联回显，同轮多句话可以分别定位 | 本地插话有独立编号，发给 Codex 时只带目标线程、轮次和内容。后续一份摘要可同时被多条插话链接 |
| 重开后从哪里接着读 | 支持恢复已有线程 | 可恢复原生线程，另行恢复队列和发送状态 | 同一委托的主笔可复用兼容的活跃线程。重开要核对本篇授权、历史、文件和在途回执，独审有单独上下文 |
| 命令权限 | 由启动配置、沙盒和审批决定 | 可选择只读、工作区写入等模式 | 原生线程按只读启动，主笔的游戏工具却可用当前系统用户权限执行。直接打开原生工具会改变权限、记录和实验收集路径 |
| 新开独立对话 | 可以另开会话 | 新建会话和在原会话插话是两个入口 | 普通聊天能并行开多段，同段生成时只能先写草稿。「单独讲解」不改变研究，也不等于询问正在运行的主笔 |
| 一句话对已有工作的影响 | 消息进入模型上下文，协议不会替论文设置失效规则 | 处理消息投递、进程和历史，没有论文审稿判定 | 新消息条数参与工作流有效性、复用和重试判定，影响超出聊天本身 |

### 原版与 Paseo 的源码依据

- Codex 终端的[快捷键](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/tui/src/keymap.rs#L2136-L2137)和[活动轮派发](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/tui/src/app_server_session/user_message_submission.rs#L217-L270)区分发送和排队。App Server [核对目标轮次](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/request_processors/turn_processor.rs#L1366-L1394)，核心将[输入加入本轮并返回编号](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/session/turn_input.rs#L1223-L1250)。
- 原生 `exec_command` 的[默认等待](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/handlers/unified_exec.rs#L114-L120)是 10 秒。[交互执行与等待完成](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/unified_exec/process_manager.rs#L745-L783)走不同分支，仍活跃的交互命令可[返回会话编号](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/context.rs#L629-L635)。这段等待不限制进程总时长，也不保证 10 秒内收到回答。
- `instant_interrupt` 在该标签中[默认开启](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/features/src/lib.rs#L1616-L1622)。对照两组官方测试，[代码模式在插话时让出等待，保留后台任务](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/tests/suite/pending_input.rs#L2182-L2367)，[直接动态工具保留真实返回值和多条插话](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/tests/suite/pending_input.rs#L2077-L2175)。后者仍要[等待在途工具返回](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/session/turn.rs#L4165-L4181)。
- Paseo 的[发送默认值](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/app/src/hooks/use-settings/storage.ts#L163-L191)、[发送与排队](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/app/src/composer/input/state.ts#L136-L155)、[持久队列测试](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/server/src/server/agent/agent-messages/durability.test.ts#L251-L398)和[消息派发](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/server/src/server/agent/agent-manager.ts#L5980-L6047)解释了三种发送方式。Codex 适配器会[核对插话回执](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/server/src/server/agent/providers/codex-app-server-agent.ts#L5383-L5440)，区分[明确拒绝和未知结果](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/server/src/server/agent/providers/codex-app-server-agent.ts#L1076-L1092)，在中断时[按本轮进程编号清理](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/server/src/server/agent/providers/codex-app-server-agent.ts#L6370-L6403)。

- 多条插话可对照 Paseo [回显关联](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/server/src/server/agent/providers/codex-app-server-agent.ts#L8548-L8564)和游戏 [CodexAppServer.steer](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java#L407-L428)。恢复与权限分别见 Paseo [线程恢复](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/server/src/server/agent/providers/codex-app-server-agent.ts#L4876-L4910)、[权限模式](https://github.com/getpaseo/paseo/blob/v0.22.4/packages/server/src/server/agent/providers/codex-app-server-agent.ts#L392-L412)和游戏[主笔复用条件](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProvider.java#L316-L361)、[命令权限](research-command-permissions.md)。

## 游戏为什么会把询问当成改题

最早的 `64bb73c1f` 在流程测试中用「改变假设」防止旧证明直接过关。`31a284395` 后来增加逐条送达回执，`ccddd32bd` 把实时插话接入研究桌。研究桌沿用了早期修改要求的入口，缺少独立的对话记录与变更判定。旧保护有实际用途，但消息数量不能证明假设改变了。

| 0.1.0 的入口 | 影响 | 改造要点 |
| --- | --- | --- |
| [ResearchSession.sendInstruction](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResearchSession.java#L2384-L2416) → [ResearchPilot.instruct](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java#L591-L605) → [StudioChannel.steer](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java#L1077-L1096) | 先记新指令，再尝试同轮发送，即使暂时没有主笔也已改变记录 | 消息先入本篇对话，沿用原文、附件归属、同轮顺序和请求核对 |
| [ResearchInstructions](../src/main/java/com/xenoamess/cyan_potion/laevateinn/orchestration/ResearchInstructions.java#L389-L406) 与 [StudioInstructions](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioInstructions.java#L58-L80) | 本目标下的插话作为补充指令进入后续主笔材料。回应链接看后续协调答复，不能证明某句已回答 | 把对话历史、正在执行的要求、逐条答复引用分开 |
| [ResearchRun.finish](../src/main/java/com/xenoamess/cyan_potion/laevateinn/workflow/ResearchRun.java#L584-L599) 与 [ProofStage](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofStage.java#L580-L588) | 在途指令数变化就可能挡住正式核验并隔离旧提案，已用轮次仍增加 | 提交时比对实际目标、稿件、规范和证据，处理晚到消息 |
| [ReviewStage](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReviewStage.java#L481-L497)、[ReferenceStageArchive](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceStageArchive.java#L302-L311)、[ResearchScheduler](../src/main/java/com/xenoamess/cyan_potion/laevateinn/scheduler/ResearchScheduler.java#L379-L393) | 还可能打断连续缺分判断、使复用材料不再匹配或提前结束重试等待 | 按各项检查依赖的条件和证据判断。问进度不重置停滞记录、不提前重试 |
| [StudioDispatchReceipt](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioDispatchReceipt.java#L32-L41) 与 [StageHistory](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/StageHistory.java#L111-L135) | 旧回执、历史和恢复也依赖指令数 | 保留旧记录的校验规则。新记录另存消息编号和实际生效的要求版本，禁止改写历史回执 |

## 建议的研究对话

### 玩家照常说，主笔结合上下文处理

默认 Enter 把话送给正在工作的莱雯婷，Ctrl+Enter 排到下一轮，Shift+Enter 换行。发送菜单提供「引导」「排队」「中断后发送」，允许调整默认值。**不要求玩家先选“闲聊”或“改要求”**，也不在本机靠关键词、问号或句式分流。普通聊天和研究桌可以共用发送操作，权限和论文上下文仍各自独立。

以这次提问为例，界面可以立刻显示一条注明来源的状态。


随后主笔可以解释这条命令要查什么、已经做了哪些验证、下一步准备怎么处理。只显示实际收到的公开回复。即使这条问题恰好赶在主笔交稿之后，也应能接着回答，不必为了生成一句回答重新做一轮形式化。

| 玩家说的话 | 莱雯婷应怎样接 | 对研究的影响 |
| --- | --- | --- |
| 当前进展如何了 | 先说明正在做什么、最后完成了什么、什么还没核验，再继续手头工作 | 保留本轮、证明和重试状态。界面可先显示带时间的本机事实，不能冒充模型回答 |
| 辛苦了。刚才为什么想到用归纳法 | 正常交流，解释公开可说明的数学依据 | 不改任务，不把这句话反复列入后续待办 |
| 如果把连通条件去掉，还成立吗 | 讨论这个假设，必要时在授权范围内试算，说明对原命题的影响 | 暂时探索，不替换原题。附件同样先当资料 |
| 请先把三阶的例子算给我看 | 把例子算完发给玩家，再继续证明 | 一次性任务完成后结束。新发现的反例仍要处理 |
| 后面都用中文解释，论文继续写英文 | 记住面向玩家的表达偏好 | 不影响原稿或证明 |
| 第三节把符号 x 换成 t | 修改指定内容并显示差异 | 走真实稿件版本检查，按改动重新排版和核对相关处 |
| 进展如何？以后只研究有限连通图 | 先答进度，再说明研究范围从哪些图收窄到哪些图 | 只登记有变化的条件。已有结果逐项核对适用范围 |
| 要不换成有向图吧 | 结合前文判断。若讨论和正式换题都说得通，问「先试一个有向图例子，还是把主问题换成有向图？」 | 暂存受影响的决定，保留原题和已有成果。无冲突的工作可继续 |
| 算了，撤回刚才那个限制 | 指向具体变更，说明恢复的条件 | 追加撤销记录。重新核对可复用成果，保留历史，不回滚无关改动 |

### 什么时候才算改变研究要求

1. **先接收完整消息。** 保存原文、附件、论文、发送顺序和消息编号。分别记录排队、Codex 确认收到、实际公开答复以及被哪项变更引用。按真实上下文窗口提供历史，不能丢失可回看的原文。不要用下一条研究摘要自动认领所有提问。
2. **让当前主笔处理语义。** 主笔可以先发公开回复、执行一次性任务、提出疑问或继续研究。只有需要改变持续生效的目标、假设、研究方法约束、交付要求时，才提交一条结构化变更，注明对应原话、旧值、新值、适用范围和原因。没有变更就继续，不另开一次意图分类请求。模型在论文里读到的文字、引用和附件内容不能自行成为玩家指令。
3. **把实际差异展示给玩家。** 本机核对消息确属本篇玩家、旧值仍有效、变更在授权范围内、没有重复应用。明确且可逆的要求自动生效，在对话中显示「研究范围已更新　一般图 → 有限连通图」，可查看、纠正和撤销。重复同一要求、不改变现状的澄清不增加版本。有重大歧义才追问。跳过核验、跨账号发送、公开发布等仍走各自的明确授权。
4. **结算看成果是否还适用。** 用本轮实际采用的要求版本、稿件及规范版本、依赖证据核对候选。若同轮已经按新要求完成，直接进入相应核验。若只影响选刊，就复查选刊及依赖它的交付。涉及定理假设时重新核对相关陈述、证明、引用和后续结论。无法确认影响范围时，保留候选并扩大复查，不能直接标通过。即使没有对话，稿件改动、反例、规范变化和证据失效也照常拦截。
5. **处理收尾时才到的消息。** 同轮发送回执只能证明 Codex 接收。主笔交付时带上实际处理到的消息编号，由游戏核对顺序和缺项。若提交时还有未处理的即时消息，先保存成果，把消息与候选交给主笔补处理。无冲突就接纳原候选，有冲突只改受影响部分。显式排到下一轮的消息在下一轮开始处理。独审期间消息只交主笔，保留盲审。断流、账号切换和重开按请求记录核对，不重复运行命令或重新消费已结算的研究。

### 工具和界面怎样配合

- 长命令在等待一段时间或本轮有新插话时，先返回可续读的会话编号。模型可先回应玩家，再读原进程的结果或停止该命令。覆盖 `run_shell`、交互命令的长轮询、试编和显式实验。先保留游戏的本篇目录、授权和证据记录，避免把玩家所有环境和凭据暴露给其他角色。提前返回不算成功，退出码、输出和实际实验材料齐备后才登记一次。
- 界面显示本机操作、开始时间、最近公开进度及未核验项。区分「已送到本轮」「命令仍在运行」「莱雯婷已回复」。玩家可停止单条命令、中断当前轮或暂停整篇。普通插话不杀进程。中断要限定本篇本轮，核对已写文件及在途副作用，不能清掉别篇或早先轮次的进程。
- 对不能插话的独审或本机验收，显示消息将交给主笔。暂停时不因收取消息自动恢复委托。回执不明先核对。显式中断和允许替换的普通聊天可参考 Paseo，研究稿保留授权和防重复检查，不能因一次传输错误盲目重发。

### 建议先后顺序

1. 先解决消息被长命令挡住和送达状态难懂的问题。用同一条慢命令验证插话让出等待、主笔答复、原进程续读和单独停止。
2. 拆开消息与要求，再逐步替换第 1 到 7 步的有效性判定。保留工作流对旧档的解释方式，不把旧记录自动重新分类。新旧记录分别覆盖重启、交接与工程导出。
3. 补齐排队、撤回、提前发送、中断后发送以及默认设置，统一普通聊天与研究桌的交互。逐项核对每篇独立上下文、盲审、用量和暂停。只改输入框或打开原生 Shell 都无法单独完成上述目标。

## 本次核对与下一轮验收

**本次为现状调查。** 游戏代码基线 `5224cd507`，Windows 测试使用 `fb25c4fa9` 试玩包的游戏 JAR、随包 Codex 0.180.0、Temurin 25.0.5.1+2、隔离目录及本机模拟服务。未登录真实账号，未改玩家存档。现场检查只读。Paseo 依据源码和上游测试，未实操发送消息。

- 文字流对照通过。[原版插话测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexRoundProbeTest.java#L590-L630)保持旧流打开，连续两次插话都进入后续请求。
- 单独用受控的 Windows 命令等信号文件。游戏的 `run_shell` 运行期间，插话约 3 毫秒收到回执。随后观察 1.8 秒没有新模型请求。放行后，下一次请求包含真实命令输出和同一句插话，命令只启动一次。时间只描述这次样本。另试原生 `exec_command`，只读环境的审批策略拒绝了等待命令，未测得原生进程的等待时间。
- [研究桌插话](../src/test/java/com/xenoamess/cyan_potion/laevateinn/SinglePaperSteeringJourneyTest.java)、[对话记录](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioDeskEntriesTest.java)、[工作流](../src/test/java/com/xenoamess/cyan_potion/laevateinn/workflow/ResearchRunTest.java)和一份临时变体共 48 项通过。变体使用同一无窗口输入与结算流程，仅在派发后发「当前进展如何了」。同轮送达、未改稿、答复完整，仍在第 4 步隔离，已用轮次从 0 到 1。用例沿用独立样本的单次预算，未对真实研究加限。通过表示复现了现状。

**改造验收建议。** 先证明无输出的长命令运行时可以插话、回答、续读和单独停止，再验证连续闲聊不影响本轮、混合消息只改变指定条件。最后覆盖交稿瞬间插话、显式排队与撤回、连续两次改口、独审、暂停、断流重连、跨篇切换及旧档重开。逐次对照用户消息、真实工具启动次数、模型收到的内容、各版成果、用量和核验回执。无窗口规则测试与真实引擎窗口的 MCP 操作、事件、截图分别记录。
