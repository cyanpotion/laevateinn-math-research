package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.StudioDrawPool.*;

/** arXiv math subjects in the display order of the eight themed pools. */
enum StudioDrawSubject {
    AC(ALGEBRA, "交换代数", "交换环、理想、局部化"),
    CT(ALGEBRA, "范畴论", "函子、自然变换、伴随"),
    GR(ALGEBRA, "群论", "有限群、群作用、群扩张"),
    KT(ALGEBRA, "K 理论与同调", "代数 K 理论、循环同调、同调代数"),
    QA(ALGEBRA, "量子代数", "量子群、霍普夫代数、量子不变量"),
    RA(ALGEBRA, "环与代数", "非交换环、结合代数、非结合代数"),
    RT(ALGEBRA, "表示论", "李代数表示、特征标、箭图表示"),

    NT(NUMBER, "数论", "素数分布、丢番图方程、数域"),

    AP(ANALYSIS, "偏微分方程分析", "椭圆方程、波动方程、弱解正则性"),
    CA(ANALYSIS, "经典分析与常微分方程", "特殊函数、实分析、常微分方程"),
    CV(ANALYSIS, "复变函数", "全纯函数、共形映射、多复变"),
    DS(ANALYSIS, "动力系统", "遍历性、分岔、符号动力系统"),
    FA(ANALYSIS, "泛函分析", "巴拿赫空间、局部凸空间、线性算子"),
    OA(ANALYSIS, "算子代数", "C* 代数、冯诺依曼代数、迹"),
    SP(ANALYSIS, "谱理论", "算子谱、特征值渐近、谱测度"),

    AG(GEOMETRY, "代数几何", "代数簇、概形、模空间"),
    AT(GEOMETRY, "代数拓扑", "同伦群、上同调、纤维化"),
    DG(GEOMETRY, "微分几何", "黎曼度量、曲率、极小曲面"),
    GN(GEOMETRY, "一般拓扑", "紧致性、分离公理、拓扑空间的基"),
    GT(GEOMETRY, "几何拓扑", "纽结、三维流形、映射类群"),
    MG(GEOMETRY, "度量几何", "测地空间、度量嵌入、度量空间的极限"),
    SG(GEOMETRY, "辛几何", "辛流形、拉格朗日子流形、辛嵌入"),

    CO(DISCRETE, "组合数学", "枚举组合、极值图论、图着色"),

    PR(PROBABILITY, "概率论", "随机过程、极限定理、随机游走"),
    ST(PROBABILITY, "统计理论", "参数估计、假设检验、渐近统计"),

    LO(LOGIC, "数理逻辑", "模型论、证明论、集合论"),
    GM(LOGIC, "一般数学", "初等恒等式、初等几何、趣味数学"),
    HO(LOGIC, "数学史与综述", "定理源流、证明方法演变、领域综述"),

    IT(APPLIED, "信息论", "信息熵、信道容量、率失真理论"),
    MP(APPLIED, "数学物理", "可积系统、统计力学、量子力学的数学结构"),
    NA(APPLIED, "数值分析", "数值积分、误差估计、迭代法"),
    OC(APPLIED, "优化与控制", "凸优化、最优控制、系统稳定性");

    final StudioDrawPool group;
    final String label, topics;

    StudioDrawSubject(StudioDrawPool group, String label, String topics) {
        this.group = group;
        this.label = label;
        this.topics = topics;
    }

    String code() {
        return "math." + name();
    }
}
