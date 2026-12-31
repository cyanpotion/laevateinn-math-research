# 第 1 步　开题查重与英文初稿

**通过这一关，书架里应有一版能回读的英文稿、书目、PDF 和构建记录，研究记录里还应有本轮前作对照。** 如果已有文献完整回答了核心问题，程序会先停下来让你决定是否改题。

## 莱雯婷按哪种情况交稿

本步由协调者交付，实际公开检索须由通道确认。下表的材料填在 `data` 中。题目、稿件版本和玩家指令以本轮授权为准。

| 情况 | 应交材料 | 接下来会发生什么 |
|---|---|---|
| 原题完成 `COMPLETE` | 检索三栏、`prior`、`title`、`body`、`selfCheck`。省略 `derivative` | 核对前作、编译和回读，全部通过才进入选刊 |
| 撞题 `COLLISION` | 检索三栏、`prior`。至少一条 `relation` 为 `covered`，指出原文位置、适用条件和完整覆盖的理由。确认没有疑问后交 `gaps=[]`，省略 `selfCheck`，停止写稿 | 核对覆盖记录和本轮结论原句，等待选择 A 或 C |
| 选择 A 后找到衍生问题 | 针对新问题重新检索、提交完整稿并重新自评，另填单行字符串 `derivative`，写清新目标和价值 | 请在判断 `novelty` 时核实新目标与原题有实质差异。本机比对原题名和原问题时保留区间括号、分数线、小数点和上下标。通过后另存目标，后续按该目标研究 |
| 选择 A 后再次撞题或受阻 | 再次撞题按 `COLLISION` 交付，保留 `derivative`。找不到可行方向时填 `BLOCKED`，交检索三栏和 `prior`，无需正文 | 再次撞题时，前作对照会注明本轮衍生目标。该目标不会成为后续研究目标。没有通过的衍生目标时，受阻或用完本组轮次会回到玩家选择 |
| 尚未写完 `INCOMPLETE` | 可以只交目前能读的英文 `body`，题名可缺。已经发现完整覆盖时应走撞题分支 | 合规文本可留作未核验阶段稿，不能凭此进入选刊 |

