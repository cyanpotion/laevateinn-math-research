package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Desktop-only, read-only keyword lookup. Never retain a query or send hits to another service. */
public final class SearchDesk {
    private static final int MAX_HITS = 32;
    private static final int MAX_EDITIONS = 60;
    private static final int MB = 1024 * 1024;
    private static final String MISSING = "请从书架打开一篇有存档的论文，再选择要查阅的版本。";
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)[/\\\\@\\p{Cc}\\p{Cf}]|sk-|gh[pousr]_|github_pat|token|password|bearer|secret|api.?key|[a-z0-9_-]{32}");

    private SearchDesk() {}

    /** Describe the selected edition only. Do not inspect another paper's text on opening. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Paper selected = selected(notebook, paperId, edition);
        if (selected == null) return MISSING;
        String id = paperId.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
                ? paperId : label(paperId);
        String scope = "跨文检索 · 本机只读\n当前选中第 " + edition + " 版，共 " + selected.versions().size() + " 版。"
                + "\n论文编号 " + id;
        try {
            var archive = selected.versions().get(edition - 1);
            if (Files.size(archive.source()) > 2 * MB) return scope + "\n源码超过 2 MiB。请改查较小版本。";
            String source = notebook.store().readVersion(paperId, edition, 2 * MB);
            scope += source.startsWith("% Read-only PDF import.") ? "\n已导入 PDF，检索依赖可提取的文字层。"
                    : "\n稿源共 " + source.lines().count() + " 行。只查这份存档，不读取未存档的编辑。";
        } catch (IOException unreadable) {
            return scope + "\n无法核对这一版的稿源，请检查存档。";
        }
        return scope
                + "\n在表单填写词句。默认仅查本篇所选版本，改成「书架」才查整个本机论文集合。"
                + "\n可限定旧版、章节或定理。结果标出源码行号，导入的 PDF 标出页码。"
                + "\n检索不会联网或保存查询，命中位置需要对照原稿核实。";
    }

    /** Local confirmation dialog. No authorization to expand a search comes from the manuscript. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        return """
                词句=
                范围=本篇
                版本=所选
                类型=全文
                章节=
                # 范围可改为书架，或用英文逗号分隔论文编号
                # 版本可改为最新、旧版、全部、2 或 1-3
                # 类型可改为定理、标题或结论卡。结论卡仅查最新稿
                # 章节可填小标题中的词语，留空查所有章节
                """;
    }

    /** The shared editor's confirmation action executes a single query. It writes no file. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        Query query;
        try {
            query = Query.parse(form, paperId);
        } catch (IllegalArgumentException malformed) {
            return "未开始检索。请填写 1 至 128 字的词句，按模板选定范围、版本和类型。"
                    + "结论卡只支持所选或最新版本，不支持章节筛选。";
        }
        if (selected(notebook, paperId, edition) == null) return MISSING;
        Search search = new Search(notebook.store(), query, gameHome);
        try {
            search.run(paperId, edition);
        } catch (IOException failed) {
            return "无法列出论文，请核对本机论文目录的读取权限。";
        }
        return search.results();
    }

    private static Paper selected(Notebook notebook, String paperId, int edition) {
        if (paperId == null || edition < 1) return null;
        try {
            var paper = notebook.store().open(paperId);
            return edition <= paper.versions().size() ? paper : null;
        } catch (IOException unavailable) {
            return null;
        }
    }

    private record Query(String phrase, Set<String> ids, String version, int first, int last, String type,
                         String section) {
        static Query parse(String form, String paperId) {
            if (form == null || form.length() > 2048 || paperId == null) throw new IllegalArgumentException();
            var fields = new HashMap<String, String>();
            for (String raw : form.lines().toList()) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int split = line.indexOf('=');
                if (split <= 0 || fields.put(line.substring(0, split).strip(), line.substring(split + 1).strip()) != null)
                    throw new IllegalArgumentException();
            }
            String phrase = fields.getOrDefault("词句", "");
            String scope = fields.getOrDefault("范围", "本篇");
            String version = fields.getOrDefault("版本", "所选");
            String type = fields.getOrDefault("类型", "全文");
            String section = fields.getOrDefault("章节", "");
            if (!Set.of("词句", "范围", "版本", "类型", "章节").containsAll(fields.keySet())
                    || phrase.isBlank() || phrase.codePointCount(0, phrase.length()) > 128 || section.length() > 128
                    || !Set.of("全文", "定理", "标题", "结论卡").contains(type)
                    || type.equals("结论卡") && (!section.isEmpty() || !Set.of("所选", "最新").contains(version)))
                throw new IllegalArgumentException();
            var ids = new HashSet<String>();
            if (scope.equals("本篇")) ids.add(paperId);
            else if (!scope.equals("书架")) {
                for (String id : scope.split("[,，]", -1)) {
                    if (!id.strip().matches("[A-Za-z0-9_-]{1,96}")) throw new IllegalArgumentException();
                    ids.add(id.strip());
                }
            }
            int first = 0, last = 0;
            if (!Set.of("所选", "最新", "全部", "旧版").contains(version)) {
                if (!version.matches("[1-9][0-9]{0,6}(-[1-9][0-9]{0,6})?")) throw new IllegalArgumentException();
                String[] values = version.split("-");
                first = Integer.parseInt(values[0]);
                last = Integer.parseInt(values[values.length - 1]);
                if (first > last) throw new IllegalArgumentException();
            }
            return new Query(phrase, ids, version, first, last, type, section);
        }

        boolean accepts(int number, int current, int latest) {
            return switch (version) {
                case "全部" -> true;
                case "旧版" -> number < latest;
                case "最新" -> number == latest;
                case "所选" -> number == current;
                default -> number >= first && number <= last;
            };
        }
    }

    private static final class Search {
        private final PaperStore store;
        private final Query query;
        private final Path gameHome;
        private final Set<String> hits = new LinkedHashSet<>();
        private int attempted, skipped, completed, bytes;
        private boolean partial;

        Search(PaperStore store, Query query, Path gameHome) {
            this.store = store;
            this.query = query;
            this.gameHome = gameHome;
        }

        void run(String paperId, int edition) throws IOException {
            List<Paper> papers = store.list();
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < papers.size(); i++) {
                Paper paper = papers.get(i);
                if (!query.ids.isEmpty() && !query.ids.contains(paper.id())) continue;
                if (!seen.add(paper.id())) continue;
                int latest = paper.versions().size();
                int current = paper.id().equals(paperId) ? edition : latest;
                for (var version : paper.versions().reversed()) {
                    if (!query.accepts(version.number(), current, latest)) continue;
                    if (hits.size() >= MAX_HITS || attempted >= MAX_EDITIONS || Thread.currentThread().isInterrupted()) {
                        partial = true;
                        return;
                    }
                    attempted++;
                    String prefix = "书架 " + (i + 1) + " · " + label(paper.title()) + " · 第 " + version.number() + " 版";
                    try {
                        inspect(paper, version, prefix);
                        completed++;
                    } catch (IOException | IllegalArgumentException invalid) {
                        skipped++;
                    }
                }
            }
            if (!seen.containsAll(query.ids)) partial = true;
        }

        private void reserve(Path path, int max) throws IOException {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !path.toRealPath().equals(path)) throw new IOException();
            long size = Files.size(path);
            if (size > max || size + bytes > 24 * MB) throw new IOException();
            bytes += (int) size;
        }

        private void inspect(Paper paper, PaperStore.Version version, String prefix) throws IOException {
            if (query.type.equals("结论卡")) {
                reserve(version.source(), 2 * MB);
                if (version.number() != paper.versions().size()) throw new IOException();
                reserve(paper.directory().resolve("research/claims.json"), 2 * MB);
                var rules = new RuleLoader(gameHome.resolve("math_research_public"));
                KnowledgeIndex index = KnowledgeIndex.rebuild(store, rules, Set.of(paper.id()));
                if (index.unavailable().containsKey(paper.id())) throw new IOException();
                var filter = new KnowledgeIndex.Query(query.phrase, paper.id(), "", Set.of(), "");
                for (var hit : index.search(filter)) {
                    if (hit.entry().pin().edition() != version.number()) throw new IOException();
                    var claim = hit.entry().claim();
                    add(prefix + " · 结论 " + label(claim.id()) + " · " + label(claim.locations().getFirst()));
                    if (hits.size() >= MAX_HITS) break;
                }
                return;
            }
            String source = store.readVersion(paper.id(), version.number(), Math.min(2 * MB, 24 * MB - bytes));
            bytes += source.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            var pending = new LinkedHashSet<String>();
            var scan = new TextSearch(query.phrase, query.type, query.section, where -> {
                pending.add(prefix + " · " + where);
                return hits.size() + pending.size() < MAX_HITS;
            });
            if (source.startsWith("% Read-only PDF import.")) {
                byte[] pdf = store.readPdf(paper.id(), version.number(), Math.min(8 * MB, 24 * MB - bytes));
                bytes += pdf.length;
                scan.pdf(pdf);
            } else {
                scan.tex(source);
            }
            pending.forEach(this::add);
            partial |= scan.partial;
        }

        private void add(String result) {
            hits.add(result);
            if (hits.size() >= MAX_HITS) partial = true;
        }

        private String results() {
            String message = "跨文检索 · 本机只读\n已查 " + completed + " 版，命中 " + hits.size() + " 处。";
            if (!hits.isEmpty()) message += "\n" + String.join("\n", hits);
            else if (attempted == 0) message += " 所选范围没有可读版本，请核对论文编号和版本。";
            else message += " 可尝试缩短词句或改查全文。";
            if (skipped > 0) message += "\n跳过 " + skipped + " 版。请检查存档、结论清单、文本层或文件大小。";
            if (partial) message += "\n仅显示部分范围。请缩小检索范围或检查论文编号、长行与结果上限。";
            return message;
        }
    }

    static String label(String text) {
        if (text.isBlank() || text.length() > 256 || PRIVATE.matcher(text).find()) return "（已隐藏）";
        return text.codePointCount(0, text.length()) > 26 ? text.substring(0, text.offsetByCodePoints(0, 26)) + "…" : text;
    }
}
