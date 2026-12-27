# 三十连与百连的 31 道前作重合待核题

2026 年 12 月 27 日，Windows x64 版 `0fec6bbff` 的两次隔离验收各用原版 Codex 发起一次联网选题。两批共登记 38 题，全部显示为 F。12 月 28 日复核其中因重合待核被排除的 31 题，**8 题查到直接覆盖原目标的公开解答或反例**，分别为三十连 T8、T11、T15、T16 和百连 T1–T4。其余 23 题有些已有部分结果，有些可能从现成定理直接推出，尚不能据此认定为新题。

| 批次 | 登记 | 重合待核 | 冻结 | 入池 |
|---|---:|---:|---:|---:|
| 三十连 | 23 | 19 | 4 | 0 |
| 百连 | 15 | 12 | 3 | 0 |

题号按各批 `research.json` 的 `candidates` 从 1 起算，可与 `selection.txt` 对照。原始判词有 32 个 `uncertain`、6 个 `duplicate`，没有 `clear`。百连 T15 另有冻结理由，据候选自述，[原文 §7.2 脚注 7](https://arxiv.org/pdf/2104.07599v3) 提及私人通信中的证明消息。该题按冻结优先计入冻结栏。未返回的名额不生成废牌。

## 为什么两批全是 F

原 `math_research` 的[评分脚本](../math_research_public/analysis/review_topics.py)分 A、B、C、D、X 和待补，允许留下复评条件。2026 年 12 月 25–26 日原项目的 `zones234`、`research`、`open` 三批 `reviews.tsv` 共 134 行，含跨批复评。28 行条件预研和 11 行优先审议中，23 行文献排查为 3 分，表示比过直接前作和别名但仍有缺口。至少 12 行条件预研明确留下前作排除任务。例如 A09 起初为 73 分 B，复查发现取补后完全覆盖，改为 47 分 X。

该游戏版本在评分外还逐题检查重合。[TopicPool](../src/main/java/com/xenoamess/cyan_potion/laevateinn/topics/TopicPool.java) 的 `exclusion` 先处理冻结，再排除重合或待核题。`discarded` 将可辨认标题和问题的被排除候选标为 F。原表允许留待预研的疑点在这里就可能阻止入池。两批的待核值都来自模型逐题返回，未见程序把整批改成待核，也没有一题只因证明难而填写待核。

按每题最主要的缺口归类，15 题未排除后作或异名结果，10 题可能是直接推论或等价归约，3 题需核对版本或统计量，另 3 题明确漏查某条线索（百连 T8、T10、T13）。两批各集中在 4 个主要来源，仅三十连 T18 在证据中另列第二个网址。当时的 [StudioCodexDraw](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioCodexDraw.java) 核对过本轮存在有效的打开页面或页内查找回执，未留存逐题页面对应关系。下表链接来自事后复核，无法据此还原当时逐题打开了哪些页面。

## 三十连 · 树、匹配与着色

以下两表中，**公开覆盖**表示已有可定位的同题或更强解答文本，含预印本和公开代码。**有限**表示核到提问、部分范围或相邻结果。**推导待核**标出本次复核的推论、计算或构造，均需独立检查。次三次图的最大度至多 3。k 饱和要求每个三度点至多有 k 个三度邻点，三个邻点均为三度点的顶点称为重点。打包序列的每个数是相应同色点距离必须严格超过的阈值。

| 题号与目标 | 可核对的原文 | 覆盖范围与差异 |
|---|---|---|
| T1 恰遗漏三叶的匹配 | [§7.1 问题 31](https://arxiv.org/pdf/2209.03408v2#page=17) | 有限。原文提出一般 k ≥ 3 的问题，只给出数量级，未给 k = 3 的精确极值。推导待核，133 阶构造计数 16,464，超过四蜘蛛方案的 16,384。 |
| T2 限最大度、遗漏一叶 | [定理 1](https://arxiv.org/pdf/2209.03408v2#page=4)、[定理 12](https://arxiv.org/pdf/2209.03408v2#page=7) | 有限。前者允许遗漏内点，后者给无度限制极值并覆盖最大度为 (n−1)/2 的边界。其余参数的取等树仍需分类。 |
| T3 偶阶树遗漏两点的连通匹配 | [定理 14、16](https://arxiv.org/pdf/2209.03408v2#page=8)、[问题 31 后段](https://arxiv.org/pdf/2209.03408v2#page=19) | 推导待核。两定理只计遗漏两叶。有完美匹配时还须补计末端相邻两点，才能合并比较极值。 |
| T4 极大匹配数的严格次小值 | [§5 定理 4](https://arxiv.org/pdf/2209.03408v2#page=11)、[Shi 等定理 3.12](https://arxiv.org/pdf/2506.08557#page=12) | 有限。两文分类的是最小值。候选样例有误，六点路径有 4 个极大匹配，次小值的重心归约待核。 |
| T5 度乘积加权 Hosoya 指数 | [定理 22](https://arxiv.org/pdf/2209.03408v2#page=14) | 推导待核。原文对固定阶数 n 可取 c > 2n。本次得到统一充分界候选 c₀ = 13，未求最小阈值。 |
| T6 树上成束最小和着色，参数 k = n−ℓ | [ISAAC §5 第一问](https://drops.dagstuhl.de/storage/00lipics/lipics-vol359-isaac2025/LIPIcs.ISAAC.2025.40/LIPIcs.ISAAC.2025.40.pdf#page=13)、[引理 6、定理 7](https://drops.dagstuhl.de/storage/00lipics/lipics-vol359-isaac2025/LIPIcs.ISAAC.2025.40/LIPIcs.ISAAC.2025.40.pdf#page=8)、[后作引理 16](https://drops.dagstuhl.de/storage/00lipics/lipics-vol400-fsttcs2026/LIPIcs.FSTTCS.2026.42/LIPIcs.FSTTCS.2026.42.pdf#page=10) | 推导待核。原算法为 XP。划分中非单点束至多 k 个，结合对数色数界可尝试得到固定参数算法。 |
| T7 树上连通束重叠度至多 2 | [ISAAC 定理 8、9](https://drops.dagstuhl.de/storage/00lipics/lipics-vol359-isaac2025/LIPIcs.ISAAC.2025.40/LIPIcs.ISAAC.2025.40.pdf#page=10) | 推导待核。原文处理树上划分或路径上重叠。分支树可以尝试在子树之间传递共享束的颜色上界。 |
| T8 零饱和、三度点在三角形或四圈上的标准四色 | [猜想 1](https://arxiv.org/pdf/2603.25113v1#page=23)、[Lean 目标](https://github.com/lean4human/L4H-20261211-104938-85EC-ElZeinMortadaZeroSaturatedSubcubicPackingChromaticNumber/blob/047bd7e188ddf197597aa32047a9e2bf24a63473/lean/targets/proposition/Target.lean)、[合并证明](https://github.com/lean4human/L4H-20261211-104938-85EC-ElZeinMortadaZeroSaturatedSubcubicPackingChromaticNumber/blob/047bd7e188ddf197597aa32047a9e2bf24a63473/lean/proofs/proposition/Solution.lean) | **公开覆盖**。目标条件逐项相符，`wishpool_solution` 包含非连通图。本次未重编 Lean。 |
| T9 一饱和、三度点在三角形上的标准五色 | [猜想 2](https://arxiv.org/pdf/2603.25113v1#page=25)、[McBrearty 定理 4](https://ndownloader.figshare.com/files/73045762#page=5) | 有限。已有三角形与路径或圈的分解。[定理 1、2](https://ndownloader.figshare.com/files/73045762#page=3) 的距离要求给不出标准五色。本次沿骨架递推的证明待核。 |
| T10 同类图的 (1,2,3,3) | [问题 1 第一问](https://arxiv.org/pdf/2603.25113v1#page=25)、[后作定理 2](https://ndownloader.figshare.com/files/73045762#page=3) | 有限。已证的 (1,2,2,4) 第三位较弱、第四位较强。有限状态转移与闭环检查待核。 |
| T11 二饱和图的 (1,1,2) | [猜想 3](https://arxiv.org/pdf/2603.25113#page=27)、[七点反例 FhcYG](https://www.trureturing.org/research/elzein-mortada-saturated-packing-conjecture-refutation/) | **公开覆盖，原猜想为假**。二打包必须命中三角形，选中任一点就排除其余所有点，删去该点仍留五圈。反例有爪，不能否定 T14。 |
| T12 二饱和图的 (1,2,2,2,2) | [猜想 4](https://arxiv.org/pdf/2603.25113#page=27)、[Mortada–Togni 定理 2](https://arxiv.org/pdf/2407.07424#page=10)、[Romaniello 定理 1.1](https://arxiv.org/pdf/2610.33803#page=2) | 有限。查到一饱和、无爪等子类。删独立集后仍须按原图距离判定二打包。 |
| T13 二饱和、三度点在三角形上的 (2,2,2,2,3) | [定理 5](https://arxiv.org/pdf/2603.25113#page=13)、[定理 1(b)(iii)](https://arxiv.org/pdf/2603.25113#page=6) | 有限。前者只给五个二打包，后者限一饱和。本次直径至多 3 的论证待核。 |
| T14 重点彼此不相邻、三度点在三角形上的 (1,1,2) | [猜想 6](https://arxiv.org/pdf/2603.25113#page=28)、[定理 6(1)](https://arxiv.org/pdf/2603.25113#page=15) | 推导待核。原定理还用第四色。本次尝试用 Hall 匹配选低度外邻点，再交换以消除奇圈。 |
| T15 连通无爪次三次图的 (1,1,3,3,3) 唯一例外 | [猜想 7](https://arxiv.org/pdf/2603.25113#page=28)、[后作定理 4](https://arxiv.org/pdf/2608.02566#page=13) | **公开覆盖**。后作的例外 H 与原图 G₁₁ 同构。若放宽连通性，须逐分量排除 H。 |
| T16 无爪次三次图的 (1,1,2,3) | [猜想 8](https://arxiv.org/pdf/2603.25113#page=28)、[后作定理 3](https://arxiv.org/pdf/2608.02566#page=11) | **公开覆盖**。定理包含 T15 的例外图，无需另加饱和条件。 |
| T17 无爪次三次图的平方七色 | [猜想 9](https://arxiv.org/pdf/2603.25113#page=28)、[Brooks 定理](https://arxiv.org/pdf/2608.02566#page=4) | 推导待核。平方图最大度至多 7。若有 K₈ 分量，原图的八点须分割成三角形，产生矛盾。 |
| T18 超立方体子图平均度至少 5 的五边彩虹路 | [猜想 4.3](https://arxiv.org/pdf/2508.14186#page=17)、[Halfpap 定理 3.1](https://arxiv.org/pdf/2210.03376#page=11) | 有限。后者覆盖平均度严格大于 5。[最小度定理](https://arxiv.org/pdf/2508.14186#page=1) 不能补齐等号。本次等号情形的证明待核。 |
| T19 内向树反转一条叶边 | [第 17 页猜想 4.3 前](https://arxiv.org/pdf/2508.14186#page=17) | 推导待核。原文讨论双半度均至少 k，题目只要求入度至少 k、出度至少 2。允许异色反向双弧时有超立方体上的星形反例草案，其他约定另查。 |

## 百连 · 枚举、格路与着色

T1–T3 对应[广义 Narayana 数原文 §6.4](https://arxiv.org/pdf/2505.09821v1#page=24) 的猜想 3、1、2。T2、T3 的公开稿主要由 AI 生成，本次核对了参数与结论，未重跑形式化证明。列为公开覆盖不代表通过同行评审。

| 题号与目标 | 可核对的原文 | 覆盖范围与差异 |
|---|---|---|
| T1 广义 Narayana 多项式逐项对数凸 | [Zeng §3.5 推论 3.7](https://arxiv.org/pdf/2610.19548v3#page=8) | **公开覆盖**。任意阶 Hankel 子式逐项非负直接蕴含目标。 |
| T2 广义 q-Narayana 数的单峰性 | [Luo 定理 1](https://hexagonmath.org/pdf/2612.08969v1#page=1) | **公开覆盖**。取 a = k、b = n−m−k 与候选相同，稿中还给出峰位及平台。 |
| T3 广义 q-Narayana 行逐项对数凹 | [Green 定理 1](https://hexagonmath.org/pdf/2612.04778v1#page=1) | **公开覆盖**。在所有内部 k 比较相邻多项式的卷积，与 T2 的单个多项式单峰性有别。 |
| T4 Dyck 子序列回避的渐近首项 | [2014 年正式版 §5 定理 5.1](https://www.sciencedirect.com/science/article/pii/S0012365X13005128/pdf#page=10) | **公开覆盖**。正式版已修正早期猜想的杨表系数。例如模式 (UD)⁴ 的首项为 n⁴/12。 |
| T5 双峰 Dyck 区间的 Möbius 函数 | [Bernini 等命题 7、8](https://flore.unifi.it/bitstream/2158/1234919/1/Bernini2021_Article_EnumerativeCombinatoricsOfInte.pdf#page=14)、[Engbers–Hammett 定理 3.10](https://arxiv.org/pdf/1507.02983v3#page=15) | 推导待核。按下端谷高为零或正，分别归约到以 UD 起始的区间和双格拉斯曼置换的 Bruhat 区间。 |
| T6 双峰 Dyck 区间的饱和链数 | [Gessel–Viennot 定理 1、推论 2](https://www.xavierviennot.org/xavier/articles_files/determinant_89.pdf#page=2) | 推导待核。把谷高非负条件编码为两条不相交路径后可用行列式计数，普通二项式乘积漏掉此约束。 |
| T8 Dyck 格秩单峰 | [问题 1](https://arxiv.org/pdf/math/0411427#page=17)、[Jandhyala 定理 1.1、§10](https://hexagonmath.org/pdf/2612.02572v1) | 有限。预印本声称覆盖充分大半长并验证到 400，未给出可用的起始界，两段不能直接拼成全称结果。 |
| T9 大 Schröder 格秩单峰 | [问题 1](https://arxiv.org/pdf/math/0411427#page=17)、[命题 14](https://cs.uwaterloo.ca/journals/JIS/VOL17/Ferrari/ferrari.pdf#page=13)、[Drake 定理 2.2.1](https://peeps.unet.brandeis.edu/~gessel/homepage/students/drakethesis.pdf#page=81) | 有限。可核实秩、面积与递推。本次算至半长 100 未见反例，仍缺全称证明。 |
| T10 Motzkin 格饱和链与统计递推 | [2002 年 §3.3 图 8–9](https://doi.org/10.1016/S0304-3975%2801%2900085-8)、[命题 8](https://cs.uwaterloo.ca/journals/JIS/VOL17/Ferrari/ferrari.pdf#page=8) | 推导待核。若允许局部替换且统计量个数固定，组合已有末段插入、替换算子与上覆盖规则即可检验饱和性。 |
| T11 两团型图着色与车放置的双射 | [Colmenarejo 等 §7.3](https://arxiv.org/pdf/2104.07599v3#page=33) | 有限。生成函数等式已有，尚需逐重数、逐权的局部可逆算法。本次仅构造单个部分行的无限族，待核。 |
| T12 极端层 P-表与带序车 | [同文 §7.4](https://arxiv.org/pdf/2104.07599v3#page=33) | 推导待核。原文已问 j = ℓ(λ) 这一层。本次的换行双射需按原文的车权统计复核。 |
| T13 反弹三的正项车公式 | [同文 §7.6](https://arxiv.org/pdf/2104.07599v3#page=34)、[一般正性预印本定理 1.1](https://github.com/openai/math/tree/main/preprints/Elementary-Positivity-of-Chromatic-Quasisymmetric-Functions-September-24-2026)、[Lee–Sung 定理 4.1](https://arxiv.org/pdf/2612.25997v1#page=22) | 有限。允许任意排列编码时已有一般公式。联动车公式另有限制，部分项带负号，仍须区分棋盘自身的统一正项规则。 |
