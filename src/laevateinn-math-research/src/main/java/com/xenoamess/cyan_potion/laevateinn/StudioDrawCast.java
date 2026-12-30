package com.xenoamess.cyan_potion.laevateinn;

import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.StudioDrawSubject.*;

/** Local character names paired with the math subjects at https://arxiv.org/category_taxonomy. */
final class StudioDrawCast {
    private record Role(String name, String english) {}

    private static final Map<StudioDrawSubject, Role> CAST = Map.ofEntries(
            role(AC, "珂缪塔缇芙", "Commutative Algebra"),
            role(AG, "姬欧梅特莉", "Algebraic Geometry"),
            role(AP, "安娜莉西丝", "Analysis of PDEs"),
            role(AT, "阿尔洁布蕾卡", "Algebraic Topology"),
            role(CA, "克拉茜卡", "Classical Analysis and ODEs"),
            role(CO, "康碧娜托莉克丝", "Combinatorics"),
            role(CT, "凯特歌莉", "Category Theory"),
            role(CV, "康普蕾克丝", "Complex Variables"),
            role(DG, "蒂芙莲夏", "Differential Geometry"),
            role(DS, "黛娜米卡", "Dynamical Systems"),
            role(FA, "芳克珊娜", "Functional Analysis"),
            role(GM, "珍娜蕾尔", "General Mathematics"),
            role(GN, "托珀洛姬", "General Topology"),
            role(GR, "格露珀", "Group Theory"),
            role(GT, "吉欧托珀娅", "Geometric Topology"),
            role(HO, "希斯托莉", "History and Overview"),
            role(IT, "茵芙玫珊", "Information Theory"),
            role(KT, "凯希欧莉", "K-Theory and Homology"),
            role(LO, "洛姬珂", "Logic"),
            role(MG, "梅特莉卡", "Metric Geometry"),
            role(MP, "菲兹克丝", "Mathematical Physics"),
            role(NA, "纽梅莉卡", "Numerical Analysis"),
            role(NT, "楠贝儿", "Number Theory"),
            role(OA, "欧佩蕾塔", "Operator Algebras"),
            role(OC, "奥普缇玛", "Optimization and Control"),
            role(PR, "普萝芭碧莉缇", "Probability"),
            role(QA, "珂婉塔姆", "Quantum Algebra"),
            role(RA, "阿尔洁布拉", "Rings and Algebras"),
            role(RT, "蕾普莉森缇雅", "Representation Theory"),
            role(SG, "辛普蕾缇卡", "Symplectic Geometry"),
            role(SP, "丝佩克特拉", "Spectral Theory"),
            role(ST, "丝塔缇丝蒂卡", "Statistics Theory"));

    private StudioDrawCast() {}

    private static Map.Entry<StudioDrawSubject, Role> role(StudioDrawSubject subject, String name, String english) {
        return Map.entry(subject, new Role(name, english));
    }

    static String name(StudioDrawSubject subject) {
        return CAST.get(subject).name();
    }

    static String english(StudioDrawSubject subject) {
        return CAST.get(subject).english();
    }
}
