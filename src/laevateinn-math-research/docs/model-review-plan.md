# 谁来判断论文研究完成了

2026 年 12 月 30 日更新至 `06870eb0a` · [每一步的交付格式](delivery/README.md) · [早期设计复盘](paper-workflow-audit.md)

**模型读语义，程序核证据，调度器根据两者的结果继续工作。** 验收必须同时回答两个问题。证明或引文在数学上支持这篇论文的主张吗？本机能确认检查针对这份原稿、确实执行并且结果有效吗？任一问题没有解决，都不能前进。

**当前版本**可在[研究设置](codex-direct.md)选择随包 Codex 或 Responses 直连。下文保留早期测试结果及对应版本。开启切换入口不能替代同题数学效果对照。

## 为什么旧版会误拒

为防止仅凭一句“完成”放行，我把“支持结论的原句能在答复中找到”扩大成了“程序可以读懂这段话”。在 `dbf2c0279` 中，第 4、6 步的文字检查把摘要拆成分句，要求每句都能匹配。第 4 步虽然安排了独立模型，文字检查仍可能让答复在送审前出局。当时两条通道共用这一层。

[原版实测](delivery/README.md#复现两次误拒)中，仅在相同完成声明后加“引理三采用数学归纳法。”或“共查阅十二篇文献。”就从接受变为拒绝。换成“仍有一个定理未证明。”也拒绝。三者结果相同，理由却完全不同。程序还可能漏掉委婉的否定。继续添加同义词无法解决这个设计问题。

## 五个公开项目如何分工

| 项目和查证入口 | 公开实现做了什么 | 本项目采用的做法 |
| --- | --- | --- |
| [OpenAI Agents SDK 评审示例](https://github.com/openai/openai-agents-python/blob/main/examples/agent_patterns/llm_as_a_judge.py) | 生成与评审用不同的智能体。程序读取评审返回的结构化分数，把具体反馈追加到下一轮输入。示例达到轮数上限仍不会宣称通过 | 保留模型作出的逐项决定和理由。小修次数只约束交付格式，不以次数作为研究通过条件 |
| [LangGraph 的生成与评估循环](https://docs.langchain.com/oss/python/langgraph/workflows-agents#evaluator-optimizer) | 评估者读实际产物。反馈、产物和评估结果保存在工作流状态里，条件边决定结束或继续改 | 在原步骤续做，保留本次材料、问题位置和需要补的证据。盲核单独取匿名材料 |
| [Pydantic AI 的输出校验](https://pydantic.dev/docs/ai/core-concepts/output/) | 可以把具体校验错误反馈给模型。文档专门区分了原句存在与原句能否支持论断，后者可另交模型评估 | 程序检查引文位置和版本，模型读上下文判断论证。抄写有误和数学错误分开处理 |
| [Microsoft AutoGen 的停止条件](https://microsoft.github.io/autogen/stable/user-guide/agentchat-user-guide/tutorial/termination.html) | 示例由评论者评阅后发出约定的 `APPROVE`，框架也提供词语触发停止机制 | 这种机制可用于结束消息循环。自由文本可能引用他人结论或写“不能批准”，不把包含某词当成论文通过凭据 |
| [Paseo 的 Codex 适配器](https://github.com/getpaseo/paseo/blob/main/packages/server/src/server/agent/providers/codex-app-server-agent.ts) | 在会话层转发一轮成功或失败等事件 | 区分模型本轮发完、交付格式合格、论文节点验收通过三种状态。接入其他提供商时遵守同一分工 |

这些资料展示了不同层次的实现。没有依据说所有框架都会自动请另一个模型判质量。一轮传输成功仍可能只交来半篇论文。评审模型也会遗漏或误读，须对照实物检查，再用有人工标注的样本衡量误放和误拒。参见 [OpenAI 评估实践](https://developers.openai.com/api/docs/guides/evaluation-best-practices)。

## 整改顺序和验收

| 顺序 | 涉及步骤和改动位置 | 要修什么 | 验收条件 |
| --- | --- | --- | --- |
| 1 · 已接入，待实测模型判断质量 | 4、6 [ResearchPilot](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java) 和 [StepReport](../src/main/java/com/xenoamess/cyan_potion/laevateinn/workflow/StepReport.java) | 正式形式化和引用对照取消中文句式否决。程序确认同版材料完整后，独立只读模型同时看原答、限定语和证据 | 允许自由说明。否决和存疑返回具体问题，下一轮协调者能看见，重开仍在原步骤。材料过期或缺少本机凭据不能放行 |
| 2 · 已接入，待本版实测 | 3 [稿件优化](delivery/03-optimization.md)，`59717f5e8`、`3056c7208` | 协调者分别判断论证、改动效果与收束。程序核实实际差异、同版同刊同路线的估计及停止条件 | 申请完成但未达所选条件时保留现稿。只有主动提交的 `INCOMPLETE` 中间修订，且 `stop=continue`、论证和效果已确认、收束为否，才可在本机验收后换稿，仍留在第 3 步 |
| 2 · 新自动审稿已接入，待真实改稿复审 | 5 及第 6 步触发的补审，重点为 [ReviewDesk](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auditdesk/ReviewDesk.java)、[ReviewIssues](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auditdesk/ReviewIssues.java) 和审稿归档 | 由模型根据原意见、修改和新稿判断每条问题是否解决。保留独立性、同版、实际分数、连续审稿和影响复查 | 叙述“原稿尚未完成的论证本版已补齐”不得单因“尚未完成”被拒。两次同分但仍有实质问题也不能过 |
| 3 · 已接入，待本版实测 | 1 [开题](delivery/01-opening.md)，`f7fc26168`、`59717f5e8` | 收件时先对照本轮目标、前作定位、覆盖关系与模型结论，再检查初稿 | 前作已覆盖却申请完成，应先退回核对，不要求补写正文。撞题与新颖性判断冲突时不登记撞题。缺少本轮确认的草稿不能成为正式初稿 |
| 3 · 已接入，待本版实测 | 2 [选刊](delivery/02-journal.md)，`90982feea` | 逐条判断条款、费用和能否预留，再检查实际选中的路线 | 不能借用同刊另一条路线的肯定判断。首投费用缺证不预留，锁定时路线改变则重新审阅 |
| 3 · 已接入，待本版实测 | 7 [经验与上架](delivery/07-lessons.md)，`56878e0b7` | 写入共享记录前核对协调者决定、正文定位或修订依据，区分本稿待办与下篇建议 | 回读本篇经验、索引和检查单，再核本轮修订对照、引用依据和版次。仅有经验文件不能证明上架 |
| 4 · 保持约定，回归 | 0 选题，双通道对照延期 | 抽卡另走 [TopicPool](../src/main/java/com/xenoamess/cyan_potion/laevateinn/topics/TopicPool.java)，未发现本次的完成句式门槛。查重未定与已证实重复要分开 | 不发起额外抽卡。核对实际返回数、来源、待核和入池记录。真实抽卡测试仍按单抽、十连、三十连、一百连的先后做 |

第 5 步和第 6 步补审自 `3f7723bab` 起沿用独立评审与协调者两次请求。协调者能读到独立评审的结构化状态、摘要、逐字摘句、缺口和表格。模型判断意见是否已经解决，程序复算分数、核对实际修订、归档和回执。独立评审未完成或明确列出缺口时，不能用同分代替完成。该判断仍可能有误，尤其要验证两位模型同时误读论文的情形。

[开题、选刊、优化和上架的判断](delivery/README.md#开题选刊优化和上架的判断)由本轮[协调者](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/CoordinatorDecision.java)在申请完成时逐项给出，不增加独立请求。新通过记录与对应请求、原始答复摘要值、实物证据及版本绑定。旧存档没有本次模型回执，维持原判定以便回放，不能补写从未取得的批准。

## 模型和程序意见不一致时

1. **格式有误**。缺字段、枚举无效、摘句不在答复中等，反馈具体字段和原因给原角色。首答后最多十次格式修正，第十次正确仍接收。仍然错误时回到节点续做。格式修正不得重写已有的本机事实。
2. **确定性检查失败**。例如正式解答依赖 `sorryAx`、编译退出码非零、论文版本不符、引文定位缺失。保留真实诊断，不能用评审意见覆盖。可修复问题进入下一轮，遇到手改文件冲突、缺少权限或环境时先提示处理。
3. **模型评审失败或证据不足**。保留材料和问题说明。程序根据结构化结果 `FAIL` 或 `UNKNOWN` 续做，不靠扫描说明里的词重判。参与盲核的模型仍不得借用上轮意见。修稿使旧版相关证据失效。
4. **两边通过**。本机在复核前后核对材料，记录独立请求号、证据摘要及其与本版结论和回执的关联。归档只证明本次流程通过，不能保证数学永远正确。

第 4 步沿用已有的独立模型评审。第 6 步在初核、盲核和对照合格后增加一次独立只读评审，实际派发计入预算。只剩一次余量仍能发这次评审。复核期间玩家暂停、改稿、改变指令或撤销授权时，不沿用失效结论。若没拿到明确回复，按传输和授权状态处理，不擅自重发。

## 本轮能证明什么

| 试验 | 观察到的结果 | 仍需确认 |
| --- | --- | --- |
| 真实 Codex 开题，`66489587d` | 首答缺少可核对的查询或网页来源。游戏把本机补查提示误作开题线索，因与授权预览不符而拒绝第二次分派。记录为 `DISPATCH → RETRY → DISPATCH → REJECT`，第二次请求没有发出 | 修复后在真实订阅下能否在原委托内完成补查 |
| [本地提示与模型摘要的区分](../src/test/java/com/xenoamess/cyan_potion/laevateinn/orchestration/OpeningFindingsTest.java)，`06870eb0a` | 同一句话出自本机时只保留补查任务，不作开题线索，也不取回更早的摘要。来自合格的模型答复时仍可供授权预览 | 实际模型补查后是否取得足够的前作依据 |
| [两路同委托补查](../src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioOpeningSearchResumeTest.java)，`b011bee4f` 为本版补入的回归用例 | 原版 Codex 与直连均用合成检索答复通过回归。第二次请求沿用原题和原委托，使用新请求号，未带入首答。两笔用量依次为 `FAILED`、`COMPLETED`。补查后按证据登记撞题，未生成稿件版本，重开记录一致 | 该样本止于 `COLLISION`。首版仍待用 Codex 和真实新稿验证一次授权、无人干预完成上架和重开 |
| [第 4 步反例](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofOpinionJourneyTest.java) | 原文针对任意自然数，证明只写零值。本机 Lean 与 Comparator 均退出 0。模拟复核判语义失败，具体问题进入下一轮协调输入，重开仍在第 4 步 | 真实评审模型能否稳定发现命题弱化 |
| [第 6 步反例](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceOpinionJourneyTest.java) | 有待核项时不发最终复核。模拟复核判原文不支持数学结论时保留归档，协调者收到原问题，重开仍在第 6 步 | 真实评审模型面对长文、跨页和证据不足时的判断 |
| [直连流程](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/FullJourneyTest.java)与 [Codex 流程](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/CodexFullJourneyTest.java) | 使用本地回环答复的五项流程测试通过，核对多句说明、独立请求号及材料摘要。TeX、Lean、Comparator 与 Git 在本机实际运行 | 真实订阅、真实检索和最终发行包尚未用这一版复跑 |

第 4 步自动启用符合条件的完整候选，仍须本机核验和独立全文复核。旧的分批测试曾让模型填 `COMPLETE`、`gaps` 为空，同时在摘要里说只核对了样例。旧版靠正则在保存候选前拒绝。新的分批测试用非空 `gaps` 验证明示未完成时保留进度。只出现在说明里的实质疑问由正式独立复核处理。因此游戏可以先保存表述有疑点的候选，再由独立复核决定是否退回。

## 如何验收判断质量

先用离线夹具检验流程，再用真实模型验证判断。把完成答复、含补充说明的同义答复、只差一个关键前提的错误答复、引用旧问题但已修正的答复、缺证据的答复做成对照组。每组固定稿件、工具输出和模型设置，事先写明预期结论与问题位置。首版记录 Codex 的误放、误拒、证据不足、返工次数、用量和耗时。检查评审是否指出了具体遗漏、弱化或不支持的引用。单次通过和离线模拟都不能证明模型准确率。