选择 **A** 会保留已有文件，回第 1 步查新题。原题的选刊和验证结果不会自动沿用。选择 **C** 会结束本篇，保留失败记录和文件。详见[撞题与衍生问题](../workflow.md#撞题时暂停由玩家选择)。

## 报告完成前核对什么

标准自动研究中，协调者在同一份[完成答复](README.md#第-1-至-7-步的共同格式)里填写 `data.selfCheck`，无需另发请求。对本轮实际研究的问题逐项[自评](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/CoordinatorDecision.java)。

- `novelty`　已对照前作原文的假设和结论，明确差异，核心问题没有被覆盖。
- `argument`　初稿回答了本题，主要结论有完整论证，没有把猜想或占位文字当作证明。
- `citations`　书目与正文引文相符，足以支持本版相关主张。

三项都能填 JSON 布尔值 `true`，且外层 `gaps` 为空，才报 `COMPLETE`。有待核实的项填 `false`，在 `gaps` 写明缺口和下一步，改报 `INCOMPLETE`。确认完整覆盖时按 `COLLISION` 交回调查。完成答复缺少自评字段或把布尔值写成字符串时，程序会要求修正格式。

### 同一句话在什么情况下算撞题

例如，前作已求出路径的边数，本题求度数之和。协调者可以在摘要里写“前作未覆盖本题核心”，也可以引用针对边数问题的“已覆盖”结论。程序按本轮目标、每条前作的 `relation` 和协调者的明确判断处理。引号、否定词和类比用语都不会改变结果。

- 只借用了前作的一个结论时，协调者应说明适用条件和剩余差异。报告 `COMPLETE` 却有任一条 `covered`，程序会先退回核对，既不要求补写正文，也不写入正式稿。
- 报告 `COLLISION` 却还有缺口，或同时勾选了 `selfCheck.novelty=true`，程序会保留问题并继续本步。只缺书目位置等格式字段时，按[共同格式修正规则](README.md#收到答案后怎样处理)交回原角色，复用本轮检索。若原文尚未查到，需要再次检索时应报 `INCOMPLETE`。
- 只有同版调查、完整的前作对照和撞题判断相符时才登记撞题。即使 `quote` 包含引号，能从摘要逐字找到即可。检索页记录不能证明模型读对了原文，前作是否足以覆盖核心仍可能误判。

## 核对每个字段

| 字段 | 格式和用途 |
|---|---|
| `channels`、`terms`、`limits` | 依次写实际查过的渠道、检索词与别名、未查范围和局限。每栏优先用非空单行字符串，多项用顿号分隔。也接受非空单行字符串数组。只有 `limits` 可单独写“无”，不得与其他内容并列 |
| `prior` | 非空对象数组，按书目顺序排列，首项对应正文 `[1]`。同一文献合并，网址的页内片段不同也不能重复登记 |
| `prior[].reference` | 单行书目原文，含作者、题名和四位年份，不带编号或链接 |
| `prior[].url` | 具体文献的公开 HTTPS 永久链接，须有文献路径。去掉查询参数、登录信息和临时授权 |
| `prior[].locator`、`assumptions`、`result`、`comparison` | 每项各用单行字符串。用中文说明原文页码或定理号、适用假设、原结论，以及和本题的共同点与剩余差异 |
| `prior[].relation` | 只填 `covered`、`partial` 或 `different`，依次表示完整覆盖、部分重合或不同。题名相似不能证明完整覆盖 |
| `title`、`body` | 单行英文题名和完整英文正文。不要带署名、凭据、文件路径、代码围栏或 TeX 文档外壳 |
| `derivative` | 仅在你选择 A 后提出新目标时填写，使用一个非空单行字符串 |

**英文初稿不附书目。** 正文第一行用 `# Abstract`，写英文摘要，再以 `# Introduction` 开始引言。引言后须有明确结果和完整论证，建议用 `Proof` 另起一段。节标题用 `#` 至 `###`。把引用编号放在对应主张的同行同句、句末标点之前，每项前作都要引用，连续编号写成 `[1][2]`。游戏按 `prior` 生成 `# References`。行内公式用 `$...$`，独立公式用 `$$...$$`，JSON 字符串中的反斜杠写两次。

## 一份完整的原题示例

以下只展示 `data` 的格式。题目、书目和自评均为合成示例，不能据此认定结论有新意。真正研究时须换成本轮查过的文献与定位。

```json
{
  "selfCheck": {"novelty": true, "argument": true, "citations": true},
  "channels": "合成期刊目录、合成预印本目录",
  "terms": "finite path、degree sum、edge incidence",
  "limits": "教学示例只覆盖合成目录，未查其他语种",
  "prior": [
    {
      "reference": "A. Example, A Definition of Finite Paths (2020).",
      "url": "https://example.org/finite-paths",
      "locator": "第 2 页定义 1",
      "assumptions": "有限无向简单图",
      "result": "给出有限路径的定义",
      "comparison": "沿用路径定义，本稿另行推导度数和",
      "relation": "partial"
    }
  ],
  "title": "Counting incidences on finite paths",
  "body": "# Abstract\nWe count vertex-edge incidences on finite paths.\n\n# Introduction\nWe use the definition of a finite path in [1].\n\nTheorem. Let a path have $n$ vertices, where $n \\ge 1$. The sum of the vertex degrees is $2(n-1)$.\n\nProof. The path has $n-1$ edges. Each edge contributes one to the degree of each of its two endpoints. Summing these contributions gives the result."
}
```

若前作已证明完全相同的结论，应据实重写该条的 `result` 和 `comparison`，填 `relation` 为 `covered`，按撞题分支交回调查。只有你选择 A 后，才可改查其他问题，例如另行研究给边赋权后哪些计数公式仍成立。

## 在本机看什么

打开研究记录中的「[研究历程](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioSearchHistory.java)」，翻到「第 1 步 · 开题与前作对照」。可检查前作编号、检索页和覆盖关系。若本轮保留了未核验的正文，可在「阶段稿 · 只读」查看。

- `research/opening/attempt-<序号>-prior.txt` 保存前作对照、回传检索页和未匹配编号。`PRIOR_WORK` 回执绑定这份文件的摘要。回传页匹配仅便于定位，不能证明已读完原文。撞题时签发的是 `OVERLAP`。
- 选择 A 后，通过的衍生目标保存在 `research/opening/goal-<摘要>.txt`，另有 `DERIVATIVE` 回执。重开后，后续研究和本机查重都会读取完整目标。旧档沿用原文件名，超过 8192 字节的目标也能回读。程序对照本篇论文、同版前作检索的请求和完整文件摘要，再检查隐私。文件缺失、被改动或未通过检查时，程序不会采用其中的目标。
- `editions/v001/` 是第一版的例子。程序回读 `main.tex` 中的题名、正文和书目，核对 `main.pdf` 与 `build.json`，检查 PDF 首页可读性和全文引文编号。相应回执为 `MANUSCRIPT`、`BIBLIOGRAPHY`、`PDF`、`BUILD`。文献内容仍要在第 6 步核验。
- 缺少已确认的检索、覆盖判断与状态冲突、公式或书目有误、构建或回读失败都会阻止通过。请按研究记录中的具体缺口核查。原题尚无正式版时，部分在归档前被退回的完整答复也能保留英文文本。`research/opening/attempt-<序号>-partial.txt` 只供核对，不会生成正式版。改题未经授权、材料含私人信息或前作已覆盖时不能靠阶段稿绕过检查。

## 版本差异与源码

写入正式初稿前须有协调者的本轮判断。缺少判断时，即使正文带有 `Theorem`、`Proof` 等标题，合规的英文文本也只能留作未核验阶段稿。正文用普通段落论证也可以通过。英文正文、引文结构、隐私、检索和构建仍要核对。[完成报告](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/workflow/StepReport.java)将协调者判断与本轮请求、答复和本版回执关联起来。旧报告沿用原有判读，手工编辑稿件也不会补出协调者判断。

基线 `23a94666a` 的开题收件限制为前作最多 100 条，检索三栏各最多 32 项，合并后每栏及各单行资料最多 1500 字符。工作区已移除这些固定限制，仍逐项检查类型、内容和隐私。开题归档会核对客户端实际回传的全部可用页面，旧档若只核对了前 128 条会保留提示。正文还须通过本机排版检查。

工作区提供[完整稿格式检查](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ManuscriptSubmission.java)和[正文文件标记](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ManuscriptDelivery.java)。仅当本轮明确给出文件编辑指令时，才按指令编辑 `manuscript/main.tex`，在 `body` 填 `@manuscript/main.tex`。文件仍写上述英文正文。若[同版留下了草稿](README.md#主笔怎样续写和交稿)，请先读已有内容再续写。普通回复直接填全文。

初稿排版失败时，若本机能定位到编辑器行号，或明确判定为排版预检不通过，主笔能从开题历史看到未采用的答复和相应提示。题名为第 1 行，正文从第 2 行起。未核实的文件路径、权限错误和异常原文不作为排版建议发送。

可对照[开题判定](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/OpeningStage.java)、[前作与检索记录](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/OpeningStageSearch.java)、[未核验阶段稿](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/OpeningDraft.java)、[衍生目标](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/OpeningGoal.java)、[正文排版](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/ArticleSource.java)和[流程状态](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/workflow/ResearchRun.java)。
