package com.xenoamess.cyan_potion.laevateinn.claims;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimForm.Entry;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimLocator.Candidate;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.claims.ClaimStore.digest;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Player annotations and separate research candidates for an immutable edition. Issues no verification receipts. */
public final class ClaimDesk {
    private static final String PDF = "导入的 PDF 没有可核对的稿源。请在研究笔记中保存英文正文，再清点结论。";
    private static final String PRIOR_UNAVAILABLE = "上一版清单无法核对。已保留旧文件，本版不自动分配编号或对照差异，请手动核对。";
    private static final String GUIDE = """
            # 编号｜行号｜英文结论｜前提｜依赖编号｜证据位置｜Lean 声明名
            # 从正文第 1 行起计，按全角竖线分栏。依赖用逗号分隔。缺项可留空，无前提请写「无」。
            # 同一结论出现多处时，用逗号列出所有行号（如 2,7,23），共用一行和一个编号。
            # 对照同版登记表时，请按登记顺序用全角分号「；」分隔多条前提，文字差异会另行提示。
            # 示例  C1｜1｜Every finite tree with at least two vertices has a leaf.｜n ≥ 2｜｜Proof 1｜Tree.hasLeaf
            # 候选行可能被截短或漏检。请补齐全文、删掉误报，跨版沿用同一结论的编号。保留首行。
            """;

    private ClaimDesk() { }

    private static final String APPROVAL = "# 全文核定=是 ";
    private static final String GENERATION = "approval-v2:";
    private static final String APPROVED_CANDIDATE = GENERATION + "candidate:";
    private static final String AUTOMATIC = "auto:";
    private static final String EXCLUDED = "# 已核对误报行=";
    private static final int MAX_LOCATIONS = 4096;
    private static final Pattern PROOF_LINE = Pattern.compile("正文第 ([1-9][0-9]{0,9}) 行");
    private static final String CANDIDATES = "claim-candidates";
    private static final String CANDIDATES_CHANGED = "论文库、稿件或待审候选已变化，请重新打开核对。";
    private static final String CHANGED = "工作稿与本版存档不符，请先核对英文正文并重新打开最新稿件。";
    private static final String REVISED = "本版未沿用旧稿核定或证明结果。请逐项核对现有 Lean 文件与本版英文结论，重新核定并在本机重放。";

    /** Rows may supply inventory input only. These are never replay receipts. */
    public record Row(String id, List<Integer> lines, String statement, String premises, String evidence,
                      String target, @JsonIgnore List<String> dependencies) {
        // Keep the historical Review digest. The pinned claims.json carries the dependency edges.
        public Row {
            lines = List.copyOf(lines);
            dependencies = List.copyOf(dependencies);
        }
        public Row(String id, List<Integer> lines, String statement, String premises, String evidence, String target) {
            this(id, lines, statement, premises, evidence, target, List.of());
        }
        @Override public String toString() { return "ClaimDesk.Row"; }
    }

    public record Review(String challengeSha256, List<Row> rows, List<Integer> excluded,
                         @JsonInclude(JsonInclude.Include.NON_EMPTY) String exceptionsDigest,
                         @JsonInclude(JsonInclude.Include.NON_EMPTY) String approvalSha256) {
        public Review {
            rows = List.copyOf(rows);
            excluded = List.copyOf(excluded);
        }
    }

    private static String challenge(Notebook notebook, String id) throws IOException {
        var file = notebook.store().readEvidence(id, "lean/Challenge.lean", Formalization.readBudget());
        if (file.isEmpty()) return "";
        String source = UTF_8.newDecoder().decode(ByteBuffer.wrap(file.get())).toString();
        return source.isBlank() ? "" : digest(source);
    }

    /** Candidate evidence can invalidate coverage, never replace annotations or confer human approval. */
    public static void propose(Notebook notebook, String id, int edition, Path profile, List<Row> rows)
            throws IOException {
        var scope = CandidateScope.of(notebook);
        var page = editable(notebook, id, edition, new ClaimStore(profile));
        if (rows.isEmpty()) return;
        String text = page.saved() ? "" : candidateRows(page, rows);
        ClaimDeskFindings.observe(profile, page.key, page.lines, rows);
        if (page.saved()) return;
        byte[] bytes = text.getBytes(UTF_8);
        ProfileFiles.updateFormalization(profile.toAbsolutePath().normalize(), CANDIDATES, scope.name(page), current -> {
            scope.check();
            return bytes;
        });
        scope.check();
    }

    /** Save an inert proposal in this paper's Git history. Never enable files or grant approval here. */
    public static boolean proposeProof(Notebook notebook, String id, int edition, Path profile,
                                       List<Row> rows, ProofDraft draft) throws IOException {
        var page = editable(notebook, id, edition, new ClaimStore(profile));
        if (reviewed(notebook, id, edition, profile).isPresent()) return false;
        if (!rows.stream().map(Row::target).toList()
                .equals(draft.declarations().stream().map(ProofDraft.Declaration::target).toList()))
            throw new IllegalArgumentException("证明候选与目标列表不一致。");
        byte[] bytes = ClaimDeskDraft.declarations(page.key, candidateRows(page, rows), draft);
        ClaimDeskFindings.observe(profile, page.key, page.lines, rows);
        return stageProof(notebook, profile, page, bytes);
    }

