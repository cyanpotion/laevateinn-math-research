package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Fault;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.require;

/** A citation number identifies a location in one edition, not every problem at that location. */
final class ReferenceStageIssues {
    private static final Pattern SUBJECT = Pattern.compile("[RC]" + ReferenceStageInventory.NUMBER);
    private static final Pattern ISSUE = Pattern.compile("I[1-9][0-9]{0,9}-(" + SUBJECT + ")-([A-Z_]+)");
    private static final Set<String> KINDS = kinds();
    static final String CLAIM_MISMATCH = "claim 未能在该引用标记所在句逐字定位。请核对分句、标点和空格，摘录连续原文。";
    private static final Pattern ROW_GAP = Pattern.compile(SUBJECT + " (?:缺原文|待核|书目与核验来源不符。|引用来源不符。"
            + "|" + Pattern.quote(CLAIM_MISMATCH)
            + "|请摘录该次引文所在句的原文主张，不能只填编号。|缺少核验项目或适用范围不符。|核验依据不足。"
            + "|核验依据与通过结论矛盾。"
            + "|请按书目顺序逐个填写 DOI 标识及各自的核验依据和结论。|请在裁定中填写该条书目的争议 DOI。"
            + "|两表摘录的主张不重叠，请对照原句重核。若有多个主张，请拆分引用标记。)");
    private static final Pattern FIELD_GAP = Pattern.compile("核验表缺少有效字段 "
            + "(?:mode|id|origin|doi|corrections|quote|locator|ref|claim|use|basis|result|metric|now|title|reason)。");

    private ReferenceStageIssues() {}

    // Only the committed packet carries the sheet, field, part and submitted physical page.
    // Never include a resolved locator, extracted source text or quotation in this hint.
    static final class SourceMismatch extends ReferenceStageInventory.Missing {
        private static final long serialVersionUID = 1L;

        enum Sheet { SEALED, BLIND, COMPARISON }

        enum Kind {
            ORIGIN("书目与核验来源不符。"), REF("引用来源不符。"),
            QUOTE("缺原文", "摘录未能唯一定位"), PAGE("缺原文", "摘录与所填 PDF 页码不符");
            private final String reason;
            private final String diagnosis;
            Kind(String reason) { this(reason, reason); }
            Kind(String reason, String diagnosis) {
                this.reason = reason;
                this.diagnosis = diagnosis;
            }
        }

        static final Pattern QUOTE_GAP = Pattern.compile(SUBJECT + " (?:"
                + Pattern.quote(Kind.QUOTE.diagnosis) + "|" + Pattern.quote(Kind.PAGE.diagnosis) + ")");

        private final String id;
        private final Kind kind;
        private final int position; // Expected R number for ref, or one-based quote part (zero for a string).
        private final int page;
        private final List<Integer> spaces;
        private final boolean clipped;
        private Sheet sheet;

        SourceMismatch(String id, Kind kind, int position) {
            this(id, kind, position, 0);
        }

        SourceMismatch(String id, Kind kind, int position, int page) {
            this(id, kind, position, page, List.of());
        }

        SourceMismatch(String id, Kind kind, int position, int page, List<Integer> spaces) {
            this(id, kind, position, page, spaces, false);
        }

        SourceMismatch(String id, Kind kind, int position, int page, List<Integer> spaces, boolean clipped) {
            super(id + " " + kind.reason);
            this.spaces = List.copyOf(spaces);
            this.clipped = clipped;
            this.id = id;
            this.kind = kind;
            this.position = position;
            this.page = page;
        }

        SourceMismatch on(Sheet sheet) {
            this.sheet = sheet;
            return this;
        }

        String record(ObjectNode packet) {
            var repair = packet.putObject("sourceRepair").put("id", id).put("kind", kind.name()).put("position", position);
            if (sheet != null) repair.put("sheet", sheet.name());
            if (page > 0) repair.put("page", page);
            if (!spaces.isEmpty()) spaces.forEach(repair.putArray("spaces")::add);
            return id + " " + kind.diagnosis;
        }

