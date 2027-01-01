package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OptimizeStage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.sources.BibliographySources;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Event;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Read-only view of local search receipts. Never display a model reply, an arbitrary file or an exception. */
final class StudioSearchHistory {
    private static final String CHOICE = "research/journal/first-choice.json";
    private static final String SURVEY = "research/journal/search-sources.md";
    private static final String LISTED = "列出此页 |";
    private static final List<String> SOURCES = List.of("分区来源", "同类成果来源", "AI研究来源", "AI写作来源",
            "AI披露来源", "AI署名来源", "AI代投来源", "名额来源", "冷却来源", "费用来源", "录用估计来源");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    // find() only needs the last character before the slash. Scanning every suffix of a long word is quadratic.
    private static final Pattern PRIVATE_TEXT = Pattern.compile(
            "(?i)[\\p{C}\\p{Zl}\\p{Zp}\\\\{}]|://|[a-z]:/|(?:^|\\s)/|\\.{1,2}/|[\\p{L}._-]/[\\p{L}._-]++/");
    private static final String HIDDEN = "（内容已隐藏）";

    private StudioSearchHistory() {}

    static String report(Notebook notebook, ResearchRun run) throws IOException {
        try {
            var store = notebook.store();
            String id = run.id();
            require(notebook.run(id).filter(run::equals).isPresent());
            try {
                require(store.readCommittedEvidence(id, "research/workflow/state.json").isPresent());
            } catch (IOException unavailable) {
                return reportText("当前研究记录暂时无法与本机 Git 核对，未展示检索对照。可继续查看研究历程。");
            }
            int current = store.open(id).versions().size();
            int start = 0;
            for (int i = run.history().size() - 1; i >= 0; i--) {
                if (run.history().get(i).action() == Action.DERIVE) {
                    start = i + 1;
                    break;
                }
            }
            String prefix = start == 0 ? "" : reportText("已转入衍生问题，原题的调查不沿用。\n\n");
            String result = prefix + reportText("第 1 步 · 开题与前作对照\n") + section(notebook, run, start, current, 1)
                    + reportText("\n\n第 2 步 · 选刊来源对照\n") + section(notebook, run, start, current, 2)
                    + reportText("\n\n第 3 步 · 优化来源对照\n") + section(notebook, run, start, current, 3)
                    + reportText("\n\n新记录保留公开文献参数和定位，隐藏私人查询。旧记录沿用当时的网址比对方式。")
                    + reportText("页面列入清单不等于核实全文、期刊政策或录用估计。")
                    + reportText("无匹配也不能据此判断是否撞题，请核对原文的假设、结论与适用范围。");
            require(notebook.run(id).filter(run::equals).isPresent()
                    && store.open(id).versions().size() == current);
            return result;
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("无法核对本篇的研究进度，请刷新后重试。");
        }
    }

