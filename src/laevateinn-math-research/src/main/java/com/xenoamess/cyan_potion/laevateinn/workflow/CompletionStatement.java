package com.xenoamess.cyan_potion.laevateinn.workflow;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Conservative grammar for the Chinese conclusions in StageReply. Each assertion ties
 * the scope of the paper to a completed action. Unknown qualifications require another
 * assessment. StepReport checks same-version receipts separately.
 */
final class CompletionStatement {
    private CompletionStatement() {}

    private static final String DRAFT = "(?:(?:本版|这版|当前版本|当前版)(?:论文|稿件|文稿)?|当前(?:稿件|稿|论文)"
            + "|本稿|本文|本篇(?:论文)?|这篇论文|本论文|本次冻结稿)";
    private static final String WHOLE = "(?:" + DRAFT + "的?)?(?:全文|全篇|全稿|整篇(?:论文|稿件)?|整份稿件)";
    private static final String EVERY = "(?:所有|全部|各[项条个处]|每一?[项条个处])";
    private static final String ALL = "(?:全部|全都|全量|均|都|悉数|逐一|逐项|逐条|逐处|逐个|一一)";
    private static final String PAST = ALL + "?已(?:经)?" + ALL + "?";
    private static final String FINISHED = "(?:" + PAST + "完成了?|" + ALL + "?完成了)";
    private static final String DONE = "(?:" + FINISHED + "|" + PAST + "(?:完毕|通过)|" + ALL + "?(?:完成|完毕|通过))";
    private static final String AND = "(?:及其?|和|与|以及|、)";
    private static final String LEAN = "(?:在?Lean4?(?:中)?|用Lean4?)";
    private static final String FORM = "(?:" + LEAN + "?形式化(?:证明|验证)?|" + LEAN + "证明)";
    private static final String CLAIMS = wholePaper("(?:数学)?(?:结论|命题|结果|断言)");
    private static final String REFERENCES = "(?:参考文献|书目(?:条目)?|文献条目)";
    private static final String INLINE = "(?:(?:文中|正文中?|文内|文稿中)的?)";
    private static final String CITATIONS = "(?:" + INLINE + "?" + EVERY + "?|" + EVERY + INLINE + ")"
            + "(?:引文|引用(?:点|处|位置)?)";
    private static final String BOTH = wholePaper("(?:" + REFERENCES + AND + CITATIONS
            + "|" + CITATIONS + AND + EVERY + "?" + REFERENCES + ")");
    private static final String CHECK = "(?:核验|核查|核实|核对|复核|查证|审校)";

    // Coverage may be stated in the scope (全文), with the subject (本稿所有…) or
    // distributively with the predicate (本稿…均已…). A chapter or list does not cover the paper.
    private static String wholePaper(String items) {
        String qualifier = "(?:中|内)?的?";
        return "(?:" + WHOLE + qualifier + EVERY + "?" + items
                + "|" + DRAFT + qualifier + "(?:" + EVERY + items
                + "|" + items + "(?=(?:已(?:经)?)?" + ALL + ")))";
    }

    // Both word orders are common. A leading verb needs an explicit perfective marker,
    // since a bare instruction to finish the work can never be a completion.
    private static Pattern completed(String object, String action) {
        return Pattern.compile("(?:" + object + "(?:的?" + action + DONE + "|" + FINISHED + action
                + "|" + PAST + action + "(?:完成|完毕|通过)?)"
                + "|" + FINISHED + "对?" + object + "的?" + action
                + "|" + PAST + "对" + object + "(?:完成了?|" + ALL + ")" + action
                + "|" + PAST + action + "了?" + object + ")");
    }

    private static final Pattern PROOF = completed(CLAIMS, FORM);
    private static final Pattern LEAN_PROOF = Pattern.compile(
            CLAIMS + PAST + LEAN + ALL + "?完成了?形式化(?:证明|验证)?");
    private static final Pattern CITATION = completed(BOTH, CHECK);
    private static final String BLIND = "(?:独立(?:只读)?(?:全量)?|全量独立(?:只读)?)盲核";
    private static final Pattern BLIND_ALL = completed(BOTH, BLIND);
    private static final String BLIND_TASK = "(?:本轮|本次|" + DRAFT + ")?(?:独立(?:只读)?全量|全量独立(?:只读)?)盲核";
    private static final Pattern BLIND_ONLY = Pattern.compile(BLIND_TASK + DONE + "|" + FINISHED + BLIND_TASK);

