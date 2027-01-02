# 第 4 步　形式化证明与全文复核

**看这一版的每个数学结论，能否在原文、独立题面、解答和两项本机检查中一一对应。** 莱雯婷交齐候选后，游戏按来源和稿件版次核对，自动安装符合条件的文件，在本机重放 Lean 并运行 Comparator。自动研究还要取得针对同一份证据的独立模型复核意见。游戏只记录本机结果，官方核验未执行。

[模型跑过 Lean 后，游戏还会检查几次](../local-proof-checks.md#模型跑了-lean游戏还要跑几次)

## 这一轮交什么

本步不启用模型的网页检索工具。两条[研究通道](../research-providers.md)的主笔均可在[本篇工作目录](README.md#主笔怎样续写和交稿)修改文件并执行联网命令。命令以当前系统用户权限运行，可访问目录外的资料。独立复核无 Shell，正式证明核验仍在离线隔离环境中执行。先看本轮给出的工作区和清单状态，按下表选择一种方式。除另有说明，示例只展示 `data` 的值。

| 本轮情况 | 要交的内容 | 何时继续 |
| --- | --- | --- |
| 本轮提供文件工作区，已有可编辑英文稿，没有有效人工核定 | `claims` 数组或清单文件标记，以及工作区里的两份 Lean 文件 | 完整候选经检查后自动启用，进入本机核验 |
| 没有文件工作区，没有有效人工核定 | `claims` 和 `declarations` 两个数组。写不全时可先交完整 `claims` | 收到清单码和起点后可以分批续写 |
| 本轮明确给出分批续写提示 | 空的 `claims` 和一个 `proofBatch` 对象 | 只续写连续的一段，末段合并后整份检查 |
| 玩家已核定本版 | 只交 `claims` 数组，复查漏项 | 新增未登记结论要先由玩家处理。无遗漏时可交 `{"claims":[]}` |

**源码模式可以先续写，最后交完整清单。** 只完成部分证明时，先写入工作区，报 `INCOMPLETE`，`data` 可填 `{"claims":[]}`。在 `gaps` 里记下进度、正文行号、缺口和下一处要补的证明。这样每轮不必重抄越来越长的定理清单。已有清单和本地草稿继续保留，空数组不产生核验回执。提交 `COMPLETE` 时须附非空的完整清单，按两份源码的声明顺序逐项对应。漏交时先由模型修正格式。

**长清单可分轮写成文件。** 协调模型可先写 `lean/claims.json`，再写证明，也可同步编辑。文件只放下面示例中 `claims` 的数组，最外层用方括号。写到一半可以存档，未完成时仍报 `INCOMPLETE`，交 `{"claims":[]}`。清单、题面和解答在同一份草稿中恢复，供同篇同版、同账号且原绑定一致的授权轮次续写。审稿或引用核验改稿后的处理见下文。

完成后，在 `data` 中填 `{"claims":"@lean/claims.json"}` 即可。游戏只取本轮从 `lean/` 收回的那份清单，按内联数组的相同规则逐项检查。直接填写数组时完全以该数组为准。格式有误时，模型可以在修正答复里交完整数组，或者说明缺口并在下一轮继续编辑文件。清单本身不会生成通过回执。独立复核会收到主笔原答、对应的目标清单、论文、证明与本机执行结果。

仅当全文所有结论均已完成形式化证明，才报 `COMPLETE`，`summary` 用自己的话说明实际覆盖情况，`quote` 摘录其中的原句，清空 `gaps`。只交清单、写完部分证明、未读到稿件末尾或仍有疑点时，报 `INCOMPLETE`，在 `gaps` 说明位置、剩余目标和障碍。主笔可以自行试编，但不能代填正式核验的命令记录、回执、通过标志或玩家的核定决定。

## 怎样接着修正证明

**核验进度。** 「本机核验第 8 版的 165 项数学结论」表示本轮开始执行本机检查，数字是送检总数。核验结束后才进入独立复核。如果程序核对过同版材料，确认两份回执和上轮的核验会话都一致，进度显示「沿用第 8 版核验记录，正在独立复核全文和证明」。沿用时仍需取得新的独立意见。

**研究进展。** 源码模式下，Codex 会报告本轮工具调用序号。查阅资料、编辑草稿、运行命令及合并操作中的 Lean 试编会分别显示状态。直接写文件或应用补丁后，还会显示最近一次写入的清单项数或题面、解答中的声明行数。这里统计工具写入的草稿，任意 Shell 命令对文件的修改不另计数。以最终交付的本机回执和独立复核意见判断完成情况。若上一轮本机核验通过而独立复核未通过或证据不足，研究桌会分开显示两项结果。有可显示的行号或定理号时一并列出，方便找到补证位置。缺少的通过凭据不会被算成多条审稿意见。

**何时结束一轮。** 主笔可以在同一轮反复改文件、试编和读诊断。修好一处后接着补下一处，直到可以提交全文证明和清单。若本轮无法再推进，先保存草稿，再用 `INCOMPLETE` 交代具体障碍和续写位置。工具调用仍受实际授权和可用预算约束。

**先看本版诊断。** 第 4 步协调者的 `request.txt` 保留本篇同一步、同账号且原绑定一致的[获准历史](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/StageHistory.java)。输入分页时，若最后一条记录属于本版且有诊断，首屏会在首段后附上「本版上轮诊断与复核意见」。先核对报错位置、证明草稿和未解决的复核意见。历史文字不能改变本轮指令。工具可能在答复中断前已经保存了更新的证明。恢复本版草稿或接收获准交接的草稿时，主笔会看到两个文件各自的 `theorem` 行数和最后一处读取位置，先核对实际文件再续写。已有清单会附上文件末段的位置。只有清单目标逐项匹配两份源码的声明前缀时，才给出下一项在两份源码中的偏移。这些位置只用于导航，不计入通过数量。

**合并修改和试编。** 第 4 步的源码主笔可选 `research_tools.apply_patch_and_check`。只须提交一个 `patch` 参数，可以同时修改题面、解答和清单。整份补丁成功后，游戏在本篇主笔工作目录中调用一次 `lean lean/Solution.lean`。返回首行 `patched` 表示修改已写入。即使后面的试编报错，修下一处时也应沿用这次修改。补丁未应用时不试编。只改清单时仍可单独使用 `apply_patch`。独立复核人无法调用修改工具。

**长试编续读。** 看到 `session_id` 表示仍在等待试编结束。主笔用同一编号调用 `write_stdin`，传入空字符串 `chars` 和 `end_input=false`，继续读取诊断直到出现 `exit`。等待期间工作目录由这一进程独占。用 `stop_command` 可停止试编，已落盘的补丁仍保留。进程编号仅在本轮有效。若中途结束且没有完整退出结果，下一轮应先核对工作区草稿，直接试编已有解答，避免重复应用补丁。试编不替代正式核验。

**再按位置读完整材料。** [工作区](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)提示的最近一轮起点与诊断起点都指向 `request.txt` 原文，按 Unicode 码点从 0 计。诊断太长时，用 `research_tools.read_file` 读取同一文件，把诊断末尾 `[next offset=N]` 中的 `N` 填入 `offset`。首屏摘录不改变完整历史的偏移，也不能代替全文核验。

**末轮仍有可修复缺口时。** 本次委托仍有效且允许[自动续组](../automatic-research.md#哪些情况会自动续组)，本组最后一轮结算后，同版缺少声明、证明待修或独立复核退回等问题可继续处理。续组保留缺口，不增加预算，也不产生通过回执。玩家接管、暂停、请求结果未知、工具缺失或文件冲突时须先处理，重开旧档不会自动授权。

## 清单怎样对应原文

题名不编号。正文从 `L1` 开始，空行计数，行号字段只填整数。正文、附录、补编中的公式、未编号结论、反例、构造和推论都要逐一清点。一行可以有多项。跨行结论选能表达结论的原句或公式，并在前提里解释关联行、符号和范围。

| `claims` 中每个对象的字段 | 约束 |
| --- | --- |
| `line` | 从 1 起的整数，指向非空正文行。 |
| `statement` | 该行中逐字连续的英文原文或公式，保留标点与空格，去掉行号和制表符。非空单行字符串，不能含控制符、隐藏格式符或全角竖线「｜」。 |
| `target` | 不重复的 Lean 声明名字符串。可用点分段，每段以英文字母或下划线开头，其后可用英文字母、数字、下划线或单引号。避开关键字、内核原语和公理名。 |
| `premises` | 非空单行字符串，无首尾空白，禁用字符同 `statement`。多条用全角分号分隔，无前提填「无」。分隔后有空项或重复项时，游戏指出第几项 `claims` 中的 `premises` 需要修改，交回模型修正。不得添加假设、把结论当成前提或以矛盾前提替代论证。 |
| `evidenceLine` | 从 1 起的整数，指向本项证明或构造开始的非空正文行。 |

新候选只填这五个字段。**人工核定后复查**只需 `line`、`statement`、`target`，未知声明名填空字符串。兼容原有五字段记录，后两项须同时出现。空清单仅能表示此次没有补项，不能凭空建立一份核定记录。

以下例子假设正文第一行是 `Every natural number equals itself.`，第二行是 `Proof. By reflexivity.`。源码模式的最终答复交这份清单。

```json
{
  "claims": [
    {
      "line": 1,
      "statement": "Every natural number equals itself.",
      "target": "Demo.identity",
      "premises": "无",
      "evidenceLine": 2
    }
  ]
}
```

## 源码模式的两份文件

先核对主笔工作目录里已有的题面和解答，它们可能来自前一轮或上一个账号。只读一处时用 `research_tools.read_file`。同时对照多处时可以用 `research_tools.read_files` 在一次工具调用中读取多个片段。下面的参数会读两个文件的前 800 个 Unicode 码点，结果按请求顺序排列。若某项末尾有 `[next offset=N]`，从该项的 `N` 继续读。

```json
{"reads":[{"path":"lean/Challenge.lean","offset":0,"length":800},{"path":"lean/Solution.lean","offset":0,"length":800}]}
```

`research_tools.write_file` 每次替换整份文件，保留已写对的部分。下面分别是两次写入的参数，不放进最终答复。

```json
{"path":"lean/Challenge.lean","content":"theorem Demo.identity (n : Nat) : n = n := by sorry\n"}
```

```json
{"path":"lean/Solution.lean","content":"theorem Demo.identity (n : Nat) : n = n := by\n  rfl\n"}
```

- 两份 UTF-8 文件按清单顺序写同名顶层 `theorem`。从 `theorem` 到命题结尾的声明头逐字一致，内部空格、分行位置和缩进都影响比对。仅在两份声明头互相比较时，CRLF 和 LF 视为同一次换行。题面声明摘要和两份完整文件摘要仍按各自原始字节计算。声明续行和证明策略要缩进。声明头里不要插入注释。
- 证明里可以用 `--` 行注释和 `/- … -/` 普通块注释，支持跨行和嵌套。游戏识别证明结构时跳过这些注释，计算文件摘要、执行核验和交给模型复核时保留原文。看到退回提示时，先按文件名、条目和行号定位，旧版退回记录可能只有概括说明。
- 如果稿件声称还做了独立计算，优先按下节登记本轮实验。也可在证明注释或本轮 `summary` 中写明可复算的算法、输入和逐项结果，区分实测与推算。复述通式的代入结果不能证明做过独立计算。
- 题面用 `by sorry` 留出待证位置。解答在 `by` 后换行写完整策略，可使用局部 `have`、`calc` 和嵌套归纳。辅助引理留在证明内。需要导入时用 `import Init` 或 `import Std`。不得导入题面、自设公理、增加顶层命令或在解答里使用占位证明。
- 同一账号下，主笔可续写玩家档案中同篇同版的 Codex 暂存稿。恢复时只补入 `lean/` 中缺少的文件。重启、换步骤或换号都不会清空目录，请先核对实际内容。工作目录里的 `lean --version` 和 `lean lean/Solution.lean` 用来检查环境、修正错误。工具结果会发给模型。试编成功后仍须正式重放、逐项比对目标，并独立核对题面与全文。

## 怎样把本轮计算交给独立复核

第 4 步主笔在工作区同时启用源码清单和试编时，可选用 [`research_tools.run_experiment(command, source_path)`](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/PaperWorkspace.java)。它和 `run_shell` 一样以当前用户权限运行，也会为本轮复核登记实验。两个参数都要填字符串。以下两种写法任选一种，假设本机用 `python` 启动 Python 3。

**运行脚本。** 例如要逐项核对长度为 1 到 5、没有相邻两个 1 的二进制串数，可先把下面一行保存到本篇主笔工作目录的 `checks/count.py`。

```python
print([sum('11' not in bin(k) for k in range(2**n)) for n in range(1, 6)])
```

用 `command` 写出实际运行的命令，`source_path` 填相对工作目录的脚本路径。工具不会自动把路径拼到命令里。

```json
{"command":"python checks/count.py","source_path":"checks/count.py"}
```

**直接写在命令里。** 同一计算也可内联，此时传空字符串。

```json
{"command":"python -c \"print([sum('11' not in bin(k) for k in range(2**n)) for n in range(1, 6)])\"","source_path":""}
```

这两种写法都枚举全部 `2**n` 个候选。省去前导零不会改变是否有相邻的 1，预期结果为 `[2, 3, 5, 8, 13]`。回报时以实际输出为准。有限枚举只核对这些长度，一般性结论仍须给出 Lean 证明。

脚本须是工作目录内非空的 UTF-8 普通文件，不能用链接、`request.txt` 或 `history/commands/` 中的记录。执行前后要能核对同一文件、大小、修改时间和内容。命令、路径、源码和输出均须符合匿名要求。完整的非零退出记录会保留为失败。超时、输出截断、脚本变动、撤权或未取得完整退出结果时不能登记。若提示「实验未登记」，先检查实际文件和执行进度，命令可能已经运行。

**共享范围。** 本轮交付达到独立复核条件时，游戏把本轮用该工具登记的实验附到核验材料，发送前先记入[本篇同账号、原绑定一致的第 4 步研究历史](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/StageHistory.java)，供获准的后续轮次查阅。旧记录不会自动成为新一轮的实验。普通 `run_shell`、`exec_command` 的结果通过隐私检查后仍会发回主笔模型。游戏不会把整份命令历史、其他脚本或脚本读取的文件自动附给复核者。

## 改稿后怎样复用证明

第 5 或第 6 步手动存稿本身不会发出请求。继续委托时，若本机发现当前稿与本题最近一次通过第 4 步的稿件不同，就先回第 4 步补验。补验通过后从原步骤、原组的下一轮继续。莱雯婷在末轮正式保存新版且须补验时，可在有效委托内按[修稿和补验的计轮规则](../automatic-research.md#第-56-步修稿后怎样继续)续组。只建议修稿不触发补验。

莱雯婷交了新版，或恢复研究时发现已换稿，游戏都可从玩家档案中为主笔取回[紧邻上版的证明草稿](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/RevisionProof.java)作参考。游戏核对同篇同题的相邻两版、上版第 4 步通过记录，以及同账号下对应的 Codex 独立复核请求。中间另存过一版、换题、换账号、原有绑定不同或缺少可核实的复核记录时，都不会自动带入旧稿的证明。工作目录中已有的文件仍可能保留。

- 本版在玩家档案中尚无证明草稿时，游戏用获准的上版题面、解答和已有清单补齐 `lean/` 中缺少的文件。主笔可直接修订。
- 本版已有草稿时，游戏在 `previous/lean/` 更新获准的上版文件，供主笔与 `lean/` 下的本版对照。`previous/` 内的参考文件可能被游戏替换，请勿用它存放本版修改。游戏只收取 `lean/` 中的交付文件。独立复核不能访问主笔工作目录。
- 从第 4 步重新授权，或从第 5、6 步继续委托且须先补验时，预览会列出将附带的上版内容。原有委托内自动回到第 4 步时，沿用委托中列明的范围。明确选择的本版换号交接和本版旧格式分批恢复优先。

上一版没有单独的清单文件时，游戏还会检查独立复核请求之前紧邻的同版主笔答复。完成状态、摘要和摘句须与上版通过记录一致，清单格式及匿名检查通过后才把原数组作为上版参考。不会根据声明名推测结论，也不会改写旧档案。

[上版定位表](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProofRevisionIndex.java)在两版正文和上版完整清单可用时生成。`previous/locations.tsv` 列出上版目标、两版结论和证据起始行号，以及两个 Lean 文件中对应声明的码点偏移和长度。模型可用 `read_files` 同时读取题面和解答。两版中任一行不唯一或文字已变时跳过。末列 `hint` 为 `reference` 时，本版在恢复前没有占用这一目标名。若本版只有一条同名清单项、五个字段均与旧项相同且至少一个行号已变化，则标为 `relocate`。模型据此核查复制后仍沿用旧行号的条目。游戏不会自行写回，也不会覆盖已改的证明。游戏按本轮对应关系更新定位表。没有可靠对应时，本轮不提供新表。若目录里仍有旧表，不要据此认定本轮行号。

上版文件只代表当时的工作进度。模型须核实新版的前提、结论、证明位置和清单。旧版核验与复核结果全部留在旧版，新稿仍须通过本机检查和独立复核。

## 旧版分批进度怎样接着写

从第 4 步重新委托时，游戏先在玩家档案中查找当前账号、本篇版本对应的 Codex 证明暂存。已有草稿就接着编辑。只有没有草稿时，才会尝试把本篇同版、同一研究规范下保存的连续部分声明还原成 `lean/Challenge.lean` 和 `lean/Solution.lean`。每项依赖都必须能在已恢复的前文中找到。

委托预览会列出准备恢复的两份文件。取消不写入。开始工作时再比对一次，内容已变就不按先前预览发送。玩家插话不会抹掉已存的声明。模型应先核对 `lean/` 中当前实际文件，试编并修复已写部分，再对照全文继续补齐。本机不会从旧稿推定任何一项已经证明。新稿仍要核对整份清单、Lean 结果、Comparator 和独立复核意见。

## 兼容整份声明与分批续写

分批续写时，若本轮没交出完整的单项证明，可打开「处理研究」核对下一项编号。游戏先核对当前稿件、规范、指令和本机暂存，再显示续写位置。已暂存 1,000 项时会显示从第 1,001 项继续。暂存损坏或版本不匹配时，窗口不会照搬上轮消息里的数字。

整份交付时，`declarations` 与 `claims` 数量相同。每个声明恰有三个字符串字段。`target` 和清单逐项配对，每个名字只用一次。`statement` 是单行 Lean 参数和命题，`proof` 是非空策略字符串，多行用 `\n`，省去定理名、赋值符和开头的 `by`。游戏按清单顺序拼装，按[受限语法](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofDraft.java)检查变量作用域、策略和对前项的引用。

```json
{
  "claims": [
    {"line":1,"statement":"Every natural number equals itself.","target":"Demo.identity","premises":"无","evidenceLine":2}
  ],
  "declarations": [
    {"target":"Demo.identity","statement":"(n : Nat) : n = n","proof":"rfl"}
  ]
}
```

分批时只用本轮给出的 `key` 和 `start`。下面假定这一项就是起点，清单码仅为示意。

```json
{
  "claims": [],
  "proofBatch": {
    "key": "0123456789abcdef",
    "start": 1,
    "items": [{"statement":"(n : Nat) : n = n","proof":"rfl"}]
  }
}
```

- `key` 是本机给出的 16 位十六进制字符串，`start` 是已保存项数加一的整数。`items` 按清单连续排列，每项只有 `statement` 和 `proof`，本机补上声明名。只有这里的 `proof` 可以用 `#1` 等全清单序号引用已有完整限定名的前项。
- 不跳项、不覆盖。起点尚未推完时保留清单码和起点，填 `items` 为空数组并报 `INCOMPLETE`。非末段也报 `INCOMPLETE`。暂存数量只代表通过草案检查的连续前段。若中段在某一项未通过受限语法检查，本机可能只保留它之前的合格项，以下轮实际起点为准。
- 末段要连同已存前段一起检查，未能确认全文完成时不保存末段。前段或清单要改动时，重交完整 `claims` 和全部 `declarations`。清单码失效时先核对本版进度。暂存损坏或无法安全写入时，检查本机档案或整份重交。

## 启用候选和本机验收

1. 游戏将完整候选存入本篇 Git 的 `research/proofs/candidates/v<版号>.json`。玩家档案、论文库、本篇同版稿件及候选摘要都相符时，自动安装题面、解答、`lean/lake-manifest.json` 和 `lean/comparator.json`。同版重做或换版时，只自动替换本机自动安装且未被改动的文件。若写入中途退出，下次授权研究处理同版答复时，会核对上次自动写入的记录和已落盘文件，补完同一份候选。即使这轮只报告了部分进展，也可以恢复写入。人工开始的操作和改过的文件留给玩家处理。补写不产生任何通过凭据。
2. 游戏自动核对本篇 Lean 版本锁和工具链。提示缺失或不符时，再到[形式化准备](../local-proof-checks.md)查看。游戏对照本版清单、题面声明头与 `research/claims.json`，绑定版次、稿源、候选来源或人工核定记录、规范和本次会话。清单不符时暂停核对，已有独立登记不会被自动覆盖。
3. 本机检查干净构建、编译、内核重放、依赖和公理，运行 Comparator 逐项目标比对。每项均须对应同一编号、声明名和声明摘要。解答不得缺定义或使用占位，允许的公理只有 `propext`、`Classical.choice`、`Quot.sound`。命令超时、退出码异常、缺少某项目标或任一检查失败都会留下缺口。
4. 游戏在 `research/proofs/<摘要>.json` 分别归档清单和重放记录，回读后比对本轮回执。`INVENTORY` 表示全文清点核对通过，`LOCAL_PROOFS` 要求非空清单中每一项同时通过两项本机检查。两项分别通过的数目不能代替交集。成功后本机保存 `proof-checks` 关联记录。稿件、自动候选或人工核定记录、输入或规范变化时须重新核对。
5. 自动研究确认本轮报告完成、没有缺口且有本机回执后，另请模型只读复核。复核前后再次对照材料。复核存疑或否决时，具体意见交回协调者重做。模型意见不能签发或补齐本机回执。

**大型证明的本机核验。** [原生执行](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/NativeLeanProcess.java)和 [Windows 隔离核验](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsVerifier.java)已取消导出文件 128 MiB、编译模块 256 MiB 的固定上限，改按游戏可用内存和临时盘剩余空间核对。若资源不足导致无法完整写入或读回，本轮拿不到 `LOCAL_PROOFS`，第 4 步不能通过。请先释放内存、腾出临时盘空间，再核验本版。无需为旧上限删减结论。

**独立复核中断后继续。** 明确拒收或已核清的中断解除后，主笔重新交付，游戏核对同一版稿件、研究规范、玩家指令、自动登记的结论和顺序、题面和解答原件、环境与回执。如果仍与本机通过记录吻合，可省去重复试编及正式执行。安装后再次对照，如已变化就不能沿用。独立复核仍须发起新请求。改稿、人工重验及尚未核清受理状态的请求不走这条恢复路径。

**独立复核退回后续组。** 独立复核未通过或依据不足时，游戏把本轮请求、核验记录和复核意见关联保存。该记录不能让论文过关。跨组或重启后，主笔在有效委托内重新交付同一版完整清单和源码，游戏重新核对上述条件及退回记录。全部吻合时可沿用本机核验结果，仍须另请独立模型复核全文。插话、改稿、规范变化、记录不符或旧存档缺少关联记录时，不能凭上轮退回意见省去核验。重启后须重新授权。

**人工接管或文件冲突。** 游戏不会替玩家核定或登记误报。若仅查看[整理结论](../claims-desktop.md)，关闭即可。保存标注后由玩家接手本版核定。`# 启用候选=是` 和 `# 全文核定=是` 可以分别确认。只手动启用、撤销核定或遇到手改文件冲突时，游戏保留原件，等待玩家处理。

## 独立复核如何交付

启用候选只完成文件准备。取得同版正式执行凭据之后，独立模型要通读原答中的补充说明、保留意见和前提，判断是否与实际证明矛盾。程序不按摘要句式提前否决。即使工具都返回 0，也要查有没有把一般结论弱化成特例。

复核请求带三个字符串。`context` 含获准的匿名资料和本版采用的两份源码，`originalReply` 是本轮协调答复，`execution` 是程序执行证据。复核者不调用工具、不联网、不改文件。游戏核对的证据层次如下。

| 位置 | 内容 |
| --- | --- |
| `execution.experiments[]`（如有） | 本轮主笔按顺序登记的计算。每项含命令 `command`、相对路径 `sourcePath`、源码 `source` 和运行结果 `result`。内联时路径与源码为空，代码在命令中。`result` 首行形如 `exit=0`，下接实际输出。请核对命令是否运行了指定脚本、算法和输入是否与稿件相符、失败后是否确实修正。实验不计入下方两项正式核验。 |
| `mode`、`claims[]` | `native` 或 `sandbox` 表示执行记录的类型。每项目标含 `id`、`target`、`statementSha256`、`exact`。是否隔离另看运行记录。 |
| `runs[]` | 分别记录 `tool`、`inputs`、`toolVersion`、`lakeVersion`、`host`、`platform`、`local`、`isolated`、`cleanBuild`、`command`、`output`、`exitCode`、`timedOut`、`targets`。 |
| `runs[].inputs` | `toolchain`、`manifestSha256`、`challengeModule`、`challengeSha256`、`solutionModule`、`solutionSha256`、`configSha256`。Lean 的比较配置摘要为空，Comparator 绑定实际配置。 |
| `runs[].targets[]` | `id`、`target`、`statementSha256`、`accepted`、`replayedFromSource`、`statementMatches`、`dependenciesAudited`、`hasPlaceholders`、`missingDefinitions`、`axioms`。 |
| 原生记录另带 `nativeAudit` | `reviewedDeclarations`、`toolSha256`、`commands`、`failure`。每条命令有 `name`、`elapsedMillis`、`exitCode`、`timedOut`、`oleanSha256`、`stderrSha256`、`diagnostics`。本机对照两份记录，要求完整日志和逐项目标结果完全一致。提交给模型时保留 `runs[0]` 的原文，`runs[1]` 用 `outputRef=/runs/0/output` 和 `targetsRef=/runs/0/targets` 引用同一份日志和结果。两项工具各自的命令、退出码及输入仍单列。沙箱模式分别传送两份输出。若比较器标为跳过构建或导出，须能在原生步骤和两份导出摘要中核实。 |

复核者只交下列四字段对象。示例展示证据不足时的填写方式，摘要需换成该轮完整 `execution` 字符串按 UTF-8 计算的 SHA-256 小写十六进制值。有实验时，摘要也覆盖 `experiments` 数组。正式核验的 `exitCodes` 仍只检查 Lean 和 Comparator。

```json
{
  "executionSha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
  "checks": {
    "coverage": "UNKNOWN",
    "semantics": "PASS",
    "targets": "PASS",
    "premises": "PASS",
    "axioms": "PASS",
    "placeholders": "PASS",
    "leanOutput": "PASS",
    "comparatorOutput": "PASS",
    "exitCodes": "PASS"
  },
  "status": "UNKNOWN",
  "problem": "附录中的推论与清单尚未逐项对应。"
}
```

`checks` 九项依次核对全文覆盖、原文语义、目标映射、前提及依赖、公理、占位、Lean 输出、Comparator 输出和全部退出码。每项只填 `PASS`、`FAIL` 或 `UNKNOWN`。`status` 优先取 `FAIL`，无失败但有疑点取 `UNKNOWN`，全部确认才取 `PASS`。通过时 `problem` 必须是空字符串，否则写单行文字说明，不复制原文、日志、路径或凭据。证据摘要不一致、输出缺失或截断时不能通过。

## 基线和工作区差异

基线 `23a94666a` 已有双文件、受限声明、分批暂存、人工核定、本机重放及九项模型复核。工作区先检查报 `COMPLETE` 的候选格式，再查稿与保存。报 `INCOMPLETE` 的进展由原流程处理。游戏取消了原句 4096 字、前提 1500 字、清单每行 8192 字以及独立复核回复 4096 字和问题说明 240 字的旧长度限制。旧提示仍可识别。既有核定解答若定理顺序不同，按目标与声明摘要核对，新源码候选须与清单同序。旧稿跳过本步时保留未核验标记，后续改版须按本版状态处理。

工作区新增 Windows 隔离核验路径。原生模式可以逐字节重建的受限输入仍能在可信工具链上执行。Windows 遇到无法按受限语法重建的源码或命令行过长时，须使用锁定的 Lean 4.37.1 和可用的隔离环境，无法隔离时不能直接运行任意源码。

**大文件回归（`7c25f0358`）。** [原生导出测试](../../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/NativeLeanProcessTest.java)完整回读 134,217,736 字节并比对 SHA-256。[Windows 测试](../../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsVerificationProcessTest.java)核对末条记录、超过 256 MiB 的合成模块输入及超出本次读取预算时的拒收。另用 Lean 4.37.1 编译合成证明，在导出的 JSON 各行补空格至总计 135,238,158 字节，Windows 隔离内核重放和 Lake 比对均通过。补空格只增加导出体积，未增加证明难度。

工作区另有 [AutomaticLeanTrial](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/AutomaticLeanTrial.java)，可判读单份解答的隔离试编结果并过滤敏感输出。第 4 步在工作区交付完整解答并明确声明完成后调用它。Windows 原生 Lean 4.37.1 用[同一轮的隔离编译](../local-proof-checks.md#一轮核验的实际成本)继续正式核验，正式回执覆盖全部九条命令。实际试编时若退出异常、诊断不全或解答含占位，这份解答不会进入正式核验。若授权和运行条件允许继续，下一轮可根据诊断修正草稿。缺少可用环境时不能据此签发回执。[工作区工具试编](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)、[玩家手动试编](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProofCorrection.java)和[正式双项核验](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/LocalProofVerifier.java)各有独立入口，不能据此推断每轮都自动试编过。

## 对照源码

- [请求与复核顺序](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java) · [静态交付检查](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofSubmission.java) · [清单及证明接收](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofStage.java) · [分批进度](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofBatchStore.java)
- [候选预览与启用](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/claims/ClaimDeskDraft.java) · [冻结清单](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofStageInventory.java) · [声明头核对](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofSource.java) · [原生运行方式](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/NativeProofReplay.java)
- [双项验收](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/Formalization.java) · [复核用执行证据](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofExecution.java) · [独立复核答复](../../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofVerdict.java)