        private static String heading(JsonNode packet) {
            String kind = packet.at("/sourceRepair/kind").asText("");
            String registration = "QUOTE".equals(kind) || "PAGE".equals(kind)
                    ? "上次核验时本机可读取已登记原文。" : "";
            if (!packet.path("blind").isObject() || !"compare".equals(packet.at("/coordinator/data/mode").textValue()))
                return registration;
            return registration + switch (packet.at("/sourceRepair/sheet").asText("")) {
                case "SEALED" -> "请重新核对封存初核表中的摘录。";
                case "BLIND" -> "以下定位针对独立盲核表中的摘录，勿套用于初核表。";
                case "COMPARISON" -> "以下定位针对主笔对照表中的摘录，请核对裁决和复查。";
                default -> "旧记录未注明哪张表有误，请分别核对初核、盲核和对照。";
            };
        }

        private static String spacingHint(JsonNode edits) {
            if (!edits.isArray() || edits.isEmpty()) return "";
            var positions = new ArrayList<Integer>(edits.size());
            for (var edit : edits) {
                if (!edit.isInt()) return "";
                positions.add(edit.intValue());
            }
            return spacingHint(positions);
        }

        private static String spacingHint(List<Integer> edits) {
            if (edits.isEmpty()) return "";
            int previous = 0;
            var changes = new java.util.StringJoiner("，");
            for (var edit : edits) {
                int at = Math.abs(edit);
                if (at <= previous) return "";
                previous = at;
                changes.add("第 " + at + " 个字符后" + (edit > 0 ? "加一个空格" : "删一个空格"));
            }
            return "请核对公共原文的空格。按上次该段引文从 1 起算的 Unicode 码点位置，建议在"
                    + changes + "。仅供核对，须按原文重新提交并通过逐字定位。";
        }

        String spacingCorrection(boolean blind) {
            if (page <= 0 || !subject(id) || kind != Kind.QUOTE && kind != Kind.PAGE) return "";
            String part = position == 0 ? "quote" : "quote 第 " + position + " 段";
            String location = "请只核对本轮" + (blind ? "盲核表 " : "初核表 ") + id + " 的 " + part
                    + "，你填写的是来源 PDF 第 " + page + " 页。";
            if (clipped) return location + "摘录首尾可能截断了单词、数字或公式。请对照原页检查上下标和小数，"
                    + "沿用本轮已查证的内容，重新摘录包含完整表达式的连续原文。无法确认时请如实列为待核。";
            String spacing = spacingHint(spaces);
            if (spacing.isEmpty()) return "";
            return location + "本机已对照该登记页的文字层，找到仅水平空格不同的候选。" + spacing
                    + "沿用本轮已查证的原文、页序和判断，仅修正摘录空格。提交后本机会再逐字定位，无需为这次空格比对重新调用工具。"
                    + "如果原文内容、版本或支持范围仍有疑问，请如实列为待核。";
        }

