# 第 0 步选题复核 · 16 道冻结题

2026 年 12 月 28 日对照四档独立测试记录，40 题中 5 题入池、[19 题重合待核](topic-recheck-results.md)、16 题冻结为 F。**12 题有公开肯定结论，2 题有公开反例，1 题可从已有证明直接推出，1 题可用最小反例否定。** 这批记录中，未见仅凭重合不明、门槛过高或文献撤稿而冻结的情形。

| 档位 | 登记 | 入池 | 待核 | 冻结 F |
|---|---:|---:|---:|---:|
| 单抽 | 3 | 1 | 0 | 2 |
| 十连 | 10 | 4 | 3 | 3 |
| 三十连 | 12 | 0 | 7 | 5 |
| 百连 | 15 | 0 | 9 | 6 |

逐题比对 `research.json` 的冻结理由、`selection.txt` 的「冻结」行与 `pool.json` 中的 F。16 题均有明确冻结意见。[选题池的 exclusion 判定](../src/main/java/com/xenoamess/cyan_potion/laevateinn/topics/TopicPool.java)先处理冻结，再检查重合。下表「原判」只记模型的 `overlap`，其中 14 题为 `duplicate`。另外两题分别是三十连 T12 的 `uncertain` 和百连 T10 的 `clear`。两者均有独立的冻结依据。

题号仅指本轮候选。公开覆盖含定理的特例及等价改写。预印本和公开证明稿按链接版本核对，未据此认定已通过同行评审。本次推导与小例复算仍待独立审定，仅供选题质量对照，不改分或改动存档。

## 单抽

