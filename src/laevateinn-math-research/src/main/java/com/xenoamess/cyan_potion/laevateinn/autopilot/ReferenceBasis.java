package com.xenoamess.cyan_potion.laevateinn.autopilot;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** Veto explicit contradictions in a PASS rationale. A non-match supplies no evidence of its own. */
final class ReferenceBasis {
    private ReferenceBasis() {}

    private static final Pattern FORMAT = Pattern.compile("[*_~\\p{Cf}]");
    private static final Pattern SPACES = Pattern.compile("\\h++");
    private static final Pattern HAN_SPACE = Pattern.compile("(?<=\\p{IsHan}) (?=\\p{IsHan})");
    private static final String CHECK = "(?:核实|核验|核对|核查|查明|查证|查阅|复核|验证)";
    private static final String SOURCE = "(?:一手来源|一手文献|原始文献|原文|全文)";
    private static final String UNSUPPORTED = "(?:缺[少失](?:引用|引文)|(?:引用|引文)缺失|(?:证据|依据)不足"
            + "|与原文不(?:一致|符)|原文(?:不|未)支持|" + SOURCE + "缺失)";
    private static final String GAP = "(?:漏引|错引|" + UNSUPPORTED + "|待核(?:实|验|对|查)?|待复核|未" + CHECK + ")"
            + "的?(?:事项|项|问题|引用|引文|书目)?";
    // Remove only the resolved observation so that another finding in the same sentence still counts.
    private static final Pattern CLEARED = Pattern.compile(
            "(?:无|没有(?:发现)?|不存在|未发现|未见|未查到|已排除)(?:任何|一处)?" + GAP
            + "|" + GAP + "(?:已(?:全部)?(?:补齐|修复|解决|清零)| ?(?:为|:|=) ?[0零])(?=$|\\p{P})"
            + "|(?i:\\b(?:no (?:evidence of )?|zero |0 )(?:remaining )?(?:missing|unverified|pending|unchecked) "
            + "(?:citations?|references?|checks?|issues?|items?|verification)\\b)");

    private static final Pattern OPEN = Pattern.compile(
            "(?:未能?|没(?:有)?|无法|不能|仍需|尚需|有待|待)(?:完全|逐项|直接|独立|完成)?" + CHECK
            + "|待核|(?:核验|复核|核查|核对)(?:未完成|未通过|失败)"
            + "|(?:缺(?:少|失)?|没有|未能?|无法|拿不到)(?:获取|取得|访问|找到|打开|阅读|[读看查][过到]?|见到)?" + SOURCE
            + "|" + SOURCE + "(?:不可用|不可得|无法(?:获取|访问|取得|打开))"
            + "|(?<!不)(?:仅|只)(?:有|见|据|[看查][过到]?|阅读了?)(?:(?:搜索)?摘要|二手(?:来源|材料))|" + UNSUPPORTED
            + "|(?:^|[。,:;]|仍|尚|有|存在|发现|确认|本稿|正文|本文)(?:[一二两三四五六七八九十0-9]+处)?(?:漏引|错引)");

    private static final Pattern OPEN_ENGLISH = Pattern.compile(
            "(?i)\\b(?:unverified|unchecked|pending verification|verification (?:is )?pending"
            + "|(?:not|never) (?:(?:yet|fully|been) ){0,3}(?:verified|checked|reviewed|confirmed|supported)"
            + "|(?:could not|cannot|unable to|failed to) (?:verify|check|access|obtain|confirm)"
            + "|(?:full[- ]text|original (?:text|source)|primary source) (?:is |was )?(?:unavailable|not available|missing|inaccessible)"
            + "|(?:no|missing) (?:full[- ]text|primary source|original text)|(?<!not )only (?:the )?abstract|abstract only(?=$|\\p{P})"
            + "|missing (?:citations?|references?)|(?:citation|reference) (?:is )?missing"
            + "|does not support (?:the|this) (?:claim|statement|conclusion)|insufficient evidence)\\b");

    static boolean contradictsPass(String basis) {
        String text = FORMAT.matcher(Normalizer.normalize(basis, Normalizer.Form.NFKC)).replaceAll("").strip();
        text = HAN_SPACE.matcher(SPACES.matcher(text).replaceAll(" ")).replaceAll("");
        String remaining = CLEARED.matcher(text).replaceAll(" ");
        return OPEN.matcher(remaining).find() || OPEN_ENGLISH.matcher(remaining).find();
    }
}