        static String hint(JsonNode packet, String gap) {
            var repair = packet.path("sourceRepair");
            var sites = packet.path("manuscriptSites");
            String id = repair.path("id").asText("");
            var number = repair.path("position");
            if (packet.has("sourceGaps") || !subject(id) || !sites.has(id)
                    || !number.isInt() || number.intValue() < 0) return "";
            int position = number.intValue();
            var page = repair.path("page");
            if (repair.has("page") && (!page.isInt() || page.intValue() < 1)) return "";
            String submitted = page.isInt() ? "上次填写的是来源 PDF 第 " + page.intValue() + " 页。" : "";
            for (var kind : Kind.values()) {
                // Older audits recorded both QUOTE and PAGE as 缺原文.
                if (!kind.name().equals(repair.path("kind").textValue())
                        || !gap.equals(id + " " + kind.diagnosis) && !gap.equals(id + " " + kind.reason)) continue;
                String part = position == 0 ? "quote" : "quote 第 " + position + " 段";
                return switch (kind) {
                    case ORIGIN -> id.startsWith("R") && position == 0
                            ? "请在 origin 逐字照录索引中本条的主来源，保留版本号或 DOI。若书目本身有误，先核实再修稿。" : "";
                    case REF -> id.startsWith("C") && sites.has("R" + position)
                            ? "请按正文标记核对该行，ref 应填 R" + position + "。" : "";
                    case QUOTE -> "。" + part + (page.isInt()
                            ? " 在所填页未能逐字匹配。" + submitted + "同页出现多次不影响定位。"
                            : " 未能在登记页内唯一定位。")
                            + spacingHint(repair.path("spaces"))
                            + "请在本轮授权范围内重新打开同版公开 PDF，对照原页和提取文本，逐字摘录同页连续原文。"
                            + "核对大小写、标点和公式中括号、运算符两侧有无空格，勿自行改写公式。"
                            + (page.isInt() ? "请核对所填页序，留意数字、字母和下标交界处的空格。" : "可能未命中或命中多页。"
                            + "若多页重复，请补入能区分页面的相邻原文，或核实并填写来源 PDF 的实际页序。")
                            + "跨页时拆段，证据不足时列为待核。";
                    case PAGE -> {
                        String spacing = page.isInt() ? spacingHint(repair.path("spaces")) : "";
                        yield "。" + part + " 可唯一定位，但与所填页序不符。" + submitted
                                + "请在本轮授权范围内重新打开同版公开 PDF，核对从 1 起算的实际页序，"
                                + (spacing.isEmpty() ? "" : "若页序有误请")
                                + "更正" + (position == 0 ? " locator" : "该段 page") + "，勿用印刷页码或本稿页序。"
                                + (spacing.isEmpty() ? "" : "若所填页无误，" + spacing);
                    }
                };
            }
            return "";
        }
    }

    // Only the coordinator sees these reminders. Never forward free text from the reply, a
    // registration or a compiler error. The caller has checked the matching local commit.
    static String followUp(JsonNode packet, StepReport report) {
        String prompt = "\n本版上轮未完成点（本机核对）";
        String gap = packet.path("gap").asText("");
        if (!gap.isEmpty() && report.localGaps().contains(gap)) {
            if (ReferenceStageSources.automatic(gap) && packet.path("sourceGaps").isArray()) {
                var advice = new StringBuilder(prompt);
                for (var entry : packet.path("sourceGaps")) {
                    String text = entry.textValue();
                    if (ReferenceStageSources.automatic(text) && report.localGaps().contains(text))
                        advice.append('\n').append(text);
                }
                return advice + "\n请重新核对各项缺件。可取回同版原文时重新初核。如另有公开版本，"
                        + "查清版本差异、原文位置和支持范围，必要时提交 revise 修订完整稿件。"
                        + "不得用其他版本冒充原件。确实无法取得必要材料且需要玩家介入时说明原因并填 BLOCKED。";
            }
            if (ROW_GAP.matcher(gap).matches() || SourceMismatch.QUOTE_GAP.matcher(gap).matches()) {
                String hint = SourceMismatch.hint(packet, gap);
                return prompt + (hint.isEmpty() ? "" : SourceMismatch.heading(packet)) + gap + hint;
            }
            if (FIELD_GAP.matcher(gap).matches()
                    || ReferenceOmissions.guidance(gap) || ReviewStage.referenceCorrectionNotice(gap)) return prompt + gap;
            if ("revise".equals(packet.at("/coordinator/data/mode").asText())) {
                return prompt + "修订稿未采纳，请核对待修编号、影响说明、完整英文正文、公式和书目格式。";
            }
            if (!packet.has("manifest")) return prompt + "引文索引不完整，请核对书目编号、来源和正文引用标记，必要时修稿。";
            if (!packet.has("blind")) return prompt + "初核表未封存，请逐行补齐全部 R/C 编号、证据、指标与三类错误。";
        }
        if (!packet.has("blind")) return "";
        if (!"COMPLETE".equals(packet.at("/blind/meaning").asText())) {
            return prompt + "独立盲核未明确完成，请重新初核后另派全量盲核。";
        }
        if (!"COMPLETE".equals(packet.at("/coordinator/meaning").asText())) {
            return prompt + "对照未明确完成，请重新初核和独立盲核，再逐项裁决、复查并明确报告本版结论。";
        }
        return prompt + "两表对照或复查未通过。请重核两表的全部分歧、三类错误及旧问题，勿沿用上轮结论。";
    }

