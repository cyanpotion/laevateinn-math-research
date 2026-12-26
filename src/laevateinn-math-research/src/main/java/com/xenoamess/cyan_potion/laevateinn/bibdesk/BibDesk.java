package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Invalid;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Work;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Personal reference drawer. Only the local editor exposes metadata or accepts imports. */
public final class BibDesk {
    private static final int PAGE = 15;
    private static final String HELP = """
            % 本机文献库。粘贴一条或多条 BibTeX，确认后仅保存公开书目字段。
            % 每条必填 title。附件、网址、私注、摘要不收录。请勿粘贴凭据或非公开材料。
            % 也可单独输入以下任一指令，查看时不会改动文献库。
            % 查看=引用键    引用=键一,键二    查找=题名或作者或 DOI    目录=2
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
        String intro = "文献库  ·  本机共 " + catalog.size() + " 条\n"
                + "打开本机编辑框，可粘贴 BibTeX、查找文献或复制引用。\n";
        if (paperId == null || paperId.isBlank() || edition < 1) return intro + "保存草稿后即可对照引用键。";
        BibliographyIndex.Report index;
        try {
            String source = notebook.store().readVersion(paperId, edition);
            if (source.startsWith("% Read-only PDF import.")) return intro + "这份 PDF 没有可对照的论文源码。";
            index = BibliographyIndex.scanText(source);
        } catch (IOException invalid) {
            return intro + "本版源码无法读取或索引，请确认存档完整。";
        }
        var keys = index.citations().stream().filter(c -> !c.bibliographyOnly())
                .map(BibliographyIndex.Citation::key).collect(Collectors.toSet());
        long matches = keys.stream().filter(catalog::containsKey).count();
        return intro + "第 " + edition + " 版主稿识别 " + keys.size() + " 个不同的正文引用键，库中匹配 "
                + matches + " 个，未匹配 " + (keys.size() - matches) + " 个。"
                + (index.incomplete() ? "\n存在未解析语法或外部文件，盘点不完整。" : "")
                + "\n只对照键名。文内书目或外部数据库可能另有记录，仍须在第 6 步查原文。";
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
        return HELP + list(List.copyOf(catalog.values()).reversed(), 1).lines()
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
     * @param form native-only form or pasted BibTeX
     * @return local feedback, an entry, a page or a copyable citation
     * @throws IOException if the library cannot be read or saved
     */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (form == null || form.length() > 512 * 1024) return "未保存。请分批粘贴，每批不超过 524288 个字符。";
        var library = new LocalLibrary(profile);
        try {
            String text = form.strip().replaceFirst("^\ufeff", "");
            String action = text.lines().map(String::strip).filter(s -> !s.isEmpty() && !s.startsWith("%"))
                    .findFirst().orElse("");
            if (action.isEmpty()) return "文献库未更改。请输入查看指令或粘贴 BibTeX 条目。";
            if (action.startsWith("@")) return library.add(new BibText(text).parse());
            if (text.lines().map(String::strip).filter(s -> !s.isEmpty() && !s.startsWith("%")).count() > 1) {
                throw new Invalid("只读查询与导入请分开操作。");
            }
            var pair = action.split("=", 2);
            if (pair.length != 2 || pair[1].isBlank()) throw new Invalid("请粘贴 BibTeX 或按说明输入查询指令。");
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
                    var found = works.values().stream().filter(work -> work.bib().toLowerCase(Locale.ROOT)
                            .contains(needle)).toList().reversed();
                    yield list(found, 1) + (found.size() > PAGE ? "\n请缩小搜索范围，查找仅列出最近的 15 条。" : "");
                }
                case "目录" -> {
                    if (!value.matches("[1-9][0-9]{0,3}")) throw new Invalid("请输入正确的目录页码。");
                    yield list(List.copyOf(works.values()).reversed(), Integer.parseInt(value));
                }
                default -> throw new Invalid("请使用查看、引用、查找、目录，或直接粘贴 BibTeX。");
            };
        } catch (Invalid invalid) {
            return "未保存。" + invalid.getMessage();
        }
    }

    private static String cite(Map<String, Work> works, String value) {
        var keys = new LinkedHashSet<String>();
        for (String part : value.split("[,，]", 21)) {
            String key = part.strip();
            if (!works.containsKey(key) || keys.size() == 20) throw new Invalid("请提供库中已有的键，每次最多 20 个。");
            keys.add(key);
        }
        return "可复制到 LaTeX 源码，书目须另行加入论文。\n\\cite{" + String.join(",", keys) + "}";
    }

    private static String list(List<Work> items, int page) {
        if (items.isEmpty()) return "暂无条目。";
        int pages = (items.size() + PAGE - 1) / PAGE;
        if (page > pages) throw new Invalid("最多 " + pages + " 页。");
        var out = new StringBuilder("共 " + items.size() + " 条  ·  第 " + page + " / " + pages + " 页");
        for (Work item : items.subList((page - 1) * PAGE, Math.min(items.size(), page * PAGE))) {
            String title = item.fields().get("title");
            out.append("\n\\cite{").append(item.key()).append("}  ")
                    .append(title.codePointCount(0, title.length()) <= 72 ? title
                            : title.substring(0, title.offsetByCodePoints(0, 72)) + "…");
        }
        return out.toString();
    }
}
