# 自动研究的提供商与执行路径

**首版只接入 OpenAI，所有模型请求都由随包原版 Codex 0.180.0 发起。** 玩家不能切换到 Responses 直连，故障时也不会回退到直连。双通道开放和正式对照延期。下文的直连实现和测试只供内部开发与核对旧记录。游戏还不能选择第三方提供商、自填服务地址或导入第三方密钥。

查看[全游戏接入现状清单](access-inventory.md)，可对照手动入口、自动研究各步骤和登录令牌的去向。账号、订阅模型列表和限额仍有单独的 HTTP 通信。

## 当前调用链

开题时，[Notebook](../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/Notebook.java) 将 Codex 写入单篇或队列新稿。首次打开尚未记录通道的旧研究稿时补记 Codex，多个窗口以最先写入的记录为准。已绑定直连的旧稿显示「旧版研究通道」。保留原稿和绑定供本机查阅，不为该篇启动问博士、论文讨论、中文伴读或自动研究。换号也不会改绑。

[StudioExecution](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioExecution.java) 仅使用 `profile/execution/debug-modes.tsv` 读取内部调试偏好。旧 `profile/execution/modes.tsv` 保持原样，不读、不迁移、不改写。

1. [单篇委托](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResearchSession.java)、[批量委托](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioQueue.java)和[交接研究](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioHandoff.java)为每篇论文创建 [StudioChannel](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)。[StudioProviders](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProviders.java) 在登记通道前检查旧稿绑定和本版可用性。首版只登记 Codex。预览显示通道、所选规范和各步模型与强度。确认后，委托绑定本次登录。
2. [ResearchPilot](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java) 为每次请求生成独立编号，标明是否检索、是否独立复核。通道核对授权、登录、模型、规范选择、目标和用量暂停状态，预留[本机预算](agent-runtime.md#本机预算和中断记录)，再由 [ResearchRoutes](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchRoutes.java) 检查所选通道能否满足检索要求。
3. [ResearchProvider](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchProvider.java) 将已授权的连接与单次请求分开。请求携带编号、消息、模型、推理强度和任务标记，不含登录凭据。`open` 只创建会话，`execute` 核对授权和剩余时间后启动一轮，原版进程可在轮内重试，`close` 可重复调用并取消在途请求。
4. 通道记录输入与输出用量，交回答复前再次核对授权。若授权已撤销，保留实际用量，丢弃答复。必须检索且已完成答复却缺少可核对的来源时，游戏不采纳提案。若能确认受理并认定为可补查的缺口，仍在授权内的主笔可以在下一轮重新检索。通过检查的临时草稿只留给同一委托、同一节点的主笔，不能充当检索回执。送达不明时先核对原请求。研究能否推进由[本机各步验收](workflow.md)决定。

| 执行路径 | 何时使用 | 能力与限制 |
| --- | --- | --- |
| [原版 Codex](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProvider.java) `openai.codex` | 本篇固定为 Codex，须安装指定版本 | 按角色通过 `dynamicTools` 注册获准的游戏工具，原生 Shell 保持关闭。按请求启用 `WEB_SEARCH`。运行中的协调会话可尝试即时接收插话（`LIVE_STEER`） |
| [内部 Responses 直连](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResponsesResearchProvider.java) `openai.responses` | 仅调试分支使用，首版不对玩家开放 | 游戏按请求启用 `WEB_SEARCH`。按角色提供获准的函数，回传工具结果的每个 POST 单独记账。插话留到后续轮次读取 |

**主笔命令由游戏执行。** 原版 Codex 通过动态工具使用游戏提供的[本机工具](agent-runtime.md#协调轮怎样使用本机工具)。Windows 和 Linux 上，主笔从本篇目录以当前系统用户权限运行 Shell，可以联网和读写目录外的文件。Windows 主笔命令不使用 AppContainer。授权允许继续时，工具结果可发给模型，命令也可以直接向外站发送资料。关闭模型网页检索不会阻断命令联网。

**玩家暂停后**，游戏阻止新工具调用和结果回传。已启动的命令结束后保留可共享的本机记录。已受理且仍需调用工具或回传结果的轮次按中断计一次。核对后[重新授权](automatic-research.md#受理后中断怎样恢复)，恢复操作不会重新激活旧请求。

**文件按论文保留。** 游戏在安装目录下为每篇论文使用一个 `research-workspaces/paper-<标识>/`。主笔的命令会话限本轮使用，资料可以跨步骤、重启和账号交接保留。接手的主笔可以读取已有文件，请勿放入凭据或私人资料。游戏每轮更新 `request.txt`，按需更新 `previous/` 中的上版对照材料。正式版变化后，下次打开工作目录时会把已有的 `manuscript/main.tex` 移到 `history/`，未提交的修改也会保留。详见[主笔怎样续写和交稿](delivery/README.md#主笔怎样续写和交稿)。

**独立审稿人只能使用一种本机工具。** 第 5 步审稿和第 6 步补审时，主笔与独立审稿人可用 `read_evidence` 分页查阅[同版稿件和可用的证明材料](delivery/05-review.md#审稿和补审能查哪些材料)。独立审稿人的本机权限仅限这一项，不能改稿、执行命令或读取主笔历史。第 6 步引用盲核者的本机工具仅限按公开期刊 DOI [查询更正与撤稿](delivery/05-review.md#查证更正与撤稿)，不能读取初核表、主笔查询记录或工作区。最终独立复核和格式修正不使用本机工具。本机正式证明核验仍在离线隔离环境中运行。

第 5 步审稿和第 6 步补审中，独立审稿者须检索并先交表。主笔可按需补查公开来源，依据充分时可以不检索。两个角色都用 Codex，各有会话和用量记录。独立评审不接收插话。**缺少固定版 Codex、启动失败、必需的检索证据不足或请求中断时都不会自动改道。**

## 怎样认定检索证据

自动研究要求检索时，各角色都须取得本次请求的证据。主笔用命令访问网站不能替代通道返回的检索证据，主笔的按需检索也不能替代独立审稿人的检索记录。第 6 步转到引用初核、盲核和协调对照后，每个请求都须检索。

- **原版 Codex。** [CodexWebEvidence](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexWebEvidence.java) 核对同一线程、同轮、同一调用编号的开始事件、工具完成事件和原始响应完成事件。原始状态须为 `completed`，两份完成记录须指向同一公开页面和同一种操作，即打开页面或页内查找。在本轮最终回答开始前核对。插话或上下文压缩后须重新核对。原版在同轮重试时，前一轮工具往返中已核实且有新增用量回执的页面可[按条件沿用](agent-runtime.md#原版-codex-如何重试)。单有搜索词、结果列表、界面显示完成或轮次末尾的快照都不足以证明打开了页面。
- **内部 Responses 直连。** [ResponsesClient](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesClient.java) 在必须检索的自动研究请求中要求完成 `web_search_call` 中的 `search` 操作，还须从工具返回的 `action.sources` 或最终答复的 `url_citation` 注记中取得可用公开网址。满足这两项后，来源清单还会列出最终回答前成功打开或在页内查找的公开网页，按首次出现顺序去重，供第 6 步比对勘误网址。单独打开页面或在正文写出链接都不能替代检索证据。

游戏在本机筛选公开页面地址，去除普通查询参数和片段，排除带凭据或签名等敏感信息的链接。地址比对本身不会访问网页，也不能证明来源支持文中的每项主张。引用仍须结合本版来源原文和具体位置核验。以上是接收条件，实际订阅服务能否提供完整证据须另行验收。

## 从 Paseo 借鉴什么

参考 Paseo 提交 `bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c`。游戏未引入 Paseo 运行时。

- [提供商注册表](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/provider-registry.ts#L1288-L1367)集中构建内置、插件和派生实例，再创建客户端。游戏沿用集中组装的做法，只登记本次连接获准使用的内置路径，不加载外部插件。
- [模型定义](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-sdk-types.ts#L120-L134)、[客户端](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-sdk-types.ts#L1165-L1199)和[会话](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-sdk-types.ts#L961-L989)分开描述模型、能力与操作。游戏先抽出执行接口和单次会话。账号、模型目录和用量暂停仍依赖现有 ChatGPT 实现。
- 会话管理器区分[创建](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-manager.ts#L3135-L3154)和[恢复](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-manager.ts#L3349-L3363)。[交接研究](automatic-research.md#账号用量暂停后怎样继续同一篇论文)须另行授权，不沿用原账号线程。新主笔根据本机论文记录继续未完成的工作，也能读取本篇工作目录。授权前请检查其中的文件是否适合交给新账号。
- [Codex 模型提供商配置](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/providers/codex/model-provider.ts#L1-L37)为不同实例区分配置键、服务地址与认证方式。后续可借鉴实例隔离。即使第三方兼容 Responses 协议，也不能向它转发 ChatGPT 登录凭据。

## 多供应商接入任务清单

勾选项已有代码和回归用例。后续任务按编号跟踪，完成时附上实现和验收记录。

- [x] **RP-01 分离执行接口。** [内部 Responses 测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/ResponsesResearchProviderTest.java)与 [Codex 测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProviderTest.java)覆盖单次发送、取消、授权失效与失败分类。
- [x] **RP-02 集中选路与结算。** [流程测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioProviderJourneyTest.java)和[授权测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioChannelAuthorizationTest.java)覆盖盲核隔离、缺失来源、失败不改道、撤权后保留实际用量。
- [ ] **RP-03 区分提供商、连接和路径。** 用模拟适配器验证新增路径无需修改研究流程，同一提供商的两套连接、不同提供商的同名模型可以并存。旧档案仍指向原 OpenAI 连接，缺失连接时停止并提示重新选择。
- [ ] **RP-04 隔离凭据与服务地址。** 每个连接独立授权、验证目标和撤销。用两台模拟服务核对请求与重定向，确保凭据不串用，预览、日志、存档和 MCP 均不泄露密钥。
- [ ] **RP-05 按连接发现模型与能力。** 核对每步所需模型、强度、检索和插话能力。无可用检索路径时阻止委托。目录变化导致已选组合失效时重新预览，不静默改用其他模型。
- [ ] **RP-06 分开计量与限额。** 按提供商、连接、模型和请求编号核对回执。模拟缺失用量、普通 429、明确限额和受理状态不明，验证未知值不记零、普通限流不自动暂停或换号、明确到限只暂停对应账号、未结请求不重发。
- [ ] **RP-07 跨提供商授权与交接。** 单篇和批量预览列明接收方、材料、权限和计量方式。更换提供商须本人重新确认，取消时不发送。交接前核对未结请求，确认后新建会话，重做未完成轮次与盲核。
- [ ] **RP-08 接入并验收首个第三方。** 完成 RP-03 至 RP-07 后，用独立测试连接和合成论文验证真实请求、检索来源、取消、撤权和用量记录。分别记录模拟测试与真实服务结果，复测两条 OpenAI 路径。
