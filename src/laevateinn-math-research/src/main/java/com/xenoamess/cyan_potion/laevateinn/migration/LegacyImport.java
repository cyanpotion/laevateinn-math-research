package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Explicit local archive selections. Never accept a path, title or paper identifier from a form. */
public final class LegacyImport {
    private LegacyImport() {}

    public enum Status { READY, ALREADY, CONFLICT, MISSING, BLOCKED, CHANGED, FAILED, DEFERRED, IMPORTED }

    /** The estimates include the historical mapping, excluding Git and the new reading edition. */
    public record Row(int number, String label, Status status, String detail, boolean pdfOnly, int files, long bytes) {
        public boolean selectable() { return status == Status.READY || status == Status.ALREADY; }

        String line() {
            return "#" + number + "  " + label + "  ·  " + detail
                    + (status == Status.READY ? "  ·  " + files + " 个文件，" + bytes + " 字节" : "");
        }
    }

    /** Scan and compare against the chosen shelf. No file creation, Git, research or network access. */
    public static Plan plan(Path workspace, Notebook notebook) throws IOException {
        return plan(workspace, notebook, scan -> {
            var preview = scan.preview();
            var hints = new ArrayList<String>();
            if (!preview.issues().isEmpty()) hints.add("扫描未能识别全部资料，请核对旧工作区和已排除项。");
            hints.addAll(preview.recoveryHints());
            return String.join("\n", hints);
        });
    }

    /** Format the optional desktop report from the exact inventory that authorizes the numbered choices. */
    public static Plan plan(Path workspace, Notebook notebook, Function<Inspection, String> report) throws IOException {
        if (notebook == null || workspace == null || !workspace.isAbsolute()) {
            throw new IOException("请选择旧工作区的本机绝对路径和当前论文库。");
        }
        try {
            Path source = PreviewFiles.root(workspace, false);
            Path target = PreviewFiles.root(notebook.collection(), true);
            var roots = new Roots(source, target);
            var review = roots.review(notebook);
            return new Plan(roots, notebook, review.entries(), report.apply(review.inspection()));
        } catch (IOException | RuntimeException problem) {
            throw new IOException("无法核对旧工作区和当前论文库。请确认两个目录互不重叠、不含链接且可读取。");
        }
    }

    /** Indexed in the same order as the immutable candidate list. No target identifiers leave the review. */
    public record Comparison(Row row, boolean sameId, boolean occupied, boolean sameTitle) {}

    public record Inspection(LegacyPreview.Report preview, int shelfSize, List<Comparison> comparisons) {
        public Inspection { comparisons = List.copyOf(comparisons); }
    }

    record Review(Inspection inspection, List<LegacyImportReview> entries) {}

    private static final class Roots {
        final Path source, target;
        final Object sourceKey;
        private final Path ancestor;
        private final Object ancestorKey;
        private Object targetKey;

        Roots(Path source, Path target) throws IOException {
            this.source = source;
            this.target = target;
            sourceKey = RecoveryFiles.fileKey(source);
            // The shelf may not exist yet. Bind its nearest existing parent, including the volume root.
            Path parent = target.getParent();
            while (parent.getParent() != null && Files.notExists(parent, LinkOption.NOFOLLOW_LINKS)) {
                parent = parent.getParent();
            }
            ancestor = parent;
            ancestorKey = CollectionMigration.parentKey(parent);
        }

        Review review(Notebook notebook) throws IOException {
            check();
            try {
                var preview = LegacyPreview.scan(source, target, LegacyPreview.DEFAULT);
                var review = LegacyImportReview.inspect(preview, notebook);
                check();
                return review;
            } catch (IOException | RuntimeException unavailable) {
                throw new IOException("无法复核来源或论文库，请重新预检。");
            }
        }