    private static String section(Notebook book, ResearchRun run, int start, int current, int step) {
        if (run.skipped().contains(step)) return reportText("已人工跳过，本步未核验。");
        boolean rejected = false;
        for (int i = run.history().size() - 1; i >= start; i--) {
            Event event = run.history().get(i);
            if (event.step() != step || event.report() == null || event.attempt() == null) continue;
            if (event.action() != Action.PASS && event.action() != Action.RETRY
                    && !(step == 1 && (event.action() == Action.COLLISION || event.action() == Action.BLOCK))) continue;
            var report = event.report();
            boolean overlap = report.meaning() == Meaning.COLLISION;
            Check check = switch (step) {
                case 1 -> overlap ? Check.OVERLAP : Check.PRIOR_WORK;
                case 2 -> Check.JOURNAL;
                default -> Check.REVISIONS;
            };
            var receipts = report.receipts().stream().filter(r -> r.check() == check).toList();
            if (receipts.isEmpty()) continue;
            try {
                require(receipts.size() == 1 && receipts.getFirst().revision().equals(report.revision()));
                int dispatch = i;
                while (dispatch > start && run.history().get(dispatch - 1).action() != Action.DISPATCH) {
                    Event pending = run.history().get(dispatch - 1);
                    require(pending.report() == null && event.attempt().equals(pending.attempt()));
                    dispatch--;
                }
                require(dispatch > start && event.attempt().equals(run.history().get(dispatch - 1).attempt())
                        && event.attempt().id().equals(run.id() + "-attempt-" + dispatch)
                        && event.attempt().step() == step && event.attempt().group() == event.group());
                int edition = edition(book, run.id(), report.revision(), current);
                String version = edition == 0 ? reportText("开题前") : reportText("第 ") + edition + reportText(" 版");
                if (edition != current) version += reportText("（旧版，当前第 ") + current + reportText(" 版）");
                String status = event.action() == Action.PASS ? "" : overlap ? reportText(" · 撞题调查") : reportText(" · 本轮未通过");
                String location = receipts.getFirst().location();
                String details;
                if (step == 1) {
                    // A collision or blocked survey archives the comparison without writing a new edition.
                    if (overlap || report.meaning() == Meaning.BLOCKED) {
                        require(report.revision().equals(event.attempt().revision()));
                    }
                    String path = "research/opening/attempt-" + dispatch + "-prior.txt";
                    boolean legacy = location.equals(path);
                    require((legacy || location.startsWith(path + "#")) && (!overlap || event.action() == Action.COLLISION)
                            && (event.action() != Action.PASS || edition > 0));
                    byte[] bytes = book.store().readCommittedEvidence(run.id(), path).orElseThrow(IOException::new);
                    require(legacy || location.equals(path + "#" + digest(bytes)));
                    details = (legacy ? reportText("旧回执未记录内容摘要，仅展示当前本机已提交版本。\n") : "")
                            + opening(bytes, overlap, event.action() == Action.PASS);
                } else if (step == 2) {
                    require(edition > 0 && report.revision().equals(event.attempt().revision()));
                    details = journal(book, run.id(), event, edition, location);
                } else {
                    require(edition > 0);
                    var comparison = OptimizeStage.searchReport(book, run.id(), event);
                    details = comparison.isEmpty() ? reportText("本轮优化旧存档没有来源对照表。") : optimization(comparison.get());
                }
                return (rejected ? reportText("较新的记录未能核对，以下为最近可核对的历史调查。\n") : "")
                        + version + status + "\n" + details;
            } catch (IOException | RuntimeException invalid) {
                // Opening attempts have separate files. The journal survey has just one current pair.
                rejected = true;
                if (step == 2) break;
            }
        }
        if (rejected) return switch (step) {
            case 1 -> reportText("开题回执与本机存档无法核对，未展示。");
            case 2 -> reportText("选刊回执、存档摘要或对照表无法核对，未展示。");
            default -> reportText("优化回执与本机对照表无法核对，未展示。");
        };
        return reportText("暂无本题已确认的检索回执。");
    }

    private static String optimization(String comparison) throws IOException {
        // The optimization reader verifies both digests. Omit its file reference and filter free-text notes.
        var out = new StringJoiner("\n");
        var lines = comparison.lines().iterator();
        while (lines.hasNext()) {
            String line = lines.next();
            if (line.startsWith("对应本轮修订记录 ")) continue;
            out.add(line.startsWith("    ") ? text(line.strip()) : StudioAssistantActions.checkedExcerpt(line));
        }
        return out.toString();
    }

    private static int edition(Notebook book, String id, String revision, int current) throws IOException {
        if (revision.equals("opening-" + id)) return 0;
        require(revision.matches("v[1-9][0-9]{0,8}-[0-9a-f]{64}"));
        int edition = Integer.parseInt(revision.substring(1, revision.indexOf('-')));
        require(edition <= current && revision.equals(LessonBook.archivedRevision(book.store(), id, edition)));
        return edition;
    }

    private static Optional<String> archivedPage(String link, boolean legacy) {
        var page = ResponsesClient.publicPage(link);
        return legacy ? page.map(address -> address.split("[?#]", 2)[0]) : page;
    }

