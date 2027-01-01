package com.xenoamess.cyan_potion.laevateinn.references;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;

import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Step 6 evidence reconciliation under REFERENCE_AUDIT.md v1.0. The local verifier supplies the
 * independently inventoried frozen files, isolated-session metadata and verified evidence links.
 * Never deserialize a model's report as any of these inputs. This class neither reads a remote
 * source nor attests that it supports a mathematical claim.
 */
public final class ReferenceAudit {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private static final Pattern ISSUE_ID = Pattern.compile("[RC][0-9]{1,9}(?:#[0-9]{1,9})?");

    private ReferenceAudit() { }

    /** A fresh round per full audit. The manifest covers the source commit and all delivered files. */
    public record Freeze(String paperId, String revision, String round, String manifestSha256) {}

    /** List every supplied DOI separately. A missing bibliography entry still has an R identifier. */
    public record Reference(String id, boolean present, List<String> dois, String separateReadingBasis) {
        public Reference { dois = List.copyOf(dois); }
    }

    /** Every mathematical citation is also substantive. */
    public enum Use { NAVIGATION, SUBSTANTIVE, MATHEMATICAL }

    /** One location, claim and source, including placeholders for missing citations. */
    public record Citation(String id, String location, String claim, String reference, Use use) {}

    /** The seven counts have different denominators. */
    public enum Metric {
        AUTHENTICITY("书目真实性"), METADATA("书目信息"), DOI("所给 DOI"), CORRESPONDENCE("引文双向对应"),
        ORIGINAL_TEXT("实质性引用原文"), MATHEMATICS("数学假设与结论"), CORRECTIONS("撤稿及勘误");

