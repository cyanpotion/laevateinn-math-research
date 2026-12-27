# 自动研究的提供商与执行路径

**当前只接入 OpenAI。** Responses 和原版 Codex 是同一提供商的两条执行路径，使用本次授权的同一 ChatGPT 注册账号。游戏还不能选择第三方提供商、自填服务地址或导入第三方密钥。下文只说明自动研究，普通聊天、抽题和手动讨论各有自己的发送流程。

查看[全游戏接入现状清单](access-inventory.md)，可对照手动入口、自动研究各步骤和登录令牌的去向。

## 当前调用链

1. [单篇委托](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResearchSession.java)、[批量委托](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioQueue.java)和[交接研究](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioHandoff.java)为每篇论文创建 [StudioChannel](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)。[StudioProviders](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProviders.java) 在预览前组装有序路径。预览显示路径、所选规范和各步模型与强度。确认后，委托绑定本次登录，本次执行只使用预览列明的路径。
2. [ResearchPilot](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java) 为每次请求生成独立编号，标明是否检索、是否独立复核。通道核对授权、登录、模型、规范选择、目标和用量暂停状态，预留[本机预算](agent-runtime.md#本机预算和中断记录)，再交给 [ResearchRoutes](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchRoutes.java) 按顺序选择首条符合检索要求的路径。
3. [ResearchProvider](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchProvider.java) 将已授权的连接与单次请求分开。请求携带编号、消息、模型、推理强度和任务标记，不含登录凭据。`open` 只创建会话，`execute` 核对授权和剩余时间后发送一次，`close` 可重复调用并取消在途请求。
4. 通道记录输入与输出用量，交回答复前再次核对授权。若授权已撤销，保留实际用量，丢弃答复。要求检索却未返回任何非空来源时，按已受理后中断处理。研究能否推进由[本机各步验收](workflow.md)决定。

| 执行路径 | 何时使用 | 能力与限制 |
| --- | --- | --- |
| [原版 Codex](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProvider.java) `openai.codex` | 预览时已安装，且本次无需检索 | 每次启动独立只读会话。运行中的主会话可尝试即时接收插话（`LIVE_STEER`） |
| [Responses](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResponsesResearchProvider.java) `openai.responses` | 需要公开检索，或预览时未安装 Codex | 支持 `WEB_SEARCH`。插话留到后续轮次读取 |

例如，第 5 步需要盲核时，独立复核人先用 Responses 检索，主请求仍可用 Codex。两次请求各有会话和用量记录。独立复核人不接收插话。**路径选定后，启动或执行失败都不会自动改走另一条路径。**

## 从 Paseo 借鉴什么

参考 Paseo 提交 `bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c`。游戏未引入 Paseo 运行时。

- [提供商注册表](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/provider-registry.ts#L1288-L1367)集中构建内置、插件和派生实例，再创建客户端。游戏沿用集中组装的做法，只登记本次连接获准使用的内置路径，不加载外部插件。
- [模型定义](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-sdk-types.ts#L120-L134)、[客户端](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-sdk-types.ts#L1165-L1199)和[会话](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-sdk-types.ts#L961-L989)分开描述模型、能力与操作。游戏先抽出执行接口和单次会话。账号、模型目录和用量暂停仍依赖现有 ChatGPT 实现。
- 会话管理器区分[创建](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-manager.ts#L3135-L3154)和[恢复](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/agent-manager.ts#L3349-L3363)。游戏只从本机论文记录恢复进度。[交接研究](automatic-research.md#账号用量暂停后怎样继续同一篇论文)须另行授权，重新执行未完成的工作，不沿用原账号线程。
- [Codex 模型提供商配置](https://github.com/getpaseo/paseo/blob/bd6e655ea6df57b6302bd9996c8fb1d07c05bd1c/packages/server/src/server/agent/providers/codex/model-provider.ts#L1-L37)为不同实例区分配置键、服务地址与认证方式。后续可借鉴实例隔离。即使第三方兼容 Responses 协议，也不能向它转发 ChatGPT 登录凭据。

## 多供应商接入任务清单

勾选项已有代码和回归用例。后续任务按编号跟踪，完成时附上实现和验收记录。

- [x] **RP-01 分离执行接口。** [Responses 测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/ResponsesResearchProviderTest.java)与 [Codex 测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProviderTest.java)覆盖单次发送、取消、授权失效与失败分类。
- [x] **RP-02 集中选路与结算。** [流程测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioProviderJourneyTest.java)和[授权测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioChannelAuthorizationTest.java)覆盖盲核隔离、缺失来源、失败不改道、撤权后保留实际用量。
- [ ] **RP-03 区分提供商、连接和路径。** 用模拟适配器验证新增路径无需修改研究流程，同一提供商的两套连接、不同提供商的同名模型可以并存。旧档案仍指向原 OpenAI 连接，缺失连接时停止并提示重新选择。
- [ ] **RP-04 隔离凭据与服务地址。** 每个连接独立授权、验证目标和撤销。用两台模拟服务核对请求与重定向，确保凭据不串用，预览、日志、存档和 MCP 均不泄露密钥。
- [ ] **RP-05 按连接发现模型与能力。** 核对每步所需模型、强度、检索和插话能力。无可用检索路径时阻止委托。目录变化导致已选组合失效时重新预览，不静默改用其他模型。
- [ ] **RP-06 分开计量与限额。** 按提供商、连接、模型和请求编号核对回执。模拟缺失用量、普通 429、明确限额和受理状态不明，验证未知值不记零、普通限流不自动暂停或换号、明确到限只暂停对应账号、未结请求不重发。
- [ ] **RP-07 跨提供商授权与交接。** 单篇和批量预览列明接收方、材料、权限和计量方式。更换提供商须本人重新确认，取消时不发送。交接前核对未结请求，确认后新建会话，重做未完成轮次与盲核。
- [ ] **RP-08 接入并验收首个第三方。** 完成 RP-03 至 RP-07 后，用独立测试连接和合成论文验证真实请求、检索来源、取消、撤权和用量记录。分别记录模拟测试与真实服务结果，复测两条 OpenAI 路径。