    /** Save both untrusted modules in Git without installing them or granting approval. */
    public static boolean proposeProofSources(Notebook notebook, String id, int edition, Path profile,
                                              List<Row> rows, String challenge, String solution) throws IOException {
        var page = editable(notebook, id, edition, new ClaimStore(profile));
        if (reviewed(notebook, id, edition, profile).isPresent()) return false;
        rows = List.copyOf(rows);
        byte[] bytes = ClaimDeskDraft.sources(page.key, candidateRows(page, rows), challenge, solution);
        ClaimDeskDraft.parse(notebook, profile, id, edition, page.key, page.lines, bytes);
        ClaimDeskFindings.observe(profile, page.key, page.lines, rows);
        return stageProof(notebook, profile, page, bytes);
    }

    private static boolean stageProof(Notebook notebook, Path profile, Page page, byte[] bytes) throws IOException {
        ClaimDeskDraft.stage(notebook, profile, page.id, page.edition, page.key, bytes, page.record);
        var proposal = ClaimDeskDraft.read(notebook, profile, page.id, page.edition, page.key, page.lines)
                .orElseThrow(IOException::new);
        return proposal.state() == ClaimDeskDraft.State.READY;
    }

    private static String candidateRows(Page page, List<Row> rows) {
        var entries = rows.stream().map(row -> new Entry(row.id(), row.lines(), row.statement(), row.premises(),
                row.dependencies(), row.evidence(), row.target())).toList();
        String text = ClaimForm.format(entries);
        if (!ClaimForm.parse(text, page.lines).equals(entries))
            throw new IllegalArgumentException("候选清单格式无效");
        return text;
    }

    private static List<Row> restoreRows(List<Entry> entries) {
        return entries.stream().map(e -> new Row(e.id(), e.lines(), e.statement(), e.premises(),
                e.evidence(), e.lean(), e.dependencies())).toList();
    }

    /** A shelved paper retains its approved inventory. All editing paths still require live notes. */
    public static Optional<Review> reviewed(Notebook notebook, String id, int edition, Path profile) throws IOException {
        var store = new ClaimStore(profile);
        var page = latest(notebook, id, edition, store, false);
        if (!page.saved() || !matchesWorkingCopy(notebook, page)) return Optional.empty();
        String sha = challenge(notebook, id);
        if (approvalToken(notebook, profile, page, sha).isEmpty()) return Optional.empty();
        var review = approval(page, sha, profile);
        return review.isPresent() && !page.record.equals(store.read(id, edition)) ? Optional.empty() : review;
    }

    /** A locally installed proposal is inventory input, independent of any player's approval. */
    public static boolean automatic(Review review) {
        return review.approvalSha256() != null && review.approvalSha256().startsWith(AUTOMATIC);
    }

    /** Install or resume only the exact complete proposal staged here. Never create a player record. */
    public static Optional<Review> activateAutomatic(Notebook notebook, String id, int edition, Path profile)
            throws IOException {
        return automatic(notebook, id, edition, profile, ProofAccess.INSTALL, null);
    }

    /** Finish the exact Git installation interrupted before its journal was finalized.
     * Never activate a different proposal, begin a fresh install or touch manual work here. */
    public static boolean resumeAutomatic(Notebook notebook, String id, int edition, Path profile)
            throws IOException {
        var pending = ClaimDeskDraft.interruptedAutomatic(notebook, profile, id, edition);
        return pending.isEmpty() || automatic(notebook, id, edition, profile, ProofAccess.INSTALL, pending.get()).isPresent();
    }

    /** A prior machine-owned edition is safe to leave in place while drafting. It never proves the new text. */
    public static boolean earlierAutomaticInputs(Notebook notebook, String id, int edition, Path profile) throws IOException {
        return edition > 1 && new ClaimStore(profile).read(id, edition).isEmpty()
                && ClaimDeskDraft.earlierInputs(notebook, profile, id, edition);
    }

    /** Read an installed automatic proposal without enabling or repairing files. */
    public static Optional<Review> automatic(Notebook notebook, String id, int edition, Path profile)
            throws IOException {
        return automatic(notebook, id, edition, profile, ProofAccess.READ, null);
    }

    /** Read-only input for a fresh local check of a previously passed, relocated edition. */
    public static Optional<Review> archivedProof(Notebook notebook, String id, int edition, Path profile)
            throws IOException {
        return automatic(notebook, id, edition, profile, ProofAccess.ARCHIVED, null);
    }

    private enum ProofAccess { READ, INSTALL, ARCHIVED }

    private static Optional<Review> automatic(Notebook notebook, String id, int edition, Path profile,
                                              ProofAccess access, String pendingToken) throws IOException {
        if (edition < 1 || notebook.store().open(id).versions().size() != edition
                || notebook.kind(id) == Notebook.Kind.IMPORTED) return Optional.empty();
        var page = load(notebook, id, edition, new ClaimStore(profile));
        if (page.saved() || !matchesWorkingCopy(notebook, page)) return Optional.empty();
        var candidate = ClaimDeskDraft.read(notebook, profile, id, edition, page.key, page.lines);
        if (candidate.isEmpty()) return Optional.empty();
        var draft = candidate.get();
        if (pendingToken != null && !pendingToken.equals(draft.token())) return Optional.empty();
        var rows = draft.rows();
        if (rows.isEmpty() || rows.stream().anyMatch(e -> e.premises().isBlank() || e.evidence().isBlank()
                || e.lean().isBlank())) return Optional.empty();
        var body = notebook.draft(id, edition).orElseThrow(IOException::new).body().lines().toList();
        if (!ClaimDeskFindings.allExcerptsPresent(rows, body)) return Optional.empty();
        if (access == ProofAccess.INSTALL && draft.state() == ClaimDeskDraft.State.READY && notebook.kind(id) == Notebook.Kind.NOTES
                && draft.installAutomatic(notebook, id, edition)) {
            draft.finishAutomatic(notebook, id, edition);
            return automatic(notebook, id, edition, profile)
                    .filter(r -> r.approvalSha256().equals(AUTOMATIC + draft.token()));
        }
        boolean available = access == ProofAccess.ARCHIVED
                ? draft.archivedCopy(notebook, id, edition) : draft.automatic(notebook, id, edition);
        if (!available || !matchesWorkingCopy(notebook, page)) return Optional.empty();
        return Optional.of(new Review(draft.challenge(), restoreRows(rows), List.of(), "", AUTOMATIC + draft.token()));
    }

