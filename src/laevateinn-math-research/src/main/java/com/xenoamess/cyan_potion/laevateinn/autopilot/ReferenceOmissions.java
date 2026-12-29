package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.require;

/** Track suspected omissions by the reported line, including a disputed report on an unchanged edition. */
final class ReferenceOmissions {
    static final String INVALID = "omissions 须逐项填写本版正文行号，不能填写标题、空行或书目。";
    private static final String LEGACY_OPEN = "本版仍有应引未引的主张，请查阅原文并用 revise 补齐正文引文和书目。";
    static final String OPEN = "本版有待核实的漏引报告。确有漏引请用 revise 补齐。若查明是误报，请重新全量初核，"
            + "明确填写 omissions=[]，待新盲核后逐号提交本版原文和裁定依据。";
    static final String UNCHECKED = "本版漏引误报须重新全量初核、独立盲核和对照。三份表都须查清无漏引并填写 omissions=[]。";
    static final String UNRESOLVED = "data.rechecks 须逐项对应本版漏引报告的完整编号，每项单独裁定，不能漏项或重复。";
    private static final Pattern ISSUE = Pattern.compile("I([1-9][0-9]{0,9})-L([1-9][0-9]{0,9})-OMISSION" + ReferenceStageInventory.NUMBER);
    private static final Pattern PLACEHOLDER = Pattern.compile("正文第 [1-9][0-9]{0,6} 行有待补引用，请核对原文后补齐书目和编号。");

    private ReferenceOmissions() {}

    static boolean guidance(String gap) {
        return OPEN.equals(gap) || LEGACY_OPEN.equals(gap) || INVALID.equals(gap) || UNCHECKED.equals(gap)
                || UNRESOLVED.equals(gap) || PLACEHOLDER.matcher(gap).matches();
    }

    static boolean issue(String id) { return ISSUE.matcher(id).matches(); }

    static boolean prose(String claim) {
        return ReferenceStageInventory.MARKER.matcher(claim).replaceAll("").codePoints().anyMatch(Character::isLetterOrDigit);
    }

    static boolean clear(JsonNode data) {
        var list = data.path("omissions");
        return list.isArray() && list.isEmpty();
    }

    static boolean mapsTo(int edition, String id, String now) {
        var match = ISSUE.matcher(id);
        return match.matches() && Long.parseLong(match.group(1)) < edition && now.startsWith("C")
                && ReferenceStageIssues.subject(now);
    }

    static boolean current(int edition, Set<String> issues) {
        String prefix = "I" + edition + "-";
        return issues.stream().anyMatch(key -> key.startsWith(prefix) && issue(key));
    }

    static boolean reported(ObjectNode packet) {
        for (String role : List.of("blind", "coordinator")) {
            var list = packet.path(role).path("data").path("omissions");
            if (!list.isMissingNode() && (!list.isArray() || !list.isEmpty())) return true;
        }
        return false;
    }

    private record Lines(String[] text, int end) {
        static Lines read(String body) {
            String[] lines = body.split("\\R");
            int end = 0;
            while (end < lines.length && !lines[end].strip().equalsIgnoreCase("# References")) end++;
            return new Lines(lines, end);
        }

        boolean valid(int line) {
            return line >= 1 && line <= end && !text[line - 1].isBlank()
                    && !text[line - 1].stripLeading().startsWith("#");
        }

        boolean valid(JsonNode item) {
            return item.isIntegralNumber() && item.canConvertToInt() && valid(item.intValue());
        }
    }

    static void checkLines(String body, JsonNode list) throws StageReply.Invalid {
        var lines = Lines.read(body);
        for (var item : list) if (!lines.valid(item)) throw new StageReply.Invalid("data." + INVALID);
    }

