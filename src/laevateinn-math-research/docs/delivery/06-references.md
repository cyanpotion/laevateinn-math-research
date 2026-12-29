# 第 6 步　核验全部书目与引用

进入第 7 步前，最新版必须有**已封存的初核表、独立盲核表、逐项对照结果、本机回执和独立模型复核意见**。你可以从研究历程找到当前版本和缺口。每个 `R` 代表一条书目，每个 `C` 代表正文里的一次引用。同一篇文献在正文中用了三次，就要查一条书目和三处主张。

第 6 步的初核与对照仍须检索公开网页。主笔可用 [Crossref 查询工具](05-review.md#查证更正与撤稿)补查已核实的期刊 DOI，核对更正、撤稿通知及其对应版本。索引没有列出通知时，请在 `basis` 说明查证范围和局限。游戏先检查本轮网页检索证据，再合并成功查到的记录网址。盲核者单独检索，不读取主笔的查询记录。

## 先判断这一轮要交什么

| 当前情况 | 交付者与 `data` | 本轮能确认什么 |
| --- | --- | --- |
| 本版缺第 5 步审稿依据，且未跳过第 5 步 | 独立审稿者和协调者按[第 5 步格式](05-review.md)补审。公开规范在各自 `data` 中另填字符串 `reviewRules`，原样复制本轮给出的第 5 步规范摘要。私人规范由本机绑定，不回填 | 补足本版审稿依据后另轮初核。补审结论只适用于审稿 |
| 初核 | 协调者交 `mode="audit"`，结论填 `INCOMPLETE` | 清点本版全部引用并封存首表 |
| 盲核 | 新的独立只读会话交自己的 `mode="audit"`，只看同版稿件与索引，不读初核表和历史结论 | 全查完才填 `COMPLETE`。已查实的错误仍须列出。尚未查明时填 `INCOMPLETE` |
| 对照 | 盲核交表后，协调者交 `mode="compare"` | 所有分歧和旧问题都已解决才填 `COMPLETE`，本机随后核验 |
| 独立复核 | 本机核对通过后，读同版匿名材料，按[独立复核格式](#独立复核如何交付)返回分项意见 | 证据齐全、各项通过且材料未变更，才可进入第 7 步 |
| 修稿 | 协调者交 `mode="revise"`，结论填 `INCOMPLETE`。初核前或拿到盲核后均可修订 | 编译并保存新版，旧表失效，重走本版核验 |

**补审中的评分分歧和引用对照分开处理。** 补审沿用第 5 步的[同稿分差裁定](05-review.md#同稿分差怎样裁定)。相邻两轮独立审稿都看不到旧分。游戏列出可裁定分歧后，协调者若要以 `COMPLETE`、`clear=true` 结束本轮且不改稿，须附 `data.adjudication`。使用公开规范时，它与 `reviewRules` 同级。未核清就报 `INCOMPLETE` 并列出缺口。裁定后分项或精确综合分仍不同，继续补审。进入引用对照后，初核与盲核的分歧另填 `rulings`，不填审稿的 `adjudication`。

初核、对照和修订示例只展示 `data`。示例文献和链接均为虚构，实际交付须逐篇查阅原件。会话标识、读写权限、检索记录、时间和本机回执由游戏记录。

**先区分补审和引用核验。** 两条通道做补审时，独立审稿人必须公开检索，主笔按需检索。双方可按授权查阅[同版稿件和可用的证明材料](05-review.md#审稿和补审能查哪些材料)。独立审稿人不能写文件或运行命令。主笔可在[本篇工作目录](README.md#主笔怎样续写和交稿)执行联网命令，但这不能替代要求的网页检索记录。进入引用核验后，初核、盲核和协调对照均须各自检索。引用盲核者没有本机工具，也不能调用补审的只读工具。最后的独立复核不检索。

**主笔和游戏各做什么。** 公共规范描述完整流程。主笔每轮按要求交回初核表、对照裁定或修订稿。游戏负责正式稿 PDF 的重建与冻结、本篇 Git 提交和回读、归档证据、另派独立盲核和安排补验。主笔工作目录可以没有正式 Git 库或成稿 PDF。初核结束仍报 `INCOMPLETE`，说明盲核与对照待执行。所引文献原件的检索、页序及逐字证据仍按原规则检查，实际缺口随编号交给下一轮。

**协调者如何接续。** 游戏每轮更新本篇工作目录的 `request.txt`，其中包括同一步、同账号、同通道的获准历史。重启、换步骤或换号后，原有文件仍可见，使用前先核对版本。若输入需要分页，最后一条记录属于本版且有诊断，首屏会在首段后附上最新诊断与复核意见。可以先按 `R`、`C` 编号核对缺口，再读完整记录。诊断过长时，按 `[next offset=N]` 用 `research_tools.read_file` 继续读 `request.txt`。位置按原文件的 Unicode 码点从 0 计，完整历史和最近一轮的起点都保留。[历史资料](../automatic-research.md#博士怎样找到上次的诊断)只供定位，不能代替本版核验，只有主笔会收到这份完整历史。

## 冻结稿和编号

- 在完整英文正文末列 `# References`。每行一条，按 `[1]`、`[2]` 连续编号，含作者、题名、年份和行末唯一的 HTTPS 来源链接。来源不能重复或含登录信息，每条至多给出一个 DOI。
- 正文标记放在所支持主张的同行、同句、句末标点之前。多篇并引写成 `[1][2]`，逐条展开范围。数学区间和下标放入公式。每条书目都须被引用，每处引用都须能找到书目。不同主张分别标引。
- `R1` 对应书目 `[1]`。`C1`、`C2` 按正文出现顺序编号。索引的 `P1` 指稿件 PDF 第 1 页。模型另查所引原文并填写原文位置。
- 下列 `R`、`C` 编号均为前缀加正整数字符串。编号数组内部不可重复。`pending` 列仍待核的编号。`omissions` 列应引未引的正文行号，按修改前的正文从 1 起算，题名不计，空行占行号。不能指向空行、标题或书目。同一行两处漏引写 `[2,2]`。各表查清为空才交 `[]`。

## 初核表与独立盲核表

| 字段 | 填写要求 |
| --- | --- |
| `mode`、`rows` | `"audit"` 和对象数组。每条书目、每次引用各交一行，`id` 唯一且与冻结稿对应 |
| 每行的 `quote`、`locator` | 单段可填连续原文字符串。跨页可填 `[{"page":2,"text":"前提原文"},{"page":3,"text":"结论原文"}]`。每段须在同一登记原件中按实际页序定位，`locator` 填章节或论证位置。不能只抄页码或标点。确知 PDF 实际页序时单独写 `PDF p.2`，从 1 起计。只有印刷页码或章节时如实写明 |
| `R` 行的 `origin`、`corrections` | 前者逐字复制该书目末尾来源，后者填写实际查阅的勘误或撤稿渠道。两者都用 HTTPS。若显式指定端口，须填写 1 到 65535 之间的有效端口号。初核或盲核填错时由原角色修正，修正后仍须核对来源 |
| `C` 行的 `ref`、`claim`、`use` | 对应的 `R` 编号、同句连续原文主张和用途。短公式也可定位，主张须包含编号以外的字母或数字，不能只抄编号。用途见下表 |
| 每行的 `checks` | 对象，键恰好覆盖本行适用指标。每个值含 `result` 和 `basis`。结论取 `PASS`、`FAIL` 或 `PENDING`。逐项依据为非空单行文字，写清版本、日期、原文核对范围和影响，数学项还要核对假设、边界和结论 |
| `faults` | 对象，三个键都要填编号数组。`UNDISCLOSED_SECONDARY` 为未披露二手转引，`FABRICATION_OR_ATTRIBUTION` 为虚构或错误归属，`SUBSTANTIVE_ERROR` 为实质性引用错误 |
| `pending`、`omissions` | 分别交待核编号数组和漏引行号数组 |

| 行或用途 | `checks` 中逐项交付的键 |
| --- | --- |
| 书目 | `AUTHENTICITY` 真实性、`METADATA` 书目信息、`CORRESPONDENCE` 双向对应、`CORRECTIONS` 撤稿与勘误。书目给了 DOI 时另加 `DOI` |
| `NAVIGATION` 导读 | `CORRESPONDENCE` |
| `SUBSTANTIVE` 实质性引用 | `CORRESPONDENCE`、`ORIGINAL_TEXT` |
| `MATHEMATICAL` 数学引用 | `CORRESPONDENCE`、`ORIGINAL_TEXT`、`MATHEMATICS` |

```json
{
  "mode": "audit",
  "rows": [
    {
      "id": "R1",
      "origin": "https://example.org/trees",
      "corrections": "https://example.org/trees/updates",
      "quote": "Every tree is connected.",
      "locator": "PDF p.2",
      "checks": {
        "AUTHENTICITY": {"result": "PASS", "basis": "2026-01-02 查阅出版方第一版全文。"},
        "METADATA": {"result": "PASS", "basis": "作者、题名、年份与第一版题名页相符。"},
        "CORRESPONDENCE": {"result": "PASS", "basis": "正文第一处引用指向本条书目。"},
        "CORRECTIONS": {"result": "PASS", "basis": "2026-01-02 查出版方更新页，无影响此结论的勘误。"}
      }
    },
    {
      "id": "C1",
      "ref": "R1",
      "claim": "Every tree is connected",
      "use": "MATHEMATICAL",
      "quote": "Every tree is connected.",
      "locator": "PDF p.2",
      "checks": {
        "CORRESPONDENCE": {"result": "PASS", "basis": "正文标记与树的定义来自同一版。"},
        "ORIGINAL_TEXT": {"result": "PASS", "basis": "第一版第二页原句陈述树的连通性。"},
        "MATHEMATICS": {"result": "PASS", "basis": "两文均以连通无环图定义树，推论包括单顶点树。"}
      }
    }
  ],
  "faults": {"UNDISCLOSED_SECONDARY": [], "FABRICATION_OR_ATTRIBUTION": [], "SUBSTANTIVE_ERROR": []},
  "pending": [],
  "omissions": []
}
```

## 对照与旧问题复查

- `mode` 填 `"compare"`。`compared` 逐一列出全部 `R` 和 `C`，并提交 `pending`、`omissions`。
- `rulings` 是对象数组。只为两表在同一编号、同一指标上的 `PASS` 与 `FAIL` 分歧各交一次裁定。`id` 填编号，`metric` 填指标键。有一方待核时须补查。
- `rechecks` 也是对象数组。每个旧问题和本轮三类错误中仅一方提出的问题都须复查。`id` 照抄清单问题号，同版漏引按[误报复核](#同版漏引误报怎样复核)逐项处理。其余问题的 `now` 填当前编号，同版仍对应原编号。`I2-C1-MATHEMATICS` 指第 2 版第 1 处数学引用问题，`I2-L5-OMISSION1` 指该版第 5 行第一处漏引，补引后须对应新版 `C` 编号。旧档直接列 `R1` 或 `C1` 时也照抄。条目合并后每个旧问题仍须单独复查。
- 跨版本拆分时，同一个 `id` 可对应多个不同的 `now`。例如一处引用拆成两处，要给同一个旧问题交两行，分别核对两处主张。相同的 `id` 和 `now` 不能重复。每行都须有自己的短引、位置、结果和依据。任一行仍有问题或待核，整项就没有通过。
- 条目重排后，编号相同的文献可能已经改变。主笔和最后复核者可参考 `coverage.sameSourceCandidates`。游戏按原版完整来源网址比对，`workByIssue` 给出旧问题在本版同址的书目编号，`citationsByWork` 列出这条书目对应的引用。缺少候选时仍须逐项核实。若改引其他来源，在 `basis` 说明换源理由以及新原文怎样支持这处主张。盲核者不会收到初核意见。
- 除下文同版无需外引的情形外，两种对象都另交 `quote`、`locator`、`result`、`basis`，要求同上。以下假设盲核质疑数学适用条件，且当前是第 3 版，已补上第 2 版遗漏的引文。

```json
{
  "mode": "compare",
  "compared": ["R1", "C1"],
  "rulings": [
    {"id": "C1", "metric": "MATHEMATICS", "quote": "Every tree is connected.", "locator": "PDF p.2",
     "result": "PASS", "basis": "核对定义，单顶点树也满足连通条件。"}
  ],
  "rechecks": [
    {"id": "I2-L5-OMISSION1", "now": "C1", "quote": "Every tree is connected.", "locator": "PDF p.2",
     "result": "PASS", "basis": "新版已在原主张句末补引第一条书目。"}
  ],
  "pending": [],
  "omissions": []
}
```

### 同版漏引误报怎样复核

**当前仍有人报漏引，本轮就不能通过。** 初核、盲核或主笔对照的 `omissions` 只要有一处有效行号，就保留问题。行号无效时由填表者修正，复查旧编号填错时由主笔修正，盲核者看不到旧报告。确实缺引或正文还留有待补标记时，按[修订交付](#修订交付)补引。

若怀疑旧报告有误，保留原报告和编号，按下列流程复查同一份冻结稿。无需为复查另存一版。

1. 主笔重做本版全量初核并封存。再开独立盲核，从头全查。盲核交表后，主笔重新逐项对照。三份答复都须显式填写 `"omissions": []`。省略字段或只在对照时清空数组均不够。
2. 在 `mode="compare"` 的 `rechecks` 内，每个同版漏引旧 `id` 单列一行。`claim` 从该编号指向的正文行逐字连续摘录受质疑的主张，首尾不带空白，至少含引用标记以外的字母或数字。同行多项也要按各自编号分别说明依据。
3. 核清后每项填 `"result": "PASS"` 并按下表提供依据。本机核对通过后，独立终核再逐项判断误报解释能否成立。终核未通过仍待核，不能凭主笔的 `PASS` 进入第 7 步。

| 复查结果 | `now` | 逐项证据 |
| --- | --- | --- |
| 正文已标引 | 当前 `C` 编号 | 引用标记须在原行。`claim` 在标记所在句中与初核、盲核各自摘录的该处主张都须有标记外的字母或数字重叠。给出登记原件的 `quote`、`locator` 和支持该主张的 `basis`，仍须逐字核验原文 |
| 本文自行推出，无需外引 | 显式填 `null`，不能省略或加引号 | 省略 `quote`、`locator`。`basis` 写明本项为何无需外引、本文推导的位置和推理依据。缺原件或未查明都不能作免引理由 |

例如，第 2 版曾报告第 2、5 行漏引。重查后，两表都已核实第 2 行的 `C1`，第 5 行是本文的直接计算。下例沿用前面的虚构书目，假定没有其他分歧和旧问题。

```text
# Introduction
Every tree is connected [1].
# Example
We put two marks on each of three edges.
There are six marks in total.
# References
[1] A. Example. Trees. 2025. https://example.org/trees
```

```json
{
  "mode": "compare",
  "compared": ["R1", "C1"],
  "rulings": [],
  "rechecks": [
    {"id": "I2-L2-OMISSION1", "now": "C1", "claim": "Every tree is connected",
     "quote": "Every tree is connected.", "locator": "PDF p.2",
     "result": "PASS", "basis": "第 2 行同句已标 [1]，两表均记为 C1。第一版第 2 页明确给出树的连通性。"},
    {"id": "I2-L5-OMISSION1", "now": null, "claim": "There are six marks in total.",
     "result": "PASS", "basis": "本文第 4 行规定三条边各标两次，第 5 行直接计算 3 × 2 = 6，无需引用外部结论。"}
  ],
  "pending": [],
  "omissions": []
}
```

这两种写法仅用于同版漏引旧问题。改稿后，旧版漏引仍须逐项对应新版 `C` 编号，其他待办沿用原复查格式。

## 修订交付

`mode` 填 `"revise"`。`issues` 列出本轮改动涉及的旧 `R` 或 `C` 编号。仅修无编号漏引时交 `[]`，把漏引列在 `omissions`。`pending` 单列仍待核的旧编号。`reason` 不能为空，写清原因、来源位置和影响。`title` 是单行英文题名，`body` 是有实际改动的完整英文正文和书目，不能只给差异。不得删去必要引用或缩减主张来取得通过。

```json
{
  "mode": "revise",
  "issues": ["C1"],
  "pending": [],
  "omissions": [],
  "reason": "原标记与主张分属两句，依据第一版第二页移回原句，结论不变。",
  "title": "Trees",
  "body": "# Introduction\nEvery tree is connected [1].\n# References\n[1] A. Example. Trees. 2025. https://example.org/trees"
}
```

修订稿用普通段落和 `#` 至 `###` 节标题。行内公式 `$...$` 不跨行，独立式 `$$...$$` 不放题名或节标题。只用本轮列出的公式命令，不加文档外壳、宏、环境或代码围栏。若本轮明确提供[工作区交稿方式](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ManuscriptDelivery.java)，协调者可在 `manuscript/main.tex` 交完整正文和书目，并把 `body` 精确填为 `"@manuscript/main.tex"`，题名仍单独填写。初核和对照不选用该文件。正式版变化后，下次打开工作目录时，游戏把已有正文移入 `history/`，未提交的旧稿也会保留。

修稿时可按本轮提示附 `proofDraft` 对象。公开规范含 `rulesVersion` 和 `data`，私人规范只交 `data`。内层按[第 4 步候选格式](04-proof.md)，行号对应新正文。未改稿、不能覆盖全部目标或没有该项要求时省略整个对象。草案要按新版通过第 4 步本机核验和独立全文复核。

若本组最后一轮正式保存了新版，且本机确认须[补验全文证明](../automatic-research.md#第-56-步修稿后怎样继续)，在本次有效委托内先给第 6 步续组，再回第 4 步。第 4 步有剩余轮次就沿用，用尽才另续一组。补验通过后回第 6 步，按需补审，再对新版做全量初核和盲核。

## 本机怎样验收

**原文从哪里来？** 已授权的自动研究收到有效初核答复后，会在核对来源前[尝试获取 arXiv 公开原文](../sources-desktop.md#第-6-步怎样自动获取公开原文)。只处理冻结稿书目中未登记且无冲突的条目。`origin` 仍照录书目链接，不能换成下载地址。游戏核对 PDF 首页的编号和版本戳，未指定版本时须从戳中读出实际版本。若书目已指定版本而首页无戳，游戏会交叉核对官网直接返回的版本文件名、规范链接、字节数、同版摘要页和 PDF 首页完整题名。版本戳冲突或残缺时不能用摘要页替代。核实的 PDF 保存在本机，全部页参与短引定位。仍须提交检索记录，完成独立盲核、对照和独立复核。

**更正作者等书目信息后还要再下载吗？** 自动修稿时，若本篇紧邻的上版已自动取得 arXiv 原文，两版都只列这篇文献一次，网址逐字相同且明确指定同一版本，游戏会核对本机原件的身份、摘要和首页版本戳。无戳原件须能用下载时保存的本机回执复核版本、文件摘要和首页完整题名。登记未移除、无冲突且新版还没有资料档案时，可直接沿用原登记页码。不会重新下载或扩大范围，新版的引用仍须逐处重核。若为手动登记的原件、网址没指定版本，或登记页码已排除首页，更正书目信息后请在新版核对并登记原件。

1. **核定范围。** 游戏按本版正文和正式 PDF 逐页比对引用的数量、顺序、页序，关联构建记录。两份表须覆盖同一份清单，各处用途一致，摘录的正文主张须有重叠。
2. **核对证据。** 自动修稿时，书目和原件都没变的资料可[沿用上版登记范围](../sources-desktop.md#自动修稿后还要重新登记吗)。游戏在本机用登记的同版来源 PDF 逐页查找。短公式可以用作定位，不能截断单词或小数，不能把不同页面拼成一句原文。分段引文逐段核对，段与段之间能否支持结论还需语义复核。明确填写 PDF 实际页序后，只在所填的登记页查找。同一句在其他页的页眉重复不会影响这一页的命中。没有指定页序时，需要在全部登记范围中只命中一页。页码填错、超出登记范围或片段未命中均须修正。下一轮提示会指出出错的编号、分段和已填页序。若游戏自动登记的公开原文只在数学标点旁的空格上有差异，且修改建议唯一，主笔还会看到自己提交的引文在哪个字符后可能要增删空格。提示不含 PDF 原文。手工登记的本机文件不提供此建议。修改后必须重新逐字定位。遵守本轮规范及来源的引用要求。定位成功后还要核实原文是否支持主张。检索结果中的勘误网址只供对照。模型填 `PASS` 却在依据中写明未核实，也要重新查证。
3. **核对独立性和结果。** 初核封存后才可开始独立盲核，盲核提交后才能对照。两表和对照必须有各自实际检索和提交记录。七项指标按各自适用范围全数通过，零分母须有不适用依据。三类错误均为零，分歧和旧问题逐项解决，无待核、漏引或缺失证据。协调者的最终结论须明确覆盖本版全部书目和引用且无遗留问题。
4. **复核并归档。** 游戏复核本版证明与适用的审稿记录，在本篇 `references/` 保存核验材料并核对提交回执。进入后续步骤时还会回查初核、盲核、对照、稿件 PDF、构建记录和摘要。单独一张表不能替代这些证据。

## 独立复核如何交付

正式对照本机检查齐全后，另发一次独立只读请求，计入预算。输入含本版匿名上下文 `context`、本轮协调者原答 `originalReply`、盲核原答 `blindReply` 及本轮程序原始证据 `evidence`，不附主笔历次记录。证据由冻结稿、初核、盲核、裁决、问题编号、覆盖统计、七项指标和错误统计构成。核对程序在评审前后读取同一版材料。该次评审不调用工具或搜索，缺必要原文时须报告证据不足。

冻结正文、封存的初核表和盲核表在 `context` 与原答复、`evidence` 完全对应时，游戏将上下文中的重复副本换成位置提示。字段、引文页序或文字有差异时保留原上下文。两份原答复、摘要绑定和整份程序证据不变。格式纠错带本轮任务、上次未通过的答复及具体原因，主笔继续研究时仍能查阅完整历史。

[评审模型](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceVerdict.java)逐项审阅依据及其上下文，区分已解决的历史问题和仍在影响本稿的疑点。盲核查完并上报错误，仍可认定它完成了盲核。如果协调者没有解决这些错误，本版不能通过。程序保留明确列出的 `FAIL`、`PENDING` 和问题编号，不再靠 `basis` 里的词语自动指定未解决问题。

同版漏引复查时，终核者按旧编号回到原行，逐项核对 `claim`、上下文和 `basis`。对已标引的主张核对来源支持，对免引的主张核读本版推导。三个空数组本身不足以推翻旧报告。查实仍有漏引时，`outstandingIssues` 和 `repairs` 都填 `FAIL`，证据不足填 `UNKNOWN`。有疑点时在 `problem` 注明旧 `id` 和本版引用编号，免引主张注明旧 `id` 和正文行号。

返回 `executionSha256`、`checks`、`status`、`problem` 四个字段。原样回显本次证据摘要。下例展示“材料没有支持 C1 主张”的结果。

```json
{
  "executionSha256": "此处原样回显请求所给的摘要",
  "checks": {
    "coverage": "PASS",
    "blindConclusion": "PASS",
    "coordinatorConclusion": "FAIL",
    "tableAgreement": "PASS",
    "sourceSupport": "FAIL",
    "outstandingIssues": "FAIL",
    "disagreements": "PASS",
    "repairs": "FAIL",
    "evidence": "PASS"
  },
  "status": "FAIL",
  "problem": "C1 的数学依据只支持有限图，本稿的结论没有此前提，协调裁决未消除该问题。"
}
```

任一分项失败填 `FAIL`，无失败但依据不足填 `UNKNOWN`，全部确认才填 `PASS`。通过时 `problem` 为空串，否则写具体缺口。失败时保留归档链接并把反馈带给下一轮协调者，不把本次结论泄露给盲核者。

本次委托允许续组且仍有效时，只有本组末轮刚结算、同版仍有可修复缺口，才会在第 6 步[自动续组](../automatic-research.md#哪些情况会自动续组)。例如原件可查，引用位置需要修正。复核者填 `UNKNOWN` 表示证据尚不充分。若是请求受理情况未知，须先核对该请求，不能据此续组重发。暂停、人工操作、原件不可访问或重开旧档都不会触发自动续组。续组不增加预算，重启后须重新授权。

| 遇到的缺口 | 后续处理 |
| --- | --- |
| 检索完成却没有可核对的网页来源 | 本轮不采纳答复。在委托和预算允许时，缺初核表就重做初核。已有同版封存且规范、指令和文件核对通过时，保留初核，重新独立盲核和对照。独立终核只读本版证据，不额外要求新检索。受理情况不明时先核对原请求 |
| 表格缺项、裁定遗漏、短引未匹配或两表主张不一致 | 原件可用时核准原句、版本和页码，补查后再交完整表。双方确认的错误要修稿 |
| 同版旧漏引经重查可能是误报 | [重做全量核验](#同版漏引误报怎样复核)，主笔逐项复查，交独立终核判断。任何一方仍报漏引就不能通过 |
| 查实漏引、引用错位、公式或排版预检失败 | 按原行号或编号修正并交完整新稿。预检未通过时保留原稿。编译另存后先回第 4 步核验新版证明并取得独立意见，再回第 6 步按需补审，重做全量初核和盲核 |
| 来源未登记、失效、不可访问、对应多版、登记页无可搜索文字，或指定页超出范围 | 在「研究记录 → 研究助手 → 资料档案 → 登记资料」核对本版原件、出处、版本、权限和页码。详见[补齐来源原文](../automatic-research.md#第-6-步怎样补齐来源原文) |
| 缺正式 PDF、构建或存档无法确认，手改证明冲突，或需要你授权 | 按「处理研究」提示核对本版和本机环境后再继续。第 6 步不能跳过 |

## 基线与工作区

基线 `23a94666a` 已有上述分轮核验、问题追踪和本机验收。该版书目和引文合计超过 1,000 条时会中止，漏引、编号数组和勘误网址对照也有条目限制。当前工作区撤去这些条目限制、核验表单行字段的 2,000 字符上限和核验记录的 4 MiB 门槛，支持五位以上编号，仍逐项核对。单行字段仍须非空且不含控制符。原文短引已取消固定字数范围，保留同页、连续和唯一定位要求。修订稿另须通过[正式排版检查](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/notebook/ArticleSource.java)。旧表省略 `omissions`、旧修订省略 `pending` 时可兼容读取。兼容读取不替代同版漏引误报复核要求的三份显式空数组。

五位及以上编号需要改变相邻书目的分行时，新稿使用第 4 版排版模板。已存档的稿件按各自的原模板重建，不会仅因模板升级而改写。

自动获取 [arXiv 公开原文](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/sources/PublicPreprint.java)也是基线之后新增的功能。工作区新增的[格式检查](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceSubmission.java)可指出字段位置和填写要求。协调者填 `INCOMPLETE` 时，只检查已交初核表或修订稿的格式。仅汇报待核项、漏引或空表时，仍须判断是否缺少本机资料。是否调用取决于[本轮交付流程](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)和所用版本。工作区改动尚不能说明当前客户端已启用该功能。

实际验收可查[分轮流程](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceStage.java)、[冻结稿索引](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceStageInventory.java)、[核验表和对照](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceStageTable.java)、[漏引追踪](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceOmissions.java)、[原文匹配](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/sources/SourceDesk.java)、[七项指标和三类错误](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/references/ReferenceAudit.java)及[本机存档](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ReferenceStageArchive.java)。