    static String opening(byte[] bytes, boolean overlap, boolean passed) throws IOException {
        var lines = lines(bytes);
        require(lines.next().equals("# 检索与前作对照"));
        var out = new StringBuilder(reportText("检索日期 ")).append(LocalDate.parse(value(lines, "检索日期 ")));
        String line = lines.next();
        String scope = reportText("检索范围（客户端回传） ");
        boolean scoped = line.startsWith(scope);
        String domains = scoped ? line.substring(scope.length()) : "";
        if (scoped) line = lines.next();
        if (!scoped || line.equals("主笔补充记录")) {
            if (scoped) line = lines.next();
            for (String field : List.of(reportText("已查渠道 "), reportText("检索词与别名 "), reportText("未查渠道与风险 "))) {
                if (scoped && !line.startsWith(field)) continue;
                require(line.startsWith(field) && line.length() > field.length());
                out.append('\n').append(field).append(text(line.substring(field.length())));
                line = lines.next();
            }
        }
        boolean indexed = line.equals("## 本轮检索页来源（客户端回传）");
        boolean legacy = true;
        var pages = new LinkedHashMap<String, Integer>();
        if (indexed) {
            String policy = lines.next();
            legacy = policy.startsWith("按去除查询参数和片段的公开网址比对。");
            require(legacy || policy.startsWith("网址比对保留公开文献参数和定位，隐藏私人查询。"));
            line = lines.next();
            boolean noPages = line.equals("无可用回传");
            if (noPages) line = lines.next();
            boolean truncated = line.equals("仅核对前 128 条回传记录。");
            if (truncated) {
                out.append(reportText("\n仅核对前 128 条回传记录。"));
                line = lines.next();
            }
            while (line.startsWith("检索页 ")) {
                int index = pages.size() + 1;
                String prefix = reportText("检索页 ") + index + "  ";
                require(line.startsWith(prefix) && (!truncated || index <= 128));
                String page = archivedPage(line.substring(prefix.length()), legacy).orElseThrow(IOException::new);
                require(pages.putIfAbsent(page, index) == null);
                out.append('\n').append(prefix).append(safe(page));
                line = lines.next();
            }
            require(noPages == pages.isEmpty());
            if (scoped) {
                String verified = pages.isEmpty() ? reportText("无可用回传") : String.join(reportText("、"), pages.keySet().stream()
                        .map(page -> URI.create(page).getHost()).distinct().toList());
                require(domains.equals(verified));
                out.append('\n').append(scope).append(safe(verified));
            }
            if (line.equals("主笔在本轮检索范围内未发现匹配前作。检索有局限，不能据此断言首创。")) {
                require(scoped && !overlap && !pages.isEmpty() && !lines.hasNext());
                return out.append('\n').append(line).toString();
            }
            require(line.startsWith("以下前作信息与比较来自模型答复"));
        } else {
            require(line.startsWith("以下对照来自本轮联网检索答复"));
            out.append(reportText("\n旧记录未附检索页。"));
        }
        if (pages.isEmpty()) out.append(reportText("\n无可用回传"));
        out.append(reportText("\n以下前作对照来自模型，原文及引用仍需核实。"));
        var missing = new StringJoiner(reportText("、")).setEmptyValue(reportText("无"));
        int number = 0;
        boolean covered = false;
        while (lines.hasNext()) {
            line = lines.next();
            if (line.startsWith("未匹配编号 ")) {
                require(indexed && !lines.hasNext() && line.equals("未匹配编号 " + missing));
                break;
            }
            require(line.startsWith("## [" + (++number) + "] "));
            var work = BibliographySources.parse(line.substring(line.indexOf("] ") + 2));
            var links = new StringJoiner("\n");
            Integer index = null;
            for (String link : work.candidates()) {
                String page = archivedPage(link, legacy).orElseThrow(IOException::new);
                if (index == null) index = pages.get(page);
                links.add(safe(page));
            }
            String status = index != null ? reportText("匹配（检索页 ") + index + reportText("）") : pages.isEmpty() ? reportText("无可用回传") : reportText("无匹配");
            if (indexed) require(value(lines, "检索页对照 ").equals(status));
            if (index == null) missing.add("[" + number + "]");
            out.append("\n\n[").append(number).append("] ").append(text(work.description()))
                    .append('\n').append(links).append(reportText("\n检索页对照 ")).append(status);
            for (String field : List.of(reportText("原文定位 "), reportText("假设 "), reportText("结论 "), reportText("覆盖关系 "), reportText("与目标的比较 "))) {
                String detail = value(lines, field);
                if (field.equals("覆盖关系 ")) {
                    require(List.of("覆盖核心问题", "部分重合", "不同").contains(detail));
                    covered |= detail.equals("覆盖核心问题");
                }
                out.append('\n').append(field).append(text(detail));
            }
            if (indexed) require(lines.hasNext());
        }
        require(number > 0 && (!overlap || covered) && (!passed || !covered));
        return out.append(reportText("\n\n未匹配编号 ")).append(missing).toString();
    }