    // Bind each challenge to its recorded edition and manuscript line. These are coordinates
    // for the final reviewer, never a decision that a citation was unnecessary.
    static Map<String, Integer> rechecks(Stage.Context c, ReferenceStageArchive.Previous previous, JsonNode blind,
                                         JsonNode decision, ReferenceStageInventory index) throws IOException {
        var required = new HashSet<String>();
        String prefix = "I" + c.edition() + "-";
        for (String id : previous.issues()) {
            if (id.startsWith(prefix) && issue(id)) required.add(id);
        }
        var rows = new HashMap<String, JsonNode>();
        for (var row : decision.path("rechecks")) {
            String id = row.path("id").asText("").strip();
            if (!issue(id)) continue;
            require(previous.issues().contains(id), "data.rechecks 的漏引编号与待核清单不符。请核对版号、原行号和序号。");
            if (!required.contains(id)) {
                require(mapsTo(c.edition(), id, row.path("now").asText("").strip()),
                        "data.rechecks 跨版漏引须复核新版 C 编号，不能按同版误报免引。");
                continue;
            }
            require(rows.put(id, row) == null, UNRESOLVED);
        }
        if (required.isEmpty()) return Map.of();
        require(previous.initial() != null && clear(previous.initial().data()) && clear(blind) && clear(decision), UNCHECKED);
        require(rows.keySet().equals(required), UNRESOLVED);
        var draft = c.notebook().draft(c.id(), c.edition()).orElseThrow(ReferenceStageInventory.UnavailableBuild::new);
        var lines = Lines.read(draft.body());
        if (index == null) index = ReferenceStageInventory.forRevision(draft.body());
        var sites = new HashMap<String, ReferenceStageInventory.Occurrence>();
        for (var site : index.uses()) sites.put(site.id(), site);
        var first = claims(previous.initial().data());
        var second = claims(blind);
        var checked = new HashMap<String, Integer>();
        for (var id : required.stream().sorted().toList()) {
            var match = ISSUE.matcher(id);
            require(match.matches(), UNRESOLVED);
            long line = Long.parseLong(match.group(2));
            var row = rows.get(id);
            String claim = row.path("claim").textValue();
            require(line <= Integer.MAX_VALUE && lines.valid((int) line) && ReferenceStageTable.validField(claim)
                    && claim.equals(claim.strip()) && ReferenceStageInventory.Occurrence.supportsClaim(
                            lines.text[(int) line - 1], claim),
                    "data.rechecks 中 " + id + " 的 claim 须逐字摘录原报告所在行的连续主张，不能只填编号。");
            if (row.path("now").isNull()) {
                require(!row.has("quote") && !row.has("locator"),
                        "data.rechecks 对无需外引的主张请省略 quote、locator，在 basis 写明理由和文内位置。");
            } else {
                String now = row.path("now").asText("").strip();
                var site = sites.get(now);
                require(site != null && line == site.line() && site.overlap(claim, first.getOrDefault(now, ""))
                                && site.overlap(claim, second.getOrDefault(now, "")),
                        "data.rechecks 中 " + id + " 的 now 须对应原行已存在的 C，claim 须与两表该处同句主张重叠。");
            }
            checked.put(id, (int) line);
        }
        return Map.copyOf(checked);
    }

    private static Map<String, String> claims(JsonNode table) {
        var result = new HashMap<String, String>();
        for (var row : table.path("rows")) {
            result.put(row.path("id").asText("").strip(), row.path("claim").asText("").strip());
        }
        return result;
    }

    // The two readers report independently. Preserve all valid observations even if the other
    // reply is malformed. A second report of the same line must not double the obligations.
    static void collect(ObjectNode packet, int edition, String body, boolean revising) throws IOException {
        var issues = new TreeSet<>(ReferenceStageIssues.stored(packet.path("issues")));
        if (revising) {
            var counts = new HashMap<Integer, Integer>();
            for (int line : ReferenceStageInventory.omissionLines(body)) {
                issues.add(id(edition, line, counts.merge(line, 1, Integer::sum)));
            }
        }
        var lines = Lines.read(body);
        boolean valid = true;
        for (String role : List.of("blind", "coordinator")) {
            var list = packet.path(role).path("data").path("omissions");
            if (list.isMissingNode()) continue; // Older audit tables have no omissions field.
            if (!list.isArray()) {
                valid = false;
                continue;
            }
            var counts = new HashMap<Integer, Integer>();
            for (var item : list) {
                int line = item.intValue();
                if (!lines.valid(item)) {
                    valid = false;
                    continue;
                }
                issues.add(id(edition, line, counts.merge(line, 1, Integer::sum)));
            }
        }
        issues.forEach(packet.putArray("issues")::add);
        require(valid, INVALID);
    }

    private static String id(int edition, int line, int ordinal) {
        return ReferenceStageIssues.id(edition, "L" + line, "OMISSION" + ordinal);
    }
}
