package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Candidate;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Kind;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Read-only local migration summary. Do not copy source prose, titles, IDs or absolute paths into the report. */
final class StudioMigration {
    private static final int DETAILS_PER_GROUP = 20;
    private static final Set<Issue> CONFLICTS = Set.of(Issue.AMBIGUOUS_MAIN, Issue.CONFLICTING_LEAN,
            Issue.DUPLICATE_ID, Issue.DUPLICATE_CONTENT, Issue.NAME_COLLISION);
    private static final Set<Issue> INCOMPLETE = Set.of(Issue.MISSING, Issue.EMPTY, Issue.UNREADABLE,
            Issue.FILE_CHANGED, Issue.LINK_OR_SPECIAL, Issue.TOO_LARGE, Issue.DEPTH_LIMIT, Issue.TOTAL_LIMIT);

    private enum Group {
        CONFLICT("待核对冲突"), INCOMPLETE("资料不全"), REVIEW("需人工复核"),
        MANUSCRIPT("可预选主稿"), PDF("可预选只读 PDF");
        final String label;
        Group(String label) { this.label = label; }
    }

    private StudioMigration() {}

    static String report(Path workspace, Path collection) throws IOException {
        if (workspace == null || collection == null || !workspace.isAbsolute() || !collection.isAbsolute()) {
            throw new IOException("请指定本机旧工作区和当前论文库的绝对路径。");
        }
        LegacyPreview.Report preview;
        List<PaperStore.Paper> shelf;
        var occupied = new HashSet<String>();
        try {
            preview = LegacyPreview.scan(workspace, collection, LegacyPreview.DEFAULT);
        } catch (IOException | DirectoryIteratorException | SecurityException error) {
            throw new IOException("无法预检。请选择两个互不重叠、可读取且不含链接的本机目录。");
        }
        try {
            shelf = new PaperStore(collection).list();
            // PaperStore skips damaged entries when reading the shelf, but their names still
            // block new workspaces. Compare names without resolving paths supplied by a source.
            if (!Files.notExists(collection, LinkOption.NOFOLLOW_LINKS)) {
                try (var entries = Files.newDirectoryStream(collection)) {
                    for (var entry : entries) {
                        String name = key(entry.getFileName().toString());
                        if (name.startsWith("paper-")) occupied.add(name);
                    }
                }
            }
        } catch (IOException | DirectoryIteratorException | SecurityException error) {
            throw new IOException("无法比对当前论文库。请核对论文库位置和读取权限后再预检。");
        }
        var ids = new HashSet<String>();
        var titles = new HashSet<String>();
        for (var book : shelf) {
            ids.add(key(book.id()));
            titles.add(key(book.title()));
        }

        // Title alone cannot establish identity. A missing or reused ID still needs review.
        var uncertainTitles = preview.papers().stream()
                .filter(p -> p.paperId().isBlank() || p.issues().contains(Issue.DUPLICATE_ID))
                .map(p -> key(LegacyCopy.title(p))).collect(Collectors.toSet());
        var groups = new EnumMap<Group, List<String>>(Group.class);
        for (Group group : Group.values()) groups.put(group, new ArrayList<>());
        int number = 0, indexed = 0, registered = 0, present = 0;
        for (var paper : preview.papers()) {
            number++;
            if (paper.indexed()) indexed++;
            if (paper.registered()) registered++;
            if (paper.present()) present++;
            boolean sameId = ids.contains(key(paper.paperId()));
            boolean blocked = !sameId && !paper.paperId().isBlank()
                    && occupied.contains("paper-" + key(paper.paperId()));
            String title = key(LegacyCopy.title(paper));
            boolean sameTitle = titles.contains(title);
            boolean repeated = sameTitle || paper.issues().contains(Issue.DUPLICATE_TITLE);
            boolean uncertain = repeated && uncertainTitles.contains(title);
            var group = group(paper, sameId || blocked || uncertain, preview.issues().contains(Issue.ENTRY_LIMIT));
            String detail = detail(number, paper);
            if (sameId) detail += "，当前书架有同一编号";
            if (blocked) detail += "，目标目录名已占用，未确认是同一篇。请先在「工具 → 检查论文库」核对清单，勿覆盖";
            if (sameTitle) detail += "，当前书架有同名论文";
            if (repeated && !sameId && !uncertain) detail += "，同名不同编号，分别保留并核对文件摘要";
            if (uncertain) detail += "，请先核对原稿编号和来源";
            for (String hint : paper.recoveryHints()) detail += "，" + hint;
            groups.get(group).add(detail);
        }
        var text = new StringBuilder("旧论文迁移预检  ·  仅读取本机资料，未迁入论文，未启动研究。\n")
                .append("候选 ").append(number).append(" 项，索引登记 ").append(indexed)
                .append(" 项，子模块登记 ").append(registered).append(" 项，发现目录 ").append(present).append(" 个。\n")
                .append("已识别材料共 ").append(preview.bytes()).append(" 字节。已与当前书架可识别的 ")
                .append(shelf.size()).append(" 篇论文比对编号和题名。同名需核对，不能据此合并。\n");
        if (!preview.issues().isEmpty()) text.append("扫描提示  ·  ").append(describe(preview.issues())).append("。\n");
        if (number == 0) text.append("未找到候选论文。\n");
        for (String hint : preview.recoveryHints()) text.append(hint).append('\n');
        for (var group : Group.values()) {
            var details = groups.get(group);
            if (details.isEmpty()) continue;
            text.append('\n').append(group.label).append("  ·  ").append(details.size()).append(" 项\n");
            details.stream().limit(DETAILS_PER_GROUP).forEach(line -> text.append(line).append('\n'));
            if (details.size() > DETAILS_PER_GROUP) {
                text.append("另有 ").append(details.size() - DETAILS_PER_GROUP).append(" 项未展开。\n");
            }
        }
        return text.append("\n没有读取 Git 历史或执行来源脚本。PDF 仅检查文件头。")
                .append("实际迁入前请逐篇核对授权、署名、附件和版本。").toString();
    }