        private final String label;
        Metric(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** Prior issue IDs must have a new recheck even for removed or merged entries. */
    public record Inventory(Freeze freeze, boolean complete, List<Reference> references,
                            List<Citation> citations, Map<Metric, String> notApplicable, Set<String> priorIssues) {
        public Inventory {
            references = List.copyOf(references);
            citations = List.copyOf(citations);
            notApplicable = Map.copyOf(notApplicable);
            priorIssues = Set.copyOf(priorIssues);
        }
    }

    /** The subject is an R or C ID. DOI checks use R001#1, R001#2, etc. in manuscript order. */
    public record Cell(Metric metric, String subject) {
        @Override public String toString() { return subject + " · " + metric; }
    }

    /** A pending source is never a pass. */
    public enum Verdict { PASS, PENDING, FAIL }

    /** SHA-256 of a retained local evidence record and the exact location within that record. */
    public record Finding(Verdict verdict, String evidenceSha256, String locator) {
        private boolean documented(Set<String> summaries) {
            return verdict != null && digest(evidenceSha256) && !summaries.contains(evidenceSha256) && present(locator);
        }
    }

    /** Each category requires an explicit inventory, including an empty set when verified clear. */
    public enum Fault {
        UNDISCLOSED_SECONDARY("未披露二手转引"), FABRICATION_OR_ATTRIBUTION("虚构文献及错误归属"),
        SUBSTANTIVE_ERROR("实质性引用错误");

        private final String label;
        Fault(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /**
     * Session, visibility and timestamps are observed by the orchestrator, never self-declared.
     * A reviewer who can open several sessions must retain one opaque reviewerId across those sessions.
     * Do not use a person's name, account or an access credential.
     */
    public record Table(Freeze freeze, String session, String tableSha256, Instant started, Instant submitted,
                        boolean blindReadOnly, Map<Cell, Finding> findings, Map<Fault, Set<String>> faults,
                        List<String> pending, String reviewerId) {
        /** Existing isolated-agent calls use the session as their one-to-one reviewer identifier. */
        public Table(Freeze freeze, String session, String tableSha256, Instant started, Instant submitted,
                     boolean blindReadOnly, Map<Cell, Finding> findings, Map<Fault, Set<String>> faults,
                     List<String> pending) {
            this(freeze, session, tableSha256, started, submitted, blindReadOnly, findings, faults, pending, session);
        }

        public Table {
            findings = Map.copyOf(findings);
            var copy = new EnumMap<Fault, Set<String>>(Fault.class);
            faults.forEach((kind, ids) -> copy.put(kind, Set.copyOf(ids)));
            faults = Map.copyOf(copy);
            pending = List.copyOf(pending);
        }
    }

    /** An issue can span several positions after the manuscript changes. */
    public record Recheck(String id, String now) { }

    /** A comparison refers to the two exact sealed tables, not just to their shared manuscript. */
    public record Comparison(Freeze freeze, String session, String recordSha256, Instant completed,
                             String initialSha256, String blindSha256, Map<Cell, Finding> rulings,
                             Map<String, Finding> issueRechecks, List<String> pending,
                             Map<Recheck, Finding> additionalRechecks) {
        public Comparison(Freeze freeze, String session, String recordSha256, Instant completed,
                          String initialSha256, String blindSha256, Map<Cell, Finding> rulings,
                          Map<String, Finding> issueRechecks, List<String> pending) {
            this(freeze, session, recordSha256, completed, initialSha256, blindSha256, rulings,
                    issueRechecks, pending, Map.of());
        }

        public Comparison {
            rulings = Map.copyOf(rulings);
            issueRechecks = Map.copyOf(issueRechecks);
            pending = List.copyOf(pending);
            additionalRechecks = Map.copyOf(additionalRechecks);
        }
    }

    /** Unknown denominators and missing evidence remain distinct from justified 0/0. */
    public record Rate(int passed, int counted, boolean denominatorKnown, String basis,
                       Set<String> failed, Set<String> pending) {
        public Rate {
            failed = Set.copyOf(failed);
            pending = Set.copyOf(pending);
        }

        /** Acceptance uses integers only. */
        public boolean complete() {
            return denominatorKnown && passed == counted && (counted != 0 || present(basis));
        }

        /** Display a percentage without rounding partial coverage to 100%. */
        public String summary() {
            if (!denominatorKnown) {
                // A partial inventory can already identify broken links. Never quote manuscript keys.
                if (failed.isEmpty() || !failed.stream().allMatch(id -> ISSUE_ID.matcher(id).matches())) {
                    return reportText("待核定");
                }
                var shown = failed.stream().sorted(Comparator.comparingInt(String::length)
                        .thenComparing(Comparator.naturalOrder())).limit(6).toList();
                return reportText("待核定，已知缺项 ") + String.join(reportText("、"), shown)
                        + (failed.size() > shown.size() ? reportText(" 等 ") + failed.size() + reportText(" 项") : "");
            }
            if (counted == 0) return complete() ? reportText("不适用（0/0） ") + basis : reportText("0/0 缺少依据");
            return passed + "/" + counted + reportText("（") + 100L * passed / counted + reportText("%）");
        }
    }

    /**
     * Gaps and receipts are ready to attach to a separately assessed main-task reply.
     * Open faults list confirmed IDs, even if other disputes in that category are pending.
     * A missing category is unknown. Only an explicitly empty category is clear.
     */
    public record Result(Verdict verdict, Map<Metric, Rate> rates, Map<Fault, Set<String>> openFaults,
                         List<String> gaps, List<Receipt> receipts) {
        public Result {
            rates = Map.copyOf(rates);
            var copy = new EnumMap<Fault, Set<String>>(Fault.class);
            openFaults.forEach((kind, ids) -> copy.put(kind, Set.copyOf(ids)));
            openFaults = Map.copyOf(copy);
            gaps = List.copyOf(gaps);
            receipts = List.copyOf(receipts);
        }

        /** Only a complete audit provides all step 6 receipts. */
        public boolean passed() { return verdict == Verdict.PASS; }
    }

    /**
     * Recompute both coverage and agreement against the current freeze. Missing tables and comparison
     * may be null. Supply independently obtained FINAL_FILES, COMMIT and RECHECKED receipts only.
     * RECHECKED covers downstream proof/review impact, including any explicit skips kept on file.
     */
    public static Result verify(Inventory inventory, Table initial, Table blind, Comparison comparison,
                                List<Receipt> localChecks) {
        var gaps = new LinkedHashSet<String>();
        var rates = new EnumMap<Metric, Rate>(Metric.class);
        var faults = new EnumMap<Fault, Set<String>>(Fault.class);
        var receipts = new ArrayList<Receipt>();
        Freeze freeze = inventory == null ? null : inventory.freeze;
        if (freeze == null || !present(freeze.paperId) || !present(freeze.revision)
                || !present(freeze.round) || !digest(freeze.manifestSha256)) {
            return new Result(Verdict.PENDING, rates, faults, List.of("缺少完整的本篇冻结清单与版本"), receipts);
        }
        var cells = enumerate(inventory, gaps);
        boolean known = gaps.isEmpty() && inventory.complete;
        if (!known) gaps.add("全量清单与分母尚未核定");
        var broken = new HashSet<String>();
        var cited = new HashSet<String>();
        for (Citation c : inventory.citations) cited.add(c.reference);
        for (Reference r : inventory.references) {
            if (!r.present || !cited.contains(r.id) && !present(r.separateReadingBasis)) {
                gaps.add(r.id + " · 缺失条目或无合规用途");
                broken.add(r.id);
            }
        }
        // A placeholder counts as an R, but a citation cannot locate an actual entry there.
        // Keep each affected C pending separately from the single failed bibliography row.
        var unlinked = new HashSet<String>();
        for (Citation c : inventory.citations) {
            if (broken.contains(c.reference)) unlinked.add(c.id);
        }
        // A table, inventory or comparison is an audit output, not a source for its own decisions.
        var summaries = new HashSet<String>();
        summaries.add(freeze.manifestSha256);
        if (initial != null) summaries.add(initial.tableSha256);
        if (blind != null) summaries.add(blind.tableSha256);
        if (comparison != null) summaries.add(comparison.recordSha256);
        boolean first = accepts(initial, freeze, cells, summaries, "初核", gaps);
        boolean second = accepts(blind, freeze, cells, summaries, "盲核", gaps);
        boolean independent = first && second && blind.blindReadOnly
                && !sameIdentifier(initial.session, blind.session)
                && !sameIdentifier(initial.reviewerId, blind.reviewerId)
                && !initial.tableSha256.equals(blind.tableSha256)
                && !blind.started.isBefore(initial.submitted);
        if (!independent) gaps.add("需要初核交表后由另一位复核人在独立只读会话完成同版全量盲核");
        boolean aligned = independent && comparison != null && freeze.equals(comparison.freeze)
                && initial.tableSha256.equals(comparison.initialSha256)
                && blind.tableSha256.equals(comparison.blindSha256)
                && sessionId(comparison.session) && digest(comparison.recordSha256)
                && !comparison.recordSha256.equals(initial.tableSha256)
                && !comparison.recordSha256.equals(blind.tableSha256)
                && !comparison.recordSha256.equals(freeze.manifestSha256)
                && comparison.completed != null && !comparison.completed.isBefore(blind.submitted);
        if (!aligned) gaps.add("缺少与本轮两份核验表对应的裁定记录");
        if (known && first && complete(initial, cells, summaries)) {
            receipts.add(receipt(Check.INITIAL, freeze, initial.session, initial.tableSha256));
        }
        if (known && independent && complete(blind, cells, summaries)) {
            receipts.add(receipt(Check.BLIND, freeze, blind.session, blind.tableSha256));
        }

        var disputes = new HashSet<Cell>();
        boolean failed = false;
        for (Metric metric : Metric.values()) {
            var pending = new LinkedHashSet<String>();
            var errors = new LinkedHashSet<String>();
            int passed = 0;
            for (Cell cell : cells) {
                if (cell.metric != metric) continue;
                Finding a = first ? initial.findings.get(cell) : null;
                Finding b = independent ? blind.findings.get(cell) : null;
                Verdict outcome = Verdict.PENDING;
                if (a != null && b != null && a.documented(summaries) && b.documented(summaries)) {
                    if (a.verdict == b.verdict) outcome = a.verdict;
                    else if (a.verdict == Verdict.PENDING || b.verdict == Verdict.PENDING) {
                        // A ruling on a disagreement cannot substitute for a missing independent source check.
                        if (a.verdict == Verdict.FAIL || b.verdict == Verdict.FAIL) outcome = Verdict.FAIL;
                    } else {
                        disputes.add(cell);
                        Finding ruling = aligned ? comparison.rulings.get(cell) : null;
                        if (ruling != null && ruling.documented(summaries)) outcome = ruling.verdict;
                        else gaps.add(cell.subject + " · " + metric + " 缺少原文裁定");
                    }
                } else if ((a != null && a.documented(summaries) && a.verdict == Verdict.FAIL)
                        || (b != null && b.documented(summaries) && b.verdict == Verdict.FAIL)) {
                    outcome = Verdict.FAIL;
                }
                if (metric == Metric.CORRESPONDENCE) {
                    if (broken.contains(cell.subject)) outcome = Verdict.FAIL;
                    else if (outcome == Verdict.PASS && unlinked.contains(cell.subject)) outcome = Verdict.PENDING;
                }
                switch (outcome) {
                    case PASS -> passed++;
                    case FAIL -> errors.add(cell.subject);
                    case PENDING -> pending.add(cell.subject);
                }
            }
            var rate = new Rate(passed, passed + errors.size() + pending.size(), known,
                    inventory.notApplicable.getOrDefault(metric, ""), errors, pending);
            rates.put(metric, rate);
            if (!errors.isEmpty()) gaps.add(metric + " 未通过 " + errors);
            if (!pending.isEmpty()) gaps.add(metric + " 待核 " + pending);
            if (known && rate.counted == 0 && !rate.complete()) gaps.add(metric + " 缺少不适用依据");
            if (rate.counted > 0 && inventory.notApplicable.containsKey(metric)) gaps.add(metric + " 错列为不适用");
            failed |= !errors.isEmpty();
        }
        if (independent) {
            failed |= checkIssues(inventory, initial, blind, aligned ? comparison : null, summaries, faults, gaps);
        }
        if (aligned) {
            if (!disputes.equals(comparison.rulings.keySet())) gaps.add("裁定范围与两表分歧不符");
            for (String item : comparison.pending) gaps.add("裁定待核 · " + item);
            if (gaps.isEmpty()) {
                for (Check check : List.of(Check.ALIGNED, Check.METRICS, Check.ZERO_ERRORS)) {
                    receipts.add(receipt(check, freeze, comparison.session, comparison.recordSha256));
                }
            }
        }
        // The manifest itself can identify the frozen delivery. Review forms and arbitration records
        // cannot substitute for a final file check, a verified commit or a downstream recheck.
        var auditOutputs = new HashSet<>(summaries);
        auditOutputs.remove(freeze.manifestSha256);
        if (localChecks == null) localChecks = List.of();
        for (Check check : List.of(Check.FINAL_FILES, Check.COMMIT, Check.RECHECKED)) {
            var matches = localChecks.stream().filter(r -> r.check() == check).toList();
            if (matches.size() != 1 || !matches.getFirst().revision().equals(freeze.revision)) {
                gaps.add("缺少唯一同版回执 · " + check.description());
                continue;
            }
            var local = matches.getFirst();
            String reference = local.location().strip().toLowerCase(Locale.ROOT);
            if (reference.startsWith("sha256:")) reference = reference.substring(7).strip();
            if (!present(local.source()) || !present(local.location()) || auditOutputs.contains(reference)) {
                gaps.add("需提供核验表和裁定记录以外的本机证据 · " + check.description());
            } else receipts.add(local);
        }
        Verdict verdict = failed ? Verdict.FAIL : gaps.isEmpty() ? Verdict.PASS : Verdict.PENDING;
        return new Result(verdict, rates, faults, List.copyOf(gaps), receipts);
    }

    private static Set<Cell> enumerate(Inventory inventory, Set<String> gaps) {
        var cells = new LinkedHashSet<Cell>();
        var refs = new HashSet<String>();
        for (Reference r : inventory.references) {
            if (!present(r.id) || !r.id.matches("R[0-9]+") || !refs.add(r.id)) {
                gaps.add("书目 R 编号不合法或重复");
                continue;
            }
            cells.add(new Cell(Metric.AUTHENTICITY, r.id));
            cells.add(new Cell(Metric.METADATA, r.id));
            cells.add(new Cell(Metric.CORRESPONDENCE, r.id));
            cells.add(new Cell(Metric.CORRECTIONS, r.id));
            for (int i = 0; i < r.dois.size(); i++) {
                cells.add(new Cell(Metric.DOI, r.id + "#" + (i + 1)));
                if (!present(r.dois.get(i))) gaps.add(r.id + " · 所给 DOI 清单不全");
            }
        }
        var ids = new HashSet<String>();
        var seen = new HashSet<List<String>>();
        for (Citation c : inventory.citations) {
            if (!present(c.id) || !c.id.matches("C[0-9]+") || !ids.add(c.id)) {
                gaps.add("引用 C 编号不合法或重复");
                continue;
            }
            cells.add(new Cell(Metric.CORRESPONDENCE, c.id));
            if (c.use != Use.NAVIGATION) cells.add(new Cell(Metric.ORIGINAL_TEXT, c.id));
            if (c.use == Use.MATHEMATICAL) cells.add(new Cell(Metric.MATHEMATICS, c.id));
            if (c.use == null || !present(c.location) || !present(c.claim) || !refs.contains(c.reference)) {
                gaps.add(c.id + " · 缺少位置、主张、来源或分类");
            } else if (!seen.add(List.of(c.location, c.claim, c.reference))) {
                gaps.add(c.id + " · 位置、主张和来源重复");
            }
        }
        return cells;
    }

    private static boolean complete(Table table, Set<Cell> cells, Set<String> summaries) {
        return table.pending.isEmpty() && table.findings.keySet().equals(cells)
                && table.findings.values().stream().allMatch(f -> f.verdict != Verdict.PENDING && f.documented(summaries))
                && table.faults.size() == Fault.values().length;
    }

    private static boolean accepts(Table table, Freeze freeze, Set<Cell> cells, Set<String> summaries,
                                   String stage, Set<String> gaps) {
        if (table == null || !freeze.equals(table.freeze) || !sessionId(table.session)
                || !sessionId(table.reviewerId) || !digest(table.tableSha256)
                || table.tableSha256.equals(freeze.manifestSha256)
                || table.started == null || table.submitted == null || table.submitted.isBefore(table.started)) {
            gaps.add(stage + " · 缺少同一冻结版本和轮次的有效核验表");
            return false;
        }
        for (String item : table.pending) gaps.add(stage + "待核 · " + item);
        for (Cell cell : table.findings.keySet()) {
            if (!cells.contains(cell)) gaps.add(stage + " · 清单外项目 " + cell);
        }
        for (Cell cell : cells) {
            Finding finding = table.findings.get(cell);
            if (finding == null || !finding.documented(summaries)) gaps.add(stage + " · 缺少逐项证据 " + cell);
        }
        for (Fault fault : Fault.values()) {
            if (!table.faults.containsKey(fault)) gaps.add(stage + " · 问题数未查清 " + fault);
        }
        return true;
    }

    private static boolean checkIssues(Inventory inventory, Table initial, Table blind, Comparison comparison,
                                       Set<String> summaries, Map<Fault, Set<String>> faults, Set<String> gaps) {
        boolean failed = false;
        var required = new HashSet<>(inventory.priorIssues);
        for (Fault kind : Fault.values()) {
            var first = initial.faults.getOrDefault(kind, Set.of());
            var second = blind.faults.getOrDefault(kind, Set.of());
            var disputed = new LinkedHashSet<>(first);
            disputed.addAll(second);
            var confirmed = new LinkedHashSet<>(first);
            confirmed.retainAll(second);
            if (!confirmed.isEmpty()) {
                gaps.add(kind + " · 双方确认仍未修正 " + confirmed);
                failed = true;
            }
            if (comparison == null) {
                // Two independently confirmed errors remain failures even before reconciliation.
                if (!confirmed.isEmpty()) faults.put(kind, confirmed);
                continue;
            }
            disputed.removeAll(confirmed);
            required.addAll(disputed);
            boolean known = initial.faults.containsKey(kind) && blind.faults.containsKey(kind);
            for (String id : disputed) {
                Finding finding = comparison.issueRechecks.get(id);
                if (finding == null || !finding.documented(summaries) || finding.verdict == Verdict.PENDING) known = false;
                else if (finding.verdict == Verdict.FAIL) confirmed.add(id);
            }
            // Partial arbitration must retain both agreed errors and already rejected challenges.
            if (known || !confirmed.isEmpty()) faults.put(kind, confirmed);
        }
        if (comparison == null) return failed;
        if (!required.equals(comparison.issueRechecks.keySet())) gaps.add("旧问题与本轮分歧未逐项对应复查");
        for (String id : required) {
            failed |= failedRecheck(id, comparison.issueRechecks.get(id), summaries, gaps);
        }
        for (var entry : comparison.additionalRechecks.entrySet()) {
            var target = entry.getKey();
            if (!inventory.priorIssues.contains(target.id)
                    || !initial.findings.containsKey(new Cell(Metric.CORRESPONDENCE, target.now))) {
                gaps.add("拆分复查须对应旧问题和本版书目或引文");
            }
            failed |= failedRecheck(target.id + " → " + target.now, entry.getValue(), summaries, gaps);
        }
        return failed;
    }

    private static boolean failedRecheck(String id, Finding finding, Set<String> summaries, Set<String> gaps) {
        if (!present(id) || finding == null || !finding.documented(summaries) || finding.verdict == Verdict.PENDING) {
            gaps.add("问题 " + id + " · 缺少本版复查证据");
        } else if (finding.verdict == Verdict.FAIL) {
            gaps.add("问题 " + id + " · 仍未解决");
            return true;
        }
        return false;
    }

    private static Receipt receipt(Check check, Freeze freeze, String session, String sha256) {
        return new Receipt(check, freeze.revision, session, "sha256:" + sha256);
    }

    private static boolean sameIdentifier(String first, String second) {
        return identifier(first).equalsIgnoreCase(identifier(second));
    }

    private static String identifier(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("[\\p{Z}\\s]", "");
    }

    private static boolean sessionId(String value) {
        return present(value) && value.equals(value.strip()) && !Character.isSpaceChar(value.codePointAt(0))
                && !Character.isSpaceChar(value.codePointBefore(value.length()))
                && value.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT);
    }

    private static boolean digest(String value) {
        return value != null && SHA256.matcher(value).matches();
    }

    private static boolean present(String value) {
        return value != null && value.codePoints().anyMatch(c -> !Character.isWhitespace(c)
                && !Character.isSpaceChar(c) && !Character.isISOControl(c) && Character.getType(c) != Character.FORMAT);
    }
}
