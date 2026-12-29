package com.xenoamess.cyan_potion.laevateinn.prior;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Local retrieval hint only. Equal wording cannot establish equal mathematical scope. */
final class PriorSimilarity {
    private static final Pattern WORD = Pattern.compile("\\p{IsHan}+|[\\p{L}&&[^\\p{IsHan}]]+|\\p{Nd}+");
    private static final Pattern SUBTITLE = Pattern.compile("[:：](?!\\d)|[—–]|--|\\s-\\s");
    private static final Pattern INDEPENDENT = Pattern.compile("\\bstable[-\\s]+sets?\\b");
    private static final Pattern COPRIME = Pattern.compile("\\b(?:relatively[-\\s]+prime|co-prime)\\b");
    private static final Pattern GCD = Pattern.compile("\\b(?:greatest common divisor|highest common factor|hcf)\\b");
    private static final Set<String> STOP = Set.of(
            "the", "an", "on", "at", "in", "to", "of", "for", "with", "by", "and", "or", "from", "under",
            "is", "are", "can", "how", "what", "when", "does", "that", "this", "some", "new", "using",
            "problem", "problems", "question", "study", "analysis", "research", "method", "approach", "results",
            "mathematical", "theorem", "proof", "prove", "show", "paper", "note", "notes",
            "result", "main", "application", "applications", "approaches", "methods", "case", "cases",
            "studies", "questions", "investigation", "investigate", "via", "into", "its", "we", "our");
    // Common modifiers count once to keep e.g. "upper bounds" from drowning out the subject.
    private static final Set<String> MODIFIERS = Set.of("upper", "lower", "bound", "number", "sharp", "estimate",
            "estimates", "general", "generalized", "finite", "combinatorial", "counting", "optimal", "improved",
            "properties", "property", "existence", "uniqueness", "asymptotic", "exact", "tight");
    private static final Pattern FILLER = Pattern.compile("关于|研究|分析|问题|一种|方法|数学|证明|定理|是否|如何|一个|"
            + "本文|若干|主要|结果|应用|讨论|探讨|情形下?|情况下?|[的与和]");
    // A small search vocabulary. Unknown Han words still contribute adjacent character pairs.
    private static final Map<String, String> TERMS = Map.ofEntries(
            Map.entry("最优", "optimal"), Map.entry("有限", "finite"), Map.entry("性质", "property"),
            Map.entry("存在性", "existence"), Map.entry("唯一性", "uniqueness"), Map.entry("一般", "general"),
            Map.entry("改进", "improved"), Map.entry("精确", "exact"), Map.entry("估计", "estimate"),
            Map.entry("特征值", "eigenvalue"), Map.entry("本征值", "eigenvalue"), Map.entry("矩阵", "matrix"),
            Map.entry("随机游走", "random walk"), Map.entry("随机漫步", "random walk"), Map.entry("随机图", "random graph"),
            Map.entry("图染色", "graph coloring"), Map.entry("图着色", "graph coloring"), Map.entry("平面图", "planar graph"),
            Map.entry("二分图", "bipartite graph"), Map.entry("二部图", "bipartite graph"),
            Map.entry("独立集", "independent set"), Map.entry("稳定集", "independent set"),
            Map.entry("匹配", "matching"), Map.entry("最大公因数", "gcd"), Map.entry("最大公约数", "gcd"),
            Map.entry("互质", "coprime"), Map.entry("互素", "coprime"),
            Map.entry("顶点", "vertex"), Map.entry("着色", "coloring"), Map.entry("染色", "coloring"),
            Map.entry("集券", "coupon collector"), Map.entry("集齐优惠券", "coupon collector"),
            Map.entry("概率", "probability"), Map.entry("机率", "probability"), Map.entry("反转", "reversal"),
            Map.entry("上界", "upper bound"), Map.entry("下界", "lower bound"), Map.entry("不等式", "inequality"));
    private static final Pattern TERM = Pattern.compile(TERMS.keySet().stream()
            .sorted((a, b) -> Integer.compare(b.length(), a.length())).collect(Collectors.joining("|")));

    private PriorSimilarity() { }

    /** Sørensen–Dice score in [0,100]. A score of 45 prompts inspection, never automatic exclusion. */
    static int score(String left, String right) {
        return compare(title(left), title(right)).points();
    }

    static int overlap(Set<String> a, Set<String> b) {
        return compare(a, b).points();
    }

