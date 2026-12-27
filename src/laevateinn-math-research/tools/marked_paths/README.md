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

## 复算

本次使用 Lean 4.37.1 自带的 Init，无第三方库。从本目录运行以下 PowerShell，`$env:TEMP` 应指向本次独立测试目录。输出只写入新建的编译目录，检查结束后可回收。

```powershell
$oldLeanPath = $env:LEAN_PATH
$build = Join-Path $env:TEMP ("paths-" + [guid]::NewGuid().ToString("N"))
$env:LEAN_PATH = (New-Item -ItemType Directory -Path $build).FullName
try {
    foreach ($module in @("Paths","Sum","Series","Alternation","Conflict","Agreement",
                          "Marking","Triple","Weights","MarkedSeries","Coefficient","Correspondence")) {
        & lean -j1 -o (Join-Path $build "$module.olean") "$module.lean"
        if ($LASTEXITCODE -ne 0) { throw "Lean failed in $module" }
    }
} finally {
    $env:LEAN_PATH = $oldLeanPath
}
```

12 个模块均通过了编译。214 个 `#print axioms` 输出中只出现 Lean 标准公理 `propext`、`Quot.sound`、`Classical.choice` 或无公理依赖。这个数量包括辅助引理，不表示原稿有 214 条结论。这里只检验上面列出的组合论内容。文献依据、全文清单覆盖、原文其他证明（包括二变量偏导推导）、同版 Lean 与 Comparator 交集及 Palomar 官方登记均须另行核对。
