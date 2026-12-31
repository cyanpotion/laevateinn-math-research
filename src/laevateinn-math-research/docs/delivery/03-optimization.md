# 第 3 步　优化与收束

游戏把可核实的首投期刊和栏目或路线、本版正式 PDF 总页数提供给主笔。核对篇幅时须考虑期刊模板和参考文献计页方法。缺少同版构建证据时不推断页数。该信息用于判断是否需要精简，不新增交付字段、固定页限或自动拒稿条件。

**先核对这轮针对哪一版、哪本期刊和哪条投稿路线，再看为什么可以停。** 可以凭本稿估计区间的下界达到目标结束，也可以在主线已讲透且没有可执行的实质改进时结束。两种情况都要留下能回读的依据。估计只表达主观判断，不保证录用。

## 本轮如何与上一轮衔接

本步由协调者执行，每轮要求公开检索。有首投计划时，核查现行政策、同类论文及其与本稿的可比性。开题时设置的目标是 0 到 100 的整数百分比，默认 70。

本机提供 `revision`、`round`、`targetPercent`、`firstChoice`、`previous` 和本轮绑定码。`firstChoice` 含 `journal`、`route`、`division`、`low`、`high`、`basis`、`uncertainty` 和对应的 `revision`。上下界均为 `-1` 表示缺少可靠估计。`previous` 是同刊同路线下、本版可核对的上次修订比较，缺少时为 `null`。这些信息供莱雯婷对照，无需把整个对象回填。

| 做法 | 正文和证据如何填写 |
|---|---|
| 实际修订 | 写出修改后的完整题名和正文。`before` 取自旧稿，`after` 须为旧稿没有的新增或改写论证。只改空白或题名不能说明贡献 |
| 未改稿，`previous` 为空 | 只在已经满足结束条件时复核。逐字保留当前题名和正文，`before` 和 `after` 摘录同一段现有论证，`impact` 解释它如何回答疑点。保留估计时完整照录本版首投的区间、依据和不确定性。首投资料版本不同或没有可靠估计时填 `null`。若本轮检索推翻原估计的依据，协调者自评通过后可撤回为 `null`，在 `assessment` 说明原因并按主线收束。原估计仍保存在 `priorEstimate` |
| 未改稿，复核已有修订 | 逐字保留当前题名、正文和 `previous` 的 `before`、`after`、`estimate`。如查明原估计已失去依据，可撤回为 `null`，在 `assessment` 解释原因，并提交完整的主线收束排查 |
| 已跳过选刊且没有人工首投 | `firstChoice` 为空，`journal`、`route`、`estimate` 均填 `null`。可以继续改稿，或按主线收束。已有人工首投时须先核对该计划 |

## 莱雯婷交回的字段

