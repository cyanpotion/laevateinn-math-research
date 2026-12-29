package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport.Row;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport.Status;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Candidate;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Kind;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyRegistry.key;

/** Private binding behind a numbered row. No path, fingerprint or source metadata is accepted from the UI. */
record LegacyImportReview(Candidate candidate, String fingerprint, Row row) {
    private static final Set<Issue> COLLISIONS = Set.of(Issue.DUPLICATE_CONTENT, Issue.DUPLICATE_ID,
            Issue.NAME_COLLISION, Issue.CONFLICTING_LEAN, Issue.AMBIGUOUS_MAIN);

    static LegacyImport.Review inspect(LegacyPreview.Report preview, Notebook notebook) throws IOException {
        var ids = new HashSet<String>();
        var titles = new HashSet<String>();
        var shelf = notebook.store().list();
        for (var paper : shelf) {
            ids.add(key(paper.id()));
            titles.add(key(paper.title()));
        }
        var recognized = Set.copyOf(ids);
        // Include occupied, unrecognized paper directories too. Never resolve an old ID as a path.
        if (!Files.notExists(notebook.collection(), LinkOption.NOFOLLOW_LINKS)) {
            try (var entries = Files.newDirectoryStream(notebook.collection())) {
                for (var path : entries) {
                    String name = key(path.getFileName().toString());
                    if (name.startsWith("paper-")) ids.add(name.substring("paper-".length()));
                }
            }
        }
        boolean truncated = preview.issues().contains(Issue.ENTRY_LIMIT) || preview.issues().contains(Issue.TOTAL_LIMIT);
        var rows = new ArrayList<LegacyImportReview>();
        var comparisons = new ArrayList<LegacyImport.Comparison>();
        for (Candidate candidate : preview.papers()) {
            int number = rows.size() + 1;
            var entry = inspect(number, candidate, truncated, ids, titles, notebook);
            rows.add(entry);
            String id = key(candidate.paperId());
            boolean sameId = recognized.contains(id);
            comparisons.add(new LegacyImport.Comparison(entry.row(), sameId,
                    !sameId && !id.isEmpty() && ids.contains(id), titles.contains(key(LegacyCopy.title(candidate)))));
        }
        return new LegacyImport.Review(new LegacyImport.Inspection(preview, shelf.size(), comparisons), rows);
    }