    // Keep the candidate digest inside the signed-off generation, independently of the original
    // activation path. Existing generations and hand-written declarations have no such field.
    private static Optional<String> approvalToken(Notebook notebook, Path profile, Page page, String sha)
            throws IOException {
        String token = "";
        if (page.record.startsWith(APPROVED_CANDIDATE, 65)
                && page.record.lines().skip(2).findFirst().orElse("").equals(APPROVAL + sha)) {
            int start = 65 + APPROVED_CANDIDATE.length();
            int end = page.record.indexOf(':', start);
            if (end - start != 64) return Optional.empty();
            token = page.record.substring(start, end);
        }
        return ClaimDeskDraft.approvalToken(notebook, profile, page.id, page.edition, page.lines, sha, token);
    }

    private static Optional<Review> approval(Page page, String challenge, Path profile) throws IOException {
        if (challenge.isEmpty() || !page.record.lines().skip(2).findFirst().orElse("").equals(APPROVAL + challenge))
            return Optional.empty();
        var rows = restoreRows(page.entries);
        var excluded = page.unmarked();
        if (!page.record.lines().skip(3).findFirst().orElse("").equals(exclusions(excluded))) return Optional.empty();
        // Bind each new approval to its unique save, even if the rows were restored verbatim.
        // Older records keep their original serialized Review until the player saves again.
        String generation = page.record.startsWith(GENERATION, 65) ? page.record.substring(0, 64) : "";
        return ClaimDeskFindings.read(profile, page.key, page.lines).approved(page.entries, page.record)
                .map(decision -> new Review(challenge, rows, excluded, decision, generation));
    }

    private static String exclusions(List<Integer> lines) {
        return EXCLUDED + lines.stream().map(Object::toString).collect(Collectors.joining(","));
    }

    /** Read the requested edition, including its own annotations and adjacent change summary. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return reportText("请先保存一版英文正文。");
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) return reportText(PDF);
        return describe(notebook, gameHome, profile, load(notebook, paperId, edition, new ClaimStore(profile)));
    }

    /**
     * Discussion preview for one archived edition. Only validated line numbers, counts and fixed
     * change labels leave the inventory, never statements, IDs, proof locations or Lean names.
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return "";
        var store = new ClaimStore(profile);
        String record = store.read(paperId, edition);
        if (record.isEmpty() || notebook.kind(paperId) == Notebook.Kind.IMPORTED) return "";
        Page page = load(notebook, paperId, edition, store, record);
        if (page.entries.isEmpty()) return "";
        var text = new StringBuilder("第 ").append(edition).append(" 版结论清单，共 ")
                .append(page.entries.size()).append(" 项。仅列登记状态，未核验命题和证明。");
        var changes = page.previous.isEmpty() ? null : ClaimChanges.compare(page.previous, page.entries);
        if (edition > 1) {
            text.append("请按本版重新核对证明覆盖。\n");
            if (changes != null) text.append(changes.summary());
            else text.append(page.priorUnavailable ? "上一版清单无法核对。" : "上一版未保存清单，无法对照。");
        }
        var missed = page.unmarked();
        if (!missed.isEmpty()) {
            text.append("\n待核对的未标注候选行共 ").append(missed.size()).append(" 行，包括 ").append(list(missed)).append("。");
        }
        var users = new HashMap<String, Integer>();
        for (Entry entry : page.entries) {
            for (String dependency : entry.dependencies()) users.merge(dependency, 1, Integer::sum);
        }
        int shown = 0;
        for (Entry entry : page.entries) {
            var gaps = new ArrayList<String>();
            if (entry.statement().isBlank()) gaps.add("结论");
            if (entry.premises().isBlank()) gaps.add("前提");
            if (entry.evidence().isBlank()) gaps.add("证据位置");
            if (entry.lean().isBlank()) gaps.add("Lean 声明名");
            String change = changes == null ? "" : changes.prompt(entry);
            String line = "\n第 " + entry.displayLines() + " 行 · 直接依赖 " + entry.dependencies().size()
                    + " 项，被 " + users.getOrDefault(entry.id(), 0) + " 项直接依赖 · "
                    + (gaps.isEmpty() ? "各栏已填" : "待补 " + String.join("、", gaps))
                    + (change.isEmpty() ? "" : " · " + change);
            if (text.length() + line.length() > 1960) {
                text.append("\n摘录不完整，还有 ").append(page.entries.size() - shown).append(" 项未列出。");
                break;
            }
            text.append(line);
            shown++;
        }
        return text.toString();
    }

    private record CandidateScope(Path collection, Object identity) {
        static CandidateScope of(Notebook book) throws IOException {
            Path collection = book.collection().toAbsolutePath().normalize();
            var entry = RecoveryFiles.inspect(collection);
            if (!entry.attributes().isDirectory()) throw new IOException(CANDIDATES_CHANGED);
            return new CandidateScope(collection, entry.key());
        }

        String name(Page page) {
            return digest("claim-candidates-v2\0" + collection + "\0" + identity + "\0" + page.key) + ".txt";
        }

        void check() throws IOException {
            if (!identity.equals(RecoveryFiles.fileKey(collection))) throw new IOException(CANDIDATES_CHANGED);
        }
    }

    private static Optional<List<Entry>> proposedRows(Notebook notebook, Path profile, Page page) throws IOException {
        var scope = CandidateScope.of(notebook);
        Path player = profile.toAbsolutePath().normalize();
        var candidate = ProfileFiles.readFormalization(player, CANDIDATES, scope.name(page));
        // An older unscoped suggestion is a read-only fallback until this collection has its own.
        if (candidate.isEmpty()) candidate = ProfileFiles.readFormalization(player, CANDIDATES, digest(page.key) + ".txt");
        scope.check();
        if (candidate.isEmpty()) return Optional.empty();
        var content = UTF_8.newDecoder().decode(ByteBuffer.wrap(candidate.get())).toString();
        try {
            return Optional.of(ClaimForm.parse(content, page.lines));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("无法核对待审候选，请检查本机档案。");
        }
    }

    private record PendingRows(Page page, List<Entry> rows, List<String> body) {}

    private static boolean acceptsCandidates(Notebook notebook, Path profile, Page page) throws IOException {
        return !page.saved() && !page.priorUnavailable
                && ClaimDeskDraft.read(notebook, profile, page.id, page.edition, page.key, page.lines).isEmpty();
    }

    private static Optional<PendingRows> pendingRows(Notebook notebook, String id, int edition, Path profile)
            throws IOException {
        var page = editable(notebook, id, edition, new ClaimStore(profile));
        if (!acceptsCandidates(notebook, profile, page)) return Optional.empty();
        var rows = proposedRows(notebook, profile, page).orElse(List.of());
        if (rows.isEmpty()) return Optional.empty();
        var body = notebook.draft(id, edition).orElseThrow(IOException::new).body().lines().toList();
        if (!ClaimDeskFindings.allExcerptsPresent(rows, body)) return Optional.empty();
        return Optional.of(new PendingRows(page, rows, body));
    }

    /** Count only unsaved excerpts for this manuscript, excluding proposals with a proof draft. */
    public static int pendingCount(Notebook notebook, String id, int edition, Path profile) throws IOException {
        return pendingRows(notebook, id, edition, profile).map(pending -> pending.rows.size()).orElse(0);
    }