    private static final String ISSUE = "(?:遗留(?:的?(?:问题|事项|错误|疑点|缺口))?|待核(?:事项|项|问题|引用)|"
            + "未(?:解决|处理|核实|核验)的?(?:引用)?(?:问题|事项|错误|疑点|项)|未决(?:问题|事项|项))";
    private static final String ZERO = "(?:(?:均|都|已|均已|已全部|全部)?清零|(?:均为|为|:|=)[0零])";
    private static final Pattern CLEAR = Pattern.compile(
            "(?:已无|无|没有|不存在|未留下|没有留下|不再有)(?:任何)?(?:" + ISSUE + "|问题)(?:" + AND + ISSUE + ")?"
            + "|(?:三类错误" + AND + ")?(?:待核项|遗留问题|未决项)" + ZERO
            + "|(?:所有|全部)(?:引用)?问题" + PAST + "(?:解决|修复)");
    // A narrow exception for the explicitly optional official service must never cover a local failure.
    private static final String OFFICIAL = "(?:Palomar)?官方(?:核验|验证|检查)";
    private static final String NOT_RUN = "(?:尚未|未能|未)(?:执行|完成|进行)";
    private static final Pattern PROOF_DETAIL = Pattern.compile(
            OFFICIAL + NOT_RUN + "|" + NOT_RUN + OFFICIAL
            + "|(?:本机|本地)?(?:两项|Lean4?" + AND + "(?:本机|本地)?(?:Palomar)?Comparator)"
            + "(?:本机|本地)?(?:检查|核验|验证)?" + DONE);
    private static final Pattern AUDIT_DETAIL = Pattern.compile(
            "(?:全篇复核|第[六6]步|(?:全量)?初核" + AND + "(?:独立)?(?:只读)?(?:全量)?盲核)" + DONE
            + "|(?:七项|7项)(?:适用)?指标" + ALL + "?(?:已)?(?:达标|为100%)"
            + "|(?:三类错误|未披露二手转引、虚构文献及错误归属、未解决实质性引用错误三类)" + ZERO
            + "|(?:所有|全部)?分歧" + PAST + "(?:裁决|解决|消除)");
    private static final Pattern RECHECK_DETAIL = Pattern.compile(
            "(?:正文修改后)?(?:已重新完成了?|重新完成了)(?:全量)?初核" + AND + "(?:独立)?(?:全量)?盲核"
            + "|引用已修复|独立盲核未沿用旧稿|未重跑无关实验|盲核表沿用旧版的(?:格式|模板|样式)");
    private static final Pattern BREAK = Pattern.compile("[。.,;!\\r\\n]+|(?:并且|且|并)(?=无|没有|已无|未留下|不存在|不再有)");

    static String conflict(int step, boolean independent, String summary, String quote) {
        if (supports(step, independent, summary) && supports(step, independent, quote)) return null;
        if (step == 4) return "请在结论和原句中明确本版全文所有数学结论的形式化证明是否已完成";
        if (independent) return "请明确本版书目和引用的独立全量盲核是否已完成";
        return "请在结论和原句中明确本版全篇参考文献及引用是否已核验完成、有无遗留问题";
    }

    private static boolean supports(int step, boolean independent, String statement) {
        String text = Normalizer.normalize(statement, Normalizer.Form.NFKC)
                .replaceAll("[\\p{Z}\\t]|\\*\\*|__", "");
        boolean finished = false, clear = false;
        for (String part : BREAK.split(text)) {
            if (part.isEmpty()) continue;
            if (step == 4) {
                if (PROOF.matcher(part).matches() || LEAN_PROOF.matcher(part).matches()) finished = true;
                else if (!PROOF_DETAIL.matcher(part).matches()) return false;
            } else if (CLEAR.matcher(part).matches()) {
                clear = true;
            } else if (BLIND_ALL.matcher(part).matches() || BLIND_ONLY.matcher(part).matches()) {
                if (independent) finished = true;
            } else if (!independent && CITATION.matcher(part).matches()) {
                finished = true;
            } else if (!AUDIT_DETAIL.matcher(part).matches() && !RECHECK_DETAIL.matcher(part).matches()) {
                return false;
            }
        }
        return finished && (step == 4 || independent || clear);
    }
}