        // The shelf may be created lazily. Pin it as soon as it exists.
        synchronized void check() throws IOException {
            try {
                if (!sourceKey.equals(RecoveryFiles.fileKey(source))) throw new IOException();
                if (!ancestorKey.equals(CollectionMigration.parentKey(ancestor))) throw new IOException();
                PreviewFiles.root(target, true);
                if (targetKey != null) {
                    if (!targetKey.equals(RecoveryFiles.fileKey(target))) throw new IOException();
                } else if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
                    targetKey = RecoveryFiles.fileKey(target);
                }
            } catch (IOException | RuntimeException changed) {
                throw new IOException("来源或目标目录已变化，请重新预检。");
            }
        }
    }

    public static final class Plan {
        private static final Pattern RANGE = Pattern.compile("([1-9][0-9]{0,5})(?:\\h*-\\h*([1-9][0-9]{0,5}))?");
        private static final String PREFIX = "选择=";
        private final Roots roots;
        private final Notebook notebook;
        private final List<LegacyImportReview> entries;
        private final String report;
        private final String instructions;

        private Plan(Roots roots, Notebook notebook, List<LegacyImportReview> entries, String report) {
            this.roots = roots;
            this.notebook = notebook;
            this.entries = List.copyOf(entries);
            this.report = report;
            var text = new StringBuilder("\n只修改首行，填写本次要收录的编号，例如 1,3,5 或 2-4。留空不会导入。")
                    .append("\n请逐篇核对复制权限、署名和附件。旧记录仅作历史材料。")
                    .append("\n本次清单  ").append(UUID.randomUUID()).append("\n候选 ").append(entries.size())
                    .append(" 项，可新收录 ").append(entries.stream().filter(e -> e.row().status() == Status.READY).count())
                    .append(" 项，已收录 ").append(entries.stream().filter(e -> e.row().status() == Status.ALREADY).count())
                    .append(" 项。已收录项仅定位原件。");
            for (var entry : entries) text.append('\n').append(entry.row().line());
            if (!report.isBlank()) text.append("\n\n").append(report);
            instructions = text.toString();
        }

        public List<Row> rows() { return entries.stream().map(LegacyImportReview::row).toList(); }
        public String report() { return report; }

        /** Empty authorization by default. The remainder is tied to this exact in-memory inventory. */
        public String template() { return PREFIX + instructions; }

        public Selection selectForm(String form) throws IOException {
            String normalized = form == null ? "" : form.replace("\r\n", "\n");
            int end = normalized.indexOf('\n');
            if (!normalized.startsWith(PREFIX) || end < 0 || !normalized.substring(end).equals(instructions)) {
                throw new IOException("请只填写本次清单首行的选择编号，保留其余各行。");
            }
            return select(normalized.substring(PREFIX.length(), end));
        }

        /** Parse explicit numbers against this preview. A single bad choice rejects the entire selection. */
        public Selection select(String numbers) throws IOException {
            if (numbers == null || numbers.length() > 1_000_000 || numbers.isBlank()
                    || numbers.contains("\r") || numbers.contains("\n")) {
                throw new IOException("请在同一行明确填写要收录的编号。");
            }
            var chosen = new LinkedHashSet<Integer>();
            for (String token : numbers.split("[,，]", -1)) {
                var range = RANGE.matcher(token.strip());
                if (!range.matches()) throw new IOException("请用逗号分隔编号，连续编号可写为 2-4。");
                int first = Integer.parseInt(range.group(1));
                int last = range.group(2) == null ? first : Integer.parseInt(range.group(2));
                if (last < first || last > entries.size()) throw new IOException("编号或范围超出本次清单。");
                for (int number = first; number <= last; number++) {
                    if (!chosen.add(number)) throw new IOException("请勿重复选择 #" + number + "。");
                    Row row = entries.get(number - 1).row();
                    if (!row.selectable()) throw new IOException("#" + number + " 暂不能收录。" + row.detail());
                }
            }
            return new Selection(this, chosen.stream().map(n -> entries.get(n - 1)).toList());
        }
    }

    public static final class Selection {
        private final Plan plan;
        private final List<LegacyImportReview> selected;

        private Selection(Plan plan, List<LegacyImportReview> selected) {
            this.plan = plan;
            this.selected = List.copyOf(selected);
        }

        public String confirmation() {
            int files = 0, fresh = 0;
            long bytes = 0;
            var summary = new StringBuilder();
            for (var entry : selected) {
                Row row = entry.row();
                if (row.status() == Status.READY) {
                    fresh++;
                    files += row.files();
                    bytes += row.bytes();
                }
                summary.append('\n').append(row.line());
            }
            return "已选择 " + selected.size() + " 项，预计新收录 " + fresh + " 篇，历史副本共 " + files
                    + " 个文件，" + bytes + " 字节。阅读版、暂存和 Git 另需空间。"
                    + "\n请确认有权复制所选材料并已核对隐私，尤其注意 PDF 和插图内的可见署名。"
                    + "\n只读来源，在当前论文库为每篇新稿建立独立本地 Git。"
                    + "\n不会覆盖旧稿、导入玩家身份、联网、执行来源脚本、启动研究或增加好感。旧证据不计为本机验证。"
                    + "\n中断后可重新预检，已收录版本仅定位原件。" + summary;
        }

        /** Invoke only after presenting confirmation() and obtaining the player's confirmation. */
        public Result run() throws IOException { return run(() -> false); }

        /** Cancel between papers. Reopening the same shelf verifies completed receipts before retrying. */
        public Result run(BooleanSupplier cancelled) throws IOException {
            if (cancelled == null) throw new IOException("缺少批次中断检查。");
            var results = new ArrayList<Item>();
            var current = new HashMap<String, LegacyImportReview>();
            boolean stopped = false;
            for (var entry : selected) {
                int number = entry.row().number();
                if (stopped || Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
                    stopped = true;
                    results.add(new Item(number, Status.DEFERRED, "", "已中断，尚未处理"));
                    continue;
                }
                if (results.isEmpty()) {
                    // Look up the original directory, never the new occupant of its former row number.
                    for (var fresh : plan.roots.review(plan.notebook).entries()) {
                        current.put(fresh.candidate().directory(), fresh);
                    }
                }
                try {
                    var fresh = current.get(entry.candidate().directory());
                    results.add(archive(entry, fresh));
                } catch (IOException | RuntimeException failure) {
                    if (failure instanceof InterruptedIOException) Thread.currentThread().interrupt();
                    results.add(new Item(number, Status.FAILED, "", "未能确认入库，请检查源文件、目标空间和 Git 后重新预检"));
                }
            }
            return new Result(results);
        }

        private Item archive(LegacyImportReview entry, LegacyImportReview fresh) throws IOException {
            int number = entry.row().number();
            if (fresh == null || !entry.candidate().equals(fresh.candidate())) {
                return new Item(number, Status.CHANGED, "", "源文件、登记或冲突状态已变化，请重新预检");
            }
            if (!fresh.row().selectable()) return new Item(number, fresh.row().status(), "", fresh.row().detail());
            if (!fresh.fingerprint().equals(entry.fingerprint())) {
                return new Item(number, Status.CHANGED, "", "材料摘要已变化，请重新预检");
            }
            plan.roots.check();
            String fingerprint = entry.fingerprint();
            if (entry.row().status() == Status.ALREADY || fresh.row().status() == Status.ALREADY) {
                var found = plan.notebook.findLegacy(fingerprint);
                if (found.isPresent()) return new Item(number, Status.ALREADY, found.get(), "已收录，已核对原条目");
                return new Item(number, Status.CHANGED, "", "已收录条目已移走，不自动重建");
            }
            var material = LegacyCopy.prepare(plan.roots.source, entry.candidate());
            if (!material.fingerprint().equals(fingerprint)) throw new IOException();
            plan.roots.check();
            var receipt = plan.notebook.importLegacyReceipt(material);
            plan.roots.check();
            String id = receipt.paper().id();
            if (!receipt.created()) return new Item(number, Status.ALREADY, id, "已收录，已核对原条目");
            return new Item(number, Status.IMPORTED, id, entry.row().pdfOnly() ? "已只读收录 PDF" : "已收录历史稿");
        }
    }

    public record Item(int number, Status status, String paperId, String detail) {}

    public record Result(List<Item> items) {
        public Result { items = List.copyOf(items); }

        public String report() {
            long imported = items.stream().filter(i -> i.status() == Status.IMPORTED).count();
            long already = items.stream().filter(i -> i.status() == Status.ALREADY).count();
            long pending = items.size() - imported - already;
            var text = new StringBuilder("本批新收录 ").append(imported).append(" 篇，已收录 ").append(already)
                    .append(" 篇，待处理 ").append(pending).append(" 篇。旧证据未计入验证，未启动研究。");
            for (var item : items) text.append("\n#").append(item.number()).append("  ·  ").append(item.detail());
            if (pending > 0) text.append("\n请重新预检后再选待处理项，已收录版本不会重复创建。");
            return text.toString();
        }
    }
}
