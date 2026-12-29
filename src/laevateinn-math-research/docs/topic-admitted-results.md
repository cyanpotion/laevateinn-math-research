# 第 0 步选题复核 · 5 道直接入池题

2026 年 12 月 28 日，单抽、十连、三十连、百连各运行一次，实际揭牌 3、10、12、15 题，共 40 题。其中 5 题直接入池，[19 题待核](topic-recheck-results.md)，16 题为 F。题号沿用[当次记录](release-scope.md#四档真实抽卡与回放)。

12 月 30 日复核后，建议优先研究强网格，给毛毛虫树增加权重分布要求。Stirling 排列和团路径适合作短篇，二叉树暂缓评为原创题。以下候选公式和判据均待独立审定。有限计算用于检查推导，检索范围不足以认定首创。本次复核不改分，不改变入池状态或玩家存档。

## 十连 T1（x10t1）· 优先核验强网格的临界常数

[Bonato 综述定理 3.4 后](https://cdm.ucalgary.ca/article/download/71194/54778#page=7)提出临界宽度问题。[图积燃烧数定理 10](https://math.torontomu.ca/~pralat/papers/2018_graph_products.pdf#page=7)在 $m=O(\sqrt n)$ 时给出 $\Theta(\sqrt n)$，另一分支要求 $m/\sqrt n\to\infty$。[后续推论 2.5](https://arxiv.org/pdf/2509.20572#page=8)处理等边强积。

对强网格 $G=P_m\boxtimes P_n$，取 $m=\lfloor c\sqrt n\rfloor$。原题求 $0<c\le2$ 时燃烧数比值 $b(G)/\sqrt n$ 的渐近下界 $\sqrt{1+c^2/12}$、上界 $\sqrt{1+5c^2/32}$ 和极限。建议优先检验 $0<c\le2\sqrt{2}$ 时的候选极限 $\sqrt{1+c^2/8}$。令 $k=\lfloor m/2\rfloor$。当 $k\ge40$ 且 $2n\ge k^2$ 时，待证的有限公式为

$$
b(G)=\left\lceil\sqrt{n+\lceil k^2/2\rceil+\mathbf{1}_{m\equiv1\pmod{4}}}\right\rceil .
$$

上下边界行的计数思路见[笛卡尔网格定理 2.3](https://arxiv.org/pdf/1911.01342#page=6)，强积下须重算每个球覆盖的长度。复核覆盖了 $13\le k\le800$ 的奇偶高度共 1,576 组、170,985,756 个条带列。按候选修正去掉例外首列后未见漏列。另有 330 例按逐点到火时间核对，均能覆盖。仍需验证取等障碍、反向排列和已燃中心替换，最优性待证。

## 十连 T2（x10t2）· 毛毛虫树加上权重分布条件

[预印本 v3 定义 3、定理 6](https://arxiv.org/pdf/2511.06539v3#page=13)给出修正平衡支配函数（MBDF）的局部约束及总叶数的模 4 必要条件。[问题 3](https://arxiv.org/pdf/2511.06539v3#page=26)追问哪些块排列能产生非零总权重。定理编号据预印本，[期刊版](https://doi.org/10.1016/j.dam.2026.09.021)全文尚未核对。

指定一条含 $n$ 个顶点的有序脊，按 $n$、附叶总数 $L$ 和权重 $w$ 计数叶数序列与非恒零标号的配对。整体变号分计，允许 $w=0$。复评时要求给出消去状态后的有理生成函数和所有可取权重。存在非零权重的候选充要条件为

$$
n\ge2,\qquad L=3n-2-4k,\qquad k\in\{0,\ldots,\lfloor 2(n-1)/3\rfloor\}.
$$

直接枚举与转移法对 $n=1,\ldots,5$ 分别得到 2、4、8、18、38 对。整数递推至 $n=40$，候选有理式的系数及权重范围均吻合。仍须说明变号编码与原文分块的关系，保留指定脊的计数约定。

## 单抽 T1（x1t1）· Stirling 排列幸运位置集短篇

[原文定理 18 和表 1](https://cs.uwaterloo.ca/journals/JIS/VOL27/Tenner/tenner12.pdf#page=9)涉及所有首次出现均幸运的情形和小阶计数。[问题 46](https://cs.uwaterloo.ca/journals/JIS/VOL27/Tenner/tenner12.pdf#page=19)提出一般集合枚举。[Xiu 定理 1.1](https://hexagonmath.org/pdf/2610.00324v1)给出三元素分类，与本题的 $n-1$ 元集合仅交于 $n=4$。

对 $n\ge3$，将每个标号出现两次的 Stirling 排列依次读作 $2n$ 辆车的偏好位。每辆车从偏好位向右找首个空位。记录恰停在偏好位的车号集合 $S$，要求 $|S|=n-1$。

在 $S$ 的位置写上步 U，其余写下步 D，初始高度为零。待证判据是首步 U、各前缀高度至少 $-2$，且前四步不为 UDDU。另须验证从 Dyck 路上步位置集中可删的 U 是否恰好满足两个条件，即它的下一步为 D，且此前已出现过 D。记 $C_i$ 为 Catalan 数，待证的不同集合数为

$$
a_n=C_{n+1}-2C_n-C_{n-1}+C_{n-2}.
$$

用最大标号成对插入并模拟停车，$n=3,\ldots,8$ 的集合数依次为 3、11、39、137、482、1,705。$n=4$ 时有 49 个对应排列、11 个不同集合。短篇需交代判据双向构造及去重。

## 十连 T6（x10t6）· 团路径持久揭示短篇

按[题源第三版](https://research.luminaryoddities.org/LO-2026-0343/v/3/files/Unbounded_Consecutive_Gaps_Liminal_Burning_Edition_3.pdf#page=2)和[第四版定理 1.1](https://research.luminaryoddities.org/LO-2026-0343/v/4/files/unbounded_consecutive_gaps_in_liminal_burning_ed4.pdf#page=2)，每轮先传播、再揭示，再从累计已揭且未燃的点中点火。设每轮揭示容量为 $q$。前作给出 $1\le q\le k$ 的精确值，$q=k+1$ 时给出上界 $\lfloor(L+1)/3\rfloor+2$。[路径后作](https://zenodo.org/records/24778553/files/liminal_burning_on_paths.pdf)处理普通路径。

将路径的 $L$ 个顶点各换成一个 $k$ 点团，相邻团之间连满所有边。对 $k\ge2$、$L\ge1$，待证 $b_{k+1}(P_L[K_k])=\lfloor L/3\rfloor+2$。若成立，结果与团宽 $k$ 无关，在 $L\equiv2\pmod{3}$ 时比原上界少一轮。对 $k=2,3$ 分别穷尽 $L=1,\ldots,9$ 的极小极大选择，两组均为 2、2、3、3、3、4、4、4、5。一般下界仍须核实双端起火后的新揭示容量和末轮完整团的处理。

## 十连 T3（x10t3）· 二叉树暂缓作为原创选题

[预印本定理 4、5](https://arxiv.org/pdf/2511.06539v3#page=11)处理特定两层树及每个顶点有零或两个孩子的树。[问题 2](https://arxiv.org/pdf/2511.06539v3#page=26)询问允许一个孩子时的充要条件。[Xu 等命题 3.3](https://dml.cz/bitstream/handle/10338.dmlcz/149227/CzechMathJ_71-2021-4_1.pdf#page=10)已给六顶点双星 $S(2,2)$ 反例，[第 945 页](https://dml.cz/bitstream/handle/10338.dmlcz/149227/CzechMathJ_71-2021-4_1.pdf#page=14)说明至多五点的树都平衡。[树特征向量分解](https://arxiv.org/pdf/1112.3193#page=4)和[无环约束优化定理 1](https://arxiv.org/pdf/1209.3419#page=9)已覆盖部分支撑结构及线性递归方法。

目标是判定闭邻域和均为零的三值标号是否全部具有零总权重。当前方案在非零标号所成的森林中检查三度点的完美匹配，并保留零点对两侧邻点的异号约束。

对 1 至 9 阶共 191 种无序有根二叉树，穷举 2,290,827 个标号，匹配判据、递归和直接计算的最大权重逐树吻合。六阶有 1 种、九阶有 6 种非平衡树，其余各阶为零。另验 13 点的零点耦合例，三个可行标号权重均为零。建议保留作验证题，待取得无需遍历支撑的结构判据或分量抵消条件后再评原创价值。