    /** Local continuation only. The rows retain unapproved free text and must stay out of prompts. */
    public static List<Row> pendingCandidates(Notebook notebook, String id, int edition, Path profile)
            throws IOException {
        return pendingRows(notebook, id, edition, profile).map(pending -> restoreRows(pending.rows)).orElse(List.of());
    }

    /** Called after verifying the copied collection. Carry only unsaved rows and preserve any target edits. */
    public static void copyPendingCandidates(Notebook source, Notebook target, String id, int edition,
                                             Path profile, List<Row> expected) throws IOException {
        var from = CandidateScope.of(source);
        var to = CandidateScope.of(target);
        if (from.identity.equals(to.identity) || expected == null || expected.isEmpty())
            throw new IOException(CANDIDATES_CHANGED);
        var pending = pendingRows(source, id, edition, profile).orElseThrow(() -> new IOException(CANDIDATES_CHANGED));
        var rows = restoreRows(pending.rows);
        var page = editable(target, id, edition, new ClaimStore(profile));
        if (!rows.equals(expected) || !pending.page.key.equals(page.key) || !acceptsCandidates(target, profile, page))
            throw new IOException(CANDIDATES_CHANGED);
        Path player = profile.toAbsolutePath().normalize();
        String name = to.name(page);
        byte[] bytes = candidateRows(page, rows).getBytes(UTF_8);
        var existing = ProfileFiles.readFormalization(player, CANDIDATES, name);
        if (existing.isPresent()) {
            if (!Arrays.equals(existing.get(), bytes)) throw new IOException(CANDIDATES_CHANGED);
        } else {
            ProfileFiles.updateFormalization(player, CANDIDATES, name, current -> {
                from.check();
                to.check();
                if (current.isPresent()) throw new IOException(CANDIDATES_CHANGED);
                return bytes;
            });
        }
        from.check();
        to.check();
        if (!rows.equals(pendingCandidates(source, id, edition, profile))
                || !rows.equals(pendingCandidates(target, id, edition, profile)))
            throw new IOException(CANDIDATES_CHANGED);
    }

    /** Step four only. Point into the authorized manuscript without sharing the form or any free text. */
    public static String pendingLocations(Notebook notebook, String id, int edition, Path profile) throws IOException {
        return locations(pendingRows(notebook, id, edition, profile), profile, 0,
                reportText("仅供定位，请复核原文、前提和证据，重交完整清单和证明。"));
    }

    /** Prioritize unfinished rows. Use spare space for recent saved rows' manuscript coordinates. */
    public static String pendingLocations(Notebook notebook, String id, int edition, Path profile, int offset)
            throws IOException {
        if (offset < 0) throw new IllegalArgumentException("已保存的候选数量不能为负数。");
        return locations(pendingRows(notebook, id, edition, profile), profile, offset,
                reportText("仅供定位，请按原序号复核原文、前提和证据。"));
    }

