# 标记格路同题对照的独立 Lean 证明

[同题实验](../../docs/harness-comparison.md)第三版的两条主要公式可以对任意非负长度逐系数核对。这里保存独立写出的证明，便于检查两份稿件中的公式与计数对象。**这些文件只供开发者复算**。它们不由游戏载入，不会替玩家核定结论或为论文签发回执。

## 定义与结果

[FiniteCoefficients](FiniteCoefficients.lean) 把无色路径的几何级数写成有限和。长度为 $n$、共有 $j$ 步的词数是
$\binom{2j}{n}\binom{n}{j}/\binom{2j}{j}$。分母始终为正。按 $j$ 求和时，超过 $n$ 的项都为零。`stable_count` 把任意截断上限 $N\ge n$ 的和与实际路径数对应，`geometric_inverse` 证明该级数乘以 $1-x-x^2$ 得 1。它只用于独立复算，不在游戏里预置这些结论。

无色单步 $S$ 长 1，双步 $D$ 长 2。删去 $S$ 后双步颜色严格交替。没有双步的词只有一种着色。任选一个 $S$ 标记，权为 1 加上它之前的红色双步总数。同一个词中的不同标记要分别计数。以下记 $T=(1-x-x^2)^{-1}$，$U=(1-x)^{-1}$。第 $n$ 项为

$$[x^n]\left(2xT^2-xU^2+x^3T^3\right)=n+\sum_{k=1}^{\lfloor n/2\rfloor}\binom{n-k}{k}(n-2k)(2+k/2).$$

[Correspondence.A08_A09](Correspondence.lean) 证明上式。左右两端分别由不同的词表与求和过程得到。`Correspondence.weight_eq` 核对两种枚举里的标记位置、整词着色及每处的权重。用有理数算 $k/2$，避免奇数项截断。长度 0 到 7 的权和为 0、1、2、8、19、44、92、186。

| 核对内容 | 文件和关键声明 |
| --- | --- |
| 长度、步数、双步数的三种分组枚举无重无漏 | [Paths](Paths.lean)、[Series](Series.lean)、[Sum](Sum.lean)、[Agreement.all_perm](Agreement.lean) |
| 交替着色、任意指定双步为红时首色唯一 | [Alternation](Alternation.lean) 的 `path_two_positive`、`path_unique_zero`、`split_red_unique` |
| 选定单步、在此前额外标一个红双步，逐长度可逆分解 | [Marking](Marking.lean) 的 `B02_fixed` 和 [Triple](Triple.lean) 的 `bijection_at` |
| 形式级数的逆、系数稳定及按前后缀卷积 | [Series](Series.lean) 的 `inverse`、`stable` 和 [MarkedSeries](MarkedSeries.lean) 的 `coefficient` |
| 按双步数求和，先合并两种首色，再用反转求逆序数均值 | [Sum](Sum.lean) 的 `twice_sum`、[Weights](Weights.lean) 的 `A09` 和 [Coefficient](Coefficient.lean) 的 `coefficient` |
| 错把标记两侧独立着色的最短反例 | [Conflict](Conflict.lean) 的 `conflict_iff`、`shortest_iff` 和 `shortest_weights`。唯一最短词为 $DSD$，合法总权为 3，错误算法得到 6。 |

字母用 `false` 表示单步、`true` 表示双步。有色词用 `none` 表示单步，`some true` 和 `some false` 分别表示红蓝双步。A 至 E 编号用于本次实验按数学内容对照，不等于游戏生成的候选编号。

## 第三版的两种证明和间隙枚举

以下按第三版候选摘录的编号定位原文。一个断言有时需要多条引理，也有多条摘录共同陈述同一结果的情形。这里的 $s$、$k$ 依次是单步数和双步数，$B=\binom{s+k}{k}$。

### 第一种有限和证明

V3C20–25 要核对附加权的两种计数。先在每个词中标记一个单步，再任选一个严格在它之前的红双步。也可以先选两个位置，较早处填双步，较晚处填单步，再填剩余字母。二者都给出一个带指定位置的 $U\,D\,V\,S\,W$。

