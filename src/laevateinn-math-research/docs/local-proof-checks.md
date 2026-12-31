# 第 4 步 · 在本机重放 Lean 证明并比较声明

[第一次打开研究室](getting-started.md) · [数学结论清单](claims-desktop.md) · [自动研究流程](workflow.md) · [本机核验规范](../math_research_public/docs/research/PALOMAR_RELEASE_GUIDE.md)

**Windows 默认可在本机核对 Lean 证明，无需 WSL。** 第 4 步按实际运行情况记录「已隔离」或「未隔离」。两种方式都能签发同等的本机检查回执，都要求编译、内核重放、公理审计和逐项目标比对通过。隔离状态只说明工具在哪里、怎样运行。

通过后只标记「本机通过，官方核验未执行」。这项检查不会向 Palomar 发送材料，也不会建立公开仓库、发布预印本或办理登记。自动研究本身需要按授权与模型通信。

运行前请核对三项准备工作。缺少任一项，研究记录会保留缺口。

1. 打开本篇最新的可编辑英文稿。在研究桌点「正式排版」可以编译最新笔记。已有正式稿时点「编辑正式稿」。见[排版与版本说明](manual/desk-and-chat.md)。
2. 本版须有完整结论清单和对应的题面、证明。自动研究会生成并检查这些材料。若你手动接管，按下文核对本版清单。
3. 备好与本篇版本锁一致的可信工具链。研究记录中的「形式化准备」只读盘点，并回读当前工作区最新稿的本机回执。真正的重放由第 4 步调用。第 5、6 步发现同版通过记录失效时也可能重新调用。