    private static LegacyImportReview inspect(int number, Candidate paper, boolean truncated, Set<String> ids,
                                              Set<String> titles, Notebook notebook) {
        var issues = paper.issues();
        boolean pdf = issues.contains(Issue.PDF_ONLY);
        String label = label(paper);
        if (truncated) return stop(number, paper, Status.BLOCKED, "扫描未完成，请缩小范围后重试");
        if (issues.contains(Issue.MISSING) || issues.contains(Issue.EMPTY)) {
            String detail = paper.registered() ? "子模块未检出，请定位本机副本"
                    : !paper.present() ? "仅有索引，缺少原件" : "目录为空，请找回原件";
            return stop(number, paper, Status.MISSING, detail);
        }
        if (issues.contains(Issue.POSSIBLE_IDENTITY)) {
            return stop(number, paper, Status.BLOCKED, "疑含身份或凭据，请先另备去标识副本");
        }
        if (issues.stream().anyMatch(COLLISIONS::contains)) {
            String detail = issues.contains(Issue.DUPLICATE_ID) ? "旧库编号重复"
                    : issues.contains(Issue.DUPLICATE_CONTENT) ? "主稿或 PDF 内容重复"
                    : issues.contains(Issue.AMBIGUOUS_MAIN) ? "多个主稿候选"
                    : issues.contains(Issue.CONFLICTING_LEAN) ? "Lean 版本锁冲突" : "旧库目录重名";
            return stop(number, paper, Status.CONFLICT, detail + "，请在副本中核对再预检");
        }
        if (paper.items().stream().filter(item -> item.kind() == Kind.PDF).count() > 1) {
            return stop(number, paper, Status.CONFLICT, "多个 PDF 候选，请先在副本中保留唯一阅读版");
        }
        if (issues.contains(Issue.BAD_PDF_HEADER) || issues.contains(Issue.BAD_METADATA)
                || issues.contains(Issue.LINK_OR_SPECIAL) || issues.contains(Issue.BAD_REFERENCE)) {
            return stop(number, paper, Status.BLOCKED, "旧记录、PDF 或路径未通过预检，请检查原件");
        }
        if (!paper.present() || paper.items().isEmpty() || issues.contains(Issue.NO_MAIN) && !pdf
                || paper.items().stream().anyMatch(item -> item.kind() == Kind.MAIN && item.bytes() == 0)) {
            return stop(number, paper, Status.MISSING, "缺少可收录主稿或唯一只读 PDF");
        }
        String fingerprint;
        String targetId;
        long bytes;
        try {
            fingerprint = LegacyCopy.fingerprint(paper);
            targetId = Notebook.legacyId(fingerprint);
            bytes = LegacyCopy.copyBytes(paper);
        } catch (IOException | RuntimeException unsafe) {
            return stop(number, paper, Status.BLOCKED, "材料、大小、依赖或隐私检查未通过，请先核对副本");
        }
        if (ids.contains(key(targetId))) {
            try {
                if (notebook.locateLegacy(fingerprint).isPresent()) {
                    var row = new Row(number, label, Status.ALREADY, "已收录同版，仅定位", pdf, 0, 0);
                    return new LegacyImportReview(paper, fingerprint, row);
                }
            } catch (IOException | RuntimeException unavailable) {
                // A damaged receipt or duplicate game ID must never trigger a replacement.
            }
            return stop(number, paper, Status.CONFLICT, "目标编号已占用或历史副本不完整，请先检查论文库");
        }
        if (!paper.paperId().isBlank() && ids.contains(key(paper.paperId()))) {
            return stop(number, paper, Status.CONFLICT, "原编号与当前论文库冲突，不能覆盖");
        }
        var detail = new StringBuilder(pdf ? "可只读收录 PDF" : "可收录历史稿");
        if (issues.contains(Issue.DUPLICATE_TITLE) || titles.contains(key(LegacyCopy.title(paper)))) {
            detail.append("，同名需核对，分别保留");
        }
        if (issues.contains(Issue.PRIVATE_OMITTED)) detail.append("，私密或隐藏项已排除");
        if (issues.contains(Issue.UNRECOGNIZED_OMITTED)) detail.append("，未识别格式已排除");
        if (issues.contains(Issue.UNREGISTERED)) detail.append("，旧库未登记");
        if (issues.contains(Issue.MISSING_LEAN_LOCK) || issues.contains(Issue.UNPINNED_LEAN)) {
            detail.append("，Lean 版本未锁定");
        }
        var row = new Row(number, label, Status.READY, detail.toString(), pdf, paper.items().size() + 1, bytes);
        return new LegacyImportReview(paper, fingerprint, row);
    }

    private static LegacyImportReview stop(int number, Candidate paper, Status status, String detail) {
        String prefix = status == Status.CONFLICT ? "冲突" : status == Status.MISSING ? "待补" : "暂停";
        return new LegacyImportReview(paper, "", new Row(number, label(paper), status, prefix + "，" + detail,
                paper.issues().contains(Issue.PDF_ONLY), 0, 0));
    }

    private static String label(Candidate paper) {
        if (!paper.present()) return "未找到目录";
        String name = paper.directory();
        if (paper.issues().contains(Issue.POSSIBLE_IDENTITY) || !name.matches("[\\p{L}\\p{N} _.-]{1,48}")
                || name.matches("(?i).*(?:sk-|(?:[0-9]{4}-){3}[0-9]{3}[0-9X]).*")) return "本机目录";
        try {
            OutboundMaterial.check(name, true);
        } catch (IOException sensitive) {
            return "本机目录";
        }
        return name;
    }

    @Override public String toString() { return "LegacyImportReview[#" + row.number() + ", " + row.status() + "]"; }
}
