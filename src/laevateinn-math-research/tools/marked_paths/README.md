# 标记格路同题对照的独立 Lean 证明

[同题实验](../../docs/harness-comparison.md)第三版的两条主要公式可以对任意非负长度逐系数核对。这里保存独立写出的证明，便于检查两份稿件中的公式与计数对象。**这些文件只供开发者复算**。它们不由游戏载入，不会替玩家核定结论或为论文签发回执。

## 定义与结果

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

## 第三版第二种证明和间隙枚举

以下按第三版候选摘录的编号定位原文。一个断言有时需要多条引理，也有多条摘录共同陈述同一结果的情形。这里的 $s$、$k$ 依次是单步数和双步数，$B=\binom{s+k}{k}$。

| 原稿候选 | 可独立复算的数学内容 |
| --- | --- |
| V3C26–28、30–36 | [ReversalSum](ReversalSum.lean) 用标记两侧的有色词表示路径。逐个红步跟踪镜像位置，证明反转是全体对象的置换。$k>0$ 时，首色在偶数个双步时翻转，无不动点。两种首色一起给出 $2sB$ 个标记对象和 $skB$ 个红步。由此得到 `fixedCountsReversalTotal` 和 `secondFiniteSumProof`，全程保留颜色。 |
| V3C3、37–40 | [Bivariate](Bivariate.lean) 以整数系数表表示二元形式级数。按总次数截断展开 $H=(1-y-z)^{-1}$。递推唯一性和逐项微分给出 $H_y=H^2$、$H_{yz}=2H^3$。`weighted` 用上行的反转求和结论，`evaluated` 扣除重复的全单步项，零指数也在范围内。 |
| V3C41 | [Substitution](Substitution.lean) 对每个 $n$ 只加总 $s+2k=n$ 的有限对。证明截断稳定，$yz$ 使系数平移 3 位。由 `sub_W` 和 `coefficient` 得到任意长度的总权生成函数。 |
| V3C43–46 | [Complementary](Complementary.lean) 对任意逐位互补着色证明同一标记的合权 $2+j$，其中 $j$ 是标记前的双步数。交替着色时，两首色的总权之差等于 $j$ 为奇数的标记个数。无双步时合法着色只有一种。 |
| V3C48–50 | [Gaps](Gaps.lean) 证明词和间隙向量能双向恢复。向量有 $k+1$ 个非负分量、和为 $s$，共 $B$ 个。`marks_blocks` 逐位置核对同一间隙内的权，再由 `sum_vectors` 回到按词的总和。 |
| V3C51–71 | [GapExamples](GapExamples.lean) 证明按间隙递增枚举无重无漏，给出一至三个双步的分色通式。长度 0 至 7 的两色列表、边界和分组总和另用有限计算核对。例如 $n=7$ 时各组贡献为 $7+75+90+14=186$。`sum_breakdown` 和 `breakdown_formula` 对所有 $n$ 成立。 |

V3C29 的具体反转和 V3C44 的任意互补前缀另有[游戏原生核对样例](../../src/test/java/com/xenoamess/cyan_potion/laevateinn/autopilot/NativePointingProofTest.java)。两项使用单独的合成稿和受限声明。

**尚待核对的范围**包括第一种有限和证明中 V3C22–25 的选位构造、二项式乘积化简及其与总和的逐步对应。文献引用的适用范围也须结合原文核定。第三版 71 条摘录仍待人工核定全文，未建立与原稿同版的独立题面和解答，未取得整篇的 Lean 与 Comparator 交集或 Palomar 官方核验。

## 复算

本次使用 Lean 4.37.1 自带的 Init，无第三方库。请从本目录执行，先将 `TEMP`、`TMP` 和 `TMPDIR` 指向独立测试目录。

对上表六个模块运行[独立重放脚本](replay.py)，将路径换成可信工具链的实际位置。

```powershell
py -3.13 -I -B -X utf8 replay.py --toolchain 'F:\Lean\lean-4.37.1-windows'
```

脚本在空目录编译依赖和六个模块，检查 `#print axioms`，用 `leanexport` 导出、按完整名称回读每条定理，再用 `leanchecker --silent --from-export` 重放。临时目录在退出时回收。Windows 实测 96 个声明全部通过，公理依赖仅涉及 `propext`、`Quot.sound`、`Classical.choice`。数量包含辅助引理。脚本没有执行论文 Comparator，也不写入游戏记录。

如需逐个编译全部模块，可运行以下 PowerShell。编译目录使用完毕后可回收。

```powershell
$oldLeanPath = $env:LEAN_PATH
$build = Join-Path $env:TEMP ("paths-" + [guid]::NewGuid().ToString("N"))
$env:LEAN_PATH = (New-Item -ItemType Directory -Path $build).FullName
try {
    foreach ($module in @("Paths","Sum","Series","Alternation","Conflict","Agreement",
                          "Marking","Triple","Weights","MarkedSeries","Coefficient","Correspondence",
                          "ReversalSum","Bivariate","Substitution","Complementary","Gaps","GapExamples")) {
        & lean -j1 -o (Join-Path $build "$module.olean") "$module.lean"
        if ($LASTEXITCODE -ne 0) { throw "Lean failed in $module" }
    }
} finally {
    $env:LEAN_PATH = $oldLeanPath
}
```