    record Match(int points, int commonTerms, boolean mainTitle) {
        Match(int points, int commonTerms) { this(points, commonTerms, false); }
    }

    record Field(Set<String> full, Set<String> heading) { }

    static Field title(String input) {
        var split = SUBTITLE.matcher(input == null ? "" : input);
        return new Field(features(input), split.find() ? features(input.substring(0, split.start())) : Set.of());
    }

    // Long paragraphs share many letter fragments by chance. For abstracts compare
    // distinct subject words and Han pairs, without spelling grams or common modifiers.
    static Set<String> abstractTerms(String text) {
        return features(text, true);
    }

    static Match compare(Field a, Field b) {
        Match whole = compare(a.full, b.full);
        if (whole.points >= 90 || a.heading.isEmpty() && b.heading.isEmpty()) return whole;
        var left = a.heading.isEmpty() ? a.full : a.heading;
        var right = b.heading.isEmpty() ? b.full : b.heading;
        Match shorter = compare(left, right);
        // A lone shared word in two different headings is not enough. Preserve the full
        // wording's priority over a match that drops the subtitle.
        if (shorter.points <= whole.points || shorter.commonTerms == 0
                || shorter.commonTerms == 1 && (!left.equals(right) || !a.heading.isEmpty() && !b.heading.isEmpty())) {
            return whole;
        }
        return new Match(Math.min(90, shorter.points), shorter.commonTerms, true);
    }
    private static final Match NONE = new Match(0, 0);

    // The query is reused for every row. Do not modify either set while scoring a pair.
    static Match compare(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return NONE;
        if (a.size() > b.size()) return compare(b, a);
        int common = 0, terms = 0, modifiers = 0;
        for (String key : a) {
            if (!b.contains(key)) continue;
            common++;
            if (MODIFIERS.contains(key)) modifiers++;
            else if (!key.startsWith("#")) terms++;
        }
        if (common == modifiers) return NONE;
        // Without a shared subject, only spelling evidence counts. Keep typo tolerance.
        int ignored = terms == 0 ? modifiers : 0;
        int score = (int) Math.round(200.0 * (common - ignored) / (a.size() + b.size() - 2 * ignored));
        return new Match(score, terms);
    }

    static Set<String> features(String input) {
        return features(input, false);
    }

    private static Set<String> features(String input, boolean subjectsOnly) {
        Set<String> keys = new HashSet<>();
        if (input == null) return keys;
        String text = Normalizer.normalize(input, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        text = INDEPENDENT.matcher(text).replaceAll("independent set");
        text = COPRIME.matcher(text).replaceAll("coprime");
        text = GCD.matcher(text).replaceAll("gcd");
        text = TERM.matcher(text).replaceAll(match -> " " + TERMS.get(match.group()) + " ");
        var tokens = WORD.matcher(FILLER.matcher(text).replaceAll(" "));
        while (tokens.find()) {
            String word = tokens.group();
            if (Character.isDigit(word.codePointAt(0))) continue;
            if (word.codePointCount(0, word.length()) < 2 || STOP.contains(word)) continue;
            if (Character.UnicodeScript.of(word.codePointAt(0)) == Character.UnicodeScript.HAN) {
                int[] letters = word.codePoints().toArray();
                for (int i = 1; i < letters.length; i++) keys.add(new String(letters, i - 1, 2));
            } else {
                String term = switch (word) {
                    case "colour", "colouring", "colorings", "colourings", "color" -> "coloring";
                    case "optimisation" -> "optimization";
                    case "vertices" -> "vertex";
                    case "matrices" -> "matrix";
                    case "inequalities" -> "inequality";
                    case "graphs", "bounds", "walks", "trees", "eigenvalues", "coupons", "paths", "edges",
                            "sets", "matchings", "integers", "pairs" ->
                            word.substring(0, word.length() - 1);
                    default -> word;
                };
                if (subjectsOnly) {
                    if (!MODIFIERS.contains(term)) keys.add(term);
                    continue;
                }
                keys.add(term);
                if (MODIFIERS.contains(term)) continue;
                // Keep grams distinct from words. Pairs tolerate transposition in shorter words.
                int[] chars = term.codePoints().toArray();
                if (chars.length >= 4) {
                    for (int i = 1; i < chars.length; i++) {
                        keys.add("#" + new String(chars, i - 1, 2));
                        if (i > 1) keys.add("#" + new String(chars, i - 2, 3));
                    }
                }
            }
        }
        return keys;
    }
}