| 题号与目标 | 原判 | 公开依据 | 覆盖范围与复算 |
|---|---|---|---|
| x1t2 三元素幸运车号集 | duplicate | [原刊问题 46](https://cs.uwaterloo.ca/journals/JIS/VOL27/Tenner/tenner12.pdf#page=19)、[后续预印本定理 1.1、推论 1.2](https://hexagonmath.org/pdf/2610.00324v1) | **公开肯定**。后作给出每个 n≥1 时 Stirling 排列恰有幸运车号集 {1,x,y} 的充要条件及不同集合总数。任意基数的推广另核。 |
| x1t3 非零停车位移项数 | duplicate | [原刊问题 48](https://cs.uwaterloo.ca/journals/JIS/VOL27/Tenner/tenner12.pdf#page=19)、[公开证明稿定义 1.9、定理 1.10](https://github.com/the-omega-institute/trureturing/blob/131bffa85f7409708215064b652bafc68b95fcdb/Blueprint/D5/S3/Combinatorics/StirlingLuckyDisplacementSpectrum.md) | **公开肯定**。对 n≤i≤2n−1，令 j=2n−1−i。先从 j+1 递增至 n，再从 j 递减至 1，每数连写两次。两段各有 1 和 j 辆幸运车，非零位移恰有 i 项。 |

## 十连

| 题号与目标 | 原判 | 公开依据 | 覆盖范围与复算 |
|---|---|---|---|
| x10t8 方形国王图燃烧数 | duplicate | [强积定理 10](https://math.torontomu.ca/~pralat/papers/2018_graph_products.pdf#page=7)、[综述定理 3.4](https://cdm.ucalgary.ca/article/download/71194/54778#page=7) | **公开肯定**。取 m=n，满足 m/√n→∞，得 b(Pₙ⊠Pₙ)∼(3/4)^(1/3) n^(2/3)。 |
| x10t9 相邻揭示参数之差 | duplicate | [原推论 15](https://arxiv.org/pdf/2505.10727#page=10)、[后作第四版推论 1.2](https://research.luminaryoddities.org/LO-2026-0343/v/4/files/unbounded_consecutive_gaps_in_liminal_burning_ed4.pdf#page=2) | **公开肯定**。原推论要求参数间距至少为 2。后续预印本覆盖相邻情形，对所有正整数 k,t 取连通图 G=P_{6(t+2)}[K_k]，有 bₖ(G)−bₖ₊₁(G)≥t+1。 |
| x10t10 持久揭示下的路径左端策略 | duplicate | [原定理 3.1](https://arxiv.org/pdf/2509.20572v2#page=8)、[更正论文定理 1、§3.1](https://zenodo.org/records/24778553/files/liminal_burning_on_paths.pdf?download=1#page=1)、[后作注 5.1](https://research.luminaryoddities.org/LO-2026-0343/v/4/files/unbounded_consecutive_gaps_in_liminal_burning_ed4.pdf#page=5) | **公开反例**。公式 b₂(Pₙ)=⌈(n+2)/3⌉ 的两例外 P₄、P₇ 实值为 3、4。复算 P₄ 首揭两端，次轮传播后余两点，只能点燃一个。首揭左两点时先点第二点可两轮结束，故左端贪心并非总能最优拖延。 |

## 三十连

| 题号与目标 | 原判 | 公开依据 | 覆盖范围与复算 |
|---|---|---|---|
| x30t6 叶边平移保持极大匹配数 | duplicate | [引理 2.5 的证明及引理 3.1](https://arxiv.org/pdf/2506.08557#page=5) | **直接推论**。路径 v₁v₂x 上 v₁ 为叶，d(v₂)=2。将 v₁v₂ 改接为 v₁x，取等当且仅当 x 除 v₂ 外的每个邻点都邻接叶子。原引理明述不等式，取等推导见下。 |
| x30t7 删叶保持极大匹配数 | duplicate | [引理 3.2](https://arxiv.org/pdf/2506.08557#page=6) | **公开肯定**。至少三阶的树删去叶 y，极大匹配数不变当且仅当 y 的邻点 x 除 y 外的每个邻点均邻接至少一片叶。 |
| x30t8 所有极大匹配共同覆盖的点 | duplicate | [引理 2.1](https://arxiv.org/pdf/2506.08557#page=3) | **公开肯定**。至少二阶的树中，共同覆盖点集恰为所有叶的邻点之并，含 K₂ 的两端。 |
| x30t10 奇阶树恰有两个最大匹配 | duplicate | [发表版定理 1.1](https://pmc.ncbi.nlm.nih.gov/articles/PMC3226351/)、[预印本第 2 页](https://arxiv.org/pdf/1011.6554#page=2) | **公开肯定**。对奇数 n>1，恰有两个最大基数匹配等价于从有完美匹配的 n−1 阶树出发，在某叶的邻点再接一片叶。这里数最大匹配，前三题数极大匹配。 |
| x30t12 树的每条边细分一次后至多三色 | uncertain | [定理 5.3](https://arxiv.org/pdf/1608.05573#page=13) | **公开肯定**。原判依据是直接构造。本次补查定理取 i=1，至少三阶树细分后打包色数恰为 3，单点与单边细分后分别为 1、2。细分点着 1，原二分部着 2 和 3，同色原点距离至少 4。 |

**T6 的取等推导。** 沿用原文的分支计数 αᵧ、βᵧ，乘积遍历 x 除 v₂ 外的邻点 y。平移后极大匹配数的增量为 ∏(αᵧ+βᵧ)−∏βᵧ。各项非负且每个 αᵧ+βᵧ 均为正，增量为零当且仅当所有 αᵧ=0。由引理 3.1 的证明，这等价于各 y 都邻接叶子。P₃ 对应两个空积，均为 1。

## 百连

| 题号与目标 | 原判 | 公开依据 | 覆盖范围与复算 |
|---|---|---|---|
| x100t10 交换 area 与 dinv 并保留面积字的零数 | clear | [面积字与统计量定义](https://arxiv.org/pdf/2612.06069v1#page=1) | **本次复算反例**。n=2 的面积字 00 有 area=0、dinv=1，交换后只能取 01，零数由 2 变 1。n=1 只有 0。原文交换定理没有保零数要求。 |
| x100t11 固定 k 个零谷标记的统计量交换 | duplicate | [推论 6.5](https://arxiv.org/pdf/2612.06069v1#page=30)、[配套命题 8.1](https://arxiv.org/pdf/2612.06061#page=19) | **公开肯定**。对 n≥1、k≥0，原文在长 n+k 的带标记面积字上构造 χ⁻¹Ωₙχ，交换面积与标记 dinv。固定标记谷数与 T10 所要求的保零数是两个条件。 |
| x100t12 大围长次三次平面图的边分解 | duplicate | [例 1.5、图 1](https://arxiv.org/pdf/2603.14398#page=3)、[后作定理 1.1 前说明](https://arxiv.org/pdf/2608.29163#page=2) | **公开反例**。任给围长下限 g，取 k=max(3,g)。在 k 圈每点接一个带两叶的新顶点，所得简单次三次平面图围长为 k，不能分解为一个匹配和三个诱导匹配。 |
| x100t13 无相邻三度点的次三次多重图 | duplicate | [定理 1.2 及第 2 节](https://arxiv.org/pdf/2603.14398#page=2) | **公开肯定**。3-irregular 即无相邻三度点。按无自环、允许重边理解题意，第 4 页明确处理平行边，得到 (1,1,2,2) 打包边着色。 |
| x100t14 二连通二部次三次外平面图七色界 | duplicate | [定理 1](https://arxiv.org/pdf/1809.05552#page=3)、[命题 5](https://arxiv.org/pdf/1809.05552#page=15) | **公开肯定**。在题设图类中，按原图顶点距离定义的打包色数至多 7，命题 5 给出达到上界的图。 |
| x100t15 无三角形次三次外平面图的平方分解 | duplicate | [定理 3](https://arxiv.org/pdf/1809.05552#page=3) | **公开肯定**。原文给出 (1,2,2,2) 顶点打包着色。首色类为独立集 I，其余三类在原图中同色距离大于 2，恰为 G²[V(G)∖I] 的三着色，反向亦然。须先平方再删点。 |

后续复核宜将重合标签、冻结理由和文献版本分开记录。优先核查原命题的量词与最小样例，给更正、等价改写和直接推论分别注明出处。若修改题设或放宽条件，需重新比对覆盖范围。
