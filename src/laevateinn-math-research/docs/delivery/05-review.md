# 第 5 步　独立审稿与协调修订

**单轮拿到高分仍需复审。** 自动研究会复查相邻两轮独立审稿、逐条处理旧意见，再核对当前版本的 PDF 和证明。玩家可以在审稿桌查看记录。

## 交付顺序

1. 本机冻结当前稿件、研究指令和评分规范。独立审稿者先读匿名稿，须自行公开检索，交本轮评分和意见。不能看历史评分、改稿或计算综合分。
2. 本机先查独立表。协调者（主笔）收到经过安全检查的状态、摘要、摘句、缺口、独立表和待修编号，逐项判断本版是否仍有问题，再交复核结果或新版全文。主笔可按需补查公开文献，已有依据充分时可以不检索。两个角色的请求编号必须不同，独立答复先于协调请求完成。
   评审应区分正文缺陷、尚未查完的证据和可另行研究的方向。只缺核验依据时先在本版补查，仍缺证据就列出待查位置、方法，保留原稿继续审阅。确需增加数学结论时，主笔要说明对应的问题、必要性和受影响的证明。另一个值得研究的问题不自动构成本稿缺陷。
3. 以下示例只展示各自的 `data`。本步接受 `COMPLETE` 或 `INCOMPLETE`。有未审部分、缺证或待修项应如实说明。示例中仍有意见且贡献未证实，应使用 `INCOMPLETE`。

## 审稿和补审能查哪些材料