| 原稿候选 | 可独立复算的数学内容 |
| --- | --- |
| V3C20–21 | [Sum](Sum.lean) 证明底词有 $B$ 个。[Extras](Extras.lean) 的 `mark_weights` 逐个标记核对附加权，`red_partition` 证明两种起色下的红双步切分去色后恰好列出每个双步位置一次。$k>0$ 时，每个底词另有 $2s$ 基础权。 |
| V3C22 | [ChoosePositions](ChoosePositions.lean) 用恰含两个真值的布尔列表指定两个位置，另取含 $k-1$ 个双步的剩余词。分段和重拼互逆，得到全部三段组且无重复。 |
| V3C22–23 | [RestorePositions](RestorePositions.lean) 的 `at_positions`、`unique_at_positions` 和 `all_counts` 核对第一个指定位置为红双步、第二个为标记单步，整词着色唯一。两处位置均按字母编号。 |
| V3C23–24 | [ProductCount](ProductCount.lean) 从帕斯卡递推导出 $2\binom{s+k}{2}\binom{s+k-2}{k-1}=skB$，适用于 $s,k>0$。对所有非负 $s,k$ 证得 $skB$ 为偶数。无单步时权为零，无双步时总权为 $s$。 |
| V3C23–25 | [FirstSum](FirstSum.lean) 的 `colored_perm` 证明两种枚举复色后只差顺序。`fixed_objects` 和 `fixed_product` 连接实际权与选位计数，`firstFiniteSumProof` 单列 $k=0$ 的贡献 $n$，代入 $s=n-2k$，在有理数中求和。 |

### 反转、形式微分和枚举

| 原稿候选 | 可独立复算的数学内容 |
| --- | --- |
| V3C26–28、30–36 | [ReversalSum](ReversalSum.lean) 用标记两侧的有色词表示路径。逐个红步跟踪镜像位置，证明反转是全体对象的置换。$k>0$ 时，首色在偶数个双步时翻转，无不动点。两种首色一起给出 $2sB$ 个标记对象和 $skB$ 个红步。由此得到 `fixedCountsReversalTotal` 和 `secondFiniteSumProof`，全程保留颜色。 |
| 直连第 2 版 V2C31 | [Nonfixed.fixed_iff 与 fixedList](Nonfixed.lean) 在同一个带标记的有色词集合中分类所有反转不动点。仅当双步数为零、单步数为奇数时，存在唯一的中央标记，权为 1。正文取正双步数时没有不动点，不能把条件性推论当作存在性主张。 |
| V3C3、37–40 | [Bivariate](Bivariate.lean) 以整数系数表表示二元形式级数。按总次数截断展开 $H=(1-y-z)^{-1}$。递推唯一性和逐项微分给出 $H_y=H^2$、$H_{yz}=2H^3$。`weighted` 用上行的反转求和结论，`evaluated` 扣除重复的全单步项，零指数也在范围内。 |
| V3C41 | [Substitution](Substitution.lean) 对每个 $n$ 只加总 $s+2k=n$ 的有限对。证明截断稳定，$yz$ 使系数平移 3 位。由 `sub_W` 和 `coefficient` 得到任意长度的总权生成函数。 |
| V3C3、29、31、42 | [Pointing](Pointing.lean) 证明按总长度标记时，每个双步比仅标单步多出两个可选位置。另核对反转算例、无双步的不动点和任意反转闭合有限族的求和条件。`sameObjects` 对齐两种证明在固定步数时的总权。 |
| V3C43–46 | [Complementary](Complementary.lean) 对任意逐位互补着色证明同一标记的合权 $2+j$，其中 $j$ 是标记前的双步数。交替着色时，两首色的总权之差等于 $j$ 为奇数的标记个数。无双步时合法着色只有一种。 |
| V3C48–50 | [Gaps](Gaps.lean) 证明词和间隙向量能双向恢复。向量有 $k+1$ 个非负分量、和为 $s$，共 $B$ 个。`marks_blocks` 逐位置核对同一间隙内的权，再由 `sum_vectors` 回到按词的总和。 |
| V3C51–71 | [GapExamples](GapExamples.lean) 证明按间隙递增枚举无重无漏，给出一至三个双步的分色通式。长度 0 至 7 的两色列表、边界和分组总和另用有限计算核对。例如 $n=7$ 时各组贡献为 $7+75+90+14=186$。`sum_breakdown` 和 `breakdown_formula` 对所有 $n$ 成立。 |

## 同版清单能核对到哪一步