    private static String locations(Optional<PendingRows> pending, Path profile, int offset, String guidance)
            throws IOException {
        if (pending.isEmpty()) return "";
        var data = pending.get();
        var page = data.page;
        var rows = data.rows;
        var out = new StringBuilder(reportText("本版待审候选共 ")).append(rows.size())
                .append(offset == 0 ? reportText(" 项，未核定，无证明草案。") : reportText(" 项，未核定，无完整证明草案。"))
                .append(reportText("按清单顺序列出正文行，方括号内为从 1 起的原文字符范围，箭头指向建议的证明起始行。"))
                .append(guidance).append('\n');
        int index = offset;
        while (index < rows.size() && out.length() <= 3800) {
            appendLocation(out, data, index++);
        }
        if (index < rows.size()) out.append(reportText("还有 ")).append(rows.size() - index).append(reportText(" 项未列出。\n"));
        var other = ClaimDeskFindings.read(profile, page.key, page.lines).unlistedLines(rows, data.body);
        if (!other.isEmpty()) {
            out.append(reportText("此前候选中另有 ")).append(other.size()).append(reportText(" 项未按原文列入本清单，可能是改写或误报，请核对。"));
            for (int line : other) {
                if (out.length() > 4050) {
                    out.append(reportText("…其余行号已略。"));
                    break;
                }
                out.append(" L").append(line);
            }
            out.append('\n');
        }
        for (int number = offset; number > 0 && number <= rows.size(); number--) {
            int before = out.length();
            if (number == offset) out.append(reportText("已暂存前项（未核定、未验证），# 后为清单序号。引用前请复核原文。\n"));
            appendLocation(out.append('#'), data, number - 1);
            if (out.length() > MAX_LOCATIONS) {
                out.setLength(before);
                break;
            }
        }
        return out.toString();
    }

    private static void appendLocation(StringBuilder out, PendingRows data, int index) {
        var row = data.rows.get(index);
        String line = data.body.get(row.line() - 1);
        int start = line.indexOf(row.statement());
        out.append(index + 1).append(" L").append(row.line());
        if (line.indexOf(row.statement(), start + 1) < 0) {
            int first = line.codePointCount(0, start);
            out.append('[').append(first + 1).append('-')
                    .append(first + row.statement().codePointCount(0, row.statement().length())).append(']');
        }
        var proof = PROOF_LINE.matcher(row.evidence());
        if (proof.matches()) {
            long number = Long.parseLong(proof.group(1));
            if (number <= data.body.size() && !data.body.get((int) number - 1).isBlank()) out.append("→L").append(number);
        }
        out.append('\n');
    }

