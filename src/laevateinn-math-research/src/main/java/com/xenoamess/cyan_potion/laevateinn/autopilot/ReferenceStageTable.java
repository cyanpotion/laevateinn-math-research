package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageIssues.SourceMismatch;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageIssues.SourceMismatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Answer;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Cell;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Comparison;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Fault;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Finding;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Recheck;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Table;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Use;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Verdict;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;

import java.io.IOException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.require;

/** Rebuild a table from actual source matches. No path, digest or session comes from a proposed row. */
record ReferenceStageTable(Table table, Map<String, Use> uses, Map<String, String> locations,
                           Map<String, String> claims) {
    @Override public String toString() { return "ReferenceStageTable[private]"; }

    static boolean validField(String value) {
        return value != null && !value.isBlank() && value.codePoints().noneMatch(Character::isISOControl);
    }

    static String field(JsonNode node, String key) throws IOException {
        String value = node.path(key).textValue();
        require(validField(value), "核验表缺少有效字段 " + key + "。");
        return value.strip();
    }

    static String claim(ReferenceStageInventory.Occurrence site, JsonNode row) throws IOException {
        String anchor = field(row, "claim");
        if (site.supportsClaim(anchor)) return anchor;
        // A rejected verbatim fragment matched only marker digits or punctuation.
        boolean markerOnly = site.text().contains(anchor) || !ReferenceOmissions.prose(anchor)
                || anchor.equals(site.id()) || anchor.equals("R" + site.number());
        throw new ReferenceStageInventory.Missing(site.id() + " " + (markerOnly
                ? "请摘录该次引文所在句的原文主张，不能只填编号。" : ReferenceStageIssues.CLAIM_MISMATCH));
    }

    static Set<String> ids(JsonNode array) throws IOException {
        require(array.isArray(), "请按编号逐项列出清单，确认无问题时使用空数组。");
        var ids = new HashSet<String>();
        for (var id : array) {
            require(id.isTextual() && ReferenceStageIssues.subject(id.textValue()) && ids.add(id.textValue()),
                    "清单编号无效或重复。");
        }
        return Set.copyOf(ids);
    }

    private static <T extends Enum<T>> T member(Class<T> type, String name) throws IOException {
        for (T item : type.getEnumConstants()) if (item.name().equals(name)) return item;
        throw new ReferenceStageInventory.Missing("引用类型、核验指标或结论不明确。");
    }

    private static String source(Context c, String origin, JsonNode item, String id) throws IOException {
        List<ReferenceSubmission.Passage> passages;
        try {
            passages = ReferenceSubmission.location(item, id);
        } catch (IOException invalid) {
            throw new ReferenceStageInventory.Missing("核验表缺少有效字段 quote。");
        }
        String document = null;
        var pages = new StringJoiner(",");
        for (int i = 0; i < passages.size(); i++) {
            var passage = passages.get(i);
            var match = locate(c, origin, id, passage, item.path("quote").isArray() ? i + 1 : 0);
            if (passages.size() == 1) return match;
            // SourceDesk verifies the bytes, the registration and the exact page on each call.
            // Never combine excerpts if a replacement happened between two reads.
            String fingerprint = match.substring(0, match.indexOf('#'));
            if (document == null) document = fingerprint;
            require(document.equals(fingerprint), id + " 缺原文");
            pages.add(Integer.toString(passage.page()));
        }
        return document + "#page=" + pages;
    }

    private static String locate(Context c, String origin, String id, ReferenceSubmission.Passage passage, int part)
            throws IOException {
        var mismatch = Kind.QUOTE;
        List<Integer> spaces = List.of();
        boolean clipped = false;
        try {
            var check = SourceDesk.checkQuote(c.notebook(), c.id(), c.edition(), c.profile(),
                    origin, passage.text(), passage.page());
            if (check.locator().isPresent()) return check.locator().orElseThrow();
            spaces = check.spaces();
            clipped = check.clipped();
            // Diagnose a wrong page within the same registered ranges. A match elsewhere can
            // never satisfy this submission. Explicitly unregistered pages take the catch below.
            if (passage.page() != 0 && SourceDesk.matchQuote(c.notebook(), c.id(), c.edition(), c.profile(),
                    origin, passage.text()).isPresent()) mismatch = Kind.PAGE;
        } catch (SourceDesk.UnregisteredPage outside) {
            throw new ReferenceStageSources.OutsideRegistration(id, passage.page());
        } catch (java.io.InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException | SecurityException unreadable) {
            // Recheck the current registration without copying sensitive errors into the audit.
        }
        // Another page can repeat the passage with different spacing. Keep the submitted page's hint.
        throw new SourceMismatch(id, mismatch, part, passage.page(), spaces, clipped);
    }

    static ReferenceStageTable read(Context c, ReferenceStageInventory index, Freeze freeze,
                                    Answer answer, String digest) throws IOException {
        var data = answer.data();
        require(field(data, "mode").equals("audit") && data.path("rows").isArray()
                && data.path("rows").size() == index.works().size() + index.uses().size(),
                "核验表须逐行覆盖所有书目和引文。");
        var rows = new HashMap<String, JsonNode>();
        for (var item : data.path("rows")) {
            require(rows.put(field(item, "id"), item) == null, "核验编号重复。");
        }
        var locations = new HashMap<String, String>();
        var findings = new HashMap<Cell, Finding>();
        var uses = new HashMap<String, Use>();
        var claims = new HashMap<String, String>();
        for (int i = 0; i < index.works().size(); i++) {
            var work = index.works().get(i);
            var row = rows.get(work.id());
            require(row != null, work.id() + " 待核");
            String origin = index.origins().get(i);
            if (!origin.equals(field(row, "origin"))) throw new SourceMismatch(work.id(), Kind.ORIGIN, 0);
            String channel = field(row, "corrections");
            require(ReferenceStageInventory.https(channel), "请记录实际核对的撤稿和勘误渠道。");
            locations.put(work.id(), source(c, origin, row, work.id()));
            addCells(work.id(), row, locations, findings, workMetrics(!work.dois().isEmpty()), work.dois());
        }
        for (var site : index.uses()) {
            var row = rows.get(site.id());
            if (row == null || !field(row, "ref").equals("R" + site.number())) {
                throw new SourceMismatch(site.id(), Kind.REF, site.number());
            }
            claims.put(site.id(), claim(site, row));
            Use use = member(Use.class, field(row, "use"));
            uses.put(site.id(), use);
            String location = source(c, index.origins().get(site.number() - 1), row, site.id());
            require(location.split("#")[0].equals(locations.get("R" + site.number()).split("#")[0]),
                    "引文与书目使用的来源版本不一致。");
            locations.put(site.id(), location);
            addCells(site.id(), row, locations, findings, citationMetrics(use), List.of());
        }
        var faults = new EnumMap<Fault, Set<String>>(Fault.class);
        for (var fault : Fault.values()) {
            var affected = ids(data.path("faults").path(fault.name()));
            require(rows.keySet().containsAll(affected), "三类错误指向未登记的条目。");
            // Two disputed fault categories at one occurrence need two separate decisions.
            var problems = new HashSet<String>();
            for (String id : affected) problems.add(ReferenceStageIssues.id(c.edition(), id, fault.name()));
            faults.put(fault, problems);
        }
        var pending = ids(data.path("pending"));
        return new ReferenceStageTable(new Table(freeze, answer.requestId(), digest, answer.started(), answer.submitted(),
                answer.blindReadOnly(), findings, faults, List.copyOf(pending)), uses, locations, Map.copyOf(claims));
    }

    static List<Metric> workMetrics(boolean doi) {
        return doi ? List.of(Metric.AUTHENTICITY, Metric.METADATA, Metric.CORRESPONDENCE, Metric.CORRECTIONS, Metric.DOI)
                : List.of(Metric.AUTHENTICITY, Metric.METADATA, Metric.CORRESPONDENCE, Metric.CORRECTIONS);
    }

    static List<Metric> citationMetrics(Use use) {
        return switch (use) {
            case MATHEMATICAL -> List.of(Metric.CORRESPONDENCE, Metric.ORIGINAL_TEXT, Metric.MATHEMATICS);
            case SUBSTANTIVE -> List.of(Metric.CORRESPONDENCE, Metric.ORIGINAL_TEXT);
            case NAVIGATION -> List.of(Metric.CORRESPONDENCE);
        };
    }

    private static void addCells(String id, JsonNode row, Map<String, String> locations, Map<Cell, Finding> findings,
                                 List<Metric> metrics, List<String> dois) throws IOException {
        JsonNode checks = row.path("checks");
        require(checks.isObject() && checks.size() == metrics.size(), id + " 缺少核验项目或适用范围不符。");
        String locator = field(row, "locator");
        for (Metric metric : metrics) {
            var check = checks.path(metric.name());
            if (metric != Metric.DOI) {
                findings.put(new Cell(metric, id), finding(verdict(check), locations.get(id), locator));
                continue;
            }
            // A legacy single-DOI decision is unambiguous. Never repeat it across several identifiers.
            String gap = id + " 请按书目顺序逐个填写 DOI 标识及各自的核验依据和结论。";
            require(check.isArray() ? check.size() == dois.size() : dois.size() == 1, gap);
            for (int i = 0; i < dois.size(); i++) {
                var item = check.isArray() ? check.get(i) : check;
                if (check.isArray() || item.has("doi")) require(dois.get(i).equalsIgnoreCase(field(item, "doi")), gap);
                findings.put(new Cell(metric, id + "#" + (i + 1)), finding(verdict(item), locations.get(id), locator));
            }
        }
    }

    private static Verdict verdict(JsonNode check) throws IOException {
        // ReferenceVerdict evaluates each rationale in the context of both tables and the paper.
        field(check, "basis");
        return member(Verdict.class, field(check, "result"));
    }

    private static Finding finding(Verdict verdict, String page, String locator) {
        int mark = page.indexOf('#');
        return new Finding(verdict, page.substring(7, mark), page.substring(mark + 1) + " " + locator);
    }

    Comparison compare(Context c, ReferenceStageInventory index, ReferenceStageTable blind,
                       Answer coordinator, String digest) throws IOException {
        return compare(c, index, blind, coordinator, digest, Map.of());
    }

    Comparison compare(Context c, ReferenceStageInventory index, ReferenceStageTable blind,
                       Answer coordinator, String digest, Map<String, Integer> challenged) throws IOException {
        var data = coordinator.data();
        require(uses.equals(blind.uses), "两份清单对引用性质的判断不一致，须对读原文后重核。");
        for (var site : index.uses()) {
            String id = site.id();
            require(site.overlap(claims.get(id), blind.claims.get(id)),
                    id + " 两表摘录的主张不重叠，请对照原句重核。若有多个主张，请拆分引用标记。");
        }
        for (var id : locations.keySet()) {
            require(locations.get(id).split("#")[0].equals(blind.locations.get(id).split("#")[0]),
                    "两表核验的来源版本不一致。");
        }
        require(field(data, "mode").equals("compare") && ids(data.path("compared")).equals(locations.keySet())
                && data.path("rulings").isArray() && data.path("rechecks").isArray(),
                "请逐项对照两份核验表，标明已核对的全部编号、分歧裁决和旧问题复核。");
        var rulings = new HashMap<Cell, Finding>();
        var rechecks = new HashMap<String, Finding>();
        var seen = new HashSet<Recheck>();
        var additional = new HashMap<Recheck, Finding>();
        for (var ruling : data.path("rulings")) {
            String id = field(ruling, "id");
            Metric metric = member(Metric.class, field(ruling, "metric"));
            String subject = id;
            if (metric == Metric.DOI) {
                require(locations.containsKey(id) && id.startsWith("R"), "裁定缺少可核对的依据或条目。");
                var dois = index.works().get(Integer.parseInt(id.substring(1)) - 1).dois();
                int position = 0;
                if (dois.size() == 1 && !ruling.has("doi")) position = 1;
                else {
                    String doi = field(ruling, "doi");
                    for (int i = 0; i < dois.size(); i++) if (dois.get(i).equalsIgnoreCase(doi)) position = i + 1;
                }
                require(position != 0, id + " 请在裁定中填写该条书目的争议 DOI。");
                subject += "#" + position;
            }
            var cell = new Cell(metric, subject);
            require(rulings.put(cell, decide(c, index, ruling, id)) == null, "同一分歧存在重复裁定。");
        }
        for (var prior : data.path("rechecks")) {
            String issue = field(prior, "id");
            Integer line = challenged.get(issue);
            String now = line != null && prior.path("now").isNull() ? null : field(prior, "now");
            require(line != null || ReferenceStageIssues.matches(c.edition(), issue, now), "同版问题须复查原书目或引文。");
            var target = new Recheck(issue, now);
            require(seen.add(target), "同一旧问题在本版同一位置存在重复复核。");
            // A claim derived in this manuscript is checked against the frozen delivery itself.
            var finding = now == null ? new Finding(verdict(prior), index.pdfHash(), "本版正文 L" + line)
                    : decide(c, index, prior, now);
            if (rechecks.putIfAbsent(issue, finding) != null) additional.put(target, finding);
        }
        return new Comparison(table.freeze(), coordinator.requestId(), digest, coordinator.submitted(), table.tableSha256(),
                blind.table.tableSha256(), rulings, rechecks, List.copyOf(ids(data.path("pending"))), additional);
    }

    private Finding decide(Context c, ReferenceStageInventory index, JsonNode row, String id) throws IOException {
        require(locations.containsKey(id), "裁定缺少可核对的依据或条目。");
        var verdict = verdict(row);
        int number = Integer.parseInt(id.substring(1));
        if (id.startsWith("C")) number = index.uses().get(number - 1).number();
        String page = source(c, index.origins().get(number - 1), row, id);
        require(page.split("#")[0].equals(locations.get(id).split("#")[0]), "原文版本或页码已变化，请重新初核。");
        return finding(verdict, page, field(row, "locator"));
    }
}
