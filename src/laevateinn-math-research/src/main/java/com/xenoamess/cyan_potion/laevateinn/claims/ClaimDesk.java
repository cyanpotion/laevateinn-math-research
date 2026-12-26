package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimForm.Entry;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimLocator.Candidate;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.claims.ClaimStore.digest;

/** Player annotations for an immutable edition. Does not issue any verification receipts. */
public final class ClaimDesk {
    private static final String PDF = "导入的 PDF 没有可核对的稿源。请在研究笔记中保存英文正文，再清点结论。";
    private static final String GUIDE = """
            # 编号｜行号｜英文结论｜前提｜依赖编号｜证据位置｜Lean 声明名
            # 从正文第 1 行起计，按全角竖线分栏。依赖用逗号分隔。缺项可留空，无前提请写「无」。
            # 示例  C1｜1｜Every finite tree with at least two vertices has a leaf.｜n ≥ 2｜｜Proof 1｜Tree.hasLeaf
            # 候选行可能被截短或漏检。请补齐全文、删掉误报，跨版沿用同一结论的编号。保留首行。
            """;

    private ClaimDesk() { }

    /** Read the requested edition, including its own annotations and adjacent change summary. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return "请先保存一版英文正文。";
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) return PDF;
        return describe(notebook, gameHome, load(notebook, paperId, edition, new ClaimStore(profile)));
    }

    /** Candidates are suggested only when no annotations exist for this edition. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var page = editable(notebook, paperId, edition, new ClaimStore(profile));
        var rows = page.saved() ? page.entries : suggestions(page);
        return page.binding(profile) + GUIDE + ClaimForm.format(rows);
    }

    /** Save only the form confirmed by the player. A stale form must be reopened. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        var store = new ClaimStore(profile);
        var page = editable(notebook, paperId, edition, store);
        if (form == null || form.length() > 4 * 1024 * 1024
                || !form.replace("\r\n", "\n").startsWith(page.binding(profile))) {
            throw new IOException("表单、清单或稿件已有变化，请重新打开后核对。");
        }
        var entries = ClaimForm.parse(form, page.lines);
        if (entries.isEmpty()) throw new IOException("请至少填写一项结论。");
        String payload = ClaimForm.format(entries);
        // A unique generation rejects old dialogs even after reverting to identical annotations.
        String body = UUID.randomUUID() + "\n" + payload;
        String record = digest(page.key + "\n" + body) + "\n" + body;
        store.write(paperId, edition, page.record, record);
        return "已保存到玩家本机档案。\n" + describe(notebook, gameHome,
                new Page(paperId, edition, page.key, page.lines, page.candidates, entries, page.previous, record));
    }

    private record Page(String id, int edition, String key, int lines, List<Candidate> candidates, List<Entry> entries,
                        List<Entry> previous, String record) {
        boolean saved() { return !record.isEmpty(); }

        String binding(Path profile) {
            return "# 结论清单 · 第 " + edition + " 版 · "
                    + digest(profile.toAbsolutePath().normalize() + "\n" + key + "\n" + record) + "\n";
        }
    }

    private static Page editable(Notebook notebook, String id, int edition, ClaimStore store) throws IOException {
        var kind = notebook.kind(id);
        if (kind == Notebook.Kind.IMPORTED) throw new IOException(PDF);
        if (edition < 1 || notebook.store().open(id).versions().size() != edition || kind != Notebook.Kind.NOTES) {
            throw new IOException("请在最新研究笔记中填写结论清单。");
        }
        return load(notebook, id, edition, store);
    }

    private static Page load(Notebook notebook, String id, int edition, ClaimStore store) throws IOException {
        String source = source(notebook, id, edition);
        String body = notebook.draft(id, edition).map(Notebook.Draft::body).orElse(source);
        int lineCount = (int) body.lines().count();
        String key = key(id, edition, source);
        String record = store.read(id, edition);
        var entries = decode(key, record, lineCount);
        List<Entry> previous = List.of();
        if (edition > 1) {
            String older = store.read(id, edition - 1);
            if (!older.isEmpty()) {
                String prior = source(notebook, id, edition - 1);
                previous = decode(key(id, edition - 1, prior), older, (int) prior.lines().count());
            }
        }
        return new Page(id, edition, key, lineCount, ClaimLocator.find(body), entries, previous, record);
    }

    private static String source(Notebook notebook, String id, int edition) throws IOException {
        var versions = notebook.store().open(id).versions();
        if (edition < 1 || edition > versions.size()) throw new IOException("所选稿件版本不存在。");
        var file = versions.get(edition - 1).source();
        var attributes = RecoveryFiles.attributes(file);
        if (!attributes.isRegularFile() || attributes.size() > 4 * 1024 * 1024) {
            throw new IOException("请检查存档稿源和文件大小。");
        }
        return notebook.store().readVersion(id, edition);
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
            if (rows.size() == ClaimForm.MAX_ENTRIES) break;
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

    private static String describe(Notebook notebook, Path gameHome, Page page) {
        var entries = page.entries;
        var text = new StringBuilder("数学结论清单 · 第 " + page.edition + " 版 · 正文 " + page.lines + " 行\n");
        var marked = entries.stream().map(Entry::line).collect(Collectors.toSet());
        var missed = page.candidates.stream().map(Candidate::line).filter(line -> !marked.contains(line)).toList();
        text.append("候选 ").append(page.candidates.size()).append(" 行，已标注 ").append(entries.size()).append(" 项。");
        if (!missed.isEmpty()) {
            text.append("\n尚未标注的候选行 ").append(list(missed)).append("。");
        }
        if (page.candidates.size() > ClaimForm.MAX_ENTRIES) {
            text.append("\n候选超出上限，表单仅预填前 ").append(ClaimForm.MAX_ENTRIES).append(" 项。");
        }
        if (page.saved()) {
            for (var row : entries.stream().limit(12).toList()) {
                text.append('\n').append(row.id()).append(" · 第 ").append(row.line()).append(" 行");
                if (!row.dependencies().isEmpty()) text.append(" · 依赖 ").append(list(row.dependencies()));
            }
            if (entries.size() > 12) text.append("\n仅列出前 12 项定位。");
            missing(text, "结论", entries.stream().filter(e -> e.statement().isBlank()).toList());
            missing(text, "前提", entries.stream().filter(e -> e.premises().isBlank()).toList());
            missing(text, "证据位置", entries.stream().filter(e -> e.evidence().isBlank()).toList());
            missing(text, "Lean 声明名", entries.stream().filter(e -> e.lean().isBlank()).toList());
            text.append('\n').append(ClaimMapping.report(notebook, page.id, page.edition, gameHome, entries));
            if (page.edition > 1) {
                text.append('\n').append(page.previous.isEmpty() ? "上一版未保存清单，无法对照。"
                        : ClaimChanges.report(page.previous, entries));
            }
        } else {
            text.append("\n本版尚未保存清单。请在最新研究笔记逐条标注。");
            if (!page.previous.isEmpty()) {
                text.append("\n上版编号 ").append(list(page.previous.stream().map(Entry::id).toList()))
                        .append("。请为同一结论保留原编号。");
            }
        }
        return text.append("\n定位仅按标题和常见环境匹配。请另查未编号的结论、附录与补编。")
                .append("\n证据位置和名称仅供核对。未重放 Lean，未运行本机 Comparator，未作官方核验。")
                .toString();
    }

    private static void missing(StringBuilder text, String field, List<Entry> rows) {
        if (rows.isEmpty()) return;
        text.append('\n').append(field).append("待补 ").append(rows.size()).append(" 项 · ")
                .append(list(rows.stream().map(Entry::id).toList()));
    }

    private static String list(List<?> values) {
        return values.stream().limit(12).map(Object::toString).collect(Collectors.joining("、"))
                + (values.size() > 12 ? "…" : "");
    }
}