V3C29 的具体反转和 V3C44 的任意互补前缀另有[游戏原生核对样例](../../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/NativePointingProofTest.java)。两项使用单独的合成稿和受限声明。将这两项目标与原稿 71 条摘录一起交给 `ClaimDesk.proposeProof` 时，游戏因目标列表不一致而拒绝，未保存部分证明。

另在隔离临时目录用原合成稿第三版的 15 份必要文件做无窗口复测，含三版稿件、当前工作稿、工作流和候选记录。稿号为 `v3-460ee1d530c81ad56383219a04348657a26983a68322116c994c9298cd7e78c5`。最初 71 条摘录全部出现在补项预览中，标题扫描仍列出未标注的 L29。用游戏的「整理结论」表单接口试存下列六处普通标注。

| 摘录 | 核对方式 |
| --- | --- |
| V3C7、8 | 保留原公式原句，正文行分别列 29、31、33 和 29、35、37，使两式共用定理标题。 |
| V3C16 | 联读 65、67、69 行，前提写明可任选严格在前的一个红双步。 |
| V3C31 | 联读 97、101、107、109 行，区分不动点条件句和含双步时排除不动点的证明。 |
| V3C47 | 只写标记位置、比较对象和长度口径，把两侧有双步的必要性及最短性留作待证结论。 |
| V3C64 | 穷尽性论证定位到 203 行。 |

重开后 71 条摘录均保留，未标注标题和未列补项均为零。15 份文件逐一核对摘要未变，工作流仍在第 4 步第 1 组 `LIMIT`，保留 47 个事件和 14 项缺口。普通标注只写入临时档案，副本已回收。标题和补项扫描无法断定数学结论已完整拆分。

**同版全文仍待核定。** 还要核对正文、附录、引用的适用范围、独立断言、依赖和边界，逐项准备与本版独立题面同名同头的解答、依赖清单和比较配置。当前[原生核对](../../docs/local-proof-checks.md)从受限声明重建输入，无法直接载入这里的自定义类型、函数及跨模块证明。没有以删项、空真命题或已有导出代替此步骤。整篇尚无绑定题面摘要的人工核定、Lean 与 Comparator 交集或 Palomar 官方核验。

## 复算

本次使用 Lean 4.37.1 自带的 Init，无第三方库。请从本目录执行，先将 `TEMP`、`TMP` 和 `TMPDIR` 指向独立测试目录。

对上述 14 个扩展模块运行[独立重放脚本](replay.py)，将路径换成可信工具链的实际位置。

```powershell
py -3.13 -I -B -X utf8 replay.py --toolchain 'F:\Lean\lean-4.37.1-windows'
```

脚本在空目录编译依赖和 14 个模块，检查 `#print axioms`，用 `leanexport` 导出、按完整名称回读每条定理，再用 `leanchecker --silent --from-export` 重放。对 `FirstSum`、`ReversalSum` 和 `Substitution` 还检查导出中是否意外使用既有逆序数、有限和或生成函数结论。临时目录在退出时回收。Windows 实测 154 个声明全部通过，公理依赖仅涉及 `propext`、`Quot.sound`、`Classical.choice`。数量包含辅助引理。脚本没有执行论文 Comparator，也不写入游戏记录。

如需逐个编译全部模块，可运行以下 PowerShell。编译目录使用完毕后可回收。

```powershell
$oldLeanPath = $env:LEAN_PATH
$build = Join-Path $env:TEMP ("paths-" + [guid]::NewGuid().ToString("N"))
$env:LEAN_PATH = (New-Item -ItemType Directory -Path $build).FullName
try {
    foreach ($module in @("Paths","Sum","Series","Alternation","Conflict","Agreement","FiniteCoefficients",
                          "Marking","Triple","Weights","MarkedSeries","Coefficient","Correspondence",
                          "Extras","ChoosePositions","RestorePositions","ProductCount","FirstSum",
                          "ReversalSum","Nonfixed","Bivariate","Substitution","Complementary","Gaps","GapExamples","Pointing")) {
        & lean -j1 -o (Join-Path $build "$module.olean") "$module.lean"
        if ($LASTEXITCODE -ne 0) { throw "Lean failed in $module" }
    }
} finally {
    $env:LEAN_PATH = $oldLeanPath
}
```
