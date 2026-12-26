package com.xenoamess.cyan_potion.laevateinn.workflow;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Local assessment of one final main-task response. Only a trusted caller that read the
 * artifacts may supply receipts. Never deserialize a model message as a StepReport.
 */
public record StepReport(String revision, String reply, Meaning meaning, String quote,
                         List<String> unresolved, List<Receipt> receipts) {

    /** Interpretation of the whole reply, including conditions and outstanding work. */
    public enum Meaning { COMPLETE, INCOMPLETE, UNCLEAR, BLOCKED, COLLISION }

    /** Successful checks by local verifiers, identified separately to report missing evidence. */
    public enum Check {
        BATCH("批次及领域实得数量"), CARDS("逐卡来源与查重"), RATINGS("评分工具与复核"),
        PRIOR_WORK("前作检索与对照"), MANUSCRIPT("可编辑完整初稿"), BIBLIOGRAPHY("书目"),
        PDF("可读 PDF"), BUILD("构建记录"),
        JOURNAL("首投推荐和分区"), POLICY("政策与出处"), CAPACITY("名额及冷却期"),
        COST("费用与路线"), ESTIMATE("本稿录用估计及依据"),
        REVISIONS("修订前后证据"), TARGET("同刊估计达标"), EXHAUSTED("主线收束依据与风险"),
        INVENTORY("全文结论清单"), LOCAL_PROOFS("同版 Lean 和本机 Comparator 全量交集"),
        REVIEW("独立审稿原分"), EQUAL_REVIEWS("相邻可比审稿原分逐项相同"),
        NO_IMPROVEMENTS("无建设性意见及待改项"), RECHECKED("改动影响范围与补验"),
        INITIAL("全量初核表"), BLIND("独立只读全量盲核表"), ALIGNED("两表对齐及分歧裁决"),
        METRICS("七项均达标或有不适用依据"), ZERO_ERRORS("三类错误及待核项清零"),
        FINAL_FILES("最终文件与回执一致"), COMMIT("本地提交与回读"),
        LESSON("本篇经验"), INDEX("经验索引"), CHECKLIST("下一篇检查表"),
        OVERLAP("前作原文位置及覆盖范围"), DERIVATIVE("另存的衍生目标");

        private final String description;

        Check(String description) {
            this.description = description;
        }

        /** Player-facing description of the check. */
        public String description() {
            return description;
        }
    }

    /** Verified artifact on a frozen revision. Source identifies the isolated verifier session. */
    public record Receipt(Check check, String revision, String source, String location) {
        public Receipt {
            Objects.requireNonNull(check);
            if (revision.isBlank() || source.isBlank() || location.isBlank()) {
                throw new IllegalArgumentException("核验凭据必须指明版本、来源和位置");
            }
        }
    }

    public StepReport {
        if (revision.isBlank()) {
            throw new IllegalArgumentException("缺少核验版本");
        }
        Objects.requireNonNull(reply);
        Objects.requireNonNull(meaning);
        Objects.requireNonNull(quote);
        unresolved = List.copyOf(unresolved);
        receipts = List.copyOf(receipts);
    }

    /** Capture a raw reply when no independent local assessment is available. */
    public static StepReport unverified(String revision, String reply) {
        return new StepReport(revision, reply, Meaning.UNCLEAR, "", List.of(), List.of());
    }

    /** Minimum receipts. Step 3 also requires either TARGET or EXHAUSTED. */
    public static Set<Check> required(int step) {
        return switch (step) {
            case 0 -> Set.of(Check.BATCH, Check.CARDS, Check.RATINGS);
            case 1 -> Set.of(Check.PRIOR_WORK, Check.MANUSCRIPT, Check.BIBLIOGRAPHY, Check.PDF, Check.BUILD);
            case 2 -> Set.of(Check.JOURNAL, Check.POLICY, Check.CAPACITY, Check.COST, Check.ESTIMATE);
            case 3 -> Set.of(Check.REVISIONS, Check.BUILD);
            case 4 -> Set.of(Check.INVENTORY, Check.LOCAL_PROOFS);
            case 5 -> Set.of(Check.REVIEW, Check.EQUAL_REVIEWS, Check.NO_IMPROVEMENTS, Check.RECHECKED);
            case 6 -> Set.of(Check.INITIAL, Check.BLIND, Check.ALIGNED, Check.METRICS, Check.ZERO_ERRORS,
                    Check.FINAL_FILES, Check.COMMIT, Check.RECHECKED);
            case 7 -> Set.of(Check.LESSON, Check.INDEX, Check.CHECKLIST);
            default -> throw new IllegalArgumentException("研究步骤应为 0 到 7");
        };
    }

    // A second, conservative veto for obvious contradictions in a purported completion.
    // The absence of a match never establishes completion.
    private static final Pattern CONTRADICTION = Pattern.compile(
            "如果|假如|倘若|等到|下次|尚未|还没|并没有|未能|未完成|未通过|没做完|没有完全|没有做完|"
            + "只(?:是|完成了?)(?:提纲|立项|部分)|仍需|仍待|待核|拿不到|未解决|"
            + "(?i:\\b(?:if|unless|incomplete|unfinished|pending|not (?:yet|complete|done|finished))\\b)");

    private static final Pattern QUOTED = Pattern.compile("“[^”]*”|「[^」]*」|\"[^\"]*\"|《[^》]*》");

    Receipt review() {
        return receipts.stream().filter(r -> r.check == Check.REVIEW && revision.equals(r.revision))
                .findFirst().orElse(null);
    }

    boolean confirmedCollision() {
        return meaning == Meaning.COLLISION && hasQuote()
                && receipts.stream().anyMatch(r -> r.check == Check.OVERLAP && revision.equals(r.revision));
    }

    private boolean hasQuote() {
        String directSpeech = QUOTED.matcher(reply).replaceAll("");
        String support = QUOTED.matcher(quote).replaceAll("");
        return reply.contains(quote) && support.codePoints().anyMatch(Character::isLetter)
                && directSpeech.contains(support);
    }

    /** Return actionable gaps for the next dispatch. Empty only when both gates pass. */
    public List<String> gaps(int step) {
        var gaps = new ArrayList<>(unresolved);
        if (meaning != Meaning.COMPLETE || !hasQuote()) {
            gaps.add("主任务尚无明确完成结论及原句");
        } else if (CONTRADICTION.matcher(reply).find()) {
            gaps.add("回复仍含条件或未完成事项，请核对全文");
        }
        var verified = new EnumMap<Check, Receipt>(Check.class);
        for (Receipt receipt : receipts) {
            if (!revision.equals(receipt.revision)) {
                gaps.add("回执版本不符 · " + receipt.check.description);
            } else if (verified.putIfAbsent(receipt.check, receipt) != null) {
                gaps.add("回执重复 · " + receipt.check.description);
            }
        }
        for (Check check : EnumSet.copyOf(required(step))) {
            if (!verified.containsKey(check)) {
                gaps.add("缺少核验 · " + check.description);
            }
        }
        if (step == 3 && !verified.containsKey(Check.TARGET) && !verified.containsKey(Check.EXHAUSTED)) {
            gaps.add("需核实同刊估计达标或主线已讲透且无可执行改进");
        }
        if (step == 6 && verified.containsKey(Check.INITIAL) && verified.containsKey(Check.BLIND)) {
            Receipt first = verified.get(Check.INITIAL);
            Receipt blind = verified.get(Check.BLIND);
            if (first.source.equals(blind.source) || first.location.equals(blind.location)) {
                gaps.add("请核对盲核会话和表格的独立性");
            }
        }
        return List.copyOf(gaps);
    }
}
