package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Invalid;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Work;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Personal reference drawer. Only the local editor exposes metadata or accepts imports. */
public final class BibDesk {
    private static final int PAGE = 15;
    private static final String HELP = """
            % 本机文献库。一次粘贴一种格式，确认后仅保存常用公开书目字段。请勿粘贴凭据或私人信息。
            % BibTeX 必填 title。RIS 每条从 TY  - JOUR 等开始、以 ER  - 结束，必填 TI 或 T1。
            % RIS 忽略外部编号并自动生成引用键。附件、网址、私注、摘要不收录。
            % 可用 @comment{…} 写多行注释。键名冲突时按本框行号分组提示，整批不保存。
            % 相同 DOI 沿用原键，近似 DOI 不自动合并。请核对提示行的标点和版本。
            % 也可单独输入以下任一指令，查看时不会改动文献库。
            % 查看=引用键    引用=键一,键二    查找=题名或作者或 DOI    目录=2
            % 引用键区分大小写，用中英文逗号分隔。重复键只保留第一次出现的位置。
            % 下方可直接复制引用。以 % 开头的说明行可以保留。
            """;

    private BibDesk() {}

    /**
     * Compare source keys with the profile without exposing titles, keys, authors or local paths.
     *
     * @param notebook open library of manuscripts
     * @param paperId selected paper
     * @param edition positive archived edition
     * @param gameHome unused host directory
     * @param profile player's private profile
     * @return summary of literal matches with scope limitations
     * @throws IOException if the library cannot be read
     */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var catalog = new LocalLibrary(profile).read();
        String intro = reportText("文献库  ·  本机共 ") + catalog.size() + reportText(" 条\n")
                + reportText("打开本机编辑框，可粘贴 BibTeX 或 RIS、查找文献或复制引用。\n");
        if (paperId == null || paperId.isBlank() || edition < 1) return intro + reportText("保存草稿后即可对照引用键。");
        try {
            String summary = compare(notebook, paperId, edition, catalog, false);
            return intro + (summary.isEmpty() ? reportText("这份 PDF 没有可对照的论文源码。") : summary);
        } catch (IOException invalid) {
            return intro + reportText("本版源码无法读取或索引，请确认存档完整。");
        }
    }

    /**
     * Prepare candidate material for explicit review. Only counts and numeric locations can leave the library.
     *
     * @param notebook active collection
     * @param paperId selected paper
     * @param edition archived version
     * @param gameHome unused host directory
     * @param profile player's private profile
     * @return a bounded summary or empty text when there is no evidence to compare
     * @throws IOException if the local catalog cannot be read
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return "";
        var catalog = new LocalLibrary(profile).read();
        if (catalog.isEmpty()) return "";
        try {
            return compare(notebook, paperId, edition, catalog, true);
        } catch (IOException unavailable) {
            return "";
        }
    }

    private static String compare(Notebook notebook, String paperId, int edition, Map<String, Work> catalog,
                                  boolean excerpt) throws IOException {
        var draft = notebook.draft(paperId, edition);
        String source = draft.isPresent() ? draft.orElseThrow().body() : notebook.store().readVersion(paperId, edition);
        if (draft.isEmpty() && source.startsWith("% Read-only PDF import.")) return "";
        var index = BibliographyIndex.scanText(source);
        var keys = index.citations().stream().filter(c -> !c.bibliographyOnly())
                .map(BibliographyIndex.Citation::key).collect(Collectors.toSet());
        if (excerpt && keys.isEmpty()) return "";
        long matches = keys.stream().filter(catalog::containsKey).count();
        String data = reportText("第 ") + edition + reportText(" 版主稿识别 ") + keys.size() + reportText(" 个不同的正文引用键，库中匹配 ")
                + matches + reportText(" 个，未匹配 ") + (keys.size() - matches) + reportText(" 个。")
                + (index.incomplete() ? reportText("\n存在未解析语法或外部文件，盘点不完整。") : "")
                + reportText("\n只对照键名。文内书目或外部数据库可能另有记录，仍须在第 6 步查原文。");
        if (draft.isPresent()) data += reportText("\n按英文草稿正文计行，引用命令仅作线索。");
        if (!excerpt) return data;
        var gaps = index.citations().stream().filter(c -> !c.bibliographyOnly() && !catalog.containsKey(c.key()))
                .map(BibliographyIndex.Citation::keyAt).limit(13).toList();
        if (gaps.isEmpty()) return data;
        return data + reportText("\n未匹配位置") + (gaps.size() > 12 ? reportText("（仅列前 12 处）") : "") + "  "
                + gaps.stream().limit(12).map(p -> "L" + p.line() + ":" + p.column()).collect(Collectors.joining(reportText("、")));
    }

    /**
     * Build the local paste area with copyable citation commands.
     *
     * @param notebook current notebook, unchanged
     * @param paperId selected paper, unused for profile-wide operations
     * @param edition selected edition, unchanged
     * @param gameHome unused host directory
     * @param profile player's private profile
     * @return native-only multiline editor contents
     * @throws IOException if the library cannot be read
     */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var catalog = new LocalLibrary(profile).read();
        return HELP + list(catalog.reversed().values(), 1).lines()
                .map(line -> "% " + line + "\n").collect(Collectors.joining()) + "\n";
    }

    /**
     * Import a batch or run a read-only query. Neither operation changes a paper.
     *
     * @param notebook current notebook, unchanged
     * @param paperId selected paper, unused for profile-wide operations
     * @param edition selected edition, unchanged
     * @param gameHome unused host directory
     * @param profile player's private profile
     * @param form native-only form or pasted BibTeX or RIS
     * @return local feedback, an entry, a page or a copyable citation
     * @throws IOException if the library cannot be read or saved
     */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (form == null) return "未保存。请输入查看指令或粘贴 BibTeX 或 RIS 条目。";
        var library = new LocalLibrary(profile);
        try {
            String text = form.replaceFirst("^(\\s*)\ufeff", "$1");
            var lines = text.lines().map(String::strip).filter(s -> !s.isEmpty() && !s.startsWith("%")).iterator();
            String action = lines.hasNext() ? lines.next() : "";
            if (action.startsWith("\ufeff")) action = action.substring(1).stripLeading();
            if (action.isEmpty()) return "文献库未更改。请输入查看指令或粘贴 BibTeX 或 RIS 条目。";
            if (action.startsWith("@")) return library.addBatch(new BibText(text).entries());
            if (RisText.startsRecord(action)) {
                return library.addBatch(RisText.entries(text))
                        + "\nRIS 仅收录常用书目字段。重开「整理文献」可复制引用键，请核对题名、版本及作者。";
            }
            if (lines.hasNext()) throw new Invalid("只读查询与导入请分开操作。");
            var pair = action.split("=", 2);
            if (pair.length != 2 || pair[1].isBlank()) throw new Invalid("请粘贴 BibTeX、RIS 或按说明输入查询指令。");
            var works = library.read();
            String value = pair[1].strip();
            return switch (pair[0].strip()) {
                case "查看" -> {
                    Work work = works.get(value);
                    if (work == null) throw new Invalid("库中没有此键，请核对大小写。");
                    String preview = work.bib();
                    if (preview.codePointCount(0, preview.length()) > 2400) {
                        preview = preview.substring(0, preview.offsetByCodePoints(0, 2400)) + "\n…条目较长，预览已截短。";
                    }
                    yield "本机条目  ·  尚未核对原文\n\\cite{" + value + "}\n\n" + preview;
                }
                case "引用" -> cite(works, value);
                case "查找" -> {
                    String needle = value.toLowerCase(Locale.ROOT);
                    var found = works.reversed().values().stream().filter(work -> work.bib().toLowerCase(Locale.ROOT)
                            .contains(needle)).toList();
                    yield list(found, 1) + (found.size() > PAGE ? "\n请缩小搜索范围，查找仅列出最近的 15 条。" : "");
                }
                case "目录" -> list(works.reversed().values(), pageNumber(value));
                default -> throw new Invalid("请使用查看、引用、查找、目录，或直接粘贴 BibTeX、RIS。");
            };
        } catch (Invalid invalid) {
            return "未保存。" + invalid.getMessage();
        }
    }

    private static String cite(Map<String, Work> works, String value) {
        var keys = new LinkedHashSet<String>();
        int start = 0;
        for (int i = 0; i <= value.length(); i++) {
            if (i < value.length() && value.charAt(i) != ',' && value.charAt(i) != '，') continue;
            Work work = works.get(value.substring(start, i).strip());
            if (work == null) throw new Invalid("请提供库中已有的键，核对大小写和逗号之间的空项。");
            keys.add(work.key());
            start = i + 1;
        }
        return "可复制到 LaTeX 源码，书目须另行加入论文。\n\\cite{" + String.join(",", keys) + "}";
    }

    private static int pageNumber(String value) {
        if (!value.matches("[1-9][0-9]*")) throw new Invalid("请输入正确的目录页码。");
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException tooLarge) {
            throw new Invalid("请输入正确的目录页码。");
        }
    }

    private static String list(Collection<Work> items, int page) {
        if (items.isEmpty()) return "暂无条目。";
        int pages = Math.ceilDiv(items.size(), PAGE);
        if (page > pages) throw new Invalid("最多 " + pages + " 页。");
        var out = new StringBuilder("共 " + items.size() + " 条  ·  第 " + page + " / " + pages + " 页");
        for (Work item : items.stream().skip((long) (page - 1) * PAGE).limit(PAGE).toList()) {
            String title = item.fields().get("title");
            out.append("\n\\cite{").append(item.key()).append("}  ")
                    .append(title.codePointCount(0, title.length()) <= 72 ? title
                            : title.substring(0, title.offsetByCodePoints(0, 72)) + "…");
        }
        return out.toString();
    }
}
