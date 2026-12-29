# 直连抽卡的 51 道题与已有研究

2026 年 12 月 30 日，按四份[真实订阅抽卡与重开记录](release-scope.md#12-月-29-日直连百连与重开)逐题查前作。以下保留游戏揭牌时的处置，列出复核后的数学判断和可以回查的出处。未改动存档，未补抽。原版 Codex 的[待核题](topic-recheck-results.md)和[冻结题](topic-freeze-results.md)另有记录。

**14 张 F 都有具体理由。** 10 个问题已有相应结果，4 个题设有反例。其余 37 题中，31 题查到部分结果或原猜想，6 题未查实所问的精确结论。未查实不保证原创，查到同一个猜想也不等于查到了解答。预印本按所引版本的陈述记录，未独立验证每篇证明。

| 目标 | 实际揭牌 | 入池 | 待核 | F | 已覆盖 | 已否定 | 部分覆盖 | 未查实 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 单抽 | 1 | 0 | 1 | 0 | 0 | 0 | 1 | 0 |
| 十连 | 13 | 5 | 3 | 5 | 4 | 1 | 8 | 0 |
| 三十连 | 26 | 8 | 11 | 7 | 5 | 2 | 15 | 4 |
| 百连 | 11 | 7 | 2 | 2 | 1 | 1 | 7 | 2 |
| 合计 | 51 | 20 | 17 | 14 | 10 | 4 | 31 | 6 |

入池的 20 题中有 17 题仅找到部分覆盖，3 题未查实。待核的 17 题中这两个数分别为 14 和 3。仅凭这些样本无法比较两条通道的数学能力。按每份返回的候选顺序编号，同一主题可能出现不同条件。

## 开题前尤其需要检查的两处

- **三十连第 1 题写反了边冲突。** [原文第 12 页的 P1](https://arxiv.org/pdf/2612.27530#page=12) 中，十条边分成五对。在线图中，边 (6,10) 到 (8,11) 的距离为 3，可以同色。它到 (7,11) 的距离为 2，必须异色。逐对核对共有 40 对冲突、5 对不冲突。这个例子纠正转述，仍未解决 10 阶、12 阶的存在性。
- **百连第 2 题和第 3 题的空集约定改变了结论。** 第 2 题允许空集仅用一次，三元素例子就能推翻下界。第 3 题排除空集，按 [2018 年猜想 3](https://people.math.ethz.ch/~sudakovb/saturated-families.pdf#page=2) 核对。对 n 从 1 到 4、s 从 2 到 n+1，穷举非空子集组成的所有族，过滤含 s 个两两不交成员的族，再逐个加入缺失成员检查极大性。共检查 131,474 个族与参数组合，得到 39 个带标号的极大族。下表按 s 递增列出结果。每组最小值都等于猜想下界，取所有与前 s−1 个元素至少有一个交点的子集即取等。有限样本不能证明通式。

| n | 各 s 的最小规模 | 各 s 的极大族数 |
| --- | --- | --- |
| 1 | 1 | 1 |
| 2 | 2、3 | 2、1 |
| 3 | 4、6、7 | 4、3、1 |
| 4 | 8、12、14、15 | 12、10、4、1 |

## 单抽

### 1. 有限偏序集线性扩张的平衡常数下确界是否随宽度严格递增——Sah 猜想 5.3

**待核 · 部分覆盖**　Sah 猜想5.3与题目一致，固定的是恰好为 w 的宽度。Aguilera 定理中的例外序和宽度至多为2，故 δ₃≥1/3+10⁻⁸>δ₂，Aires 则给出 δ_w→1/2。Ireland 已用链长为 1, 2, 4, … 的不交并证明 δ_w&lt;1/2，并描述充分大宽度的有理数值域，但未比较相邻左端点，本次未查实从 δ₃&lt;δ₄ 起的完整结论或反例。

[Sah arXiv v2 第15页猜想5.3、5.4和问题5.5（作者存档第14页）。Aguilera 与 Aires 预印本各第1页定理1。Ireland 预印本第2页推论1.4及第11–12页证明。](https://arxiv.org/pdf/1811.01500) · [2612.27594](https://arxiv.org/pdf/2612.27594) · [2609.30895](https://arxiv.org/pdf/2609.30895) · [Hexagon 2612.07613](https://hexagonmath.org/pdf/2612.07613) · [1811.01500.pdf](https://www.mit.edu/~asah/papers/1811.01500.pdf)


## 十连

### 1. 一般 GLS 块图的公平 (k+2) 染色与缺色分配

**入池 · 部分覆盖**　原文明确将一般 GLS 的公平 k+2 染色列为未解决问题，等大小物品时给出所有 t≥k+2 的染色，一般情形的定理3仅给 n+2 色，n>k 时不能据此推出所求结论。Gomes 等定理2的装箱等价性针对 k+1 色，Lauri 定理2的六块反例含度为1的顶点，题设 k≥2 的 GLS 图没有这种顶点。未查实一般结论或相同的缺色分配证明。

[§4 第17–20页，§4.1 第20–22页，§4.2 第23页定理3。正式版 Discrete Applied Mathematics 385 (2026) 178–193 仅核到摘要。](https://arxiv.org/pdf/2402.05289) · [S0166218X26000740](https://www.sciencedirect.com/science/article/pii/S0166218X26000740) · [1810.13036](https://arxiv.org/pdf/1810.13036#page=5) · [2608.14517](https://arxiv.org/pdf/2608.14517#page=3)

### 2. 平面图三部分公平诱导森林划分

**入池 · 部分覆盖**　Esperet 等已提出同一问题，Kim 等在问题 1.3 重述，定理 2.2 和 3.1 分别保证公平三分后各部均为 2 退化图、至少两部为森林。2026 年两篇预印本的一般度数界取三色时要求最大度至多 5，Gao、Shan 定理 1.3 还允许一个例外顶点的度数至多为 10。未查到涵盖任意平面图的证明或反例。

[Kim、Oum、Zhang，Discrete Mathematics 344 (2021) 112351，第 2 页问题 1.3、定理 2.2 和 3.1。另见 arXiv:1410.0861 第 4 页 Open problems、2611.40441v1 定理 1.1、2612.01948v1 第 2 页定理 1.2–1.3。](https://web.xidian.edu.cn/zhangxin/files/603a44fc639b6.pdf#page=2) · [1410.0861](https://arxiv.org/pdf/1410.0861#page=4) · [2611.40441](https://arxiv.org/pdf/2611.40441#page=1) · [2612.01948](https://arxiv.org/pdf/2612.01948#page=2) · [2604.13606](https://arxiv.org/pdf/2604.13606#page=2)

### 3. 七正则图内部划分的有限例外问题

**入池 · 部分覆盖**　Zuo、Chen 的期刊摘要（仅核到出版社首页预览）覆盖最小边割小于7的7正则图，Ma、Yang 取 a=b=4 又覆盖无四环者。Lin、Zeng 的有限例外定理只处理5、8正则图，两个不交的4凝聚集可扩张成内部划分的归约已有。Shapko 等给出24、26、28、30阶7正则反例，定理4的无限反例在度7时不含 q=1/2，未查实对含四环的7边连通7正则图存在统一阶数阈值或有无界阶反例。

[Shapko 等预印本 v2 第4页猜想1.3、定理4，第57页命题6.7(2)，第63–64页§8。另见 Zuo、Chen《Graphs and Combinatorics》42 (2026) 58 第1页摘要，Ma、Yang 预印本第2页定理2，Lin、Zeng 预印本第2页问题1.1、定理1.2及第3页引理2.1。](https://arxiv.org/pdf/2612.27709) · [www.researchgate.net](https://www.researchgate.net/publication/407386973_On_the_Internal_Partitions_of_some_Regular_Graphs_On_the_Internal_PartitionsB-Q_Zuo_Y-H_Chen) · [1706.07292](https://arxiv.org/pdf/1706.07292) · [2610.19014](https://arxiv.org/pdf/2610.19014)

### 4. 次三次平面图两个匹配与两个诱导匹配的最小围长阈值

**入池 · 部分覆盖**　Liu、Yang、Zhang 的预印本把本题原样列为公开问题，证明无相邻三度点或 mad(G)&lt;20/9 均足以保证所求分解，后者推出围长至少20时成立。图1的 G₃ 由内外两个五圈分别连接中间十圈的奇、偶号顶点，例1.7证明该围长5的图不可染，故有 6≤g≤20。Kim、Liu、Xu 的后续预印本第2页沿引上界20，其定理1.1、1.2处理一个普通匹配配五个或四个诱导匹配，未能据此或其他所查文献核实精确阈值。

[第2页定理1.2，第3页图1、定理1.4与推论1.6，第4页例1.7，第9页 Open Question 4.1](https://arxiv.org/pdf/2603.14398) · [2608.29163](https://arxiv.org/pdf/2608.29163)

### 5. 外平面图的逐点锐列表正常无冲突染色

**待核 · 部分覆盖**　Kashima 等发表于 Discrete Mathematics 的外平面图定理要求各点列表至少有 d(v)+2 色，引理9只保证耳内点和一个根端点有唯一邻色。命题4、11及 Huijuan Xu 预印本定理1.3的反例均给二度点三色列表，不能否定本题。本题是 Kashima 等猜想4.1的外平面图特例（较大列表可取子列表），Lu、Ying、Song 的预印本证明了 mad(G)&lt;12/5 或 Δ(G)≤3 的情形，未查实一般外平面图的结论。

[外平面图论文第2–3页定理3、命题4，第4页引理9，第9页命题11 / 2601.15611 第15页猜想4.1 / 2608.29375 第4页猜想1.2、定理1.7–1.8 / 2610.41668 第2页定理1.2–1.3、第11–12页第4节](https://arxiv.org/pdf/2509.06280) · [S0012365X2500408X](https://www.sciencedirect.com/science/article/abs/pii/S0012365X2500408X) · [2601.15611](https://arxiv.org/pdf/2601.15611) · [2608.29375](https://arxiv.org/pdf/2608.29375) · [2610.41668](https://arxiv.org/pdf/2610.41668)

### 6. 一般块图的公平染色谱是否无间隙

**待核 · 部分覆盖**　Dybizbański 等在正式版§5已明确提出块图公平色数与阈值相等的猜想，并说明没有完整证明，编号问题3.6仅针对 Bℓ(n,k) 子类。推论2.7证明 α_min=α 的块图谱无间隙，Furmańczyk 与 Mkrtchyan 另证等大小物品的 GLS 子类。Lauri 的六块反例只表明公平色数与指定下界之差可以任意大，未给出谱内缺口，未查实全类证明或反例。

[Gap one bounds for the equitable chromatic number of block graphs，§5 结论（预印本第19页），推论2.7、问题3.6。另见 arXiv:2402.05289 §4.1 末、arXiv:2608.14517 定理2及引理7–8。](https://www.sciencedirect.com/science/article/pii/S0166218X23003736) · [2002.10151](https://arxiv.org/pdf/2002.10151#page=19) · [2402.05289](https://arxiv.org/pdf/2402.05289#page=22) · [2608.14517](https://arxiv.org/pdf/2608.14517#page=4)

### 7. 一般图的公平 d 退化染色锐界

**入池 · 部分覆盖**　本题正是已发表的普通染色猜想1.3(1)在 d≥2 的部分，完全图给出锐性，原文已证区间图、(d+1)退化图及 mad(G)&lt;d+4 且 k≥4（d=2 时 k≥5）等情形。Gao、Lo、Shan 对一般图证明的充分条件为 k≥Δ/d+1，两篇森林预印本要求 k≥(Δ+1)/2。Iarochkin 等另证 d=2 且 Δ≤4、d=3 且 Δ≤5 的完整范围，仍未查实一般图在题设门槛下的证明或反例。

[Zhang、Zhang，Theoretical Computer Science 871 (2021)，第53页命题1.2、猜想1.3(1)、定理2.3(3)，定理3.5、4.4。预印本 arXiv:2604.13606 第2页猜想1.5、定理1.6，2612.19394v2 第17页推论4.7，2611.40441 第1页定理1.1，2612.01948 第2页定理1.2–1.3。](https://web.xidian.edu.cn/zhangxin/files/60a521d225cd1.pdf#page=3) · [2604.13606](https://arxiv.org/pdf/2604.13606) · [2612.19394](https://arxiv.org/pdf/2612.19394) · [2611.40441](https://arxiv.org/pdf/2611.40441) · [2612.01948](https://arxiv.org/pdf/2612.01948)

### 8. 除 Petersen 图外次三次图的 (1,1,2,3) 顶点打包染色

**待核 · 部分覆盖**　2016 年原问未明写连通性，Hou 等的猜想 19 与本题完全相同，其定理 5 仅证 (1,1,2,2)，末色仍允许距离 3。Jonck 等在 2017、2018 年会议摘要中声称已证无 Petersen 分量的情形，但摘要未附证明，未查到可核实的完整论证。已核实的 (1,1,2,3) 结果包括 (3,0) 饱和子类（正式刊公开预览可见定理 1）和无爪子类（预印本），2026 年 10 月预印本仍将一般连通情形列为开放，未查实其后有证明或反例。

[Hou、Liu、Wang 预印本第 3 页 Theorem 5、第 9 页 Conjecture 19。另见 Gastineau、Togni (2016) Proposition 4 和第 2470 页 §5 第一问，BCC 2017 摘要 PDF 第 46 页、SAMS 2018 摘要 PDF 第 54 页，Mortada、El Zein (2026) Theorem 1，arXiv:2608.02566 第 11 页 Theorem 3 和第 15 页 Problem 2，arXiv:2610.33803 第 13 页 §6。](https://arxiv.org/pdf/2603.23434) · [pdf](https://www.sciencedirect.com/science/article/pii/S0012365X1630111X/pdf#page=10) · [AbstractBooklet.pdf](https://combinatorics.cis.strath.ac.uk/bcc2017/AbstractBooklet.pdf#page=46) · [sams-2018-abstracts.pdf](https://www.ru.ac.za/media/rhodesuniversity/content/mathematics/documents/sams-2018-abstracts.pdf#page=54) · [S0166218X26001484](https://www.sciencedirect.com/science/article/abs/pii/S0166218X26001484) · [2608.02566](https://arxiv.org/pdf/2608.02566) · [2610.33803](https://arxiv.org/pdf/2610.33803)

### 9. 三正则图的 (1,1,1,3) 边打包染色猜想

**F · 已覆盖**　Gastineau 与 Togni 的猜想 1 对应本题，Hou、Wang 与 Yang 的定理 1.2 仅证明无爪三正则图情形。Thirumal 的 Hexagon 预印本定理 1 涵盖除 Petersen、Tietze 外所有有限连通简单次三次图，给出线图中两两距离至少 4 的边集 F，使余边可分为三个匹配，且 |F| 达到使图可三边染色的最小删边数。本题是其三正则特例，本次仅核对文献，未独立复核完整证明或运行 Lean 验证。

[Hexagon 2612.04360v1（2026-12-19），第 1 节第 1–2 页定理 1 (i)–(iii)，第 35 页形式化说明](https://hexagonmath.org/pdf/2612.04360v1) · [Hexagon 2612.04360v1](https://hexagonmath.org/2612.04360v1) · [1711.10906](https://arxiv.org/pdf/1711.10906#page=10) · [2502.16962](https://arxiv.org/pdf/2502.16962#page=2) · [S0166218X25005219](https://www.sciencedirect.com/science/article/abs/pii/S0166218X25005219)

### 10. 无爪次三次图的一个独立集与四个二打包集划分

**F · 已覆盖**　Romaniello 的预印本证明每个有限简单无爪次三次图都可划分为一个独立集和四个二打包集，每个二打包集内不同顶点在原图中距离至少为3。定义允许空部，证明明确可逐连通分量着色，也不要求无桥，完整覆盖原猜想。

[Romaniello，arXiv:2610.33803v1，第1页定义、第2页定理1.1、第7–8页证明。原猜想见 arXiv:2608.02566v1 第15页猜想1。](https://arxiv.org/pdf/2610.33803) · [2608.02566](https://arxiv.org/pdf/2608.02566) · [2610.33803](https://arxiv.org/abs/2610.33803)

### 11. 具有完美匹配的三正则图的精确二等分

**F · 已覆盖**　Esperet、Mazzuoccolo、Tarsi 的猜想 9 用 4-弱二等分表述同一条件。Frijio 的推论 1.2 对除 Petersen 图外所有有完美匹配的连通无自环三正则多重图保证两部等大且各部诱导子图最大度至多 1，涵盖简单图且不限桥数。未复跑附录的有限验证，但 Cui 的后续预印本另给出纯组合证明，除 Petersen 图外，无此二等分的连通三正则简单图均无完美匹配。

[Frijio 预印本第 1 页定理 1.1、推论 1.2 首句，第 22 页附录 A。Cui 预印本第 4 页定理 1.12 及其后对猜想 1.7 的推论，第 5 页证明概述。原预印本第 5 页猜想 9](https://arxiv.org/pdf/2612.19967) · [1504.03500](https://arxiv.org/pdf/1504.03500#page=5) · [2612.24444](https://arxiv.org/pdf/2612.24444#page=4)

### 12. 最大度控制下的公平顶点荫度猜想

**F · 已覆盖**　Gao、Shan 定理1.2对每个有限简单图及每个整数 k≥⌈(Δ(G)+1)/2⌉给出大小相差至多1的 k 个诱导森林，明许空部，定理1.3还允许至多一个点的度达到给定上界的两倍。Niu、Zhang 预印本定理1.1的条件 Δ(G)≤2r−1 在 r=k 时与本题等价，同样允许空部，无图阶限制。两份预印本均覆盖原猜想，较早的 Gao、Lo、Shan 定理1.4 仅适用于 n≥3Δ⁴ 且 k≥(Δ+2)/2。

[Gao、Shan 预印本第1页定义与猜想1.1，第2页定理1.2、1.3，第3节证明于第16页结束](https://arxiv.org/pdf/2612.01948) · [第1页定义、猜想1.1与定理1.1，第16页证明结尾](https://arxiv.org/pdf/2611.40441) · [Wu、Zhang、Li 原预印本第1页摘要、第11页猜想4.4](https://arxiv.org/pdf/1211.4193) · [Discrete Mathematics 313 (2013), 2696–2701，第2697页定义、第2701页猜想4.2](https://web.xidian.edu.cn/zhangxin/files/20191231_192645.pdf#page=1) · [第2页猜想1.3、定理1.4](https://arxiv.org/pdf/2604.13606)

### 13. 块图公平色数的 gap-one 上界猜想

**F · 已否定**　Lauri 对所有整数 d≥2、k≥4d−1 构造了 L=k、公平色数为 k+d 的连通块图。取 d=2、k=7 得 32 点图，α_min=4、L=7，公平染色若至多用 8 色，相邻的 v、w 所在两色类都须包含唯一叶点才能各有至少 4 点，故实际所需的 9 色超过上界 8。DBLP 已收录期刊版《Discrete Applied Mathematics》396（2027）222–225，定理编号按公开预印本。

[Lauri 预印本第 2 页定理 2、第 3–5 页引理 4–8、第 5 页 G₂,₇ 算例。原猜想见 arXiv:2002.10151 第 4 页猜想 1.3。](https://arxiv.org/pdf/2608.14517) · [2002.10151](https://arxiv.org/pdf/2002.10151#page=4) · [2402.05289](https://arxiv.org/pdf/2402.05289#page=4) · [Lauri27.html](https://dblp.uni-trier.de/rec/journals/dam/Lauri27.html)


## 三十连

### 1. 强色指数为六而列表强色指数更大的最小连通三正则图

**入池 · 部分覆盖**　定理 13 给出 14 阶连通三正则见证，随后用 Ohba 定理推出至少 10 阶，结合阶数必为偶数，只剩 10、12、14 三种可能。模型把 (P1) 的五对边写反了，每对内部不冲突，不同对之间的边才冲突。Petersen 图的普通强色指数为 5，未查到判定 10、12 阶是否有合格见证的后作。

[Knor 与 Škrekovski，预印本 v1，第 2 页末、第 12–13 页 (P1)、(P2)、定理 13 及其后一段。另见 Noel、Reed 与 Wu 第 2 页猜想 1.1 及其证明，Lužar 等正式版第 3 页定理 1.7。](https://arxiv.org/pdf/2612.27530) · [2612.27530](https://arxiv.org/abs/2612.27530) · [1211.1999](https://arxiv.org/pdf/1211.1999) · [Dokument.php](https://dirros.openscience.si/Dokument.php?id=40096&lang=eng#page=3)

### 2. 三正则图强色指数八、九处的列表分离谱

**入池 · 未查实**　问题 14 与本题的无限族要求相同，定理 3 和 11 在三正则情形分别给出普通强色指数为 6 和 7 的分离族。第 11 页指出列表大小至少 8 时，原构造的双端口部件无法强迫两条外边同色，这只排除了该方法。定理 1.4 使普通值 9 的分离必有列表值 10，问题 6.1 和猜想 6.2 均非已证结论，未查实 8、9 任一取值的无限族存在或不存在。

[Knor 与 Škrekovski，预印本 v1，第 2 页定理 3、第 10–11 页定理 11 及其后说明、第 13 页问题 14。另见 Lužar 等正式版第 3 页定理 1.4、第 17 页问题 6.1 和猜想 6.2。](https://arxiv.org/pdf/2612.27530) · [2612.27530](https://arxiv.org/abs/2612.27530) · [Dokument.php](https://dirros.openscience.si/Dokument.php?id=40096&lang=eng#page=17) · [2410.01049](https://arxiv.org/pdf/2410.01049#page=20)

### 3. 列表强色指数达到十时是否必有普通十色障碍

**入池 · 未查实**　正式版问题 6.1 正是所问逆命题，定理 1.4 的列表上界 10 只保证普通值为 10 时列表值也为 10。Zhu–Miao 对最大平均度小于 14/5 的次三正则图证明列表值至多 9，排除了该范围。Knor–Škrekovski 对三正则图给出普通值为 6、7 的分离族，未证明列表值达到 10，问题 14 仅询问普通值为 8 或 9 的无限连通三正则分离族，本次未查到一般逆命题的证明或单个反例。

[Lužar 等，European Journal of Combinatorics 131 (2026), 104243，定理 1.4 及第 17 页 §6 Question 6.1（arXiv:2410.01049v3 第 20 页）。Zhu–Miao 定理 1.4(iii)。Knor–Škrekovski 预印本第 2、10、13 页定理 3、11 及 Problem 14。](https://www.sciencedirect.com/science/article/pii/S0195669825001325) · [Dokument.php](https://dirros.openscience.si/Dokument.php?id=40096&lang=eng#page=17) · [2410.01049](https://arxiv.org/pdf/2410.01049) · [S0012365X14002210](https://www.sciencedirect.com/science/article/pii/S0012365X14002210) · [2612.27530](https://arxiv.org/pdf/2612.27530)

### 4. 无桥次三正则图的八列表强边着色界

**待核 · 部分覆盖**　正式版猜想6.2与本题完全相同，定理1.4对所有次三正则图给出十列表上界，猜想1.3及早期猜想5.4讨论普通八色。Zhu 与 Miao 在最大平均度小于8/3时证明任意八列表均可行，且排除了极小反例中两个相邻的二度顶点，该密度条件不覆盖三正则图。Knor 与 Škrekovski 的预印本问题14询问普通强色指数为8或9且列表值更大的连通三正则图是否各有无限多个，未要求无桥，未查到本题全范围的证明或反例。

[Lužar 等，European Journal of Combinatorics 131 (2026) 104243，第17页猜想6.2、第2页猜想1.3、第3页定理1.4。Zhu 与 Miao (2014) 定理1.4(ii)、第4节断言4.1(2)。arXiv:2101.04768 第11页猜想5.4，arXiv:2612.27530 第13页问题14。](https://dirros.openscience.si/Dokument.php?id=40096&lang=eng#page=17) · [2410.01049](https://arxiv.org/pdf/2410.01049#page=20) · [S0012365X14002210](https://www.sciencedirect.com/science/article/pii/S0012365X14002210) · [2101.04768](https://arxiv.org/pdf/2101.04768#page=11) · [2612.27530](https://arxiv.org/pdf/2612.27530#page=13)

### 5. Petersen 图所有有限覆盖的五列表强边着色障碍

**待核 · 部分覆盖**　三正则图覆盖 Petersen 图当且仅当普通强色指数为5，故本题等价于已发表的猜想6.4，投影无需唯一。原文证明一个连通无限族及 Petersen 图本身（列表值7），另列出两个双覆盖实例，Hasanvand 用线图平方的列表着色处理了广义 Petersen 图 P(n,2)、P(n,3) 的特定无限族。Knor 与 Škrekovski 的预印本定理3在三正则情形处理普通强色指数为6的无限族，未查到任意有限覆盖的证明或反例。

[European Journal of Combinatorics 131 (2026) 104243，第3页定理1.6、1.7，第9页定理4.1，第10–11页图4及前文，第17页猜想6.4。另见 arXiv:2101.04768 推论2.3及第3节，2211.00622v4 第3.2节定理3.4、3.5，2612.27530v1 第2页定理3。](https://dirros.openscience.si/Dokument.php?id=40096&lang=eng#page=17) · [2410.01049](https://arxiv.org/pdf/2410.01049) · [2101.04768](https://arxiv.org/pdf/2101.04768) · [2211.00622](https://arxiv.org/pdf/2211.00622) · [2612.27530](https://arxiv.org/pdf/2612.27530)

### 6. 一般三正则图列表正规边着色的九色锐界

**待核 · 未查实**　正式版猜想 6.6 已提出任意三正则图的九列表正规边着色上界。推论 1.9 给出通用上界 10，定理 5.1 给出有桥无限族下界 9，定理 1.7 的七列表强着色结论只针对 Petersen 图。后作 arXiv:2612.27530 定理 3 分离的是普通与列表强色指数，未查实九列表正规上界的证明或反例。

[European Journal of Combinatorics 131 (2026) 104243，推论 1.9、定理 1.7、5.1 及第 18 页猜想 6.6。arXiv:2612.27530 第 2 页定理 3](https://www.sciencedirect.com/science/article/pii/S0195669825001325) · [2410.01049](https://arxiv.org/pdf/2410.01049) · [2612.27530](https://arxiv.org/pdf/2612.27530)

### 7. 十四阶以上无桥三正则图的七列表正规边着色

**待核 · 未查实**　正式版猜想 6.7 与题目同为至少 14 阶连通无桥三正则图的七列表正规上界。定理 5.2 的七列表反例仅 12 阶且有二边割，定理 5.3 的循环四边连通无限族仅排除六列表。后作 arXiv:2608.10012 的 112 阶反例排除普通五色正规着色，未查实本题的证明或反例。

[European Journal of Combinatorics 131 (2026) 104243，定理 5.2、5.3、图 8、9 及第 18 页猜想 6.7。arXiv:2608.10012 第 1 页定理 1.1](https://www.sciencedirect.com/science/article/pii/S0195669825001325) · [2410.01049](https://arxiv.org/pdf/2410.01049) · [2608.10012](https://arxiv.org/pdf/2608.10012)

### 8. 混合奇偶环笛卡尔积上的距离三匹配预着色延拓

**入池 · 部分覆盖**　v1–v3 曾将 ℓ≥2 列为定理，v4 起改列猜想，v7 猜想4.2 与本题完全一致，定理1.8 要求各因子均为第一类，定理3.1 处理双奇环五色。k=2 时，H=C₂ℓ₊₁□K₂ 是可三边着色的三正则平面图，Ellingham–Goddyn 定理1.2 保证其可从三色列表边着色，结合 v7 定理2.8 后的说明即得 H□K₂≅C₂ℓ₊₁□C₄ 的四色延拓，这是两文合推的特例。2603.23139 的猜想限制预着边数且给五色，未查实主文正式版或后作对一般情形的证明或反例。

[预印本 v7 第2页定义1.4–1.5、第3页定理1.8、第9–10页定理2.8及证明后说明、第11页定理3.1、第18页猜想4.2。另见 v1 第8页定理4.1、v4 第11页猜想4.2、Ellingham–Goddyn（1996）定理1.2、arXiv:2603.23139v2 第3页猜想1.6。](https://arxiv.org/pdf/2310.09973v7) · [2310.09973v1](https://arxiv.org/pdf/2310.09973v1) · [2310.09973v2](https://arxiv.org/pdf/2310.09973v2) · [2310.09973v3](https://arxiv.org/pdf/2310.09973v3) · [2310.09973v4](https://arxiv.org/pdf/2310.09973v4) · [www.academia.edu](https://www.academia.edu/178743758/List_edge_colourings_of_some_1_factorable_multigraphs) · [paper](https://math.vanderbilt.edu/ellingmn/paper/) · [2603.23139v2](https://arxiv.org/pdf/2603.23139v2)

### 9. 不等最大度第一类图笛卡尔积的距离三预着色延拓

**入池 · 部分覆盖**　本题是预印本猜想4.1的不等度部分，未查实一般结论。定理1.8直接用于两因子时要求等度，但再分解为第一类因子后，只要各因子最大度之和 D 为偶数且每项至多 D/2 即可适用。推论2.9覆盖二部图与超立方体的积，Bärnkopf 另证二部图与偶阶完全图、超立方体或星图的积在距离至少2时即可最优延拓，故题中 K₁,₃□K₁,₂ 的任意距离三预着色已有五色延拓保证。

[第3页定理1.8，第9–11页定理2.8及推论2.9，第18页猜想4.1。另见 arXiv:2509.15764v3 第3–5页定理1.10、推论2.3、定理3.3。](https://arxiv.org/pdf/2310.09973v7) · [2509.15764v3](https://arxiv.org/pdf/2509.15764v3) · [S0166218X26001204](https://www.sciencedirect.com/science/article/abs/pii/S0166218X26001204)

### 10. 任意图棱柱上的距离三匹配最优延拓

**入池 · 部分覆盖**　本题正是猜想4.3，原文证明了二部底图和奇环情形，对一般第一类底图仅给出依赖列表边着色猜想的归约。Bärnkopf 的已刊论文（预印本2509.15764v3第3页定理1.10取m=1）将二部底图的距离要求放宽至二。预印本2603.23139v2第2页猜想1.5限制预着色边数且对第二类底图用Δ(G)+2色，第14页定理3.4对最大度至多三的底图用五色处理至多四条边，未查到任意底图、任意大小匹配用Δ(G)+1色的证明或反例。

[arXiv:2310.09973v7 第2页定义1.4–1.5、第9–10页定理2.8及其后说明、第18页猜想4.3](https://arxiv.org/pdf/2310.09973) · [2509.15764](https://arxiv.org/pdf/2509.15764) · [S0166218X26001204](https://www.sciencedirect.com/science/article/abs/pii/S0166218X26001204) · [2603.23139](https://arxiv.org/pdf/2603.23139)

### 11. 完全平衡二部因子上的 Evans 型笛卡尔积预着色延拓

**入池 · 部分覆盖**　题目与猜想4.1完全一致，猜想4.2仅涉及笛卡尔幂，定理2.3、2.6覆盖 n=1、2，树因子定理2.8不覆盖 n≥3。单个 Kₙ,ₙ 的拉丁方补全不保证跨层协调，但 Casselgren 等的定理6已证明 G=K₂、k=0、n≥2 时任意 n 条边的预着色均可延拓。距离3匹配定理对这两个因子要求 χ′(G)=r=n，且排除相邻预着边，未查实 n≥3 时针对一般 G 的证明或反例。

[Bärnkopf–Győri 预印本 v2 第21页猜想4.1、4.2，第3、5、7页定理2.3、2.6、2.8，Casselgren–Petros–Fufa 期刊稿第6页定理5、6，arXiv:2310.09973v7 第3页定理1.8](https://arxiv.org/pdf/2603.23139) · [FULLTEXT01.pdf](https://www.diva-portal.org/smash/get/diva2%3A1845522/FULLTEXT01.pdf#page=6) · [2303.05507](https://arxiv.org/pdf/2303.05507#page=5) · [2310.09973v7](https://arxiv.org/pdf/2310.09973v7#page=3) · [CompletionPartialLatSq18pp.pdf](https://www.math.uci.edu/~brusso/CompletionPartialLatSq18pp.pdf#page=8) · [2606.31143](https://arxiv.org/pdf/2606.31143#page=2) · [1711.01066](https://arxiv.org/pdf/1711.01066#page=30)

### 12. 无三角形正则性之外的棱柱预着色数增一问题

**待核 · 部分覆盖**　题目与猜想1.5一致，原论文猜想1的陈述未明写 k&lt;χ′(G)，随后才说明通常取此范围。原论文处理树、完全图、完全二部图等特例，结合后作已覆盖最大度至多3的图及 k&lt;Δ(G) 的无三角形正则图。距离3匹配猜想另限预着边间距及 Δ(G)+1 色，未查实一般 Δ(G)≥4 情形的证明或反例。

[Bärnkopf–Győri 预印本 v2 第2页猜想1.5，第3–4页定理2.3，第14页定理3.4，第20–21页结语。Casselgren–Petros–Fufa 期刊稿 PDF 第3页猜想1及下文，定理4、6、8、11、12、17和命题15、16。另见 arXiv:2310.09973v7 第18页猜想4.3。](https://arxiv.org/pdf/2603.23139) · [FULLTEXT01.pdf](https://www.diva-portal.org/smash/get/diva2%3A1845522/FULLTEXT01.pdf) · [2310.09973](https://arxiv.org/pdf/2310.09973)

### 13. 无桥简单三正则底图的截断图是否总能强六边着色

**入池 · 部分覆盖**　原题未明写无桥，Labbate–Romaniello 据出题人私信澄清后证明二部或无爪无桥底图的情形，并给出一般端口兼容充要条件与两图各删一边后交叉重接的拼接定理。Han–Cui 已证明所有棱柱底图，奇数 n≥5 的 Cₙ□K₂ 非二部且含诱导爪，已满足所提两类之外无限族的要求。Tanwar 的18阶例有桥且底图有重边，Arévalo 报告的简单底图枚举仅至20阶（核读附件，20阶未公开全量记录，未独立复算），未查实一般命题的证明或反例。

[Labbate–Romaniello 预印本 v2 第2页定理1.1、1.2，第3–4页引理2.1、2.2，第23页§5。另见原题第5页问题4.1，Han–Cui（2023）出版摘要，Tanwar 预印本第2页定理1与构造1–2、§5及附件 verify.py，Arévalo 网页§6及数据目录。](https://arxiv.org/pdf/2610.41950) · [2511.02892](https://arxiv.org/pdf/2511.02892) · [s12190-023-01847-x](https://link.springer.com/article/10.1007/s12190-023-01847-x) · [2607.23462](https://arxiv.org/pdf/2607.23462) · [verify.py](https://arxiv.org/src/2607.23462v1/anc/verify.py) · [strong-truncations](https://fabianarevalo.com/strong-truncations) · [README.md](https://raw.githubusercontent.com/farev/Matematica/main/conjectures/strong-truncations/README.md) · [simpleq20_verify.txt](https://raw.githubusercontent.com/farev/Matematica/main/conjectures/strong-truncations/data/simpleq20_verify.txt)

### 14. 稀疏次三正则图的五色富邻边着色

**待核 · 部分覆盖**　Chen、Nan、Zhou 的正式刊定理4在 mad(G)&lt;36/13 下保证六色富邻边着色，且每个二度点都关联富边，定理12的编号据后作转述，未取得该定理的完整证明。两篇预印本分别给出三度点诱导子图最大度至多1、连通无爪且异于 K₄、二连通外平面等情形的五色结论。Kashima 等在第14页建议将冲突图方法推广到该稀疏类，未查到覆盖整个稀疏类的五色证明或反例。

[Discrete Applied Mathematics 378 (2026), 538–546，摘要第(1)项及引言猜想2、定理4。arXiv:2610.21868v1 第2页定理1.2、第3页引理2.2。arXiv:2611.24297v1 第2页定理2、3及第14页第4节。](https://www.sciencedirect.com/science/article/abs/pii/S0166218X25004858) · [2610.21868](https://arxiv.org/pdf/2610.21868) · [2611.24297](https://arxiv.org/pdf/2611.24297)

### 15. 一般次三正则无环多重图的富邻五边着色猜想

**待核 · 部分覆盖**　原刊明确允许平行边、排除自环，以相邻边异色为正常着色要求，题述正是猜想 1.2，定理 1.1 给出一般七色界。Kashima 等预印本证明连通无爪（排除 K₄）及二连通外平面次三正则多重图的五色界，第 14 页仍列一般情形为开放问题。Kong 等预印本的五色定理只适用于 Δ(G[V₃])≤1 的次三正则简单图，未查到一般多重图五色猜想的证明或反例。

[Petruševski、Škrekovski，Discrete Mathematics 347 (2024) 113803，公开引言首段、定理 1.1、猜想 1.2。arXiv 2611.24297v1 第 2 页猜想 1、定理 2–3 及第 14 页第 4 节。arXiv 2610.21868v1 第 1 页约定、第 2 页定理 1.2](https://www.sciencedirect.com/science/article/abs/pii/S0012365X23004892) · [2611.24297](https://arxiv.org/pdf/2611.24297#page=2) · [2611.24297](https://arxiv.org/pdf/2611.24297#page=14) · [2610.21868](https://arxiv.org/pdf/2610.21868#page=2)

### 16. 任意大围长三正则图的强六边着色阈值

**待核 · 部分覆盖**　问题 5.1 与本题相同，定理 2.4 和注 2.5 只构造了围长任意大且强色指数恰为 6 的二部三正则图。围长 8 的 Tutte–Coxeter 图需 7 色（arXiv:2607.23462 第 5 页注 1 的计算结果），仅推出若阈值存在则至少为 9。Duckworth 等第 6 节定理 2 对随机三正则图最大诱导匹配的一阶矩上界为 0.282069n，高于六色分解的平均类大小 n/4，无法据此排除六色，未查实一般阈值或任意大围长的反例。

[Lužar 等，arXiv 版第 5–6 页定理 2.4、注 2.5，第 10–11 页问题 5.1 及其前段（期刊版 J. Graph Theory 100，2022，686–697）](https://arxiv.org/pdf/2101.04768) · [jgt.22802](https://onlinelibrary.wiley.com/doi/10.1002/jgt.22802) · [2607.23462](https://arxiv.org/pdf/2607.23462#page=5) · [mimj.pdf](https://users.monash.edu/~nwormald/papers/mimj.pdf#page=10) · [2112.01443](https://arxiv.org/pdf/2112.01443#page=2) · [1205.4171](https://arxiv.org/pdf/1205.4171#page=3) · [1508.03515](https://arxiv.org/pdf/1508.03515#page=1)

### 17. 可定向双环面上多面体嵌入三正则图的 Tait 着色

**待核 · 部分覆盖**　Ulrigg 预印本给出亏格至少 3 的反例，明确将亏格 2 列为未决，后续检索也未查实一般结论。Mohar 与 Vodopivec 的作者稿定理 6.1 覆盖至 30 阶，Brinkmann 等对至多 36 阶弱 snark 的枚举结合 Ulrigg 第 9 页的星积归约，将反例下界提高到 38 阶。逐边核对 Davis 网页的七个面圈，18 阶例中面 0 与面 1 共用 0–4、3–7、1–5 三条边，对偶有重边，不满足多面体条件。

[Ulrigg，arXiv:2612.12823v1，第2页定理1及下段、第5页引理2、第9页第5节末](https://arxiv.org/pdf/2612.12823) · [Mohar、Vodopivec，作者稿第2页定义、第19页定理6.1](https://www.sfu.ca/~mohar/Reprints/2006/BM06_CPC15_Vodopivec_PolyhedralEmbedding.pdf) · [Brinkmann、Tucker、Van Cleemput，DMTCS 23 (2021)，第7页第3.1节、第13页引理10](https://dmtcs.episciences.org/articles/8657/download) · [2026-12-11，Seven oriented cycles，面表及其下方对偶说明](https://itsdavis.com/solved-conjectures/results/grunbaum-even-double-torus/)

### 18. 偶阶完全图的一般列表边着色猜想

**待核 · 部分覆盖**　Schauz 已将全偶阶命题列作猜想并证明奇素数 p 的 p+1 阶，Jafari 预印本 v1 证明 p−1、2p 阶，v2 将这两族加强到在线边着色。无序一因子分解的有符号和 Sₙ 在任一模数下非零即足以推出 χ′ₗ(Kₙ)=n−1，单个模数下为零不能否定可着色性，例如 S₂ₚ≡−p（模 p²）。当 n=50+210t（整数 t≥0）时，n−1、n+1、n/2 分别有真因子 7、3、5，故三族均不覆盖这些 n，Uyar 亦将 K₅₀ 和全偶阶命题列为未解，未查到通证或反例。

[Jafari 预印本 v2 第2页定理1.1、1.2（证明分别在第10、15页），第5页命题2.2，第15–16页命题5.3、推论5.4，第19页结论。](https://arxiv.org/pdf/2608.22895v2) · [Schauz，Electronic Journal of Combinatorics 21(3), P3.43（2014），第2–3页猜想1.3、定理1.4、1.5。](https://www.combinatorics.org/ojs/index.php/eljc/article/download/v21i3p43/pdf/) · [Jafari 预印本 v1 第2–3页定理1.1、1.2，给出列表边着色结论。](https://arxiv.org/pdf/2608.22895v1) · [Uyar，2026年12月手稿第5节第8–9页，关于 7⁷ 整除 S₅₀ 的论证标为未作机器核验，末段 Open 列明范围。](https://aliuyar.dev/papers/math/graph-conjectures-lean-partial-results.pdf?v=c51048cb)

### 19. 树宽四图的弱列表边着色猜想剩余度数

**待核 · 部分覆盖**　Lang 引理4.3 字面称树宽至多4时每边至少 max{10,d(u),d(v)} 色即可，能涵盖 Δ=9，但证明依赖路径宽至多4的引理2.5，定理1(3)也限于路径宽，故仅据此确认 Δ=9 的路径宽至多4子类。Zhang 等取全负签名即得普通列表结论，但树宽4时要求 Δ≥10，另两篇分别要求 Δ≥25 和仅处理普通边着色。题内各度数满足 mad(G)&lt;(Δ+3)/2 的子类及 Δ=8、9 的平面子类已有证明，未查实任一度数下全部树宽4图的结论或反例。

[Lang 预印本第1页定理1(3)、第8页引理2.5、第22–23页引理4.3及证明。Zhang 等期刊版定理1.3（预印本第3页）。Harrelson、Reavis 正式刊 PDF 第3页定理2.1。Bonamy 预印本第2页推论1。另见 arXiv:1311.2969 第2页定理1 和 arXiv:1603.05018 第1页命题1。](https://arxiv.org/pdf/1504.02122) · [S0166218X26004294](https://www.sciencedirect.com/science/article/pii/S0166218X26004294) · [2608.19852](https://arxiv.org/pdf/2608.19852) · [pdf_229](https://ejgta.org/index.php/ejgta/article/download/1409/pdf_229) · [1303.4025](https://arxiv.org/pdf/1303.4025) · [1311.2969](https://arxiv.org/pdf/1311.2969) · [1603.05018](https://arxiv.org/pdf/1603.05018)

### 20. 普通三正则图六强色与列表强色分离无限族

**F · 已覆盖**　原题预印本未限定三正则，期刊版加入三正则，均未明写连通。Knor 和 Škrekovski 的预印本定理3取 k=3 得到有限连通简单三正则图，普通强色指数为6，列表强色指数严格大于6。构造中图的阶数随整数 g≥2 严格增长，故有无限多个两两不同构的实例。

[v1 第2页定理3，第3页第2节，第5–6页观察7，第8页定理3证明。原题见 arXiv:2410.01049v3 第21页问题6.3、期刊版第17页。](https://arxiv.org/pdf/2612.27530) · [2410.01049](https://arxiv.org/pdf/2410.01049#page=21) · [Dokument.php](https://dirros.openscience.si/Dokument.php?id=40096&lang=eng#page=17)

### 21. 每个较大最大度上的普通与列表强色指数分离

**F · 已覆盖**　Knor 和 Škrekovski 的预印本定理3对每个整数 k≥3 构造有限连通简单 k 正则图，普通强色指数为 k(k+1)/2，列表强色指数更大。固定任意 k≥4 时，最大度恰为 k，阶数随整数 g≥1 严格增长，故每个 k 都有无限多个两两不同构的实例。

[v1 第2页问题2、定理3，第3页第2节，第5–6页观察7，第8页定理3证明。原题见 arXiv:2410.01049v3 第21页问题6.5、期刊版第18页。](https://arxiv.org/pdf/2612.27530) · [2410.01049](https://arxiv.org/pdf/2410.01049#page=21) · [Dokument.php](https://dirros.openscience.si/Dokument.php?id=40096&lang=eng#page=18)

### 22. 不附加无桥条件的无钻石无爪三正则图强六边着色

**F · 已否定**　Tanwar 将两个九顶点块各自唯一的二度顶点用一条桥连接，得到18点27边的连通简单三正则图，既无诱导爪也无钻石，且不是三棱柱。单块已无法用六色强边着色，整图的强色指数为7，故允许桥时命题为假。原问题4.1首句未写无桥条件，后作第2页说明原意要求无桥，且本例收缩三角形后有重边，故该反例不能否定无桥版或限定简单底图的截断版。

[Tanwar 预印本 v1，第2页定理1、构造1–2及命题1，第4页命题2及定理1证明，第4–5页命题3](https://arxiv.org/pdf/2607.23462) · [2511.02892](https://arxiv.org/pdf/2511.02892#page=5) · [2610.41950](https://arxiv.org/pdf/2610.41950#page=2)

### 23. 偶环笛卡尔幂上的距离三匹配预着色延拓

**F · 已覆盖**　原刊猜想5.2写作4色，Bärnkopf 与 Győri 的 v7 预印本明确按 2d 色表述并证明，边距取两边端点间距离的最小值。对任意 k≥2，偶环 C₂ₖ 是最大度为 2 的第一类图，d 个因子的总度 D=2d 为偶数且 2Δ(Gᵢ)=4≤D，d=2 时取等号。定理1.8因此保证任意距离至少 3 的匹配上使用至多 2d 色的预着色均能延拓为正常 2d 边着色。

[第2页定义1.4–1.5，第3页猜想1.7及定理1.8，第6–9页证明。原刊第25页猜想5.2](https://arxiv.org/pdf/2310.09973v7) · [download](https://dmtcs.episciences.org/articles/13718/download#page=25)

### 24. 二连通 apex 三正则图的三边着色

**F · 已覆盖**　定理 1.4 断言每个二连通 apex 三正则图都有正常三边着色，文中 apex 只要求存在顶点 v 使 G−v 平面，直接涵盖题设的有限简单图。定理 1.3 说明 apex 与 doublecross 两种情形合起来足以推出 Tutte 三边着色猜想。该预印本使用计算机辅助证明，本次未重跑计算，未查到影响定理 1.4 的公开撤回、勘误或已记录的证明缺口。

[Inoue 等，arXiv:2608.22870v1，第 2 页定理 1.3、1.4 及其间的 apex 定义，第 6 页证明结构说明](https://arxiv.org/pdf/2608.22870) · [2608.22870](https://arxiv.org/abs/2608.22870)

### 25. 可定向亏格三、四上的 Grünbaum 三边着色猜想

**F · 已否定**　Ulrigg 的预印本定理1给出两个三正则图，54阶 G₃ 和66阶 G₄ 分别在亏格3和4的闭可定向曲面上有多面体嵌入，均无正常三边着色。第4节将18阶 Blanuša 图与两份20阶 Sn₇ 依次作点积得到 G₃，再与 Heawood 图作星积得到 G₄，连接不同图的新增边均不产生环或重边，故两个反例也满足简单图限制。原引的第4节实际从第6页开始，第7页展开两图的构造。

[Ulrigg，arXiv:2612.12823v1，第1页定义与猜想，第2页定理1，第5页引理2，第6–8页第4节（第7页引理3、4），第10–11页图8、9](https://arxiv.org/pdf/2612.12823) · [2612.12823](https://arxiv.org/abs/2612.12823)

### 26. 大最大度下 Erdős–Nešetřil 强边着色精确界

**F · 已覆盖**　Cheng 与 Wang 的预印本对所有最大度 Δ≥1275 的有限简单图给出强边色数上界，偶数时为 5Δ²/4，奇数时为 (5Δ²−2Δ+1)/4，均等于 Δ²+⌊Δ/2⌋²。Wang 较早的 arXiv:2612.02357 第1页定理1.2仅给出 1.333168Δ²。另有 Garcia、Lidický 与 Methuku 的 Hexagon 预印本 2612.03776v1 第2页定理1.2直接给出题述存在性，编号须注明 Hexagon 以免与 arXiv 同号论文混淆。

[Cheng、Wang，arXiv:2612.29989v1，第1页引言及定理1.2，第24页证明结尾](https://arxiv.org/pdf/2612.29989) · [Hexagon 2612.03776v1](https://hexagonmath.org/pdf/2612.03776v1#page=2) · [2612.02357](https://arxiv.org/pdf/2612.02357) · [2612.29989](https://arxiv.org/abs/2612.29989)


## 百连

### 1. 交叉饱和集合族最小总规模的等号分类

**入池 · 未查实**　定理5证明总规模下界，第3节给出题述取等构造，并将其是否穷尽所有情形列为待解问题。Ge 等只改进单族下界，Cerf–Tesio 刻画的是不交发生概率等于两概率乘积的情形，原作引理6比较的却是与翻转事件相交的概率。Radhakrishnan–Tassion 对后者给出量化等式，未查实能推出所问多族分类的结果或反例。

[Bucić 等（2018）第726页定理5、第727–728页引理6、式(1)–(3)及断言7、第730页第3节。Ge 等预印本第2页。Cerf–Tesio 预印本 v2 第2页定理1.3、推论1.4。Radhakrishnan–Tassion 预印本第6页命题2。](https://people.math.ethz.ch/~sudakovb/saturated-families.pdf) · [2603.18948](https://arxiv.org/pdf/2603.18948) · [2607.02272](https://arxiv.org/pdf/2607.02272) · [2410.23250](https://arxiv.org/pdf/2410.23250)

### 2. 允许空集仅用一次的无大匹配极大集合族密度下界

**F · 已否定**　取 n=s=3，令 F 由空集及所有至少含两点的集合组成，非空成员两两相交，故无三个不同的两两不交成员。缺失的每个单点集均能与其补集及空集组成三匹配，但 |F|=5&lt;6。将同一族复制三次时可重复选空集，原文归约不适用于此约定，反例只否定题设版本。

[Bucić 等（2018）第726页猜想3、定理4与定理5之间的同族归约。反例按本题不同成员约定独立核验。](https://people.math.ethz.ch/~sudakovb/saturated-families.pdf) · [2603.18948](https://arxiv.org/pdf/2603.18948)

### 3. 非空集合上的 Erdős–Kleitman 饱和密度猜想

**入池 · 部分覆盖**　n≥s−1 时极大性保证有 s−1 个不交成员，故加入空集也会产生 s 匹配，本题对应2018年猜想3，例11达到所求密度。1974年刊本定义为禁 k 个不交成员，问题(4)却印作 2ⁿ−2ⁿ⁻ᵏ，与2018年按 s=k 重述的指数相差1。Ge 等的下界密度在固定 s 下仍趋于 1−1/s，12月后作求无匹配族的最大规模，未查实本题全称结论。

[Ge–Wang–Xu 预印本 v1 第2页定理1.2、1.3及第5节命题5.1。Bucić 等（2018）第726页猜想3、定理4和第731页例11。Erdős–Kleitman（1974）第283页1.3及第285页问题(4)。2612.09792v1 第1页定义及第3页定理1.3。](https://arxiv.org/pdf/2603.18948) · [saturated-families.pdf](https://people.math.ethz.ch/~sudakovb/saturated-families.pdf) · [1974-25.pdf](https://old.renyi.hu/~p_erdos/1974-25.pdf) · [2612.09792](https://arxiv.org/pdf/2612.09792)

### 4. 相交集合族三重多样性的精确极值

**入池 · 部分覆盖**　Frankl–Wang 将同一精确极值列为问题6.2，已证 m₃(4)=3 及固定 k 下 g₃(n,k)=3C(n−7,k−4)+Oₖ(n^{k−5})，并列出四种四元等号构造。例4.1的射影平面构造在 k=5 时取得 3(n−7)，定理1.7的上界仍有常数差，作者还指出 k≥6 时此构造可改进。Patkós 对 β₀,₃ 只给渐近式，Zhang 在 n≥500k 时确定的是双重多样性，未查实本题精确解或四元等号族完整分类，正式版仅核到书目和摘要。

[Frankl–Wang 预印本第2页定义1.2、第4页定理1.7、第10–11页例4.1–4.4及命题4.5、第22页问题6.2。Patkós 预印本第1–3页定义1.1及定理1.4–1.5。Zhang 预印本第3页定理1.5。](https://arxiv.org/pdf/2212.11650) · [p01.xhtml](https://msp.org/cnt/2025/14-2/p01.xhtml) · [2501.02596](https://arxiv.org/pdf/2501.02596) · [2612.08871](https://arxiv.org/pdf/2612.08871)

### 5. 最大覆盖数相交族相邻多样性极值的渐近分离

**待核 · 未查实**　Frankl–Wang 的预印本已明确提出同一猜想，涵盖每个固定 ℓ≥0，期刊版仅核到发表记录。2026 年 10 月预印本定理 1.5、1.6 给出 m₀(k) 下界和辅助族的最小覆盖构造，推翻的是该文猜想 1.4，未比较相邻极值。12 月预印本定理 1.4、1.5 研究给定 n 且不限定覆盖数的多样性，本题即使在 ℓ=0 时也未查到证明或反例。

[第 2 页定义 1.1，第 22 页猜想 6.1 及式 (6.1)](https://arxiv.org/pdf/2212.11650) · [cnt.2025.14.91](https://doi.org/10.2140/cnt.2025.14.91) · [2610.37315](https://arxiv.org/pdf/2610.37315) · [2010.02541](https://arxiv.org/pdf/2010.02541) · [2612.08871](https://arxiv.org/pdf/2612.08871)

### 6. 最小覆盖计数二阶系数的对数损失能否消去

**入池 · 部分覆盖**　Frankl、Ota、Tokushige 的论文于1995年收稿、1998年发表，定理1.1给出固定 t、k→∞ 时 p_t(k)=k^t−b(t)k^{t−1}+O_t(k^{t−2})，原猜想2未明写核非空，Patkós 明确要求非空且两两不交，与本题一致。Patkós 的随机块长为 Θ(√(t log t))，异常块数上界为 ⌈3√t⌉，所得 b(t) 上界仍含 √log t。后作定义2.10确有 v 个不交公共核 Bᵢ，但每核缺损 4h+2s=Θ(√(v log v))，未查实消去对数的结论、引理3.4两参数均为 O(√t) 的无限族或排除该路线的证明。

[Patkós 预印本 v1 第2页定理1.1及前文、第5–7页引理3.4、3.5与定理3.6。Frankl–Ota–Tokushige（1998）第48–49页猜想2、定理1.1。Frankl 等预印本 2610.37315v1 第9–12页式(2.10)、推论2.8、引理2.9及定义2.10](https://arxiv.org/pdf/2610.28029) · [j82.pdf](https://www.renyi.hu/~pfrankl/j82.pdf) · [2610.37315](https://arxiv.org/pdf/2610.37315)

### 7. 最大覆盖数相交超图规模的平方根指数修正

**入池 · 部分覆盖**　Frankl 等对所有 log k≥32 的整数证明 M(k)≥k^k exp(−50√(k log k))，推论 2.2 实际计入 b^v(k−v)!。第 3 节另述充分大 k 时 √k/5≤log(k^k/M(k))≤10√(k log k)，未展开优化证明，右端仍多出无界因子 √log k，左端与题设相容。后作定理 6 解决极大相交族的底集大小，未改进边数估计，所核文献未证实或否定题设。

[Frankl 等预印本 v1 第 2–4 页定理 1.5、1.6 及推论 2.2，第 19 页第 3 节。另见 Zakharov 预印本 v2 第 1–2 页定理 1.1、1.2 和正式版摘要，arXiv:2611.36499 第 4 页定理 6 及上文。](https://arxiv.org/pdf/2610.37315) · [2010.02541](https://arxiv.org/pdf/2010.02541) · [4EC9D8D187A9AA15C054BBBB11C9C2AF](https://www.cambridge.org/core/journals/combinatorics-probability-and-computing/article/abs/on-the-size-of-maximal-intersecting-families/4EC9D8D187A9AA15C054BBBB11C9C2AF) · [2611.36499](https://arxiv.org/pdf/2611.36499)

### 8. 四元相交族覆盖数为四时的精确最大规模

**待核 · 部分覆盖**　1996年原文明确提出同一极值问题并给出42边下界，Majumder 后来给出两种不同构的42边例子。按 Majumder 转述的 Hanson–Toft 定理，极大四元相交族至多用16点，覆盖数为4的相交族可扩至极大，故此界也适用于潜在反例。两篇2026年预印本均记载42≤M(4)≤64，64的出处标为待刊，未查到其公开原证明、严格改进或一般情形的精确值。

[Frankl–Ota–Tokushige（1996）第36–37页例1、第39页§3 问题1、第40页§4.1 表。arXiv:2610.37315v1 第1–2页 Claim 1.2 及例1.3前、第19页[7]。2606.01817v1 第2页式(1.4)。1402.7158 第1页定义1.1、第3页式(9)后。1411.1480 第7页例4.1–4.2及注4.3](https://www.renyi.hu/~pfrankl/j79.pdf) · [2610.37315](https://arxiv.org/pdf/2610.37315) · [2606.01817](https://arxiv.org/pdf/2606.01817) · [1402.7158](https://arxiv.org/pdf/1402.7158) · [1411.1480](https://arxiv.org/pdf/1411.1480)

### 9. 最大覆盖数交叉相交族的对角乘积猜想

**入池 · 部分覆盖**　Lin、Frankl、Wu 在允许共同边的条件下证明了猜想值是下界，并对 k=2、3 及充分大的 k 证明等号。定理1.6未给出数值阈值，k=4 时式(1.7)只给出上界20480，高于目标4489。后作定理1.1仅处理无共同边的三元情形，未查到覆盖全部 k≥4 的证明或反例。

[arXiv v1，第2–3页定义1.3、定理1.5–1.8及式(1.7)–(1.8)，第8–9页断言4.3–4.6，第14页猜想7.1](https://arxiv.org/pdf/2606.01817) · [2609.26206](https://arxiv.org/pdf/2609.26206)

### 10. 非一致无匹配集合族的全参数双权极值公式

**入池 · 部分覆盖**　题中公式是 Chi–Wang 猜想1.4的极值部分，后续四人预印本对每个固定 m≥3、所有 s≥s₀(m) 和所有余数证明了它，稳定性定理也先固定层数。Frankl–Kupavskii 已发表的两篇论文合计证明 ℓ=2 或 s≥(m+3)ℓ+3 时 e(n,s)=|P|，覆盖本题全部 s=3 情形，故先导例已有确值 e(10,3)=848+36=884。未查实其余参数的统一证明或反例。

[2612.09792v1 第2页式(1.1)–(1.2)、第3页猜想1.2及定理1.3、第4页§3、第25页定理6.3。2607.25611v2 第3页定理1.3、第4页猜想1.4。1701.04107v2 第2页定理1式(3)，1607.06122v2 第3页定理1(i)、(iii)。](https://arxiv.org/pdf/2612.09792) · [2607.25611](https://arxiv.org/pdf/2607.25611) · [1701.04107](https://arxiv.org/pdf/1701.04107) · [1607.06122](https://arxiv.org/pdf/1607.06122) · [S0195669818301392](https://www.sciencedirect.com/science/article/pii/S0195669818301392) · [publications](https://kupavskii.com/publications/)

### 11. 无共同边的三元交叉相交族乘积锐界

**F · 已覆盖**　Ramos、Hulak、de Queiroz 的预印本定理1.1直接解决原作猜想7.2，要求两族无共同边、交叉相交且覆盖数均为3，允许支撑点重合。作者通过有限计算证明乘积至多100，第8节给出六点上各含十条边且覆盖数均为3的取等构造。本次核对了原文，未独立复跑计算证明。

[arXiv v1，第1页定理1.1，第2页引理2.2，第7页表1及第8节，第7–8页第9节](https://arxiv.org/pdf/2609.26206) · [2606.01817](https://arxiv.org/pdf/2606.01817)