    private static String journal(Notebook book, String id, Event event, int edition, String location)
            throws IOException {
        byte[] bytes = book.store().readCommittedEvidence(id, CHOICE).orElseThrow(IOException::new);
        String hash = digest(bytes);
        var sourceDigest = JournalStage.sourceDigest(location, hash);
        var archive = JSON.readTree(bytes);
        require(archive.path("edition").isInt() && archive.path("edition").intValue() == edition
                && event.attempt().id().equals(archive.path("attempt").textValue())
                && event.attempt().rulesVersion().equals(archive.path("rules").textValue())
                && event.report().revision().equals(archive.path("revision").textValue()));
        var companion = book.store().readCommittedEvidence(id, SURVEY);
        if (companion.isEmpty()) {
            require(sourceDigest.isEmpty());
            return reportText("旧回执仅核对了选刊记录，未找到对应的来源对照表。");
        }
        if (sourceDigest.isPresent()) require(sourceDigest.get().equals(digest(companion.get())));
        // A complete comparison contains eleven source rows per route. Stream the verified report.
        var lines = lines(companion.get());
        require(lines.next().equals("# 选刊来源对照"));
        var date = LocalDate.parse(value(lines, "第 " + edition + " 版 · "));
        require(lines.next().equals("对应选刊记录 `first-choice.json` 的 SHA-256 为 `" + hash + "`。"));
        String summary = lines.next();
        var pages = Pattern.compile("^本轮检索元数据共列出 ([1-9][0-9]*) 个可比对页面。").matcher(summary);
        boolean hasPages = pages.find();
        require(hasPages || summary.startsWith("本轮未回传检索来源网址。")
                || summary.startsWith("本轮回传的网址均不可用于公开页面比对。"));
        var out = new StringBuilder();
        if (sourceDigest.isEmpty()) out.append(reportText("旧回执仅绑定选刊记录，未保存附表摘要。以下为当前本机已提交的附表。\n"));
        out.append(reportText("以下为当时的选刊调查。改刊或调整顺序后，当前首投请查看选刊表。\n检索日期 "))
                .append(date).append('\n')
                .append(hasPages ? pages.group() : reportText("无可用回传"));
        var routes = archive.path("data").path("routes");
        require(routes.isArray() && !routes.isEmpty());
        boolean writingOnly = JournalStage.WRITING_ONLY.equals(archive.path("slot").asText());
        String purpose = writingOnly ? reportText("写作参考") : reportText("当时首投");
        int matched = 0;
        int selected = 0;
        int uncomparable = 0;
        var pageStates = new HashMap<String, String>();
        var listed = new HashSet<String>();
        var choicePages = new HashSet<String>();
        var pending = new StringJoiner(reportText("、"));
        var rows = new StringBuilder();
        String heading = lines.next();
        boolean legacy = heading.startsWith("网址比对忽略查询参数和片段。");
        while (!heading.startsWith("## 第 ")) heading = lines.next();
        for (int i = 0; i < routes.size(); i++) {
            var route = routes.get(i);
            String journal = VenueAutomation.publicLabel(route.path(reportText("期刊")).asText().strip());
            String name = VenueAutomation.publicLabel(route.path(reportText("路线")).asText().strip());
            String label = reportText("第 ") + (i + 1) + reportText(" 条 · ") + journal + " · " + name;
            if (i > 0) heading = lines.next();
            boolean chosen = journal.equals(archive.at("/selected/journal").textValue())
                    && name.equals(archive.at("/selected/route").textValue());
            if (chosen) selected++;
            String suffix = writingOnly ? reportText("（写作参考，未预留）") : reportText("（本轮首投）");
            require(heading.equals("## " + label + (chosen ? suffix : "")));
            // Both names can contain parentheses. Keep the decision outside quoted, untrusted labels.
            String tier = route.path(reportText("级别")).asText().strip();
            require(List.of("主投", "冲刺", "备选").contains(tier));
            rows.append(reportText("\n\n第 ")).append(i + 1).append(reportText(" 条")).append(chosen ? reportText("【") + purpose + reportText("】") : comparisonLabel(route))
                    .append(tier).append(reportText(" · 期刊「")).append(text(journal)).append(reportText("」 · 路线「")).append(text(name)).append("」");
            for (String code : route.path("ISSN").asText().split("\\|")) {
                if (code.strip().matches("[0-9]{4}-?[0-9]{3}[0-9Xx]")) rows.append(" · ISSN ").append(code.strip());
            }
            var missing = JournalStage.missingFields(route);
            if (!missing.isEmpty()) rows.append(reportText("\n待补项目  ")).append(String.join(reportText("、"), missing));
            require(lines.next().equals("| 核查项 | 选刊表登记页 | 本轮检索元数据 |"));
            require(lines.next().equals("| --- | --- | --- |"));
            for (String field : SOURCES) {
                require(route.path(field).isTextual() || route.path(field).isMissingNode() && missing.contains(field));
                String source = route.path(field).asText().split("\\|", 2)[0].strip();
                var page = archivedPage(source, legacy);
                String link = page.map(url -> "`" + url + "`").orElse(reportText("未显示"));
                String state = value(lines, "| " + field + " | " + link + " | ");
                if (page.isEmpty()) {
                    require(state.equals(missing.contains(field) ? "待补来源 |" : "登记网址不可比对 |"));
                    uncomparable++;
                } else {
                    // All routes were compared against one set of pages. Swapped rows can preserve the totals.
                    require(pageStates.computeIfAbsent(page.get(), unused -> state).equals(state));
                    if (chosen) choicePages.add(page.get());
                    if (!hasPages) require(state.equals("无可用页面清单 |"));
                    else if (state.equals(LISTED)) {
                        matched++;
                        listed.add(page.get());
                    } else require(state.equals("未列出此页 |"));
                }
                if (chosen && !state.equals(LISTED)) pending.add(field);
                rows.append('\n').append(field).append(" · ").append(state, 0, state.length() - 2)
                        .append("  ").append(page.map(StudioSearchHistory::safe).orElse(reportText("未显示")));
            }
        }
        int total = routes.size() * SOURCES.size();
        String counts = reportText("共 ") + total + reportText(" 栏，其中 ") + matched + reportText(" 栏的网址在清单中，另有 ") + (total - matched) + reportText(" 栏需补核。");
        require(selected == 1 && !lines.hasNext() && summary.contains(counts));
        if (hasPages) require(listed.size() <= Integer.parseInt(pages.group(1)));
        // Rebuild the historical summary only from verified states and fixed field names.
        out.append('\n').append(counts)
                .append('\n').append(coverage(reportText("全表"), pageStates.keySet(), listed, hasPages))
                .append('\n').append(coverage(purpose, choicePages, listed, hasPages));
        if (writingOnly) out.append(reportText("\n本次仅作写作参考，未预留名额。投稿前请核对条款、费用、预算、名额及冷却期。"));
        if (uncomparable > 0) out.append(reportText("\n另有 ")).append(uncomparable).append(reportText(" 栏网址不可比对，未计入页数。"));
        if (pending.length() > 0) out.append(reportText("\n投稿前请核对")).append(purpose).append(reportText("的")).append(pending).append(reportText("，确认原文和适用范围。"));
        return out.append(reportText("\n同一网址只计一页。页数不能说明搜索次数，未匹配也不能断定未检索。")).append(rows).toString();
    }

