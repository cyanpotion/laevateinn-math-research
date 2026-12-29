package com.xenoamess.cyan_potion.laevateinn.workflow;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Local assessment of one final main-task response. Only a trusted caller that read the
 * artifacts may supply receipts. Never deserialize a model message as a StepReport.
 */
public record StepReport(String revision, String reply, Meaning meaning, String quote,
                         List<String> unresolved, List<Receipt> receipts, int localGapCount) {

    /** Receipt source for two different raw scorecards reconciled against the same evidence. */
    public static final String ADJUDICATION = "ReviewAdjudication";

    /** Older records and unassessed replies do not identify the source of any individual gap. */
    public StepReport(String revision, String reply, Meaning meaning, String quote,
                      List<String> unresolved, List<Receipt> receipts) {
        this(revision, reply, meaning, quote, unresolved, receipts, 0);
    }

    /** Only the suffix appended by the local verifier. Callers must still redact dynamic values. */
    public List<String> localGaps() {
        return unresolved.subList(unresolved.size() - localGapCount, unresolved.size());
    }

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
        REVIEW("独立审稿原分"), EQUAL_REVIEWS("同版相邻两轮原分相同或逐项裁定后同分"),
        NO_IMPROVEMENTS("无建设性意见及待改项"), RECHECKED("改动影响范围与补验"),
        INITIAL("全量初核表"), BLIND("独立只读全量盲核表"), ALIGNED("两表对齐及分歧裁决"),
        METRICS("七项均达标或有不适用依据"), ZERO_ERRORS("三类错误及待核项清零"),
        FINAL_FILES("最终文件与回执一致"), COMMIT("本地提交与回读"),
        LESSON("本篇经验"), INDEX("经验索引"), CHECKLIST("下一篇检查表"),
        OVERLAP("前作原文位置及覆盖范围"), DERIVATIVE("另存的衍生目标"),
        MODEL_OPINION("独立模型复核意见");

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

        // Keep the original evidence for replay. Cosmetic differences cannot establish independence.
        boolean independentOf(Receipt other) {
            return distinct(source, other.source) && distinct(location, other.location);
        }

        private static boolean distinct(String first, String second) {
            String a = identifier(first);
            String b = identifier(second);
            return !a.isEmpty() && !b.isEmpty() && !a.equalsIgnoreCase(b);
        }

        private static String identifier(String value) {
            return Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("[\\p{Z}\\p{Cf}\\p{Cc}]", "");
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
        if (localGapCount < 0 || localGapCount > unresolved.size()) {
            throw new IllegalArgumentException("本机核验待办数量与核验记录不符");
        }
        receipts = List.copyOf(receipts);
    }

    /** Capture a raw reply when no independent local assessment is available. */
    public static StepReport unverified(String revision, String reply) {
        return new StepReport(revision, reply, Meaning.UNCLEAR, "", List.of(), List.of());
    }

    private static final String OPINION = "model-opinion-v1:";
    private static final Pattern OPINION_LOCATION = Pattern.compile(OPINION + "[46]:([0-9a-f]{64}):[0-9a-f]{64}");

    /** Only the trusted coordinator may issue this after an explicit independent approval. */
    public StepReport withOpinion(int step, UUID request, String evidenceDigest) {
        if ((step != 4 && step != 6) || request == null || evidenceDigest == null
                || !evidenceDigest.matches("[0-9a-f]{64}") || hasOpinion()) {
            throw new IllegalArgumentException("独立复核的步骤、请求号或材料摘要无效，或已有复核回执");
        }
        var reviewed = new ArrayList<>(receipts);
        reviewed.add(opinion(step, request, evidenceDigest, receipts));
        var result = new StepReport(revision, reply, meaning, quote, unresolved, reviewed, localGapCount);
        if (!result.gaps(step).isEmpty()) {
            throw new IllegalArgumentException("须有明确完成状态、逐字摘句、完整同版凭据及独立复核，且无待办");
        }
        return result;
    }

    private boolean hasOpinion() {
        // Changing the check alone must not turn a reviewed report into a legacy one.
        return receipts.stream().anyMatch(r -> r.check == Check.MODEL_OPINION
                || r.location.startsWith(OPINION) && OPINION_LOCATION.matcher(r.location).matches());
    }

    private boolean validOpinion(int step) {
        if ((step != 4 && step != 6) || meaning != Meaning.COMPLETE || !unresolved.isEmpty()
                || !reply.contains(quote) || quote.codePoints().noneMatch(Character::isLetter)) return false;
        Receipt receipt = uniqueCurrent(Check.MODEL_OPINION);
        if (receipt == null || receipt != receipts.getLast()) return false;
        var location = OPINION_LOCATION.matcher(receipt.location);
        if (!location.matches()) return false;
        var local = receipts.subList(0, receipts.size() - 1);
        try {
            UUID request = UUID.fromString(receipt.source);
            return receipt.equals(opinion(step, request, location.group(1), local))
                    && local.stream().allMatch(receipt::independentOf);
        } catch (IllegalArgumentException malformedRequest) {
            return false;
        }
    }

    // Versioned and length-delimited so a newline or separator in one field cannot move into another.
    private Receipt opinion(int step, UUID request, String evidence, List<Receipt> local) {
        String prefix = OPINION + step + ":" + evidence + ":";
        return new Receipt(Check.MODEL_OPINION, revision, request.toString(),
                prefix + digest(prefix, request.toString(), local));
    }

    // A review has two distinct existing participants. Bind their actual deliveries to the
    // local recheck without issuing an extra opinion or replacing the scorer's Git evidence.
    private static final String DECISION = "#review-v1:";
    private static final Pattern REVIEW_LOCATION = Pattern.compile(
            "(research/reviews/auto-[0-9a-f-]{36}\\.json)" + DECISION + "([0-9a-f]{64}):([0-9a-f]{64}):[0-9a-f]{64}");

    public StepReport withReviewDecision(String independent, String coordinator) {
        var check = uniqueCurrent(Check.RECHECKED);
        if (check == null || check != receipts.getLast() || hasOpinion() || hasReviewDecision()) {
            throw new IllegalArgumentException("须有同版的审稿补验记录。");
        }
        var sealed = new ArrayList<>(receipts);
        sealed.set(sealed.size() - 1, decision(check, independent, coordinator));
        var result = new StepReport(revision, reply, meaning, quote, unresolved, sealed, localGapCount);
        if (!result.gaps(5).isEmpty()) throw new IllegalArgumentException("审稿结论、双方答复或本机补验不完整。");
        return result;
    }

    private boolean hasReviewDecision() {
        return receipts.stream().anyMatch(r -> r.location.contains(DECISION));
    }

    private Receipt decision(Receipt check, String independent, String coordinator) {
        String prefix = check.location + DECISION + independent + ":" + coordinator + ":";
        return new Receipt(Check.RECHECKED, revision, check.source,
                prefix + digest(prefix, check.source, receipts.subList(0, receipts.size() - 1)));
    }

    private boolean validReviewDecision() {
        if (meaning != Meaning.COMPLETE || !unresolved.isEmpty() || !reply.contains(quote)
                || quote.codePoints().noneMatch(Character::isLetter) || receipts.size() != required(5).size()) return false;
        var check = uniqueCurrent(Check.RECHECKED);
        var independent = review();
        if (independent == null || check == null || check != receipts.getLast()
                || !check.source.matches("auto-[0-9a-f-]{36}") || check.source.equals(independent.source)) return false;
        var match = REVIEW_LOCATION.matcher(check.location);
        return match.matches() && match.group(1).equals(independent.location)
                && independent.location.equals("research/reviews/" + independent.source + ".json")
                && check.equals(decision(new Receipt(Check.RECHECKED, revision, check.source, match.group(1)),
                        match.group(2), match.group(3)));
    }

    /** Old reports have no answer digests. The matching Git sheet must also be a legacy one. */
    public record ReviewBinding(String coordinator, String independentDigest, String coordinatorDigest) {}

    public ReviewBinding reviewBinding() {
        if (!gaps(5).isEmpty()) throw new IllegalStateException("本轮审稿尚无有效补验记录。");
        var check = uniqueCurrent(Check.RECHECKED);
        var location = REVIEW_LOCATION.matcher(check.location);
        return location.matches() ? new ReviewBinding(check.source, location.group(2), location.group(3))
                : new ReviewBinding(check.source, "", "");
    }

    // Bind a locally read set of artifacts to the original self-assessment without
    // changing the checklist, the Git path, or the meaning of legacy receipts.
    private static final String COORDINATOR = "#coordinator-v1:";
    private static final Pattern COORDINATOR_LINK = Pattern.compile(
            "([1237]):([0-9a-f-]{36}):([0-9a-f]{64}):[0-9a-f]{64}");

    public StepReport withCoordinatorDecision(int step, UUID request, String answerDigest) {
        if (!canSeal(step) || request == null || hasCoordinatorDecision()
                || answerDigest == null || !answerDigest.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("本轮协调者判断或同版回执不完整。");
        var verified = new ArrayList<>(receipts);
        verified.set(verified.size() - 1, coordinatorReceipt(step, request, answerDigest, receipts));
        var result = new StepReport(revision, reply, meaning, quote, unresolved, verified, localGapCount);
        if (!result.gaps(step).isEmpty()) throw new IllegalArgumentException("协调者判断未能与本版核验一致。");
        return result;
    }

    private boolean hasCoordinatorDecision() {
        return receipts.stream().anyMatch(r -> r.location.contains(COORDINATOR));
    }

    private boolean canSeal(int step) {
        if (meaning != Meaning.COMPLETE || !unresolved.isEmpty() || !reply.contains(quote)
                || quote.codePoints().noneMatch(Character::isLetter) || receipts.isEmpty()
                || hasOpinion() || hasReviewDecision()) return false;
        var allowed = EnumSet.copyOf(required(step));
        if (step == 1) allowed.add(Check.DERIVATIVE);
        if (step == 3) {
            boolean target = uniqueCurrent(Check.TARGET) != null;
            if (target == (uniqueCurrent(Check.EXHAUSTED) != null)) return false;
            allowed.add(target ? Check.TARGET : Check.EXHAUSTED);
        }
        return (step == 1 || step == 2 || step == 3 || step == 7)
                && receipts.stream().allMatch(r -> allowed.contains(r.check))
                && required(step).stream().allMatch(check -> uniqueCurrent(check) != null);
    }

    private Receipt coordinatorReceipt(int step, UUID request, String answerDigest, List<Receipt> local) {
        var last = local.getLast();
        String prefix = COORDINATOR + step + ":" + request + ":" + answerDigest + ":";
        return new Receipt(last.check, revision, last.source,
                last.location + prefix + digest(prefix, request.toString(), local));
    }

    private boolean validCoordinatorDecision(int step) {
        if (!canSeal(step)) return false;
        var last = receipts.getLast();
        int offset = last.location.indexOf(COORDINATOR);
        if (offset < 1 || last.location.substring(0, offset).isBlank()) return false;
        var match = COORDINATOR_LINK.matcher(last.location.substring(offset + COORDINATOR.length()));
        if (!match.matches() || !match.group(1).equals(Integer.toString(step))) return false;
        var local = new ArrayList<>(receipts);
        local.set(local.size() - 1, new Receipt(last.check, revision, last.source, last.location.substring(0, offset)));
        if (local.stream().anyMatch(r -> r.location.contains(COORDINATOR))) return false;
        try {
            return last.equals(coordinatorReceipt(step, UUID.fromString(match.group(2)), match.group(3), local));
        } catch (IllegalArgumentException invalidRequest) {
            return false;
        }
    }

    private String digest(String prefix, String source, List<Receipt> local) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                field(out, prefix);
                field(out, source);
                field(out, revision);
                field(out, reply);
                field(out, quote);
                out.writeInt(local.size());
                for (var receipt : local) {
                    field(out, receipt.check.name());
                    field(out, receipt.revision);
                    field(out, receipt.source);
                    field(out, receipt.location);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void field(DataOutputStream out, String text) throws IOException {
        out.writeInt(text.length());
        out.writeChars(text);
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
            "如果|假如|倘若|等到|下次|尚未|还没|并没有|未能|没做完|没有完全|没有做完|"
            + "(?:未|没(?:有)?)(?:全部|完全|彻底|正式)?(?:完成|通过|解决|修复|修完|修好|查完|核完|覆盖|核实|核验|做完|写完|跑完|验证)|"
            + "(?:只|仅)(?:是|完成了?|做了?)?(?:提纲|立项|部分|一半)|先停在|暂时停|"
            + "仍需|还需|仍待|尚需|有待|待核|待修|拿不到|无法(?:完成|核验|获取|访问|继续)|"
            + "(?:未|没有)(?:全部|完全|彻底)(?:做好|写好|结束)|还剩[^。！？；，\\n]{0,20}(?:处|条|项|篇|个)|"
            + "(?:仍|还|尚)有[^。！？；，\\n]{0,24}(?:遗漏|缺口|问题|错误|失败|需|待)|"
            + "(?i:\\b(?:if|unless|incomplete|unfinished|pending|unresolved|partially|"
            + "(?:not|never)\\s+(?:(?:fully|completely|all)\\s+)?(?:yet|completed?|done|finish(?:ed)?|fixed|verified|passed)|"
            + "still\\s+(?:needs?|remains?|open|missing))\\b)");

    private static final Pattern QUOTED = Pattern.compile(
            "“[^”]*”|「[^」]*」|‘[^’]*’|\"[^\"]*\"|《[^》]*》|`[^`]*`|(?m:^\\h*>.*$)");
    private static final Pattern RESOLVED = Pattern.compile(
            "(?:无|没有|不存在|不再有|零)(?:任何)?(?:未解决|未完成|待核|待修)的?(?:事项|项|问题|意见|错误)");
    // A venue survey cannot attest the author's later submission or disclosure. Only exempt a
    // complete disclaimer about those duties. Missing policy checks must still veto reservation.
    private static final String AUTHOR_DUTIES = "(?:这些|上述|前述|全部|投稿前的)?(?:投稿|披露)?义务";
    private static final String NO_ATTESTATION = "尚未被?(?:声称|声明|宣称)";
    private static final String FULFILLED = "已(?:经)?(?:履行|完成)";
    private static final Pattern AUTHOR_DISCLAIMER = Pattern.compile(
            "(?:^|(?<=[。！？；，\\n]))\\h*(?:本轮|本报告|本次选刊)?(?:"
            + NO_ATTESTATION + "(?:人类)?作者" + FULFILLED + AUTHOR_DUTIES
            + "|" + AUTHOR_DUTIES + NO_ATTESTATION + "为?" + FULFILLED + ")\\h*(?=[。！？；，\\n]|$)");
    // A recommendation can explicitly rule out reliance on a shorter format. Keep the
    // format and clause boundaries narrow so policy gaps and conditional advice survive.
    private static final String SHORT_FORMAT = "(?:(?:研究|技术)?(?:短文|简报|短报|快报|短篇(?:论文|文章|通讯))"
            + "|(?i:(?:short|brief|rapid|research|technical)\\h+(?:note|communication|report|article|paper|letter)s?))";
    private static final Pattern EXCLUDED_FORMAT_LENGTH = Pattern.compile(
            "(?:^|(?<=[。！？；，,;\\n]))\\h*不以(?:尚未(?:核定|确认)篇幅(?:上限)?|篇幅(?:上限)?尚未(?:核定|确认))的\\h*"
            + SHORT_FORMAT + "\\h*(?:路线|稿型)为前提\\h*(?=[。！；!;]|$)");
    // Match an asserted count as a whole clause, not a goal such as “待核项清零后即可结束”.
    private static final Pattern CITATION_ZERO = Pattern.compile(
            "(?m)(?:^|(?<=[，,。；;、]))\\h*(?:(?:三类错误[及和与])?待核项|未解决实质性引用错误(?:三类)?)"
            + "\\h*(?:(?:已|均已|全部|已全部|均)?清零|(?:均为|为|[：:=])\\h*[0零])\\h*(?=$|[。；;，,！!])");
    private static final Pattern OPTIONAL_OFFICIAL = Pattern.compile(
            "(?:官方(?:核验|验证|检查)(?:尚未|未能|未)(?:执行|完成|进行)|"
            + "(?:尚未|未能|未)(?:执行|完成|进行)\\s*(?:Palomar\\s*)?官方(?:核验|验证|检查))");
    private static final String OPTIMIZATION_GAP = "需核实同刊估计达标或主线已讲透且无可执行改进";
    // An editorial risk may be explicitly distinguished from open mathematical work.
    // Keep adjacent qualifications visible, including a second issue in the same sentence.
    private static final Pattern DENIED_OPEN_ISSUE = Pattern.compile(
            "(?m)(?:^|(?<=[。,;:!?]))\\h*不构成(?:本题|本稿|本篇|本轮|本文|当前|主线)?"
            + "尚未(?:处理|解决|修复|完成)的(?:数学|证明|实质性)?(?:缺口|问题|漏洞|事项)\\h*(?=$|[。,;!])");
    // The estimate may miss the goal even after the main argument has been exhausted.
    // Only match the estimate clause. An unfinished proof elsewhere still vetoes the round.
    private static final Pattern MISSED_TARGET = Pattern.compile(
            "(?:^|[。,;:!?]|虽然?|但|本稿|本篇|本轮|当前)\\h*(?:的)?(?:同刊)?(?:录用(?:概率|率)?)?"
            + "(?:估计)?(?:区间)?(?:的)?(?:下界|下限)?(?:仍然?|依然)?(?:尚未|未能?|还没(?:有)?|没有)"
            + "(?:达标|(?:达到?|达成)\\h*(?:[0-9]{1,3}\\h*%\\h*的?)?(?:录用(?:概率|率)?)?目标(?:录用率)?)"
            + "(?=$|[\\s。,;:!?]|但|且|也|仍)");

    /** Both the main response and the local comparison must agree with a claimed target hit. */
    public static boolean reportsMissedTarget(String text) {
        return MISSED_TARGET.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("[*_~\\p{Cf}]", "")).find();
    }

    private static final Pattern OPEN_REVIEW = Pattern.compile(
            "(?:^|[，。；：]|仍|还|尚|但|却|仍然|本轮|最新审稿)有\\s*(?:[一二两三四五六七八九十几多0-9]+\\s*[条项个])?"
            + "(?:建设性的?(?:审稿)?(?:意见|建议)|(?:明显|实质|进一步)的?(?:提高|改进|提升)空间|(?:提高|改进|提升)空间)");
    private static final Pattern STOPPED_AUDIT = Pattern.compile(
            "先到这里|先停(?:在|下|一下)|(?:核|查|做)到一半|"
            + "(?:盲核|复核|核验|初核)(?:留到|留待|推迟到|等到|放到|尚未|未做|未开展|未进行)|"
            + "下一轮再(?:盲核|复核|核验|修复|继续)|(?:只|仅)完成了?初核");
    private static final String AUDIT = "(?:初核|盲核|复核|核验)(?:表格?|记录|结果|回执)?";
    private static final String NOT_REPEATED = "(?:未|没(?:有)?)(?:重跑|重做|重新(?:执行|进行|开展|跑|做))";
    private static final Pattern STALE_AUDIT = Pattern.compile(
            AUDIT + "\\h*(?:仍然?|继续|直接|仅)?(?:沿用|复用)了?(?:旧[稿版]|上一?[稿版轮]|前一[稿版轮])"
            + "(?!的?(?:模板|格式|样式))"
            + "|" + AUDIT + "\\h*(?:本版|本稿|本轮)?(?:仍|还)?" + NOT_REPEATED + "(?=\\s|[，。；！？,.!?;]|$)"
            + "|" + NOT_REPEATED + "(?:独立|全量|只读){0,3}" + AUDIT);

    private String completionConflict(int step, boolean independent) {
        String text = RESOLVED.matcher(reply.replaceAll("[*_~\\p{Cf}]", "")).replaceAll(" ");
        if (step == 2) {
            text = EXCLUDED_FORMAT_LENGTH.matcher(text).replaceAll(" ");
            text = AUTHOR_DISCLAIMER.matcher(text).replaceAll(" ");
        }
        if (step == 3) {
            if (uniqueCurrent(Check.TARGET) != null) {
                if (uniqueCurrent(Check.EXHAUSTED) != null || reportsMissedTarget(text)) return OPTIMIZATION_GAP;
            } else if (uniqueCurrent(Check.EXHAUSTED) != null) {
                text = MISSED_TARGET.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll(" ");
                text = DENIED_OPEN_ISSUE.matcher(text).replaceAll(" ");
            }
        }
        if (step == 4) text = OPTIONAL_OFFICIAL.matcher(text).replaceAll(" ");
        if (step == 6) text = CITATION_ZERO.matcher(text).replaceAll(" ");
        if (step == 5 && OPEN_REVIEW.matcher(text).find()) return "审稿仍有建设性意见或提高空间，须处理后复审";
        if (step == 6 && STALE_AUDIT.matcher(text).find()) return "回复表明核验沿用旧稿或未重做，请对本版重新完成全量初核和独立盲核";
        if (step == 6 && STOPPED_AUDIT.matcher(text).find()) return "核验中途停下，请继续全量初核、独立盲核和修复复核";
        if ((step == 4 || step == 6) && unresolved.isEmpty()) {
            return CompletionStatement.conflict(step, independent, reply, quote);
        }
        return CONTRADICTION.matcher(text).find() ? "回复仍含条件或未完成事项，请核对全文" : null;
    }

    // A later decision may reuse a single check from a round that otherwise needed more work.
    // Never choose one of several incompatible records just because it happens to come first.
    Receipt uniqueCurrent(Check check) {
        Receipt match = null;
        for (var receipt : receipts) {
            if (receipt.check != check) continue;
            if (match != null || !revision.equals(receipt.revision)) return null;
            match = receipt;
        }
        return match;
    }

    Receipt review() {
        return uniqueCurrent(Check.REVIEW);
    }

    boolean confirmedCollision() {
        return meaning == Meaning.COLLISION && reply.contains(quote)
                && quote.codePoints().anyMatch(Character::isLetter) && uniqueCurrent(Check.OVERLAP) != null;
    }

    private boolean hasQuote() {
        String directSpeech = QUOTED.matcher(reply).replaceAll("");
        String support = QUOTED.matcher(quote).replaceAll("");
        return reply.contains(quote) && support.codePoints().anyMatch(Character::isLetter)
                && directSpeech.contains(support);
    }

    /** A reviewed conclusion depends on its exact local receipts. Legacy conclusions use the text alone. */
    public boolean positiveConclusion(int step) {
        return positiveConclusion(step, false);
    }

    /** A blind reader reports its own completed audit. Only the coordinator can close all findings. */
    public boolean positiveIndependentConclusion(int step) {
        return positiveConclusion(step, true);
    }

    private boolean positiveConclusion(int step, boolean independent) {
        if (hasOpinion() || hasReviewDecision() || hasCoordinatorDecision()) return !independent && gaps(step).isEmpty();
        return meaning == Meaning.COMPLETE && unresolved.isEmpty() && hasQuote()
                && completionConflict(step, independent) == null;
    }

    /** Return actionable gaps for the next dispatch. Empty only when both gates pass. */
    public List<String> gaps(int step) {
        var gaps = new ArrayList<>(unresolved);
        if (hasCoordinatorDecision()) {
            if (!validCoordinatorDecision(step)) gaps.add("协调者判断与本轮答复或本版实物不符，请重新核对。");
        } else if (hasOpinion()) {
            if (!validOpinion(step)) gaps.add("独立模型复核回执与本版结论或凭据不符，请重新复核");
        } else if (hasReviewDecision()) {
            if (!validReviewDecision()) gaps.add("审稿结论与双方答复或同版补验不一致，请复核。");
            else if (step == 6) gaps.add("已完成本版补审，请继续核验引用。");
            else if (step != 5) gaps.add("审稿结论不能用于其他步骤。");
        } else if (meaning != Meaning.COMPLETE || !hasQuote()) {
            gaps.add("主任务尚无明确完成结论及原句");
        } else if (unresolved.isEmpty()) {
            // Only legacy completion claims need the fallback. A pending round already
            // carries explicit gaps. Do not turn its progress summary into more findings.
            String conflict = completionConflict(step, false);
            if (conflict != null) gaps.add(conflict);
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
            gaps.add(OPTIMIZATION_GAP);
        }
        if (step == 6 && verified.containsKey(Check.INITIAL) && verified.containsKey(Check.BLIND)) {
            Receipt first = verified.get(Check.INITIAL);
            Receipt blind = verified.get(Check.BLIND);
            if (!first.independentOf(blind)) {
                gaps.add("请核对盲核会话和表格的独立性");
            }
        }
        return List.copyOf(gaps);
    }
}