    private static Set<String> kinds() {
        var names = new HashSet<>(Set.of("PENDING", "EDIT"));
        for (var metric : Metric.values()) names.add(metric.name());
        for (var fault : Fault.values()) names.add(fault.name());
        return Set.copyOf(names);
    }

    static String id(int edition, String subject, String kind) {
        return "I" + edition + "-" + subject + "-" + kind;
    }

    // A remapped row is possible after a revision, but a same-edition dispute still names its row.
    static boolean matches(int edition, String key, String now) {
        if (ReferenceOmissions.issue(key)) return ReferenceOmissions.mapsTo(edition, key, now);
        var match = ISSUE.matcher(key);
        return !key.startsWith("I" + edition + "-") || match.matches() && match.group(1).equals(now);
    }

    static boolean subject(String id) { return SUBJECT.matcher(id).matches(); }

    static boolean issue(String key) {
        var match = ISSUE.matcher(key);
        return subject(key) || ReferenceOmissions.issue(key) || match.matches() && KINDS.contains(match.group(2));
    }

    // Read only receipt-bound local IDs. Keep legacy R/C identifiers exact for old recheck forms.
    static Set<String> stored(JsonNode array) throws IOException {
        require(array.isArray(), "旧问题清单缺失。");
        var result = new HashSet<String>();
        for (var value : array) {
            String key = value.asText("");
            require(value.isTextual() && issue(key) && result.add(key), "旧问题编号无效或重复。");
        }
        return Set.copyOf(result);
    }

    // Capture negative observations even when no passing table can be signed. Only reference
    // positions already known from the local manuscript or the validated seal can introduce IDs.
    static void collect(ObjectNode packet, int edition, Set<String> subjects, JsonNode... reports) throws IOException {
        var issues = new TreeSet<>(stored(packet.path("issues")));
        for (var data : reports) {
            if (data.path("mode").asText().strip().equals("audit")) {
                for (var row : data.path("rows")) {
                    String subject = row.path("id").asText("").strip();
                    if (!subjects.contains(subject)) continue;
                    for (var metric : Metric.values()) {
                        var check = row.path("checks").path(metric.name());
                        if (negative(check) || metric == Metric.DOI && check.isArray()
                                && check.valueStream().anyMatch(ReferenceStageIssues::negative)) {
                            issues.add(id(edition, subject, metric.name()));
                        }
                    }
                }
                for (var fault : Fault.values()) {
                    add(issues, edition, subjects, data.path("faults").path(fault.name()), fault.name());
                }
            } else if (data.path("mode").asText().strip().equals("compare")) {
                // The coordinator may have discovered a new problem that neither reader listed.
                for (var ruling : data.path("rulings")) {
                    String subject = ruling.path("id").asText("").strip();
                    if (!subjects.contains(subject) || !negative(ruling)) continue;
                    String name = ruling.path("metric").asText("").strip();
                    for (var metric : Metric.values()) {
                        if (metric.name().equals(name)) issues.add(id(edition, subject, name));
                    }
                }
            }
            add(issues, edition, subjects, data.path("pending"), "PENDING");
        }
        write(packet, issues);
    }

    private static boolean negative(JsonNode check) {
        String verdict = check.path("result").asText("").strip();
        return verdict.equals("FAIL") || verdict.equals("PENDING");
    }

    private static void add(Set<String> issues, int edition, Set<String> subjects, JsonNode list, String kind) {
        if (!list.isArray()) return;
        for (var item : list) {
            String subject = item.asText("");
            if (subjects.contains(subject)) issues.add(id(edition, subject, kind));
        }
    }

    // A coordinator may discover a new problem and revise before there is an audit table.
    static void edits(ObjectNode packet, int edition, Set<String> subjects) throws IOException {
        var issues = new TreeSet<>(stored(packet.path("issues")));
        for (String subject : subjects) issues.add(id(edition, subject, "EDIT"));
        write(packet, issues);
    }

    private static void write(ObjectNode packet, Set<String> issues) {
        issues.forEach(packet.putArray("issues")::add);
    }
}