    private static String key(String label) {
        // Match batch import and collection copy without changing the original path spelling.
        return Normalizer.normalize(label.strip(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    private static Group group(Candidate paper, boolean collision, boolean truncated) {
        var issues = paper.issues();
        if (collision || issues.stream().anyMatch(CONFLICTS::contains)) return Group.CONFLICT;
        if (truncated || paper.items().isEmpty() || issues.stream().anyMatch(INCOMPLETE::contains)) {
            return Group.INCOMPLETE;
        }
        if (issues.stream().anyMatch(i -> i != Issue.PDF_ONLY && i != Issue.NO_MAIN
                && i != Issue.UNREGISTERED && i != Issue.DUPLICATE_TITLE)) {
            return Group.REVIEW;
        }
        if (paper.items().stream().anyMatch(i -> i.kind() == Kind.MAIN && i.bytes() > 0)) return Group.MANUSCRIPT;
        return issues.contains(Issue.PDF_ONLY) ? Group.PDF : Group.INCOMPLETE;
    }

    private static String detail(int number, Candidate paper) {
        // Only a single plain directory label can identify an entry. Never echo registry-only strings.
        String name = paper.directory();
        String label = paper.present() && name.matches("[\\p{L}\\p{N} _.-]{1,48}") ? "  " + name : "";
        String count = paper.items().size() + " 个文件";
        if (paper.items().stream().anyMatch(item -> item.kind() == Kind.MAIN && item.bytes() == 0)) {
            count += "，主稿为空，请从备份恢复后重新预检";
        }
        if (paper.issues().contains(Issue.NO_MAIN) && !paper.issues().contains(Issue.PDF_ONLY)) {
            count += "，请核对主稿文件名和所在目录，补齐缺失的源码";
        }
        if (!paper.leanVersion().isBlank()) count += "，Lean " + paper.leanVersion();
        return "#" + number + label + "  ·  " + count
                + (paper.issues().isEmpty() ? "" : "，" + describe(paper.issues()));
    }

    private static String describe(Set<Issue> issues) {
        return issues.stream().sorted().map(issue -> switch (issue) {
            case MISSING -> "缺少本机目录";
            case EMPTY -> "目录为空";
            case NO_MAIN -> "未识别主稿";
            case AMBIGUOUS_MAIN -> "多个主稿候选，请在副本中确认唯一主稿后重试";
            case PDF_ONLY -> "只有 PDF 可供阅读";
            case BAD_PDF_HEADER -> "PDF 文件头异常，请从原稿重新导出 PDF 后重试";
            case MISSING_LEAN_LOCK -> "缺少 Lean 版本锁";
            case UNPINNED_LEAN -> "Lean 版本待核实";
            case CONFLICTING_LEAN -> "Lean 版本锁不一致";
            case BAD_REFERENCE -> "不安全的路径已跳过";
            case BAD_METADATA -> "旧记录格式异常";
            case DUPLICATE_ID -> "旧库编号重复";
            case DUPLICATE_TITLE -> "旧库题名重复";
            case DUPLICATE_CONTENT -> "旧库主稿或 PDF 内容相同";
            case NAME_COLLISION -> "目录重名";
            case LINK_OR_SPECIAL -> "已跳过链接或特殊文件";
            case FILE_CHANGED -> "文件正在变化，请稍后复查";
            case UNREADABLE -> "部分资料不可读";
            case TOO_LARGE -> "已跳过过大文件";
            case DEPTH_LIMIT -> "未扫描更深层目录";
            case ENTRY_LIMIT -> "达到条目上限，部分目录未扫描";
            case TOTAL_LIMIT -> "达到容量上限，部分文件未扫描";
            case PRIVATE_OMITTED -> "已排除私密或隐藏项目";
            case UNRECOGNIZED_OMITTED -> "已跳过未识别格式";
            case POSSIBLE_IDENTITY -> "可能含身份或凭据信息";
            case UNREGISTERED -> "旧库未登记";
        }).collect(Collectors.joining("，"));
    }
}