标准自动研究中，协调者把三项[自评](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/CoordinatorDecision.java)写进[本轮答复](README.md#第-1-至-7-步的共同格式)的 `data.selfCheck`，无需另发请求。实际改稿和同版复核都要重新判断。

- `argument`　确认本稿可以采纳。全文假设、结论和证明相符，论证完整，摘录能支持结论，旧稿的论证漏洞已经解决。
- `impact`　对照原稿和本版，核实改动的效果或同版复核的依据，并确认能否采用、沿用或撤回估计。要核对同刊同路线的个案证据、区间变化和不确定性。证据不足时把估计写成 `null`，据实说明原因后仍可确认这一项。`data.impact` 仍写中文说明，`data.selfCheck.impact` 填布尔值。
- `stopping`　单独判断达标或主线收束的理由是否充分。缺乏可靠估计时仍可据实判断主线是否已讲透。

比如「未将总体录用率换算成本稿概率。同刊相似短文也逐一处理了退化情形。」提及全刊数据不会直接否决本稿估计。协调者需检查所举论文与本稿是否可比。只有总体数据、缺少个案依据时，应撤回数字。即使材料写得像已达标，只要协调者否决了修订或估计，这一轮也不会替换现行稿。

三项均为 JSON 布尔值 `true` 且外层 `gaps` 为空，才可报 `COMPLETE`。未通过或不确定的项填 `false`，在 `gaps` 写出具体缺口和下一步，改报 `INCOMPLETE`。可保存中间修订的条件见[继续或结束](#怎样决定继续或结束)。

| `data` 中的字段 | 格式和用途 |
|---|---|
| `binding`、`journal`、`route`、`targetPercent` | 原样填写本轮绑定码、首投刊名、路线和整数目标。换刊、换路线或换稿后须读新资料 |
| `question`、`deferred`、`weakness` | 用中文逐项说明主问题、暂缓的旁支、主线最关键的薄弱点 |
| `title`、`body` | 单行英文标题和完整英文稿。保留摘要、引言、证明、书目。即使期刊不收摘要，内部稿仍保留 `# Abstract`，在 `assessment` 说明投稿前的排版需要 |
| `claim`、`support` | 分别逐字摘录当前提交稿的核心结论与支撑证据，两句须不同 |
| `before`、`after` | 对照上表选取修订前后的原句。四项摘录各用一个非空字符串，取自书目之前的连续英文原文，须足以定位论证。不得自行补引号或省略号 |
| `impact`、`assessment` | 用中文解释证据的变化或复核结果、同刊估计的依据与变动、无法估计的原因。说明须有实质内容，不填占位文字 |
| `estimate` | 无充分依据或首投资料没有可核对的本稿估计时写 `null`。有依据时写对象，`low` 和 `high` 为 0 到 100 的整数且下界不大于上界，`basis` 和 `uncertainty` 分别用中文写本稿依据与不确定性。去掉网址后两项仍要有内容且能区分。不得用评分或全刊统计换算本稿概率 |
| `sources` | 对象内的 `estimate`、`policy`、`comparable` 依次是本轮采用的估计依据、期刊政策和同类论文的公开网址字符串数组。去掉查询参数与登录信息。查无明文或样本时该数组填 `[]`，另在 `assessment` 写清检索范围和风险 |
| `stop`、`closure` | 按下面的停止条件填写。除主线收束外，`closure` 填 `null` |

正文沿用普通段落、`#` 至 `###` 节标题和游戏支持的数学公式。`# References` 下从 `[1]` 起连续编号，每条都要引用。每行一条书目，含作者、题名、四位年份及末尾唯一的公开 HTTPS 来源。正文引文紧跟对应主张，放在句末标点之前，逐条写成 `[1][2]`。

## 怎样决定继续或结束

- `continue` 用于仍有实质工作时。报告 `INCOMPLETE`，指出没解决的证明漏洞、影响结论的来源疑点或可执行改进。只在正文和修订依据已核实、仍需继续优化时提交可采纳的中间版。
- `target` 要求同刊同路线的本稿估计下界至少达到目标，且结论和说明相符。只有上界达标、擅自调高数字或仍有可修漏洞都不能通过。
- `exhausted` 要求主线已充分展开，且没有可执行的实质改进。即使不能可靠估计也可据此结束。若保留数字，下界须低于目标。须明确写出未达目标，估计未知时在 `assessment` 和 `closure.risks` 说明。不能一面报告已经达标，一面声称未达标。

只有后两种理由证据充分且本步没有缺口时才可报告完成。编译、归档和后续审稿由游戏分别核验。

**继续时怎样保留改动。** 假设已经补齐边界情形，仍需补充同刊样本比较。在外层填 `status` 为 `INCOMPLETE`，将待做的比较列入 `gaps`。以下只展示 `data` 中有关继续的字段，仍要交齐完整新稿、摘录、估计、检索对照等材料。

```json
{
  "selfCheck": {"argument": true, "impact": true, "stopping": false},
  "stop": "continue",
  "closure": null
}
```

本机核过实际检索、改动、构建和回读后可保存中间版，留下 `REVISIONS`、`BUILD`，不签发结束回执，继续第 3 步。缺少自评、`argument` 或 `impact` 为 `false`、继续时却把 `stopping` 填为 `true`，都不能用这份答复替换当前版。仍有论证漏洞时只保留工作区草稿和具体缺口。同版复核不能按此办法保存新版本。

申请完成却列有缺口、同时填写 `continue` 或没有满足所选停止条件时，程序会保留当前版，退回本步。比如目标是 35%，估计为 34% 到 44%，选择 `target` 即使提交了完整新稿也不会切换版本。确定修订本身可用且还有工作要做时，须明确按上面的中间版方式提交。

## 一份实际改稿的示例

沿用[开题示例](01-opening.md)，本轮专门补充单顶点情形。刊名、网址、估计和绑定码都是合成值，真实交付须使用本轮材料。

```json
{
  "selfCheck": {"argument": true, "impact": true, "stopping": true},
  "binding": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "journal": "Example Journal",
  "route": "regular",
  "targetPercent": 35,
  "question": "有限路径的顶点度数之和是多少",
  "deferred": "暂缓边带权的推广",
  "weakness": "原论证省略了单顶点的边界情形",
  "title": "Counting incidences on finite paths",
  "body": "# Abstract\nWe count vertex-edge incidences on finite paths.\n\n# Introduction\nWe use the definition of a finite path in [1].\n\nTheorem. Let a path have $n$ vertices, where $n \\ge 1$. The sum of the vertex degrees is $2(n-1)$.\n\nProof. If $n=1$, the only vertex has degree zero. Suppose now that $n \\ge 2$. Each of the $n-1$ edges contributes one incidence at each end. This gives the stated degree sum.\n\n# References\n[1] A. Example, A Definition of Finite Paths (2020). https://example.org/finite-paths",
  "claim": "The sum of the vertex degrees is $2(n-1)$.",
  "support": "Each of the $n-1$ edges contributes one incidence at each end.",
  "before": "The path has $n-1$ edges.",
  "after": "If $n=1$, the only vertex has degree zero.",
  "impact": "分开讨论单顶点和至少两个顶点，补齐零边情形",
  "assessment": "合成样本要求覆盖退化情形，补充证明后下界达到目标",
  "estimate": {
    "low": 35,
    "high": 44,
    "basis": "同刊相似短文明确处理了单顶点情形",
    "uncertainty": "样本较少，编辑可能认为结果过于基础"
  },
  "sources": {
    "estimate": [
      "https://example.org/study"
    ],
    "policy": [
      "https://example.org/policy"
    ],
    "comparable": [
      "https://example.org/article"
    ]
  },
  "stop": "target",
  "closure": null
}
```

若没有可靠估计，且进一步推广会改变主问题，可按主线收束重新自评。下例只列出要替换的字段，还应按真实检索结果调整 `sources`。`closure` 的六段中文须分别说明正确性、原创性、可复现性、期刊适配、停止依据和剩余风险。其中 `targetUnmet` 和 `noActionableChange` 必须如实为 `true`，分别确认未达目标和没有实质改进可执行。自评不能代填这两项。

```json
{
  "selfCheck": {"argument": true, "impact": true, "stopping": true},
  "assessment": "同刊缺少可比样本，无法估计录用概率，按未达目标记录。主线已充分展开。",
  "estimate": null,
  "stop": "exhausted",
  "closure": {
    "correctness": "逐点检查了单顶点与一般路径的度数计数",
    "originality": "已逐条比较前作中的定义和本文的计数结论",
    "reproducibility": "读者可沿边枚举两端并复算总和",
    "fit": "已核对该刊短文范围与篇幅",
    "reason": "继续推广到带权路径会改变本题的研究对象",
    "risks": "录用概率未知，编辑可能认为贡献过窄",
    "targetUnmet": true,
    "noActionableChange": true
  }
}
```

## 本机如何验收

打开研究记录中的「[研究历程](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioSearchHistory.java)」，翻到「第 3 步 · 优化来源对照」。先看对应版次和本轮是否通过，再看估计区间、依据与待核对页面。

1. 先核对授权、检索、协调者决定、版本、绑定码和首投资料。对照真实正文核实摘录和实际差异，再检查区间与停止条件。通过后才编译并保存新版，同版复核沿用现有构建，两者都要回读题名、正文、PDF 和构建记录。
2. 在 `research/optimization/round-<序号>.json` 留下首投、目标、前后版次、本轮请求和规则、前次估计、比较和检索对照摘要。首次同版复核的前后版次相同，不会产生空白修订。若手动换稿后只有旧版首投资料，`priorEstimate` 填 `null`，旧数字仍可在原首投资料中回看。
3. 同目录的 `round-<序号>-sources.md` 对照前后估计、依据、风险与本轮回传检索页。网址匹配只说明这次检索回传了该页。无回传页、没有匹配或政策未查明都会提示复核。
4. 本版须有 `REVISIONS`、`BUILD`，并且只有一个有效结束回执 `TARGET` 或 `EXHAUSTED`。明确确认可采用的中间修订只保留前两项，留在第 3 步。指令、稿件或首投变化时须重新核对。报告缺失或摘要不符时不能沿用旧比较。

## 版本差异与源码

主笔自评通过后，程序先在本次交付正文的书目之前逐字查找 `claim`、`support` 和 `after`。若有字段找不到，程序一次列出所有错位的字段名，交回同一主笔[修正格式](README.md#收到答案后怎样处理)。只修正摘录时可以保留初次答复选中的 `@manuscript/main.tex`，这时使用该次交付已冻结的正文。修正会用到模型额度，不会重新检索或打开当前工作文件。正文缺少依据时应说明缺口，留待下一轮研究。正式采纳时仍会检查摘录、改动和原稿之间的关系。

本轮自评通过的自动答复不再按旧规则要求摘录至少 8 个有效字符、中文说明至少 4 个有效字符。程序仍逐字定位原文。判断 `claim` 和 `support` 是否不同、`after` 是否为新增论证时忽略空白，保留大小写、小数点和数学运算符。格式差异本身不能证明论证有改进。

只有完成报告才会把协调者的完成判断与本轮请求、答复和本版回执关联起来。旧报告保留原有判读，手工改稿不会自动获得本轮判断或结束回执。

基线 `23a94666a` 已支持实际修订和两种同版复核，文字说明与摘录受 4096 字符限制。检索对照分别展示至多 128 个不同页面和 128 条引用线索。工作区已移除这些固定限制和优化报告单独设置的回读上限。页面比对范围仍取决于本轮客户端实际回传的资料。

工作区提供[完整稿格式检查](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ManuscriptSubmission.java)和[正文文件标记](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ManuscriptDelivery.java)。仅当本轮明确提供编辑指令且确有新稿时，才在工作区编辑 `manuscript/main.tex`，在 `body` 填 `@manuscript/main.tex`。续写前先核对[同版留下的修改](README.md#主笔怎样续写和交稿)和本轮正式稿。保留原稿的同版复核仍直接填写原正文。

修订稿通过交付格式检查后仍需实际编译。本机能定位排版行错或预检问题时，保留当前正式稿，自动在第 3 步继续。同一授权下，稿件、研究规范和玩家指令均未变化时，主笔能看到此前未采用的交付和对应的修正提示。通过工作区交稿时，先读留下的正文和本轮正式稿。不会把任意异常文字、编译器路径或原始日志拼进请求。缺少排版程序、无法确认存档成功等本机故障需先处理，待修稿保存情况以研究记录为准。

可对照[优化派发与归档](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/OptimizeStage.java)、[修订与停止条件](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/OptimizeStageProposal.java)、[检索对照](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/OptimizeStageSearchReport.java)、[首投核对](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/JournalStage.java)和[步骤回执](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/workflow/StepReport.java)。