    // Use only the survey's recorded judgments. Older surveys may lack the three review fields.
    static String comparisonLabel(JsonNode route) {
        boolean confirmed = true;
        for (String key : List.of(reportText("匹配"), reportText("条款支持"), reportText("费用有据"), reportText("可预留"))) {
            String answer = route.path(key).asText("").strip();
            if (answer.equals("否")) return reportText("【仅作比较，暂不推荐】");
            if (!answer.equals("是")) confirmed = false;
        }
        return confirmed ? reportText("【其他候选】") : reportText("【待核实】");
    }

    private static String coverage(String label, Set<String> registered, Set<String> listed, boolean hasPages) {
        if (registered.isEmpty()) return label + reportText("没有可比对的登记页。");
        String count = label + reportText("有 ") + registered.size() + reportText(" 个不同的可比对登记页，");
        if (!hasPages) return count + reportText("无可用回传，均需补核。");
        long matched = registered.stream().filter(listed::contains).count();
        return count + reportText("清单列出 ") + matched + reportText(" 个，") + (registered.size() - matched) + reportText(" 个待核。");
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static Iterator<String> lines(byte[] bytes) throws IOException {
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().lines()
                .filter(line -> !line.isBlank()).iterator();
    }

    private static String value(Iterator<String> lines, String field) throws IOException {
        String line = lines.next();
        require(line.startsWith(field) && line.length() > field.length());
        return line.substring(field.length());
    }

    private static String text(String field) {
        return PRIVATE_TEXT.matcher(Normalizer.normalize(field, Normalizer.Form.NFKC)).find()
                ? HIDDEN : safe(field);
    }

    private static String safe(String value) {
        try {
            return StudioAssistantActions.checkedExcerpt(value);
        } catch (IOException unsafe) {
            return HIDDEN;
        }
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("检索记录与本机凭据不符。");
    }
}
