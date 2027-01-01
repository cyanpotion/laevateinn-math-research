package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/** Desktop-only, read-only keyword lookup. Never retain a query or send hits to another service. */
public final class SearchDesk {
    private static final String HIDDEN = "（已隐藏）";
    private static final String MISSING = "请从书架打开一篇有存档的论文，再选择要查阅的版本。";
    private static final String INSUFFICIENT = "本机可用内存不足，未保留不完整的检索结果。请缩小检索范围后重试。";
    private static final String CANCELLED = "已取消跨文检索，未保留查询和结果。";
    private static final Map<KnowledgeIndex.Status, String> STATUSES = Map.of(
            KnowledgeIndex.Status.PROVED, "已证", KnowledgeIndex.Status.CONJECTURE, "猜想",
            KnowledgeIndex.Status.OBSERVATION, "实验观察", KnowledgeIndex.Status.REFUTED, "已反驳",
            KnowledgeIndex.Status.STALE, "已过期", KnowledgeIndex.Status.UNCHECKED, "待核");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)[/\\\\@\\p{Cc}\\p{Cf}]|sk-|gh[pousr]_|github_pat|token|password|bearer|secret|api.?key|[a-z0-9_-]{32}");

    private SearchDesk() {}

    /** Describe the selected edition only. Do not inspect another paper's text on opening. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Paper selected = selected(notebook, paperId, edition);
        if (selected == null) return reportText(MISSING);
        // The scope field accepts exact IDs copied from this report. Never abbreviate a visible ID.
        String id = paperId.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
                || !PRIVATE.matcher(paperId).find() ? paperId : reportText(HIDDEN);
        String scope = reportText("跨文检索 · 本机只读\n当前选中第 ") + edition + reportText(" 版，共 ") + selected.versions().size() + reportText(" 版。")
                + reportText("\n论文编号 ") + id;
        try {
            String source = notebook.store().readVersion(paperId, edition, Formalization.readBudget());
            scope += source.startsWith("% Read-only PDF import.") ? reportText("\n已导入 PDF，检索依赖可提取的文字层。")
                    : reportText("\n稿源共 ") + source.lines().count() + reportText(" 行。只查这份存档，不读取未存档的编辑。");
        } catch (IOException unreadable) {
            return scope + reportText("\n无法核对这一版的稿源，请检查存档。");
        }
        return scope
                + reportText("\n默认仅查本篇所选版本。查重时用「其他论文」排除本篇所有版本，「书架」则包含本篇。")
                + reportText("\n可限定旧版、章节或定理。结果标出源码行号，导入的 PDF 标出页码。")
                + reportText("\n检索不会联网或保存查询，命中位置需要对照原稿核实。");
    }

    /**
     * Prepare a local discussion preview consisting exclusively of selected-version counts.
     * Never replay a lookup or include shelf labels, search terms, hits or source fragments.
     *
     * @param notebook active local collection
     * @param paperId selected paper
     * @param edition selected archive number
     * @param gameHome reserved desktop context
     * @param profile reserved player context
     * @return a short structural summary, empty for missing or unsupported sources
     * @throws IOException if the collection cannot be inspected
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (Thread.currentThread().isInterrupted() || selected(notebook, paperId, edition) == null) return "";
        try {
            String source = notebook.store().readVersion(paperId, edition, Formalization.readBudget());
            if (source.startsWith("% Read-only PDF import.")) return "";
            String counts = TextSearch.outline(source);
            checkCancelled();
            return counts.isEmpty() ? "" : "本篇第 " + edition + " 版检索范围  ·  " + counts;
        } catch (IOException | CancellationException unavailable) {
            return "";
        }
    }

    /** Local confirmation dialog. No authorization to expand a search comes from the manuscript. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        return template("本篇", "所选", "范围填「其他论文」排除本篇所有版本，填「书架」包含本篇，也可用逗号分隔论文编号");
    }

    /** A shelf search has no implicit current paper, even if one is open on the desk. */
    public static String shelfTemplate() {
        return template("书架", "最新", "确认后只查本机当前书架。范围可改为逗号分隔的论文编号");
    }

    private static String template(String scope, String version, String hint) {
        return """
                词句=
                范围=%s
                版本=%s
                类型=全文
                章节=
                领域=
                状态=
                前提=
                # %s
                # 版本可改为最新、旧版、全部、2 或 1-3
                # 类型可改为定理、标题或结论卡。结论卡仅查最新稿
                # 结论卡可按领域全名、状态或前提词句筛选。有筛选时词句可留空
                # 状态可填已证、猜想、实验观察、已反驳、已过期、待核，多选用逗号分隔
                # 章节可填标题中的词语，包含下级章节，留空查所有章节
                # 中英文可混排，支持跨行词句或公式。仅按文字匹配，不推断公式等价
                """.formatted(scope, version, hint);
    }

    /** Query the explicitly confirmed shelf or paper IDs without changing the desk's selected version. */
    public static String searchShelf(Notebook notebook, List<Paper> visible, String form) {
        return shelfResults(notebook, visible, form).report();
    }

    /** Keep the report and its exact source links together until the player leaves this search. */
    public static ShelfResults shelfResults(Notebook notebook, List<Paper> visible, String form) {
        var links = new ArrayList<ShelfResults.Hit>();
        String report = search(notebook, null, 0, List.copyOf(visible), form, links);
        return new ShelfResults(notebook, report, links);
    }

    /** The shared editor's confirmation action executes a single query. It writes no file. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (paperId == null) return MISSING;
        return search(notebook, paperId, edition, null, form, null);
    }

    private static String search(Notebook notebook, String paperId, int edition, List<Paper> visible, String form,
                                 List<ShelfResults.Hit> links) {
        if (form != null && form.length() > Formalization.readBudget()) return INSUFFICIENT;
        Query query;
        try {
            query = Query.parse(form, paperId);
        } catch (CancellationException cancelled) {
            return CANCELLED;
        } catch (IllegalArgumentException malformed) {
            if (paperId == null) return "未开始检索。范围请填「书架」或论文编号，版本请填最新、旧版、全部或版号。"
                    + "请填写检索词句。结论卡只查最新稿，按领域、状态或前提筛选时可不填词句。";
            return "未开始检索。请填写检索词句，按模板选定范围、版本和类型。"
                    + "领域、状态、前提仅适用于结论卡，有筛选时可不填词句。结论卡只支持所选或最新版本，不支持章节筛选。";
        }
        try {
            checkCancelled();
            if (paperId != null) {
                var current = selected(notebook, paperId, edition);
                checkCancelled();
                if (current == null) return MISSING;
            }
            var papers = notebook.store().list();
            if (visible != null) {
                // Preserve the visible numbering and exclude hidden or newly added papers.
                if (!new HashSet<>(papers).containsAll(visible)) return "书架记录已变化，请重新打开书架再查。";
                papers = visible;
            }
            Search search = new Search(notebook, query, links != null);
            search.run(paperId, edition, papers);
            String result = search.results();
            checkCancelled();
            if (links != null) links.addAll(search.hits);
            return result;
        } catch (CancellationException cancelled) {
            return CANCELLED;
        } catch (ResultCapacity | OutOfMemoryError exhausted) {
            if (links != null) links.clear();
            return INSUFFICIENT;
        } catch (IOException failed) {
            if (Thread.currentThread().isInterrupted()) return CANCELLED;
            return "无法列出论文，请核对本机论文目录的读取权限。";
        }
    }

    static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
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

    private record Query(String phrase, Set<String> ids, boolean otherPapers, String version, int first, int last,
                         String type, String section, String field, Set<KnowledgeIndex.Status> statuses,
                         String premise) {
        static Query parse(String form, String paperId) {
            if (form == null) throw new IllegalArgumentException();
            var fields = new HashMap<String, String>();
            var lines = form.lines().iterator();
            while (lines.hasNext()) {
                checkCancelled();
                String line = lines.next().strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int split = line.indexOf('=');
                if (split <= 0 || fields.put(line.substring(0, split).strip(), line.substring(split + 1).strip()) != null)
                    throw new IllegalArgumentException();
            }
            String phrase = fields.getOrDefault("词句", "");
            String scope = fields.getOrDefault("范围", "本篇");
            String version = fields.getOrDefault("版本", paperId == null ? "最新" : "所选");
            // Never infer consent to query the whole collection from a missing or desk-relative scope.
            if (paperId == null && (scope.equals("本篇") || scope.equals("其他论文") || version.equals("所选"))) {
                throw new IllegalArgumentException();
            }
            String type = fields.getOrDefault("类型", "全文");
            String section = fields.getOrDefault("章节", "");
            String field = fields.getOrDefault("领域", "");
            String premise = fields.getOrDefault("前提", "");
            String requested = fields.getOrDefault("状态", "");
            var statuses = new HashSet<KnowledgeIndex.Status>();
            if (!requested.isEmpty()) {
                for (String item : requested.split("[,，]", -1)) {
                    statuses.add(STATUSES.entrySet().stream().filter(e -> e.getValue().equals(item.strip()))
                            .map(Map.Entry::getKey).findFirst().orElseThrow(IllegalArgumentException::new));
                }
            }
            boolean filtered = !statuses.isEmpty() || !field.isEmpty() || !premise.isEmpty();
            if (!Set.of("词句", "范围", "版本", "类型", "章节", "领域", "状态", "前提").containsAll(fields.keySet())
                    || phrase.isBlank() && !filtered || filtered && !type.equals("结论卡")
                    || !Set.of("全文", "定理", "标题", "结论卡").contains(type)
                    || type.equals("结论卡") && (!section.isEmpty() || !Set.of("所选", "最新").contains(version)))
                throw new IllegalArgumentException();
            var ids = new HashSet<String>();
            boolean otherPapers = scope.equals("其他论文");
            if (scope.equals("本篇")) ids.add(paperId);
            else if (!scope.equals("书架") && !otherPapers) {
                for (String id : scope.split("[,，]", -1)) {
                    if (!id.strip().matches("[A-Za-z0-9_-]{1,96}")) throw new IllegalArgumentException();
                    ids.add(id.strip());
                }
            }
            int first = 0, last = 0;
            if (!Set.of("所选", "最新", "全部", "旧版").contains(version)) {
                if (!version.matches("[1-9][0-9]*+(-[1-9][0-9]*+)?")) throw new IllegalArgumentException();
                String[] values = version.split("-");
                first = Integer.parseInt(values[0]);
                last = Integer.parseInt(values[values.length - 1]);
                if (first > last) throw new IllegalArgumentException();
            }
            return new Query(phrase, ids, otherPapers, version, first, last, type, section, field,
                    Set.copyOf(statuses), premise);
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

    private static final class ResultCapacity extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class Search {
        private final PaperStore store;
        private final Query query;
        private final RuleLoader rules;
        // Text positions are unique per edition; the index emits one hit per claim key.
        // Unrelated keys can have identical display text after masking or truncation.
        private final List<ShelfResults.Hit> hits = new ArrayList<>();
        private final boolean withLinks;
        private final Map<KnowledgeIndex.Key, Integer> maskedLabels = new HashMap<>();
        private final Map<KnowledgeIndex.Key, ShelfResults.Hit> cards = new LinkedHashMap<>();
        private final ArrayDeque<KnowledgeIndex.Key> pendingCards = new ArrayDeque<>();
        private record Scope(int slot, int edition, String prefix, Paper paper) {}
        private final Map<String, Scope> claims = new LinkedHashMap<>();
        private final StringBuilder rows = new StringBuilder();
        private int attempted, skipped, completed, matches;
        private boolean partial, rulesUnavailable;

        Search(Notebook notebook, Query query, boolean withLinks) {
            this.store = notebook.store();
            this.query = query;
            this.rules = notebook.rules();
            this.withLinks = withLinks;
        }

        void run(String paperId, int edition, List<Paper> papers) throws IOException {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < papers.size(); i++) {
                checkCancelled();
                Paper paper = papers.get(i);
                if (query.otherPapers && paper.id().equals(paperId)) continue;
                if (!query.ids.isEmpty() && !query.ids.contains(paper.id())) continue;
                if (!seen.add(paper.id())) continue;
                int latest = paper.versions().size();
                int current = paper.id().equals(paperId) ? edition : latest;
                for (var version : paper.versions().reversed()) {
                    if (!query.accepts(version.number(), current, latest)) continue;
                    checkCancelled();
                    attempted++;
                    int previous = matches, length = rows.length();
                    String prefix = "书架 " + (i + 1) + " · " + label(paper.title()) + " · 第 " + version.number() + " 版";
                    try {
                        if (query.type.equals("结论卡")) {
                            if (version.number() != latest) throw new IOException();
                            // KnowledgeIndex validates the published manuscript and manifest together.
                            // A working file can differ from that record during an interrupted save.
                            claims.put(paper.id(), new Scope(i + 1, latest, prefix, paper));
                        } else {
                            inspect(i + 1, paper, version, prefix);
                            checkCancelled();
                            completed++;
                        }
                    } catch (IOException | IllegalArgumentException invalid) {
                        checkCancelled();
                        // PaperPdf wraps unchecked visitor failures as IOExceptions.
                        if (invalid.getCause() instanceof ResultCapacity limit) throw limit;
                        // A late PDF parse failure invalidates every position in this edition.
                        rows.setLength(length);
                        if (withLinks) hits.subList(previous, hits.size()).clear();
                        matches = previous;
                        skipped++;
                    }
                }
            }
            if (!claims.isEmpty()) inspectClaims();
            if (!seen.containsAll(query.ids)) partial = true;
        }

        // One rule snapshot for exactly the selected papers. Never follow links outside that set.
        private void inspectClaims() throws IOException {
            checkCancelled();
            KnowledgeIndex index;
            try {
                index = KnowledgeIndex.rebuild(store, rules, claims.keySet());
            } catch (IOException | IllegalArgumentException | SecurityException missingRules) {
                checkCancelled();
                rulesUnavailable = true;
                skipped += claims.size();
                return;
            }
            checkCancelled();
            for (String id : index.unavailable().keySet()) claims.remove(id);
            for (var item : claims.entrySet()) {
                if (store.open(item.getKey()).versions().size() != item.getValue().edition) {
                    throw new IOException("检索时稿件已换版。");
                }
            }
            skipped = attempted - claims.size();
            completed = claims.size();
            var filter = new KnowledgeIndex.Query(query.phrase, "", query.field, query.statuses, query.premise);
            for (var hit : index.search(filter)) {
                checkCancelled();
                var pin = hit.entry().pin();
                var scope = claims.get(pin.key().paperId());
                if (scope == null || scope.edition != pin.edition()) throw new IOException("检索时稿件已换版。");
                var claim = hit.entry().claim();
                // A match may include the full premise or alias. Display only its category.
                String reason = hit.match().split(" · ", 2)[0];
                var direct = links(index, pin);
                add(scope.slot, scope.prefix + " · 结论 " + claimLabel(pin.key()) + " · " + label(claim.locations().getFirst())
                        + " · " + reason + " · 登记为" + STATUSES.get(claim.status())
                        + (hit.needsReview() ? " · 依赖待复核" : "")
                        + positions("依赖", direct.sources) + positions("用于", direct.consumers),
                        withLinks ? ShelfResults.claim(scope.paper, hit.entry(), index.rulesDigest()) : null);
                if (withLinks) cards.put(pin.key(), hits.getLast());
            }
            // Filters select starting points. A proof may use a claim that did not match the phrase.
            if (cards.isEmpty()) return;
            var review = new HashSet<KnowledgeIndex.Key>();
            for (var link : index.review().keySet()) review.add(link.consumer());
            pendingCards.addAll(cards.keySet());
            while (!pendingCards.isEmpty()) {
                checkCancelled();
                var key = pendingCards.removeFirst();
                var direct = links(index, index.find(key).orElseThrow(IOException::new).pin());
                connect(index, cards.get(key), "依赖", direct.sources, review);
                connect(index, cards.get(key), "用于", direct.consumers, review);
            }
        }

        private void connect(KnowledgeIndex index, ShelfResults.Hit from, String direction,
                             Set<KnowledgeIndex.Key> targets, Set<KnowledgeIndex.Key> review) throws IOException {
            for (var key : targets) {
                checkCancelled();
                var scope = claims.get(key.paperId());
                var target = cards.get(key);
                if (target == null) {
                    var entry = index.find(key).orElseThrow(IOException::new);
                    if (scope == null || scope.edition != entry.pin().edition()) throw new IOException();
                    target = new ShelfResults.Hit(scope.slot, scope.prefix + " · 结论 " + claimLabel(key)
                            + " · 登记为" + STATUSES.get(entry.claim().status())
                            + (review.contains(key) ? " · 依赖待复核" : ""),
                            ShelfResults.claim(scope.paper, entry, index.rulesDigest()));
                    cards.put(key, target);
                    pendingCards.addLast(key);
                }
                from.link(direction + " · 书架 " + scope.slot + " · 第 " + scope.edition + " 版 · " + claimLabel(key), target);
            }
        }

        private record Relations(Set<KnowledgeIndex.Key> sources, Set<KnowledgeIndex.Key> consumers) {}

        private Relations links(KnowledgeIndex index, KnowledgeIndex.Pin pin) {
            var sources = new LinkedHashSet<KnowledgeIndex.Key>();
            for (var link : index.uses(pin.key())) {
                var source = link.use().source();
                if (link.use().purpose() == KnowledgeIndex.Purpose.RESULT && index.find(source.key())
                        .filter(entry -> entry.pin().equals(source)).isPresent()) sources.add(source.key());
            }
            var consumers = new LinkedHashSet<KnowledgeIndex.Key>();
            for (var link : index.usersAt(pin)) {
                if (link.use().purpose() == KnowledgeIndex.Purpose.RESULT) consumers.add(link.consumer());
            }
            return new Relations(sources, consumers);
        }

        private String claimLabel(KnowledgeIndex.Key key) {
            String display = label(key.claimId());
            if (display.equals(key.claimId())) return display;
            // Use query-local numbers so the same masked claim can be followed in either direction.
            int number = maskedLabels.computeIfAbsent(key, ignored -> maskedLabels.size() + 1);
            return display + reportText("〔本次 ") + number + "〕";
        }

        private String position(KnowledgeIndex.Key key) {
            return reportText("书架 ") + claims.get(key.paperId()).slot + reportText(" 的 ") + claimLabel(key);
        }

        private String positions(String relation, Set<KnowledgeIndex.Key> items) {
            if (items.isEmpty()) return "";
            return " · " + relation + " " + String.join(reportText("、"), items.stream().limit(3).map(this::position).toList())
                    + (items.size() > 3 ? reportText(" 等 ") + items.size() + reportText(" 项") : "");
        }

        private void inspect(int slot, Paper paper, PaperStore.Version version, String prefix) throws IOException {
            String source = store.readVersion(paper.id(), version.number(), Formalization.readBudget());
            byte[] pdf = source.startsWith("% Read-only PDF import.")
                    ? store.readPdf(paper.id(), version.number(), PaperPdf.bookByteBudget()) : null;
            String stamp = !withLinks ? "" : ShelfResults.digest(pdf == null
                    ? source.getBytes(java.nio.charset.StandardCharsets.UTF_8) : pdf);
            var scan = new TextSearch(query.phrase, query.type, query.section, (where, page, first, last) -> {
                add(slot, prefix + " · " + where, withLinks
                        ? ShelfResults.text(paper, version.number(), stamp, page, first, last) : null);
                return true;
            });
            if (pdf != null) scan.pdf(pdf);
            else scan.tex(source);
            partial |= scan.partial;
        }

        private void add(int slot, String result, ShelfResults.Source source) {
            String label = withLinks ? "〔" + (matches + 1) + "〕" + result : result;
            // Reserve space for growth and the final UTF-16 report. No source fragments are retained.
            long needed = (long) rows.length() + label.length() + 1;
            if (needed > rows.capacity() && needed > Formalization.readBudget()) throw new ResultCapacity();
            rows.append('\n').append(label);
            if (withLinks) hits.add(new ShelfResults.Hit(slot, label, source));
            matches++;
        }

        private String results() {
            String message = reportText("跨文检索 · 本机只读\n已查 ") + completed + reportText(" 版，命中 ") + matches + reportText(" 处。");
            if (query.otherPapers) message += reportText(" 已排除本篇所有版本。");
            if (matches == 0) {
                if (attempted == 0) message += reportText(" 所选范围没有可读版本，请核对论文编号和版本。");
                else message += reportText(" 可尝试缩短词句或改查全文。");
            }
            if (query.type.equals("结论卡") && matches > 0) {
                rows.append(reportText("\n只列检索范围内相同版本与证据的直接证明依赖。登记状态和文字匹配不能替代证明核验。"));
            }
            if (rulesUnavailable) rows.append(reportText("\n跳过 ")).append(skipped).append(reportText(" 版。无法核对第 1 步跨篇复用规范，请检查所选规范及摘录核准。"));
            else if (skipped > 0) rows.append(reportText("\n跳过 ")).append(skipped).append(reportText(" 版。请检查存档、结论清单、文本层或本机可用内存。"));
            if (partial) rows.append(reportText("\n仅显示部分范围。请检查论文编号或 PDF 文字层。"));
            if ((long) rows.length() + message.length() > PaperPdf.bookByteBudget() / 2) throw new ResultCapacity();
            return rows.insert(0, message).toString();
        }
    }

    static String label(String text) {
        if (text.isBlank() || text.length() > 256 || PRIVATE.matcher(text).find()) return HIDDEN;
        return text.codePointCount(0, text.length()) > 26 ? text.substring(0, text.offsetByCodePoints(0, 26)) + "…" : text;
    }
}