原版 Codex 和 Responses 直连都按本篇授权分配工具。第 5 步审稿和第 6 步补审采用同样的分工。独立审稿人另开只读会话，不能接收主笔的历史或插话。主笔可读写本轮隔离副本并运行隔离 Shell。两人检索时都只用公开学术概念，不向搜索服务发送未公开稿件、证明、私人信息或本机路径。主笔补查的来源不能替代独立审稿人自己的[检索记录](../research-providers.md#怎样认定检索证据)。

**按需查阅同版材料。** 双方用 `research_tools.read_evidence` 只读查阅本轮已核验的[三份稿件材料](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/ArticleReview.java)。本版有可核验的 Lean 记录时，另附[四份证明材料](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofStage.java)。缺少同版证明时仍可核对前三份，不借用旧版证明。双方都不能修改冻结材料。独立审稿人只能用这一项本机工具，无权读写主笔工作区或运行命令。

| `path` | 可以核对什么 |
| --- | --- |
| `article.txt` | 本版题名与正文 |
| `pages.txt` | PDF 文字层，按从 1 起的物理页标注。公式和阅读顺序可能失真，不能据此确认图像或版面排印 |
| `build.json` | 本版构建工具、编译次数、页数、退出状态和文件摘要 |
| `claims.json` | 结论编号 `id`、声明名 `target` 和正文行 `lines` 的对应关系。有明确论证起点时还列出 `evidenceLine` |
| `Challenge.lean` | 本机核验采用的独立题面，可对照原文检查假设和结论 |
| `Solution.lean` | 对应的解答，可核对声明和实际证明 |
| `execution.json` | 逐项执行依据、工具链和输入摘要、Lean 与 Comparator 运行结果、公理核对记录 |

例如，用 `{"path":"article.txt","offset":0,"length":null}` 从头读取正文。`path` 只填本轮已提供的文件名，不加目录。`offset` 从 0 起按 Unicode 码点计算，填 `null` 从头读。`length` 填正整数或 `null`，每页最多 12,288 个码点。看到 `[next offset=N]` 时把 `N` 用作下一页的 `offset`。若回传片段被截断，在原位置缩短 `length` 重读。只报告实际检查过的范围，本机检查通过不等于官方核验。

[匿名轮次与计时摘要](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReviewEffort.java)列出本研究目标第 1 至 4 步的已结算轮次。计时仅统计本版一次核验中有完整记录的原生命令，缺少记录时耗时未知。每轮可有多次请求，不能据此推算总工时或实际费用，也不能把轮数和耗时直接换成效率分。

[只读工具](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ReviewEvidence.java)按本轮授权、角色、请求和版本核对访问资格。直连回传工具结果的每个请求都单独计入[本机预算](../automatic-research.md#给自动研究设置本机预算)。格式修正、引用盲核和第 4、6 步的最终只读复核均不开放这项工具。

**下一轮如何接着改稿。** 主笔可在 `request.txt` 查阅本篇同一步、同账号、同通道的[获准历史](../automatic-research.md#博士怎样找到上次的诊断)，包括修稿反馈和实际取得的公开检索来源。换版后旧资料只供定位，新稿仍须重新核对。下一位独立审稿人看不到主笔历史，仍须自行检索。

## 独立审稿者交七个字段

| 字段 | 填写方式 |
| --- | --- |
| `basis` | 单行字符串。收到 `RV1-` 开头的本版核对码就原样填写。没有核对码时按文献编号顺序列出实际使用的外部文献对照编号。 |
| `excerpt` | 冻结稿中能定位复核内容的连续单行正文，保留原句和空格。 |
| `review` | 单行中文，说明复核位置、理由和实际验证范围。 |
| `scores` | 对象，按本轮量表列齐所有原分及说明。 |
| `issues` | 字符串数组，每条用单行中文写明位置、理由和操作建议。没有新意见时填 `[]`。 |
| `noAdvice` | 布尔值，表示没有建设性意见。 |
| `exhausted` | 布尔值，表示没有实质提升空间。有新意见时这两个值都必须为 `false`。 |

每个评分项只含 `score`、`at`、`reason`、`gap`、`confidence`。原分是 0 到 5 的数值，步长 0.5，不能给数值加引号。证据不足填 `null`。只有不参与基础加权的可选维度可以填字符串 `"不适用"`。其余四项分别用单行文字写证据位置、中文理由、缺口和把握度。打分时位置要具体。复核说明、评分理由和意见不能只填“无”或“同上”。

下面按[内置量表](../../math_research_public/docs/research/RESEARCH_REVIEW_V2.json)列齐十个基础项和两个贡献项。该量表允许基础研究新颖性、研究效率和研究方向价值填“不适用”。贡献项另评，须写明核实的结果编号、文献、原文位置和具体差异。示例中的 R1 是合成编号，假设本轮没有提供核对码。

```json
{
  "basis": "R1",
  "excerpt": "A one-vertex tree has no edges.",
  "review": "复核定理一的单点边界，证明使用简单图约定，正文没有明确这个前提。",
  "scores": {
    "基础·数学正确性": {"score":4,"at":"定理一","reason":"按简单图约定结论成立","gap":"需明示约定","confidence":"高"},
    "基础·研究新颖性": {"score":null,"at":"引言第二段","reason":"尚未取得前作原文","gap":"缺少对照","confidence":"低"},
    "基础·成果深度": {"score":1,"at":"定理一","reason":"只处理单点情形","gap":"未讨论推广","confidence":"高"},
    "基础·证明完整度": {"score":3.5,"at":"证明首句","reason":"边的两端需不同","gap":"缺少简单图约定","confidence":"高"},
    "基础·Lean 形式化质量": {"score":null,"at":"定理一","reason":"无法核对本版声明","gap":"缺本版记录","confidence":"低"},
    "基础·反例与边界分析": {"score":3,"at":"定理一","reason":"考虑了最小树","gap":"未讨论自环","confidence":"中"},
    "基础·文献调查质量": {"score":null,"at":"参考文献 R1","reason":"公开检索只取得摘要","gap":"缺原文","confidence":"低"},
    "基础·研究效率": {"score":"不适用","at":"全文","reason":"独立审稿未取得投入记录","gap":"无可比记录","confidence":"低"},
    "基础·可复现性": {"score":3,"at":"证明第一段","reason":"可手工逐边检查","gap":"需明示约定","confidence":"中"},
    "基础·研究方向价值": {"score":2,"at":"引言末段","reason":"边界问题有明确表述","gap":"缺推广路线","confidence":"中"},
    "已验证贡献·研究新颖性": {"score":null,"at":"定理一与 R1","reason":"未取得原文，无法确认差异","gap":"缺原文位置","confidence":"低"},
    "已验证贡献·成果深度": {"score":null,"at":"定理一与 R1","reason":"增量尚未核实","gap":"缺原文对照","confidence":"低"}
  },
  "issues": ["定理一未声明简单图约定，导致证明首句依据不明，请在定理前定义允许的边。"],
  "noAdvice": false,
  "exhausted": false
}
```

## 协调者交五个字段

| 字段 | 填写方式 |
| --- | --- |
| `excerpt` | 取当前冻结稿英文原句，规则同上。 |
| `impact` | 单行中文，说明涉及的陈述、证明、引用与实际复核，修稿时逐项说明修改。 |
| `clear` | 布尔值。无待修意见且无提升空间才填 `true`。提交修订稿必须填 `false`。 |
| `resolutions` | 已在当前冻结稿核实的旧意见处理数组。没有可关闭的填 `[]`。 |
| `replacement` | 无需改稿填 `null`，改稿时提交仅含 `title` 和 `body` 的对象。 |

```json
{
  "excerpt": "A one-vertex tree has no edges.",
  "impact": "定理一的证明依赖边的两端不同，已在定理前补入简单图约定，需在新版复审。",
  "clear": false,
  "resolutions": [],
  "replacement": {
    "title": "Trees on One Vertex",
    "body": "All graphs here are simple.\nA one-vertex tree has no edges.\nProof. Each edge needs two distinct vertices."
  }
}
```

例中假设原稿只有这条短结论和证明。实际修稿须提交完整英文正文。保留已有的 `# Abstract`、`# Introduction`、证明和 `# References`，维护原有引文结构。书目连续编号，每条都要引用并列明作者、题名、年份和唯一公开 HTTPS 来源。正文引用与主张同句，在句末标点前展开为 `[1][2]`。标题单行，正文按本轮公式白名单排版。不能只改题名、空白或换行，不能交代码围栏、文档外壳或自定义宏。

当前工作区另有[工作区稿件交付](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ManuscriptDelivery.java)改动。仅当本轮明确提供该选项时，协调者可将完整正文写到 `manuscript/main.tex`，在 `replacement.body` 中单独填 `@manuscript/main.tex`，同时照常交标题并填 `clear=false`。文件只写正文，公式反斜杠写一次。直接在 JSON 里交全文时，反斜杠写两次。没有明确选择文件时，工作区草稿不会自动替换正文。

旧意见按“轮次.序号”编号。下例只能在新版已冻结、原句可以核实且该编号仍待修时放入 `resolutions`。每项填三个或四个字符串。`id` 不重复，`change` 用具体的单行中文且不含竖线。当前轮新建议和拟稿中的修改都留给下一版复核。

* 新增内容用 `excerpt` 指出本版新增原句，忽略空白后应当在原版中找不到。
* 删除或改写时可同时给出 `before` 和 `excerpt`。前者是旧稿中已消失的原句，后者是相应改写处的本版原句。整段删除时可摘相邻的保留行。游戏核对两版位置和原文，模型判断实际问题是否解决。只有本次协调者收到相应待修意见的前后差异，独立审稿仍单独进行。

```json
[{"id":"1.1","change":"已明确只考虑简单图，并核实证明首句使用这一约定。","excerpt":"All graphs here are simple."}]
```

### 可选的新版证明草案

已跳过第 4 步、没有改稿或无法覆盖全部结论时，省略 `proofDraft`，不要填 `null`。改稿时可在协调者的 `data` 里附带它。公开规范下 `rulesVersion` 原样复制本轮给定的第 4 步摘要。私人规范下仅交 `data`，由本机绑定版本。下面单独展示 `proofDraft` 的值，使用私人规范的字段形状，假设修订稿正文第一行是自然数自反性，第二行是证明。

```json
{
  "data": {
    "claims": [{"line":1,"statement":"Each natural number equals itself.","target":"Example.identity","premises":"无","evidenceLine":2}],
    "declarations": [{"target":"Example.identity","statement":"(n : Nat) : n = n","proof":"rfl"}]
  }
}
```

`claims` 与 `declarations` 两数组须完整对应。正文行号从 1 起算，题名不计、空行计入。`statement` 在清单中是原文行，在声明中是 Lean 命题。`premises` 写前提，无前提填“无”，多条用全角分号分隔。`evidenceLine` 指证明起始行。`target` 是唯一且一致的声明名，`proof` 是对应证明。这里不能使用分批交付或提交本机回执。

### 第 6 步补审

第 6 步发现本版缺少可复用的第 5 步审稿依据、且未跳过第 5 步时，会先补审。独立审稿人须检索，主笔按需检索。双方按上述格式交付。使用公开规范时，双方在各自 `data` 内与 `excerpt` 同级另加 `reviewRules`，照抄本轮提供的第 5 步规范摘要。使用私人规范时省略，由本机补入。摘要为 64 位小写十六进制字符串。补审后仍需做[引用初核、盲核和对照](06-references.md#先判断这一轮要交什么)，各自须检索。

## 本机如何验收

| 凭据 | 本机核对内容 |
| --- | --- |
| `REVIEW` | 独立表与冻结稿、规范、原分和证据基准相符，复核完整。提供本版核对码时，须有独立检索记录且核对码匹配。 |
| `EQUAL_REVIEWS` | 相邻两轮针对同版，审稿编号不同，规范、量表、工具、证据基准与适用项可比，原分和精确综合分逐项一致，且有新的独立复核依据。只换编号、标点或把握度不够。 |
| `NO_IMPROVEMENTS` | 两项独立声明和协调者 `clear` 均为真，没有未关闭意见。声明“已解决”不能代替登记修改和复核依据。手录意见在审稿桌处理。 |
| `RECHECKED` | 回读本版正式编译记录和 PDF，核对同版形式化凭据或完成本机补验，再核对两轮本地审稿档与论文 Git 记录。已跳过第 4 步的稿件继续标明未核验。 |

四项凭据齐备且本轮结论完整、无未决缺口才可通过。新自动审稿由独立评审报告本轮是否审完，由协调者判断意见是否已经处理。引用「旧稿尚未完成的证明已补齐」不会因出现「尚未」被自动退回。若独立评审说未审完，或者任一方仍列有缺口，即使两次分数相同也不能通过。本机仍会检查每个处理编号、原文位置、实际差异和两轮证据。

系统在自动表中保存两个不同的请求标识、两份最终答复的 SHA-256 和独立评审的完成状态。通过时，补验凭据将这些答复摘要与本版结论、摘句、同轮凭据关联。重开后复用前须与本机审稿表及 Git 副本一致。这里沿用两位模型角色，不为读摘要再发一次请求。手录表不能自行添加自动判断标记。无标记的旧记录沿用原有文字核对方式。

审稿表保存在本机档案，自动审稿还须匹配论文内 `research/reviews/auto-….json` 的已提交副本。系统收到 `RV1-` 核对码时，以 `EXT1-` 外部文献基准做跨轮对照。核对码只定位稿件和文献，不能证明已经查过原文。

- **检索完成却没有可核对的网页来源**　这轮已经用掉，不能把意见交给主笔或当成完成。游戏会在剩余轮次、委托和预算允许时，以新的独立请求重新检索和审稿。原请求的用量保留。请求受理情况不明、检索中断、授权失效或预算不足时，不会按缺来源自动重派。第 5 步普通审稿达到本组上限仍需续组。
- **独立审稿尚未完成**　如果审稿人报告 `INCOMPLETE` 且还没交评分表，系统在剩余轮次内重新派审，允许检索。此时不会要求审稿人在没有检索权限的格式修正里补出评分，也不会转交未完成的意见。
- **独立表不合格**　游戏按本轮实际量表检查标签和每项能否填“不适用”，还会核对独立审稿人的 `excerpt` 是否出自这份冻结稿。若本轮给出了稿件核对码 `basis` 或补审规范摘要 `reviewRules`，也会逐项比对。抄错时，指出出错字段，让独立审稿人在原检索证据上改表，最多修正 10 次。仍未修好且委托与预算允许时，重新派审本节点。第 6 步补审也适用。未通过的表不会送给协调者或用来证明审稿完成。系统不代填稿件核对码。修正后仍要核验原请求的检索证据，稿件、规范和授权也须与派审时一致。
- **评分不齐、分数有变化或复核重复**　缺少相应凭据，按当前冻结稿补证和复审。有待修项时先修订。
- **改稿成功**　旧分数保留在原版。除旧档已跳过形式化的情形，游戏回到第 4 步核验新稿全部证明，取得独立复核意见后返回修稿步骤，重新积累同版审稿。修稿和核验各自消耗对应步骤的轮次。末轮正式保存新版且本机确认须补证时，可按[本次委托的续组条件](../automatic-research.md#第-56-步修稿后怎样继续)继续。普通审稿到限、授权失效或预算不足时会停下。
- **模型可以修的摘录或排版错误**　协调者引文对不上冻结稿、处理意见引用旧句，或本机明确指出修订稿的行格式、排版预检或页数问题时，保留原稿。委托和预算有效时，在本组剩余轮次里自动再审。协调者会收到同版的具体诊断，下一位独立审稿人不会看到。已经归档的审稿表保留，但这次失败不计入通过所需的两轮。
- **其他改稿故障**　存表前的检查失败时，本轮不存表。若已存表但本机编译、存盘或归档失败且无法归因于明确的稿件错误，原稿保持不变，按提示检查环境和审稿桌。若本机保存了待修稿，可在正式稿编辑器载入。
- **版本、权限、规范或已提交副本发生变化**　停止采用旧依据，先检查当前版本和本机记录，按新条件重新派审。

## 版本与依据

基线 `23a94666a` 对多数单行文字限 2048 个字符，证据基准限 512 个字符，合成审稿表限 64 KiB，审稿副本回读限 1 MiB，本篇历史记录限 16 MiB。当前工作区调整了这些限制，新增按字段和项号提示格式问题的检查。保存与回读仍受可用内存等实际资源约束。工作区变化尚不代表已发布，也不保证当前客户端已经启用自动纠错。

- [双方字段与判定](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReviewStage.java) · [静态格式检查](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReviewSubmission.java) · [请求顺序和本地绑定](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)
- [证据基准](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReviewBasis.java) · [量表录入](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/auditdesk/ScoreForm.java) · [评分比较](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/review/ReviewScorer.java)
- [意见和处理](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/auditdesk/ReviewIssues.java) · [归档回读](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/auditdesk/ReviewStageArchive.java) · [补审条件](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceStage.java) · [步骤凭据](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/workflow/StepReport.java)