    /** Candidates are suggested only when no annotations exist for this edition. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var page = editable(notebook, paperId, edition, new ClaimStore(profile));
        var rows = page.entries;
        String warning = page.priorUnavailable ? "# " + PRIOR_UNAVAILABLE + "\n" : "";
        if (edition > 1 && !page.saved()) warning += "# " + REVISED + "\n";
        if (!page.saved() && !page.priorUnavailable) {
            try {
                var candidate = proposedRows(notebook, profile, page);
                if (candidate.isPresent()) {
                    rows = candidate.get();
                    warning += "# 以下是待审候选。请逐项核对正文，删误报、补漏项并填写证据位置。保存不代表证明通过。\n";
                }
            } catch (IOException | IllegalArgumentException unavailable) {
                warning += "# 无法读取待审候选，已保留本地扫描结果。\n";
            }
        }
        try {
            String sha = challenge(notebook, paperId);
            try {
                if (approvalToken(notebook, profile, page, sha).isEmpty()) {
                    warning += "# 上次启用尚未完成，或现有声明仍属旧候选。不能沿用旧核定，请核对本版证明。\n";
                    sha = "";
                }
                var candidate = ClaimDeskDraft.read(notebook, profile, paperId, edition, page.key, page.lines);
                if (candidate.isPresent()) {
                    var draft = candidate.get();
                    if (!page.saved() && !page.priorUnavailable) rows = draft.rows();
                    switch (draft.state()) {
                        case READY -> {
                            warning += draft.preview(false);
                            sha = draft.challenge();
                        }
                        case ACTIVE -> {
                            if (!page.saved() && draft.automatic(notebook, paperId, edition)) {
                                warning = "# 自动研究已启用本版候选。独立核对和本机重放的结果见研究记录。\n"
                                        + "# 只查看请直接关闭。保存标注后将由你接手本版核定。\n";
                            } else {
                                warning += "# 本机文件与本版候选一致。仍需人工核定及实际重放。\n"
                                        + "# 同版重试若需新证明，请保留「全文核定」为否并保存，撤销原核定后继续研究。\n";
                            }
                        }
                        case UNTRACKED -> warning += "# 文件与候选一致，但缺少本机启用记录，无法确认是否手写。"
                                + "后续不会自动替换，请先备份并手动核对。\n";
                        case CONFLICT -> warning += "# 本篇已有不同的 Lean 文件，已保留原件。本版候选未启用。\n"
                                + "# 缺少本机启用记录或文件已变动，不能确认来源，不会覆盖。请先备份并手动核对是否仍是旧稿声明。\n";
                    }
                }
            } catch (IOException unavailable) {
                sha = "";
                warning += "# 无法核对本版 Lean 候选或启用记录。已保留原件，仍可手动整理清单。\n";
            }
            if (!sha.isEmpty()) {
                warning += "# 仅在逐项核对本版正文、附录、补编及 lean/Challenge.lean 的定义、前提和结论无误后，将下一行的否改为是。每次修改须重核。\n"
                        + "# 全文核定=否 " + sha + "\n"
                        + "# 若已核实未标注的候选行均为误报，按升序填写行号，逗号分隔。其余留空。\n"
                        + EXCLUDED + "\n";
                if (page.record.lines().skip(2).findFirst().orElse("").startsWith(APPROVAL))
                    warning += "# 本版有过核定记录。保留「否」再保存会撤销原核定。\n";
            }
        } catch (IOException unreadable) {
            warning += "# 无法读取本篇 Lean 声明，仍可保存普通标注。\n";
        }
        if (rows.isEmpty() && !page.saved() && !page.priorUnavailable) rows = suggestions(page);
        var findings = ClaimDeskFindings.read(profile, page.key, page.lines);
        return page.binding(notebook, profile, findings) + warning + findings.template(rows) + GUIDE + ClaimForm.format(rows);
    }

    /** Save only the form confirmed by the player. A stale form must be reopened. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        var store = new ClaimStore(profile);
        var page = editable(notebook, paperId, edition, store);
        var findings = ClaimDeskFindings.read(profile, page.key, page.lines);
        if (form == null || !form.replace("\r\n", "\n").startsWith(page.binding(notebook, profile, findings))) {
            throw new IOException("表单、清单或稿件已有变化，请重新打开后核对。");
        }
        var entries = ClaimForm.parse(form, page.lines);
        if (entries.isEmpty()) throw new IOException("请至少填写一项结论。");
        String payload = ClaimForm.format(entries);
        ClaimDeskDraft requested = null;
        if (ClaimDeskDraft.requested(form)) {
            requested = ClaimDeskDraft.read(notebook, profile, paperId, edition, page.key, page.lines)
                    .orElseThrow(() -> new IOException("本版候选已变化，请重新打开核对。"));
            requested.validate(form, entries);
        }
        var decision = form.lines().filter(line -> line.startsWith("# 全文核定=是")).toList();
        String generation = "";
        if (!decision.isEmpty()) {
            String sha = requested == null ? challenge(notebook, paperId) : requested.challenge();
            String token = requested == null ? approvalToken(notebook, profile, page, sha)
                    .orElseThrow(() -> new IOException("本版证明尚未启用，请先核对并确认本版候选，不能核定旧声明。"))
                    : requested.token();
            generation = token.isEmpty() ? GENERATION : APPROVED_CANDIDATE + token + ":";
            if (sha.isEmpty() || !decision.equals(List.of(APPROVAL + sha)))
                throw new IOException("本篇 Lean 声明已变动或核定标记无效，请重新打开核对。");
            if (entries.stream().anyMatch(e -> e.statement().isBlank() || e.premises().isBlank()
                    || e.evidence().isBlank() || e.lean().isBlank()))
                throw new IOException("核定前请补齐结论、前提、证据位置和 Lean 声明名。也可先保留普通标注。");
            var missed = page.unmarked(entries);
            var listed = form.lines().filter(line -> line.startsWith(EXCLUDED)).toList();
            if (!(missed.isEmpty() && listed.isEmpty()) && !listed.equals(List.of(exclusions(missed))))
                throw new IOException("请登记尚未标注的候选行 " + list(missed) + "，或逐行核对后在误报栏列明。");
            String exceptions = findings.decision(entries, form);
            payload = APPROVAL + sha + "\n" + exclusions(missed) + "\n"
                    + (exceptions.isEmpty() ? "" : exceptions + "\n") + payload;
        }
        // A unique generation rejects old dialogs even after reverting to identical annotations.
        String body = generation + UUID.randomUUID() + "\n" + payload;
        String record = digest(page.key + "\n" + body) + "\n" + body;
        if (requested != null) requested.install(notebook, paperId, edition, page.record);
        if (!matchesWorkingCopy(notebook, page)) throw new IOException(CHANGED);
        store.write(paperId, edition, page.record, record);
        if (requested != null) requested.finish(notebook, paperId, edition, record);
        return (requested == null ? "" : "已启用本版 Lean 候选，尚未重放。\n")
                + "已保存到玩家本机档案。\n" + (decision.isEmpty() ? "" : "已记录本版人工核定，仍须实际重放并比较。\n")
                + describe(notebook, gameHome, profile,
                new Page(paperId, edition, page.key, page.lines, page.candidates, entries, page.previous, record,
                        page.priorUnavailable));
    }

    private record Page(String id, int edition, String key, int lines, List<Candidate> candidates, List<Entry> entries,
                        List<Entry> previous, String record, boolean priorUnavailable) {
        boolean saved() { return !record.isEmpty(); }

        List<Integer> unmarked() { return unmarked(entries); }

        List<Integer> unmarked(List<Entry> rows) {
            var marked = rows.stream().flatMap(e -> e.lines().stream()).collect(Collectors.toSet());
            return candidates.stream().map(Candidate::line).filter(line -> !marked.contains(line)).toList();
        }

        String binding(Notebook notebook, Path profile, ClaimDeskFindings findings) {
            String origin = saved() ? "" : ClaimDeskDraft.automaticBinding(notebook, profile, id, edition);
            return "# 结论清单 · 第 " + edition + " 版 · "
                    + digest(profile.toAbsolutePath().normalize() + "\n" + key + "\n" + record
                            + (priorUnavailable ? "\nprior-unavailable" : "") + findings.binding()
                            + (origin.isEmpty() ? "" : "\nauto:" + origin)) + "\n";
        }
    }

    private static Page editable(Notebook notebook, String id, int edition, ClaimStore store) throws IOException {
        var page = latest(notebook, id, edition, store, true);
        if (!matchesWorkingCopy(notebook, page)) throw new IOException(CHANGED);
        return page;
    }

    private static boolean matchesWorkingCopy(Notebook notebook, Page page) throws IOException {
        var store = notebook.store();
        var paper = store.open(page.id);
        if (paper.versions().size() != page.edition) return false;
        var attrs = RecoveryFiles.attributes(paper.directory().resolve("manuscript/main.tex"));
        return attrs.isRegularFile() && attrs.size() <= Formalization.readBudget()
                && page.key.equals(key(page.id, page.edition, store.readDraft(page.id)))
                && store.open(page.id).versions().size() == page.edition;
    }

    private static Page latest(Notebook notebook, String id, int edition, ClaimStore store, boolean editing)
            throws IOException {
        var kind = notebook.kind(id);
        if (kind == Notebook.Kind.IMPORTED) throw new IOException(PDF);
        if (edition < 1 || notebook.store().open(id).versions().size() != edition
                || editing && kind != Notebook.Kind.NOTES) {
            throw new IOException("请在最新研究笔记中填写结论清单。");
        }
        return load(notebook, id, edition, store);
    }

    private static Page load(Notebook notebook, String id, int edition, ClaimStore store) throws IOException {
        return load(notebook, id, edition, store, store.read(id, edition));
    }

    private static Page load(Notebook notebook, String id, int edition, ClaimStore store, String record)
            throws IOException {
        String source = source(notebook, id, edition);
        String body = notebook.draft(id, edition).map(Notebook.Draft::body).orElse(source);
        int lineCount = (int) body.lines().count();
        String key = key(id, edition, source);
        var entries = decode(key, record, lineCount);
        List<Entry> previous = List.of();
        boolean unavailable = false;
        if (edition > 1) {
            // The comparison is optional. Never let a bad prior edition replace or hide a valid current list.
            try {
                String older = store.read(id, edition - 1);
                if (!older.isEmpty()) {
                    String prior = source(notebook, id, edition - 1);
                    String priorBody = notebook.draft(id, edition - 1).map(Notebook.Draft::body).orElse(prior);
                    previous = decode(key(id, edition - 1, prior), older, (int) priorBody.lines().count());
                }
            } catch (IOException invalidPrior) {
                if (Thread.currentThread().isInterrupted()) throw invalidPrior;
                unavailable = true;
            }
        }
        return new Page(id, edition, key, lineCount, ClaimLocator.find(body), entries, previous, record, unavailable);
    }

    private static String source(Notebook notebook, String id, int edition) throws IOException {
        var versions = notebook.store().open(id).versions();
        if (edition < 1 || edition > versions.size()) throw new IOException("所选稿件版本不存在。");
        var file = versions.get(edition - 1).source();
        var attributes = RecoveryFiles.attributes(file);
        if (!attributes.isRegularFile()) throw new IOException("请检查存档稿源。");
        return notebook.store().readVersion(id, edition, Formalization.readBudget());
    }

    private static String key(String id, int edition, String source) {
        return id + "\n" + edition + "\n" + digest(source);
    }

    private static List<Entry> decode(String key, String record, int lines) throws IOException {
        if (record.isEmpty()) return List.of();
        int split = record.indexOf('\n', 65);
        if (split < 0 || record.charAt(64) != '\n'
                || !record.startsWith(digest(key + "\n" + record.substring(65)))) {
            throw new IOException("清单与论文、版本或存档不符，请核对本机档案。");
        }
        try {
            return ClaimForm.parse(record.substring(split + 1), lines);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("本版清单格式不完整，已保留原文件。");
        }
    }

    // Reuse only unambiguous exact headings. Never infer continuity from order or carry proof evidence.
    private static List<Entry> suggestions(Page page) {
        var priorIds = new HashSet<String>();
        var byText = new HashMap<String, String>();
        for (var previous : page.previous) {
            priorIds.add(previous.id());
            byText.merge(previous.statement(), previous.id(), (a, b) -> "");
        }
        var repeated = page.candidates.stream().collect(Collectors.groupingBy(Candidate::heading, Collectors.counting()));
        var rows = new ArrayList<Entry>();
        int next = 1;
        for (var candidate : page.candidates) {
            String text = candidate.heading();
            String id = byText.get(text);
            if (id == null || id.isEmpty() || text.endsWith("…") || repeated.get(text) > 1) {
                while (priorIds.contains("C" + next)) next++;
                id = "C" + next++;
            }
            rows.add(new Entry(id, candidate.line(), text, "", List.of(), "", ""));
        }
        return rows;
    }

    // Match the editor's precedence. A heading count cannot tell a player how many proposals arrived.
    private static boolean pending(StringBuilder text, Notebook notebook, Path profile, Page page) {
        if (page.saved() || page.priorUnavailable) return false;
        try {
            var proof = ClaimDeskDraft.read(notebook, profile, page.id, page.edition, page.key, page.lines);
            var rows = proof.isPresent() ? proof.get().rows() : proposedRows(notebook, profile, page).orElse(List.of());
            if (rows.isEmpty()) return false;
            if (proof.isPresent() && proof.get().automatic(notebook, page.id, page.edition)
                    && matchesWorkingCopy(notebook, page)) {
                text.append(reportText("\n自动研究已启用本版候选，共 ")).append(rows.size())
                        .append(reportText(" 项。未记录人工核定。独立核对和本机重放的结果见研究记录。"));
                return true;
            }
            text.append(reportText("\n自动研究待审 ")).append(rows.size()).append(reportText(" 项，尚未核定。"));
            text.append(proof.isPresent()
                    ? reportText("本版候选包含 Lean 声明和证明草案，仍需逐项核对并在本机重放。")
                    : reportText("本版候选是正文摘录，请核对前提、证据位置和建议名称。没有 Lean 声明和证明草案。"));
            if (notebook.kind(page.id) == Notebook.Kind.NOTES && matchesWorkingCopy(notebook, page)) {
                text.append(reportText("可在「整理结论」逐项核对原句与证明位置。"));
            }
        } catch (IOException | IllegalArgumentException unreadable) {
            text.append(reportText("\n无法读取待审候选。仍可查看本机扫描结果。"));
        }
        return false;
    }

    private static String describe(Notebook notebook, Path gameHome, Path profile, Page page) {
        var entries = page.entries;
        var text = new StringBuilder(reportText("数学结论清单 · 第 ") + page.edition + reportText(" 版 · 正文 ") + page.lines + reportText(" 行\n"));
        var missed = page.unmarked();
        text.append(reportText("本机扫描候选 ")).append(page.candidates.size()).append(reportText(" 行，已标注 ")).append(entries.size()).append(reportText(" 项。"));
        if (pending(text, notebook, profile, page)) return text.toString();
        if (!missed.isEmpty()) {
            text.append(reportText("\n尚未标注的候选行 ")).append(list(missed)).append(reportText("。"));
        }
        if (page.priorUnavailable) text.append('\n').append(reportText(PRIOR_UNAVAILABLE));
        if (page.saved()) {
            var stamp = page.record.lines().skip(2).findFirst().orElse("");
            if (stamp.startsWith(APPROVAL)) {
                try {
                    if (notebook.store().open(page.id).versions().size() != page.edition) {
                        text.append(reportText("\n仅显示历史核定记录，不能用于当前稿件。"));
                    } else if (!matchesWorkingCopy(notebook, page)) {
                        text.append('\n').append(reportText(CHANGED));
                    } else {
                        String sha = challenge(notebook, page.id);
                        if (approvalToken(notebook, profile, page, sha).isEmpty())
                            text.append(reportText("\n本版证明尚未启用，不能沿用旧核定。请在「整理结论」重新确认。"));
                        else if (!stamp.equals(APPROVAL + sha)) text.append(reportText("\n独立声明已变化，请重新核定本版清单。"));
                        else if (approval(page, sha, profile).isEmpty())
                            text.append(reportText("\n本版有待核对的候选行或补项，请在「整理结论」复核后重新核定。"));
                        else text.append(reportText("\n本版人工核定与当前独立声明一致，未据此判定证明结果。"));
                    }
                } catch (IOException unavailable) {
                    text.append(reportText("\n无法核对本版稿件、声明或补项，原核定不得用于重放。"));
                }
            } else {
                text.append(reportText("\n本版只保存了标注，尚未全文核定。"));
            }
            for (var row : entries.stream().limit(12).toList()) {
                text.append('\n').append(row.id()).append(reportText(" · 第 ")).append(row.displayLines()).append(reportText(" 行"));
                if (!row.dependencies().isEmpty()) text.append(reportText(" · 依赖 ")).append(list(row.dependencies()));
            }
            if (entries.size() > 12) text.append(reportText("\n仅列出前 12 项定位。"));
            missing(text, reportText("结论"), entries.stream().filter(e -> e.statement().isBlank()).toList());
            missing(text, reportText("前提"), entries.stream().filter(e -> e.premises().isBlank()).toList());
            missing(text, reportText("证据位置"), entries.stream().filter(e -> e.evidence().isBlank()).toList());
            missing(text, reportText("Lean 声明名"), entries.stream().filter(e -> e.lean().isBlank()).toList());
            text.append('\n').append(ClaimMapping.report(notebook, page.id, page.edition, gameHome, profile, entries));
            if (page.edition > 1 && !page.priorUnavailable) {
                text.append('\n').append(page.previous.isEmpty() ? reportText("上一版未保存清单，无法对照。")
                        : ClaimChanges.report(page.previous, entries));
            }
        } else {
            text.append(reportText("\n本版尚未保存清单。请在最新研究笔记逐条标注。"));
            if (page.edition > 1) text.append('\n').append(reportText(REVISED));
            if (!page.previous.isEmpty()) {
                text.append(reportText("\n上版编号 ")).append(list(page.previous.stream().map(Entry::id).toList()))
                        .append(reportText("。请为同一结论保留原编号。"));
                var preview = suggestions(page).stream().collect(Collectors.toMap(Entry::id, Entry::line));
                for (var before : page.previous.stream().limit(12).toList()) {
                    text.append('\n').append(before.id()).append(reportText(" · 上版第 ")).append(before.displayLines()).append(reportText(" 行"));
                    Integer line = preview.get(before.id());
                    if (line == null) text.append(reportText("，请核对此项在本版的位置或是否已移除。"));
                    else text.append(reportText("，本版候选第 ")).append(line).append(reportText(" 行，待复核。"));
                }
                text.append(reportText("\n请在本版重填前提、依赖、证据位置与 Lean 声明名。"));
            }
        }
        return text.append(reportText("\n定位仅按标题和常见环境匹配。请另查未编号的结论、附录与补编。"))
                .append(reportText("\n证据位置和名称仅供核对。未重放 Lean，未运行本机 Comparator，未作官方核验。"))
                .toString();
    }

    private static void missing(StringBuilder text, String field, List<Entry> rows) {
        if (rows.isEmpty()) return;
        text.append('\n').append(field).append(reportText("待补 ")).append(rows.size()).append(reportText(" 项 · "))
                .append(list(rows.stream().map(Entry::id).toList()));
    }

    private static String list(List<?> values) {
        return values.stream().limit(12).map(Object::toString).collect(Collectors.joining("、"))
                + (values.size() > 12 ? "…" : "");
    }
}