开发版的实测范围见[本机联测记录](release-scope.md#已做的本机联测)。启动入口见[Windows x64 和 Linux x64 发行目录说明](getting-started.md#已有打包好的游戏目录)。

## 主笔的计算会给谁看

第 4 步主笔在工作目录里试算时，通过隐私检查的命令结果会发回主笔模型。若论文还声称做了独立计算，主笔可用 [`run_experiment`](delivery/04-proof.md#怎样把本轮计算交给独立复核) 把本轮选定的实验交给独立复核模型。它和普通主笔命令一样以当前用户权限运行，能联网。命令、指定脚本的相对路径与源码、实际输出和退出码会一起共享。内联代码直接包含在命令中。请勿在这些材料中放入个人资料、密钥或本机绝对路径。

本轮达到独立复核条件时，游戏会在发送前把通过匿名检查的实验记录随核验材料保存在本篇同账号、同通道的第 4 步研究历史中。普通命令历史和其他工作目录文件不会自动附给独立复核模型。复核模型能阅读这次计算的记录，没有权限打开主笔工作目录或自行重跑脚本。

**实验不会增加正式通过项数。** 即使枚举的每个样例都符合预期，游戏仍要用本版题面和解答重放 Lean，再由 Comparator 逐项核对声明。两项通过后，独立模型还要检查证明是否覆盖全文。实验退出码非零时，复核者看到的是失败记录。没有登记实验也不改变这三项要求。

## 旧版写到一半的证明还在吗

如果旧版已经分批保存了部分证明，重新委托时可以在预览中看到将要恢复的两份 Lean 文件。莱雯婷会先检查这些草稿，再接着写。已有新版工作区草稿就优先用它。旧稿的错误也会保留，方便定位和修正。详见[旧版分批进度怎样接着写](delivery/04-proof.md#旧版分批进度怎样接着写)。

## 原生核对接受哪些输入

本机检查使用本篇 `lean/` 下的四份输入。题面 `Challenge.lean` 列出要证的命题，解答 `Solution.lean` 给出同名定理的证明，`lake-manifest.json` 和 `comparator.json` 指定依赖及比对目标。

**自动研究会自行准备这四份文件。** 游戏先将完整候选保存在本篇 Git，再核对当前玩家档案、论文库、稿件版次和文件内容。只有本机生成且来源可核对的候选才会自动启用。同版修正或换版时，只能替换上次自动安装且没有手改的输入。独立登记、原件或来源有冲突时保留原件，等待你处理。

本机检查通过后，独立模型还要对照全文、证明、协调答复和工具输出。比如原文声称「对所有自然数成立」，题面与解答却只写了「对 0 成立」。即使两项工具都认可这个特例，独立复核仍应指出量词被削弱，退回第 4 步继续修改。复核意见不能代替本机检查。

**只有自己接手时才需要下列选项。** 暂停研究后，打开「研究记录 → 研究助手 → 数学结论 → 整理结论」。只查看请直接关闭。保存标注后由你负责本版核定。

| 表单里的文字 | 你在确认什么 | 保存后会怎样 |
| --- | --- | --- |
| `# 启用候选=是` | 要用莱雯婷刚写的这份证明吗？ | 游戏把证明文件放进这篇论文的 `lean/` 目录。你手改过的文件有冲突时会保留原件。 |
| `# 全文核定=是` | 论文里该证明的结论都列全了吗？每一项的条件和结论都跟原文一致吗？ | 游戏记下你核对过这份清单。它还要运行 Lean 和 Comparator，再请模型复核。 |

手动接管时，把要确认的那一行从「否」改为「是」，保留后面的文件摘要。两项可以一次保存。只启用并未确认清单完整。再次以「全文核定=否」保存会撤销上次核定。自动研究不会代填这两项或误报行。

**点击保存不会运行 Lean，也不会让第 4 步通过。** 如果研究正在等你确认，保存后回「研究记录 → 处理研究」选「已解除」，再点「自动研究」。见[第 4 步的完整操作](automatic-research.md#第-4-步需要你做什么)。

在 Windows，能按固定模板重建且导出命令未超过系统长度的材料可以直接在本机核对。其他符合源码要求的材料走 Windows 隔离进程，要求本篇使用 Lean 4.37.1。隔离运行时，游戏逐步交付本次检查需要的文件，包括刚编译的解答模块。

直接在本机核对的路径不使用系统沙箱。游戏从本版解答中读取目标、声明和证明策略，按[受限语法](../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofDraft.java)重新生成题面、解答、依赖清单和比较配置。只有重建结果与本版采用的四份材料逐字节相同，且输入摘要、公理检查和目标都相符，才把重建的内容交给可信工具链。正式核验器不会执行论文目录中的脚本、插件或任意 Lean 工程，也不接受外部导出文件代替本次重放。

着色路径可以用 `List (Option Bool)` 表示，单步用 `Option.none`，双步用 `Option.some true` 或 `Option.some false` 区分颜色。可核对反转是否保持步数、长度及交替着色等性质。`List.filterMap id` 只保留有颜色的步，`List.replicate 2 b` 表示两个同色步。[反转样例](../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofDraftReversalTest.java)还核对了一个容易漏掉的边界。若标记两侧反转后仍相同，且至少有一个双步，则离标记最近的两个双步必定同色，和交替条件冲突。没有双步时不能用这个结论。七项引理均已通过本机 Lean 和 Comparator，整篇稿件仍须逐项核定。

要验证标记之前的双步着色，可将颜色依次写成 `w : List Bool`，用 `List.map Bool.not w` 逐位取反。受限格式接受 `List.nil` 和对显式布尔列表的归纳。写 `induction w with` 后分别给出 `| nil =>` 和 `| cons b t ih =>` 两支，表头、表尾和归纳假设只在第二支可用。反色模板只接受固定函数和一个列表变量。

[两项标记权样例](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/NativePointingProofTest.java)使用独立合成稿。反转红双步、标记、蓝双步时，权从 2 变为 1。对任意长度为 $j$ 的双步颜色前缀，每个位置在两种互补着色中恰好一次为红，故合权为 $2+j$，无需颜色交替。Windows 无窗口实测使用 Lean 4.37.1，核定样例后两项都通过了 Lean 和 Comparator，记录为未隔离。[整条路径的独立数学证明](../tools/marked_paths/README.md)另行复算。

### 先引入假设再归纳

可对显式的 `Nat`、`List Nat`、`List Bool` 或 `List (Option Bool)` 参数多次归纳，支持连续归纳和嵌套归纳。可以直接归纳，也可先用 `intro h` 引入假设，或用 `constructor` 拆开目标并完成前面的目标。按缩进划分各层分支。前面引入的假设在两支中都可用，表头、表尾和归纳假设只在后一个分支可用。在 `declarations` 兼容格式中，声明的词法单元数、括号层数、整数字面量位数和策略行数均无固定上限。变量名以小写英文字母开头，可继续用字母、数字或下划线，须避开关键字和保留名。游戏仍需有可用内存读入材料，证明确实能否完成由本机工具核验。

[本机样例](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/NativePrefixedInductionTest.java)分别核对在两个词前加相同前缀、给不等式两边加相同自然数时能否保持大小关系。两条均通过 Lean 4.37.1 和 Comparator，错误地用原假设替代归纳推理时未通过。

### 按总步长枚举与计数

当命题需要按总步长列举布尔词时，游戏在题面和解答开头写入同一份[固定定义](../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofPrelude.java)。`MathCoreV1.words n` 同时返回上一层和当前层。第 0 层的前一层没有词，第 0 层本身只含空词。每前进一步，上一层的词前加双步，当前层的词前加单步，两部分拼成新的一层。`MathCoreV1.fib n` 从数对 $(0,1)$ 开始，独立递推到 $(F_n,F_{n+1})$。

[合成小稿](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/NativeWordCountTest.java)核对了两层长度，并对任意布尔词证明它在对应层中恰好出现一次、在不对应的层中出现零次。Windows 本机 Lean 4.37.1 和 Comparator 均通过。保留长度等式却把当前层换成上一层计算出现次数时，Lean 拒绝出具凭据。该样例不计入其他论文。

只有命题实际使用内置定义才添加这段前缀。旧稿继续按原字节重建。前缀参与完整文件摘要和公理审计，不能借此添加自定义代码。改变一个字节、只保留一侧前缀、重复添加或给未使用定义的解答附加该前缀都不能通过原生重放。

### 无色步长与有序组成

无色路径可用 `w : List Bool` 表示，`false` 是单步，`true` 是双步。将步长依次写为 1 和 2 得到有序组成。只对所有部件都为 1 或 2 的列表，反向转换才能恢复原列表。

- 正向转换写作 `List.map Nat.succ (List.map Bool.toNat w)`。
- 反向转换写作 `List.map (Nat.beq 2) a`，其中 `a : List Nat`。
- 限定部件范围写作 `a ⊆ List.cons 1 (List.cons 2 List.nil)`。左侧可写变量或正向转换，两者都可以加括号。括号须配对，重建时保留原有分组。

两种转换各自接一个已绑定的变量，也可以相互嵌套一次，内层加括号。受限语法不接受任意映射函数或一般子集运算。[独立小稿](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/NativeCompositionTest.java)用一条声明核对合法范围、双向还原和总步长，涵盖空词与任意长度。将双步权重误写为 3 时，本机核验会拒绝。

### 引用同一份清单里的引理

按结论清单顺序先列引理，再列使用它的推论。给要复用的引理起一个以大写字母开头、含点的完整声明名，例如 `Marked.partition`。后面的证明可写 `rw [Marked.partition]`、`exact Marked.partition w` 或 `apply Marked.partition`。重写时可以按引理签名提供参数，例如 `rw [Marked.partition a b c d]`。每个参数都要是已绑定的局部名称或非负整数。模型返回声明的先后顺序不会改变清单顺序。不能引用自身、后面的目标或其他稿件的声明。该语法只用于证明，不能把前项目标名写进题面代替数学前提。

[三条相依结论的合成稿](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/NativeDependentProofTest.java)先证明一个布尔列表及其逐位取反后的真值数之和等于列表长度，再求两种着色的标记权之和，最后证明两者同时反转时该总权不变。Windows 本机用 Lean 4.37.1 和 Comparator 逐项通过。在内存中只移除中间一条比对结果后，清单仍可核实，全文证明未通过。本次未隔离，未办理官方核验。

候选声明未通过语法检查时，先按 `declarations` 项号查看目标、声明或证明提示。行号按展开后的证明计算，写在 `=>` 后的第一条策略单独占一行。命题检查会区分不支持的字符、括号不配对、参数重名、未绑定变量和不支持的表达式。旧版按长度或层数拒收的记录仍可读取，继续研究时会提示保留完整声明重试。结论中出现映射、求和或步长枚举时，提示会指出应复查的模板，具体失败点仍须核对。续写只带入规定的提示，不回显未通过的命题或证明。通过这一步后仍须正式重放并独立复核全文。

「研究记录 → 形式化准备」列出工具和配置。有可核实的同版结果时，页首显示稿次、Lean 和 Comparator 的覆盖数量、两项交集与实际隔离状态。切换下次运行的环境不会改写上次结果。盘点不执行论文代码，也不签发回执。即使在 `PATH` 中找到同名程序，运行时仍要核对所选工具链及实际版本。

### 开发者复测固定样例

从仓库根目录运行以下命令。将路径改为自己信任的 Windows Lean 工具链根目录，另需可从 PATH 找到的 `git.exe`、`which.exe` 和 `env.exe`。诊断仅使用脚本中的固定源码，在空白临时目录执行，不接收论文或其他导出文件。

```powershell
py -3.13 -I -B -X utf8 src/laevateinn-math-research/tools/probe_native_lean.py --toolchain 'F:\Lean\lean-4.37.1-windows'
```

2026 年 12 月 27 日在 Windows 11 使用[官方 4.37.1 Windows 包](https://github.com/leanprover/lean4/releases/tag/v4.37.1)中的真实程序与 Init 库跑过。算术命题 `2 + 2 = 4` 编译、导出和独立重放都成功。默认隔离尝试退出码为 2，提示需要 Linux 命名空间。仅对固定样例直接比对导出文件时，正确解得到 `accepted`。把声明换成同样为真的 `3 + 1 = 4` 后，比对器报告声明不一致。`sandboxed=false` 表示这次比对未隔离。这个诊断脚本没有核对任何论文的同版清单，不能用其输出给论文补签回执。

### 游戏第 4 步实测

**当前自动流程。** 在有效委托下，若你未接管本版且文件无冲突，游戏可自动启用来源和版次相符的完整候选，无需你填写「启用候选」或「全文核定」。本机核验通过后，还须由独立模型复核。研究记录中的「本版清单含 2 项声明」只说明清单中有两项，不能据此判断是否经过人工核定或通过核验。

**旧版人工核定样例。** 下列历史测试记录保留了当时的操作步骤。

2026 年 12 月 27 日，Windows 无窗口集成测试使用上述真实工具链和合成稿件，从核定游戏生成的证明草案开始，完成本机重放、发出两项回执、进入第 5 步并重开档案。记录为未隔离。修改证明或改变回执字节后，原有记录失效。另一次用 `2 + 2 = 5` 和 `rfl` 构造的错误证明在 Lean 检查时失败，仅保留清点回执。以上均未使用真实论文或 Palomar 官方服务。

同一套 Windows 原生工具链也通过了[四项归纳证明](../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofDraftInductionTest.java)和[两项逆序清单](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofStageInventoryOrderTest.java)的核验。表单顺序与题面相反时，程序仍按声明对应的结论编号记录结果。[回执回读测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/NativeComparatorReportTest.java)使用合成日志，确认缺少公理审计或两列导出摘要不一致时不能判为通过。

2026 年 12 月 28 日，Windows 本机 [Pascal 行和样例](../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofPascalNativeTest.java)从第 0 行递推，证明任意自然数 `n` 的第 `n` 行二项式系数之和等于 `2^n`。候选声明使用固定的 Pascal 递推式，可把它放在有限和中。求和上限允许嵌套使用 `Nat.succ`，索引仍须在当前作用域内。自然数归纳可用 `induction n generalizing k with` 对另一个显式自然数参数泛化。原生输入重建成功，Lean 4.37.1 与本机 Comparator 均通过 15/15，前 13 项无公理依赖，最后两项仅用 `propext`。这是未隔离的独立合成稿，结果不会写回研究中的论文。

`119e5ccd1` 的单抽全流程用例在 Windows 无窗口模式下用同一张卡跑通第 0 至 7 步，全程无跳步。当时第 4 步先停在全文核定。模拟玩家确认第二版的两项声明后，工具链重新编译本版证明，`Counts.total` 与 `Counts.zero` 均通过 Lean 4.37.1 和本机 Comparator 核对。重开上架稿后，同版证明回执仍有效。本次原生核对未隔离。单抽使用本机回环服务，登录、检索、模型答复和稿件均为合成样例，未连接真实订阅或 Palomar 官方服务。

**复测当前自动流程。** 现行 [FullJourneyTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/FullJourneyTest.java) 会检查本机自动启用候选时没有写入人工核定。除下述工具链设置外，还需设置 `-Dlaevateinn.test.tex=true`，在 JUnit 控制台中用 `--select-method=com.xenoamess.cyan_potion.laevateinn.autopilot.FullJourneyTest#fromSingleDrawThroughNativeProofToReopenedShelfWithoutSkippingAnyStage` 只选择该方法。

在运行本模块的 JUnit 测试时，将 `laevateinn.test.nativeLean` 设为可信原生工具链根目录。若使用其他版本，同步指定 `laevateinn.test.nativeVersion`。测试入口见 [NativeProofStageTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/NativeProofStageTest.java) 和 [LocalProofVerifierTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/LocalProofVerifierTest.java)。测试仅在临时目录内生成合成论文。

## 本机有 Lean，第 4 步仍提示未锁定

本机工具链目录决定去哪里找程序。论文的 `lean/lean-toolchain` 决定这一篇使用哪个版本。即使已指定 `laevateinn.proof.nativeRoot`，本篇缺少版本锁时，研究命令也用不到这个目录里的 Lean。

1. 在最新可编辑稿打开「研究记录 → 形式化准备」，查看本篇版本。收起了节点图时，可以从「版本与工具 → 研究记录」进入。
2. 若本篇尚未锁定，在「研究记录 → 固定 Lean」填写与本机工具匹配的版本，按原样确认。回到「形式化准备」核对。已有版本锁时先检查工具链是否匹配，保留原锁和已保存的证明材料。
3. 新打开的研究进程才会使用修正后的设置。若研究已因缺锁停下，在研究对话点「重试本轮」。如果看到「核对原请求」，先核实原请求结果。恢复时保留原档案、论文库和研究工作区，暂存的证明仍须试编和核验。

## 选择版本和运行环境

1. 打开论文，在「研究桌 → 研究记录 → 固定 Lean」确认本篇版本。默认 `stable` 取核对过的最新正式版，不自动选 RC。离线时可填写确切版本。见[版本锁说明](getting-started.md#开题后固定本篇的-lean-版本)。
2. 查看本篇目录的 `lean/lean-toolchain`。固定后沿用这个版本。切换新论文的默认值不改变旧稿。若选了预发布版，也须能从实际 Lean 和 Lake 输出中核实相同标记。无法核实时停止。
3. 根据下表确认默认运行方式。若本次启动明确指定了工具链，先核对下方的启动属性。游戏不自动安装工具。请使用可信、专用的工具链，不从论文包运行安装程序。工具链根目录下应有 `bin/lean`、`bin/lake`、`bin/leanexport`、`bin/leanchecker` 和配套的 `lib/lean` 库目录。Windows 原生工具带 `.exe` 后缀。

| 当前环境 | 第 4 步怎样运行 |
| --- | --- |
| Windows 未指定专用 WSL | 使用 Windows 原生工具链核对受限输入，记录未隔离 |
| Windows 已指定专用 WSL | 只在选定的发行版中走隔离流程。配置缺项、工具不符或隔离失败时停下，不改用原生，也不使用默认发行版 |
| Linux 已安装可用的 `/usr/bin/bwrap` | 默认走隔离流程。隔离启动失败时核对环境，不自动改用原生 |
| Linux 未安装 bubblewrap | 可使用 Linux 原生工具链核对受限输入，记录未隔离 |

### 指定原生工具链

要明确选择原生核对，在启动游戏时用 JVM 属性 `laevateinn.proof.nativeRoot` 指定可信工具链的绝对路径，填包含 `bin` 和 `lib/lean` 的根目录。请使用与论文集合分开的本机目录。未指定根目录且采用原生模式时，游戏查找本机 Elan 中与本篇版本锁匹配的已安装版本。只在 `PATH` 中找到工具时，可在下方明确指定根目录。指定的目录无效时，游戏会停止重放。

Windows 可使用自定义目录名，例如 `lean-local-windows`。文件盘点时，游戏对照发行包或 Elan 目录名中的版本标记及工具链根目录下的 `lean-toolchain` 文件。没有标记时仍可尝试重放。即使盘点显示文件齐全，重放时仍须核对 Lean 和 Lake 的实际版本输出与本篇锁一致。

**启动属性优先于档案设置。** 显式指定 `nativeRoot` 后，本次启动会忽略档案中保存的 WSL 设置。它不能与下面的两个 WSL 启动属性同时指定。要重新使用档案设置，移除启动属性后重启。

在 Windows 发行目录中打开 PowerShell，把下例中的路径换成与本篇版本一致的目录。**路径含空格时，保留包住整个 `-D…` 参数的双引号**，这样 Java 会把它读作一个参数。路径填到工具链根目录为止，末尾不加 `bin` 或 `lean.exe`。

```powershell
$previous = $env:JDK_JAVA_OPTIONS
try {
    $env:JDK_JAVA_OPTIONS = $previous + ' "-Dlaevateinn.proof.nativeRoot=F:/Lean Tools/lean-4.37.1-windows"'
    .\Laevateinn.cmd
} finally {
    $env:JDK_JAVA_OPTIONS = $previous
}
```

### Windows 可选的专用 WSL 2

使用能创建嵌套 Linux 用户、挂载、进程和网络命名空间的专用 WSL 2 发行版。在 Windows 运行 `wsl.exe --list --verbose`，按[微软的 WSL 命令说明](https://learn.microsoft.com/zh-cn/windows/wsl/basic-commands)核对发行版名称和版本。请在选定的发行版里预先备好 Linux 工具链、bubblewrap 及下文列出的系统工具。游戏不会自行选用默认 WSL 发行版。

#### 在游戏里填写

在原生窗口打开「研究设置 → 证明环境」。若没有看到按钮，请确认前台操作已结束，并等所有论文的自动研究都已停下，包括排队中的委托。保留两个字段和顺序，只替换等号右边的内容。以下假设发行版叫 `LeanProof`，工具链位于该发行版内的 `/opt/lean`。

```text
WSL发行版=LeanProof
工具链根目录=/opt/lean
```

| 字段 | 填写范围 |
| --- | --- |
| WSL发行版 | 1 至 64 个字符，首字符为英文字母或数字，其后还可用点、下划线和连字符。请填发行版名，勿粘贴启动命令 |
| 工具链根目录 | 填包含 `bin` 和 `lib` 的 Linux 目录，必须在 `/opt/` 或 `/usr/local/` 下。全路径最长 1024 个字符，每段 1 至 255 个字符。允许英文字母、数字、下划线、加号、点和连字符，每段不能以点或连字符开头。末尾不加 `/`、`/bin` 或 `/lib` |

不要填 Windows 盘符、`/mnt/c`、压缩包、Elan 代理或带空格的路径。两行同时填写才能保存。要清除本机设置，保留字段和等号，两项同时留空后确认。若另一窗口改过设置，重新打开表单再核对。

**保存只校验格式。** 这一步不启动 WSL，不检查发行版是否存在、是否为 WSL 2 或工具是否可用，不安装程序，也不更改新论文默认版本或本篇版本锁。设置保存在当前玩家档案的 `proof-machine/wsl.json`，同一档案的论文共用这对设置。换到版本锁不同的论文时，请在下次重放前核对或更换工具链根目录。

#### 临时用 JVM 启动参数覆盖

通常使用上面的游戏设置即可。若要为一次启动指定其他环境，同时设置 `laevateinn.proof.wsl` 和 `laevateinn.proof.toolchain` 两个 JVM 属性。**只要出现其中任一个属性，程序就只读取启动参数这一对。** 缺一项、空值或格式无效都会阻止重放，不会从档案补齐，也不会回退到已保存的设置。此时表单仍可修改档案，但当前进程继续采用启动参数。要恢复档案设置，去掉两项属性后重启。

已经拿到 Windows 发行目录时，在该目录打开 PowerShell。将示例中的两个值替换成你的配置。若从源码启动，在仓库根目录使用相同写法，把启动一行换成 `.\scripts\run-laevateinn.ps1`。已有构建时可以加 `-SkipBuild`。

```powershell
$previous = $env:JDK_JAVA_OPTIONS
try {
    $env:JDK_JAVA_OPTIONS = "$previous -Dlaevateinn.proof.wsl=LeanProof -Dlaevateinn.proof.toolchain=/opt/lean"
    .\Laevateinn.cmd
} finally {
    $env:JDK_JAVA_OPTIONS = $previous
}
```

Windows 的「形式化准备」可以查看本次生效的配置。打开报告不会启动 WSL、探测发行版或验证其隔离能力。WSL 重放成功只计入 Windows 客户端的本机检查，不能代替 Linux 客户端验收。

### 原生 Linux 桌面

Linux 无需填写 WSL 设置。使用 Elan 时默认检查 `~/.elan/toolchains`，自定义安装时为游戏进程传入绝对路径 `ELAN_HOME`。其中应有 `leanprover--lean4---` 加确切版本标记的目录。工具链根、`bin` 和 `lib` 应用实际目录，不能与待验证的论文目录互相包含。Windows 的两项 WSL 属性不参与这里的查找。

在 Linux 发行目录中可按下例指定 Elan 位置。若从源码仓库根目录启动，脚本名换成 `scripts/run-laevateinn.sh`。Linux 客户端尚未进行实机验收。

```bash
ELAN_HOME="$HOME/.elan" bash Laevateinn.sh
```

## 仅在使用隔离模式时检查这些条件

以下命令在目标 Linux 终端中运行。Windows 可先用 `wsl.exe --distribution LeanProof --cd / --exec /bin/sh` 打开选定发行版。换成实际工具链目录后，从与论文无关的位置检查。示例只查询可信工具的版本、帮助和隔离能力，不读取论文。

```sh
(
    set -eu
    cd /
    tools=/opt/lean
    for name in lean lake leanexport leanchecker
    do
        test -x "$tools/bin/$name" || exit 1
    done
    for name in bwrap prlimit timeout base64 git which env sh true
    do
        test -x "/usr/bin/$name" || exit 1
    done
    "$tools/bin/lean" --version
    "$tools/bin/lake" --version
    "$tools/bin/lake" help check
    "$tools/bin/lake" help comparator
    /usr/bin/bwrap --unshare-all --new-session --die-with-parent --clearenv \
        --ro-bind /usr/bin /usr/bin --ro-bind /usr/lib /usr/lib \
        --ro-bind /lib /lib --ro-bind-try /lib64 /lib64 --symlink usr/bin /bin \
        --size 536870912 --tmpfs /tmp --size 536870912 --tmpfs /work --chdir /work \
        -- /bin/sh -ec '
            test -w /tmp
            test -w /work
            /usr/bin/bwrap --unshare-all --ro-bind /usr/bin /usr/bin \
                --ro-bind /usr/lib /usr/lib --ro-bind /lib /lib \
                --ro-bind-try /lib64 /lib64 -- /usr/bin/true
            printf "%s\n" "Nested namespace probe completed"
        '
)
```

- 两行版本输出中的 **Lean 版本**应与本篇锁一致。Lake 自己有单独的版本号。帮助中要有 `check` 与 `comparator`，比较器需支持 `bwrap` 隔离。单独安装一个同名第三方程序不会替代 Lake 内置命令。
- 最后一行 `Nested namespace probe completed` 只说明这次简化的可写目录和嵌套隔离探测完成。若失败，检查 [bubblewrap 选项](https://github.com/containers/bubblewrap/blob/main/bwrap.xml)、系统命名空间限制、动态库和执行权限。隔离重放失败后不会自动切换运行方式。请勿使用管理员权限运行稿件。
- 正式启动器还需要 `/usr/lib`、`/lib` 及相应动态加载器，按需使用 `/usr/lib64`、`/lib64` 和 `/etc/alternatives/which`。系统工具只读，工具链的 `bin` 与 `lib` 只读映射到 `/tools`。程序使用固定路径 `/usr/bin/bwrap`，不会继承论文给出的命令、构建脚本和插件。

## 准备一份可核对的样例

请为练习单独开题，避免覆盖已有证明。若正在自动研究，先暂停并核对未结请求。在研究桌点「快速笔记」保存以下两行，第一行是标题。再点「打开目录」，在**本篇**的 `lean` 目录里分别保存下面四个 UTF-8 文件。路径大小写要一致，使用普通文件，不使用链接。桌面助手保存的 `DraftV001.lean` 等练习稿不会自动转成这四个输入。

**原生模式逐字节核对。** 示例与游戏的[生成格式](../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofDraft.java)一致。请保存为无 BOM 的 UTF-8，使用 LF 换行。两份 Lean 文件与 `lake-manifest.json` 末尾各有一个 LF，`comparator.json` 末尾没有换行。两份 JSON 各占一行，不要自动缩进、重排字段或调整公理顺序。

```text
Reflexivity on natural numbers
Theorem 1. Every natural number equals itself.
```

### `lean/Challenge.lean`

```lean
theorem Example.identity (n : Nat) : n = n := by sorry
```

### `lean/Solution.lean`

```lean
theorem Example.identity (n : Nat) : n = n := by
  rfl
```

### `lean/comparator.json`

```json
{"challenge_module":"Challenge","solution_module":"Solution","theorem_names":["Example.identity"],"definition_names":[],"permitted_axioms":["Classical.choice","Quot.sound","propext"]}
```

### `lean/lake-manifest.json`

```json
{"version":"1.2.0","name":"LocalReplay","lakeDir":".lake","packagesDir":".lake/packages","packages":[],"fixedToolchain":false}
```

这里的 `version` 表示 [Lake 清单格式版本](https://github.com/leanprover/lean4/blob/master/src/lake/Lake/Load/Manifest.lean)，与 Lean 编译器版本分开。原生模式只接受上面的生成格式。隔离重放的清单版本兼容范围从 `0.5.0` 起，主版本至多为 1。旧式整数 `n` 表示 `0.n.0`。只有缺少 `version` 时才读取旧字段 `schemaVersion`。

如果只填 `{"packages":[]}`、把 Lean 版本填在这里或给出不兼容的格式，程序会在启动工具前停下，回读旧记录时也不会计入通过。请从可信的同版工程恢复正确清单，核对依赖后重新执行。程序不会代填版本或改写清单来匹配回执。

## 核定全文并启动

下面的练习使用你手写的文件，演示如何人工接管。委托莱雯婷自动生成并启用证明时，无需照填。

1. 在「研究记录 → 研究助手 → 数学结论 → 整理结论」重新打开本版表单。保留所有 `#` 行，以这条记录替换练习稿的候选行。正文行号不计标题，依赖编号留空。

   ```text
   C1｜1｜Theorem 1. Every natural number equals itself.｜无｜｜Solution.lean 中的 Example.identity｜Example.identity
   ```

2. 核对正文、附录、补编及未编号结果，逐一查证变量、前提、量词和结论。同一行有多个结论时要逐项核定。看到 `# 补项` 时，按[逐项补核说明](claims-desktop.md#一行里有两条结论时)检查。只有已确认的误报才在 `# 已核对误报行=` 后填写升序行号，用半角逗号分隔。把 `# 全文核定=否` 改为 `# 全文核定=是`，保留后面的声明摘要并保存。若没有核定行，检查 `Challenge.lean` 后重开。再次保存为「否」会撤销核定。
3. 在「研究记录」查看当前阶段。点「自动研究」并核准范围后，程序从当前阶段推进。对你已核定的清单，莱雯婷复查漏项。若发现尚未登记的结论，先核对补项，再保存人工核定。游戏仍需实际重放和独立复核，不能手填「已通过」。
4. 打开「研究历程」查看缺口。阶段正在等待干预时点「处理研究」。解除阻碍后按屏幕提示续组或恢复。第 4 步不能跳过。旧档里的历史跳过记录仍标为未核验。

游戏会在本篇本地 Git 保存登记及核验材料。不要将其它工作留在该论文仓库的暂存区，不要手改 `paper.json` 或正在写入的回执。请自行保留四份原始输入的版本。游戏保存回执时只提交它负责写入的文件。

## 本版支持到哪里

- 两种方式都只支持不带外部依赖的核心 Lean 定理。Mathlib、额外模块、外部核、定义比较、自编构建脚本和插件都在当前范围之外。不得为了适配而删掉论文的必要条件或依赖。
- **原生核对**不按固定条数截断清单。点分目标名的各段以英文字母开头，后接英文字母、数字或下划线。避开关键字，完整目标名不能与导出的内核原语或公理同名，例如 `Nat.add` 或 `propext`。声明只使用支持的参数、常量和运算符。旧格式的策略包括 `rfl`、`assumption` 或 `exact h`。不接受自行添加的导入、命令或注释。
- **源码重放**可用 `Init` 或 `Std`，允许简单的 `module`、`public section` 和公开声明。源码解析器允许下划线开头或含单引号的名字。使用原生导出器时还须遵守上一行的目标命名要求。
- 游戏不再按 240 个字符截断或拒绝目标名。每个目标只出现一次，声明头换行时要缩进续行。两份文件中从 `theorem` 到 `:=` 之前的声明头去掉首尾空白后须逐行相同，空格和缩进均计入。跨文件比较把 CRLF 与 LF 视为同一次换行。清单仍绑定题面声明头的原始字节，文件摘要和工具回执也保留原始字节差异。独立声明的 `by sorry` 只留在 Challenge。Solution 中每条 `by` 后都要有证明策略，空行或注释不能填补缺口。续行应缩进，不接受占位、额外公理、元编程命令或原生归约替代证明。
- 题面、解答和比较清单按实际内容读取，受可用内存与工具运行条件约束。无外部依赖的 `lake-manifest.json` 最多 64 KiB。比较清单须完整覆盖登记目标。原生模式保留示例中的三种公理及顺序，隔离模式也允许使用其子集。当前自动入口绑定本版 `manuscript/main.tex`。另有独立 `.tex` 补充稿源时，不能把主文件的通过计为全文通过。

## 怎样判断结果

**原生核对**按顺序执行九个步骤。完整通过时，`LEAN` 和 `COMPARATOR` 两条运行记录的 `output` 都保留这九步的日志。

如果前八步已经通过，只有最后的比较器命令未能运行或执行失败，游戏会保留经过核对的前八步记录和失败提示。例如一个目标的结果可显示为 Lean 1/1、Comparator 0/1、两者交集 0/1。此时仍缺比较证据，只签发清点回执。修复工具后须对同一版材料完整重放，不能把两次运行的结果拼在一起。

| 步骤 | 核对内容 |
| --- | --- |
| 1–2 | `lean --version` 和 `lake --version` 报出的 Lean 版本都要与本篇锁一致。 |
| 3–4 | 先编译本版 `Solution.lean` 得到 `Solution.olean`，再独立编译 `Challenge.lean`。 |
| 5 | `lean Audit.lean` 导入本轮刚编译的解答模块，按登记顺序逐项列出依赖的公理。 |
| 6–7 | 通过 `leanexport` 或其隔离库入口分别导出 `Challenge.ndjson` 和 `Solution.ndjson`，各记一份 SHA-256 摘要。 |
| 8 | `leanchecker --silent --from-export Solution.ndjson` 重放解答。 |
| 9 | `lake comparator --json` 或 Windows 隔离库入口比对本轮的两份导出，核对目标、声明、公理和默认内核结果。 |

回读时，游戏会复核每步命令、退出状态、版本、公理审计和比较报告，并在两条记录之间逐一比对摘要。题面摘要要与另一条记录的题面摘要相同，解答摘要也要对应。缺少任一摘要、日志只剩 `success` 或只有顶层 `accepted`，都不能取得 `LOCAL_PROOFS`。

**Linux 或 WSL 下的隔离重放。** 每条命令都在新的隔离工作目录 `/work` 执行。程序只经标准输入带入四份材料、游戏生成的 `lakefile.toml` 和在证明后附加逐项 `#print axioms` 的 `Audit.lean`。本篇目录没有直接挂入，`/work` 和 `/tmp` 各有 512 MiB 临时空间，退出即丢弃。程序先查 Lean、Lake 版本和 `lake help comparator`，再运行 `lean Audit.lean`、`lake check` 和 `lake comparator`。有结构化报告时后两项附加 `--json`。程序识别 0.1.0 和 0.2.0 报告格式。只提供文字报告的兼容版本须有完整的构建、导出、目标和内核记录。解析失败不会降级重试。

两种方式都从本版材料重新编译，不复用论文已有的 `.lake` 或编译产物。参考 [Lean 验证说明](https://lean-lang.org/doc/reference/latest/ValidatingProofs/)及 Lake 的[文字输出](https://github.com/leanprover/lean4/blob/v4.36.0/src/lake/Lake/CLI/Check.lean)、[第一版 JSON](https://github.com/leanprover/lean4/blob/v4.37.0-rc1/src/lake/Lake/CLI/Check.lean)与[当前报告定义](https://github.com/leanprover/lean4/blob/master/src/lake/Lake/CLI/Check.lean)。这些源码链接只用于对照输出格式，不限定玩家的工具链版本。

| 本机记录 | 怎样看 |
| --- | --- |
| `research/claims.json` | 本版登记。若已有独立登记，程序会核对并保留，不自动覆盖冲突。 |
| `research/proofs/<摘要>.json` 中的 `claims` | 独立清点，逐项记录编号、目标和声明摘要。`INVENTORY` 只表示清点成立。 |
| 同目录另一份记录中的 `runs` | 核对宿主、实际执行平台和是否隔离。分别查看 `LEAN` 与 `COMPARATOR` 的命令、版本、输入摘要、退出状态、日志及 `targets`。按 `id` 对齐 `target`、`statementSha256` 与公理。未完成的工具可能没有对应记录。只按各项已核实的结果计数，不能由一列推断另一列。 |
| `LOCAL_PROOFS` | 同版完整清单中每个编号都进入两列交集，且无未解决差异。只看两列数量、退出码或模型评价不足以验收。 |
| 玩家档案 `proof-activations`、`proof-checks` | 前者记录启用来源与输入摘要，后者将同版自动候选或人工核定与本机检查、规范及回执关联。单有启用记录无法确认检查通过。 |

### 何时需要重新核对

- **换版或撤销核定。** 第 5、6 步修稿后会回第 4 步重新检查，取得新版独立意见后再返回原步骤。旧版未完成的请求不能为新版签发回执。若你主动撤销核定，需在人工接管的清单中重新确认。
- **本版记录不再匹配。** 若自动候选、人工核定记录、结论登记、第 4 步规范、Lean 版本锁、四份输入或回执与原检查不符，原有通过记录不再适用。先核对变更，按本版重新运行两项检查。只改写回执中的通过标记无法恢复结果。

**若反复失败**，先查日志中最早出现的缺口。工具不匹配时检查版本锁和所选环境。原生输入不符时对照四份文件、换行和本版清单，出现未许可公理时检查实际证明依赖。正式核验等待工具实际退出，不再按固定的 120 秒判失败。主动停止时会中断核验，已有输出可用于下一轮修复。合并输出预算以 512 KiB 为起点，随本次冻结输入和可用内存调整。两种方式下，中断、超时或日志无法核实都不能记为通过。保留原始材料，再按本版重跑。

## 模型跑了 Lean，游戏还要跑几次

**模型交源码，游戏直接向本机工具取证。** 使用文件工作区时，`status`、`summary`、`quote`、`gaps`、`data` 是模型最后交给游戏的[交付格式](delivery/04-proof.md)。`data.claims` 记录原文位置、结论、前提、证明位置和 Lean 目标名。源码分别写入 `lean/Challenge.lean` 和 `lean/Solution.lean`。模型不填退出码、是否有 `sorry` 或通过回执。

下表只数游戏额外发起的工作。模型自行执行命令的次数另计，可能为零，也可能有很多次。一次正式核验是整套检查，包含多条命令。

| 场合 | 自动试编 | 正式核验 | 下一步 |
| --- | --- | --- | --- |
| 开发中，交 `INCOMPLETE`、有明确待办或仅修正交付格式 | 不为每次中间答复启动 | 不启动 | 保留进度。在授权和环境允许时继续第 4 步 |
| 自动研究交齐源码，报告 `COMPLETE` 且解答非空 | Windows 原生 4.37.1 先执行正式核验的前三条命令，其他环境尝试独立试编一次 | 本机来源与完整候选相符、能安全安装时进入正式核验 | 试编报错就退回修改。试编不可用时仍可核对候选，试编本身不出具通过回执 |
| 自动研究交齐受限格式的声明和证明，或已人工核定、报告完成且没有新缺口 | 不启动 | 对本版清单和输入执行完整核验 | 本机通过后，再让独立模型对照全文与证据 |
| 本机通过、独立评审要求继续，紧接着在同一委托再次报完成 | 题面、解答、清单文件与提交清单摘要均相同，且本机回执仍有效时，省去源码试编 | 仅在同一份回执和输入能回读验证时复用 | 仍须发起新的独立模型评审。不能复用上一轮的模型结论 |
| 本机已通过，独立复核中断或要求补查，重新委托后原样交齐源码和清单 | 满足恢复条件时可省去 | 回读并核对已保存的本机回执 | 仍需本轮独立复核 |
| 核验记录损坏、证明或其他核验输入发生变化 | 依交付方式而定 | 不沿用上轮的核验结果 | 重新检查当前材料。手改冲突或人工核定失效时暂停，待你核对后继续 |

**同一委托内原样重交。** 独立评审明确返回失败或证据不足后，游戏为紧接着的一轮保留本机回执和提交摘要。程序核对指令数量、论文版次、自动候选或人工核定清单及本步规范，重新读取证明、依赖清单、比较配置、版本锁和运行记录，验证声明、回执摘要和原核验会话。沿用本机回执时没有重新探测工具二进制。

同一份源码原样重交时，程序先对比两份源码、清单文件和实际提交清单，再核实上轮回执。自动安装后再次核实回执。在两次检查之间发生变化，也必须经过正式重放或中止，不能跳过验收。临时摘要只保留到该委托的下一轮。

**重新委托。** 使用文件工作区时，如果第 4 步[中断后恢复](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofRestartReuseTest.java)或[收到异议后续组](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/RetryProofReuseTest.java)，程序会另行核对上一轮记录、版次、规范、指令数量和本机回执。新交的清单及顺序必须与本版自动启用的候选一致，两份源码必须与已安装的文件逐字节相同。已有异议时还要核实它与上次核验的关联。这两项测试使用模拟执行日志。只凭论文相同或重启前曾通过，不能保证免试编。只交声明而没有源码文件的答复不走这条恢复路径。

Windows 本机测试用模拟模型走了三轮。初稿含 `sorry`，即使退出码为 0，仍因警告退回。第二轮提交正确解答，正式重放通过，独立评审要求重新核对覆盖范围。第三轮原样重交，未再试编或重放，另一次独立评审通过后才进入第 5 步。三轮一共两次自动试编、一次正式核验、两次独立评审。此例只验证相同材料，不适用于新增或修订定理。

### 如何发现解答里的占位证明

1. 模型可以在[论文工作区](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/PaperWorkspace.java)反复调用工具调试。模型看到的终端片段可能截短、被重定向，或对应旧稿。正式检查不依赖这些片段，也不要求模型复述警告。调试中已经修掉的占位不影响最终结果。
2. [自动研究调度](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)只在符合上表条件时触发[候选试编](../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/AutomaticLeanTrial.java)。[正式检查](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofStage.java)重新读取本版采用的文件，核对输入摘要。独立题面 `Challenge.lean` 可以用占位表示待证明的命题，只有题面编译时允许对应的预期警告。正式解答 `Solution.lean` 不能留占位。
3. 游戏启动本机工具，检查退出状态、超时、输出是否完整以及诊断。[原生执行器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/NativeLeanProcess.java)对编译器的标准输出和标准错误都做检查。归档保留核验记录，部分标准错误只保留摘要，不能据此逐字还原每次调试的终端。
4. 游戏按本版目标生成 `#print axioms` 指令。[公理检查](../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/LocalProofVerifier.java)逐项对齐名称、顺序和依赖，只允许 `propext`、`Classical.choice` 和 `Quot.sound`。解答间接使用带 `sorry` 的引理，也会暴露 `sorryAx`。详见 [Lean 手册关于公理依赖的说明](https://lean-lang.org/doc/reference/latest/Axioms)。
5. 本机通过后，独立模型收到同版论文、结论与证明、协调模型原答和核验记录，包括退出码及工具输出。模型负责检查漏项、前提变化、量词弱化等语义问题。程序在复核前后比对材料。复核未通过时，意见进入后续第 4 步上下文。莱雯婷可修正自动启用的证明并重交。若要替换你亲自核定的证明，先撤销核定并重新核对。只有两边都通过，才能继续后续步骤。

### 一轮核验的实际成本

12 月 30 日在 Windows 用 `4a0255109` 实测。主笔在工作目录中调试一次、交回后在干净环境中再编译一次，因此一次成功的样本共编译解答两次。错误后修复的样本对两个版本各编译两次。两者最终都只有一套正式核验，前三条命令通过后接着完成余下六条。模型回复是模拟的，编译和比较实际执行。

另一次单独测试连续交回两份字节完全相同的错误解答，均声明完成，两次都重新试编，耗时分别为 29.8 秒和 30.8 秒。更正后通过本机检查，随后独审有异议，原稿再次交回以及退出后重开均未新增核验命令。已有的通过回执仍须匹配同版材料。失败诊断不会签发通过回执。

[原生核验命令](../src/main/java/com/xenoamess/cyan_potion/laevateinn/formalization/NativeLeanCommands.java)包括工具版本检查、解答和题面编译、目标公理检查、两份导出、内核重放和 Comparator 比较。原生和 Windows 隔离路径一轮正式核验内只从源码编译一次 `Solution.lean`。游戏生成的 `Audit.lean` 用 `import Solution` 读取本轮的 `Solution.olean`，逐项目标查公理。导出器使用同一份模块。Windows 隔离编译生成 `.olean.server` 和 `.olean.private` 时，游戏会把它们和同名 `.olean` 一起绑定到本轮编译摘要。公理检查和导出都使用这组文件，缺少一件或内容变化时拒绝移交。普通单文件模块继续沿用原摘要。旧版先查公理、再另编一次解答的完整回执仍可读取。命令日志和执行顺序对不上就拒绝。使用 Linux 或 WSL 的独立 Lake 沙箱仍按原流程检查。

Windows 原生 Lean 4.37.1 下，自动提交源码时先在干净环境中查询 Lean 和 Lake 版本并编译 `Solution.lean`。解答有误时反馈退出码与已过滤的诊断，保留草稿。解答通过后，游戏在本次调用内保留编译模块。核对论文路径、解答字节、工具安装与命令，验证模块摘要后，正式核验从题面编译接着执行，九条命令中仅有一次解答编译。重复使用、解答变化或环境切换都会导致拒绝，详见[隔离重放测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/WindowsSourceReplayTest.java)。

模型在可写工作区自行运行的命令仍可用于调试，不能拿那里的编译产物签发回执。上述接续只对同一次交付有效。修订重交、单独点试编和 Linux 或 WSL 的 Lake 路径仍可能再次编译。游戏保留独立的题面核对、公理检查、内核重放、Comparator 和模型复核。

#### 同一篇稿件交三次，实际编译几次

2026 年 12 月 29 日的[同稿重交实测](../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/ProofReuseLedgerTest.java)在 Windows 无窗口模式使用真实 Lean 4.37.1 和本机 Comparator。合成稿有两项定理，模型答复由离线测试提供。同一委托内前两次独立复核均要求补查，第三次通过。下表按阶段列出新增次数。

| 阶段 | 解答编译 | Comparator | 新建隔离工作区 | 本轮凭据 |
| --- | ---: | ---: | ---: | --- |
| 模型在可写副本手动试编 | 1 | 0 | 1 | `run_shell` 执行 `lean lean/Solution.lean` 返回 0，只供调试 |
| 首次交齐源码 | 1 | 1 | 9 | 自动试编先执行 3 条命令，正式核验接续 6 条，两个目标均通过 |
| 第二次原样重交 | 0 | 0 | 0 | 新的独立复核收到与首轮相同的完整 `execution` 记录 |
| 第三次只改第二项证明 | 1 | 1 | 9 | 题面摘要相同，解答摘要变化，重新核验两个目标 |
| 过审后重开档案 | 0 | 0 | 0 | 第 5 步状态与保存时一致，回读第 4 步同版回执成功 |

**只改一项也要重新核验整份证明。** 此例把第二项的 `exact Nat.add_zero n` 改为 `rfl`。两次正式执行的 `runs[0].inputs.challengeSha256` 相同，`solutionSha256` 不同。两份 `nativeAudit.commands` 都记录了九条退出码为 0 的命令，其中各有一次 `solution` 和一次 `compare`。连同模型自行调试，解答共编译三次，Comparator 共运行两次。过审后重开只检查已存回执，不能据此推断主动重验也会省去编译。

[Windows 隔离核验器](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/WindowsVerifier.java)为每条正式命令创建独立工作区。测试监听专用临时目录的创建事件，再与命令回执交叉核对，所以原样重交时看到旧日志里的九条命令不会重复计数。工作区数只适用于这条隔离路径，不能用来推算整个系统的进程数或模型在一个可写副本里自行执行的命令数。

#### 其他实测

- Windows 上用 Lean 4.37.1 做对照。2,000 条简单的 `n + 0 = n` 证明，四轮交替测量。单独编译解答的中位时间是 2.391 秒。旧方法公理检查重新处理源码，中位时间 2.352 秒。改用本轮编译模块后为 0.543 秒。每轮 2,000 项公理输出逐字节相同。这里只比较公理检查，不包含导出、内核重放、比较或模型用时。
- [占位测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/formalization/NativeLeanProcessStepTest.java)在 Windows 上用 Lean 4.37.1 编译含直接占位、间接引用和正常证明的样例。编译退出码为 0。测试单独导入模块，得到零警告、退出码 0，但前两项依赖 `sorryAx`，只有正常证明通过公理检查。
- [同版重试测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ProofOpinionJourneyTest.java)使用一个目标，原文要求任意自然数，解答只证明零值。改动前两轮本机核验分别耗时 4.376 秒和 3.594 秒。改动后，两次独立评审之间文件未动时只运行一轮正式核验，损坏本机索引则运行两轮。两种情况都留在第 4 步。测试使用真实本机工具和模拟模型，计时不含模型等待，不能外推到长论文。
