package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.net.IDN;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.topics.TopicRatingTable.CANDIDATES;
import static com.xenoamess.cyan_potion.laevateinn.topics.TopicRatingTable.DIMENSIONS;
import static com.xenoamess.cyan_potion.laevateinn.topics.TopicRatingTable.REVIEWS;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Validates untrusted model rows and archives the pinned reference rubric without executing it. */
final class TopicReview {
    private static final String TOOL_SHA256 = "59a384d1765f2bd0ab26787d1ba777157f8f08bed5c20f0af87e96028ee3d60d";
    private static final Pattern GRADE = Pattern.compile(
            "^\\| (T\\d+) \\| [^|]* \\| (\\d+|—) \\| ([ABCDX]|待补) \\| (\\d+ [ABCDX]|—) \\| .*", Pattern.DOTALL);
    // Keep the authority within one citation, even next to punctuation in Chinese prose.
    private static final Pattern SOURCE = Pattern.compile(
            "https?://(\\[[^\\]\\s/]+\\]|[\\p{L}\\p{N}\\p{M}.-]+)((?::[0-9]+)?/[^\\s<>\"\\],;|，。；、（）《》“”]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern LOCATOR = Pattern.compile("[\\p{L}\\p{N}\\p{S}]");
    private final Path folder;

    // Read both scores from the checked report, never from a model-supplied grade or a second formula.
    record Assessment(String total, String grade, String conservative) {
        String summary() {
            if (total.equals("—")) return "原分有缺项，未计算总分";
            return "总分 " + total + " / 100，保守复算（新增内容降低一级） " + conservative.replace("X", "冻结");
        }
    }

    private enum DecisionMode { EXPLICIT, LOCAL, INVALID }

    record Row(String key, String title, String question, String field, String source, String evidence,
               String reason, String condition, String overlap, String previousId, String previousBatchId, String change,
               String decision, DecisionMode mode, String freeze, String confidence,
               String scores, List<String> points, String candidateLine) {
        boolean frozen() {
            return !freeze.isBlank() && !freeze.equals("—");
        }

        String decisionFor(String band) {
            if (mode != DecisionMode.LOCAL) return decision;
            if (!overlap.equals("clear") || !hasSource(this)) return "未入选";
            return switch (band) {
                case "A" -> "优先审议";
                case "B" -> "条件预研";
                default -> "未入选";
            };
        }

        String reviewLine(String disposition) {
            var fields = new ArrayList<String>();
            fields.add(key);
            fields.addAll(points);
            fields.addAll(List.of(confidence, freeze, disposition, reason, condition, evidence));
            return line(fields);
        }

        // The existing card reader shows the rationale, while the original evidence and attribution stay verbatim.
        String rationale(Assessment assessment, String retainedSource, String conflict) {
            StringBuilder out = new StringBuilder("本轮初评 · 待独立复核\n").append(conflict);
            if (!previousId.isEmpty()) out.append("旧题复评 ").append(change).append('\n');
            if (frozen()) out.append("冻结理由　").append(freeze).append('\n');
            out.append("初评意见　").append(reason).append('\n').append(key).append("  ·  ");
            if (assessment == null) {
                out.append(mode == DecisionMode.INVALID ? "处置委托无效，未纳入审核报告" : "评审处置与档位不符，未纳入审核报告");
            } else {
                out.append(assessment.summary()).append("  ·  处置 ").append(decisionFor(assessment.grade()));
                if (mode == DecisionMode.LOCAL) out.append("（本机按原分判定）");
            }
            out.append('\n').append(scores);
            if (!source.equals(retainedSource)) out.append("\n本次核对来源　").append(source);
            return out.toString();
        }
    }

    TopicReview(Path publicRules, Path folder) throws IOException {
        this.folder = folder;
        // Recheck after the request. Only stage the exact bytes verified here.
        Files.write(folder.resolve("review_topics.py"), verifiedScript(publicRules, null), StandardOpenOption.CREATE_NEW);
    }

    static void preflight(Path publicRules, String expectedScriptDigest) throws IOException {
        if (expectedScriptDigest == null) throw new IOException("第 0 步规范中缺少选题工具，请检查公共包。");
        verifiedScript(publicRules, expectedScriptDigest);
    }

    private static byte[] verifiedScript(Path publicRules, String expectedScriptDigest) throws IOException {
        byte[] raw;
        try {
            raw = RecoveryFiles.read(publicRules.toAbsolutePath().normalize().resolve("analysis/review_topics.py"),
                    4 * 1024 * 1024);
        } catch (IOException e) {
            throw new IOException("无法读取选题工具，请检查本机公共包。");
        }
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            // RuleLoader hashes the original file. The trusted tool also permits CRLF checkouts.
            if (expectedScriptDigest != null && !expectedScriptDigest.equals(HexFormat.of().formatHex(sha.digest(raw)))) {
                throw new IOException("选题工具与本轮规范快照不符，请重新核对。");
            }
            byte[] script = new String(raw, UTF_8).replace("\r\n", "\n").getBytes(UTF_8);
            if (!TOOL_SHA256.equals(HexFormat.of().formatHex(sha.digest(script)))) {
                throw new IOException("选题工具版本与已核验的公共包不符，已停止审核");
            }
            return script;
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static Row parse(String key, JsonNode item) {
        String title = text(item, "title");
        String source = text(item, "source");
        String question = text(item, "question");
        String field = text(item, "field");
        String evidence = text(item, "evidence");
        String reason = text(item, "reason");
        String condition = text(item, "condition");
        String overlap = choice(item, "overlap", Set.of("clear", "duplicate", "uncertain"));
        String confidence = choice(item, "confidence", Set.of("高", "中", "低"));
        DecisionMode mode = DecisionMode.EXPLICIT;
        if (item.has("localDecision")) {
            var local = item.get("localDecision");
            mode = local.isBoolean() && local.booleanValue() && !item.has("decision")
                    ? DecisionMode.LOCAL : DecisionMode.INVALID;
        }
        // The preflight table starts delegated rows without a recommendation. research.json retains the request.
        String decision = mode == DecisionMode.EXPLICIT
                ? choice(item, "decision", Set.of("优先审议", "条件预研", "未入选")) : "未入选";
        String freeze = optional(item, "freeze");
        // Preserve the reported conflict through scoring even if the response omits a separate veto.
        if (overlap.equals("duplicate") && (freeze.isBlank() || freeze.equals("—"))
                && (hasSource(source) || hasSource(evidence))) {
            freeze = "本轮标记与前作重复，待复核";
        }
        List<String> levels = levels(item.path("points"));
        boolean frozen = !freeze.isBlank() && !freeze.equals("—");
        if ((levels.get(1).equals("0") || levels.get(7).equals("0")) && !frozen) {
            throw new IllegalArgumentException("零分冻结须提供理由");
        }
        var scores = new ArrayList<String>();
        for (int i = 0; i < DIMENSIONS.size(); i++) {
            String raw = levels.get(i);
            scores.add(DIMENSIONS.get(i) + " " + (raw.isEmpty() ? "待补" : raw));
        }
        scores.add("把握度 " + confidence);
        return new Row(key, title, question, field, source, evidence, reason, condition, overlap,
                optional(item, "previousId"), item.has("previousBatchId") ? optional(item, "previousBatchId") : null,
                optional(item, "change"), decision, mode, freeze, confidence, String.join("，", scores),
                levels, line(List.of(key, title, source)));
    }

    // The table defines both the names and the order. Never infer missing levels from a proposed grade.
    private static List<String> levels(JsonNode points) {
        if (points.isTextual()) {
            String[] values = TopicRatingTable.strip(points.textValue()).split("[,，、]", DIMENSIONS.size() + 1);
            if (values.length != DIMENSIONS.size()) throw new IllegalArgumentException("缺少八维原分");
            return Arrays.stream(values).map(TopicReview::level).toList();
        }
        if (points.size() != DIMENSIONS.size() || !(points.isArray()
                || points.isObject() && DIMENSIONS.stream().allMatch(points::has))) {
            throw new IllegalArgumentException("缺少八维原分");
        }
        var result = new ArrayList<String>();
        for (int i = 0; i < DIMENSIONS.size(); i++) {
            JsonNode point = points.isArray() ? points.get(i) : points.get(DIMENSIONS.get(i));
            if (point.isNull()) result.add("");
            else if (point.isTextual()) result.add(level(point.textValue()));
            else if (point.isNumber() && point.canConvertToInt() && point.canConvertToExactIntegral()
                    && point.intValue() >= 0 && point.intValue() <= 5) result.add(Integer.toString(point.intValue()));
            else throw new IllegalArgumentException("原分须为 0–5 的整数或 null");
        }
        return List.copyOf(result);
    }

    private static String level(String raw) {
        String value = TopicRatingTable.strip(raw);
        if (value.equals("null")) return "";
        int n = value.length() == 1 ? Character.digit(value.charAt(0), 10) : -1;
        if (n < 0 || n > 5) throw new IllegalArgumentException("原分须为 0–5 的整数或 null");
        return Integer.toString(n);
    }

    // Only complete A-D rows reach admission. Compare original levels and tool totals, never the
    // sensitivity calculation or the model's proposed grade. One response cannot attest independence.
    static String differences(Row kept, Assessment a, Row other, Assessment b) {
        var flags = new ArrayList<String>();
        for (int i = 0; i < DIMENSIONS.size(); i++) {
            int gap = Math.abs(Integer.parseInt(kept.points().get(i)) - Integer.parseInt(other.points().get(i)));
            if (gap >= 2) flags.add(DIMENSIONS.get(i) + "相差 " + gap + " 级");
        }
        int gap = Math.abs(Integer.parseInt(a.total()) - Integer.parseInt(b.total()));
        if (gap >= 8) flags.add("总分相差 " + gap + " 分");
        if (!a.grade().equals(b.grade())) flags.add("跨档");
        return String.join("、", flags);
    }

    static boolean hasSource(Row row) {
        return hasSource(row.source()) || hasSource(row.evidence());
    }

    // A DOI can contain parentheses. Only an unmatched ')' closes the surrounding citation.
    private static int sourceEnd(String text, Matcher link) {
        int depth = 0;
        for (int i = link.start(2); i < link.end(); i++) {
            char c = text.charAt(i);
            if (c == '(') depth++;
            if (c == ')' && --depth < 0) return i;
        }
        return link.end();
    }

    static Set<String> references(String text) {
        var pages = new HashSet<String>();
        var links = SOURCE.matcher(text);
        int end = 0;
        while (links.find(end)) {
            end = sourceEnd(text, links);
            String url = text.substring(links.start(), end);
            int hash = url.indexOf('#');
            pages.add(hash < 0 ? url : url.substring(0, hash));
        }
        return pages;
    }

    private static boolean hasSource(String text) {
        var links = SOURCE.matcher(text);
        int end = 0;
        while (links.find(end)) {
            end = sourceEnd(text, links);
            try {
                // IDN and URI validate locally without resolving a host or following a link.
                String host = links.group(1);
                if (!host.startsWith("[")) host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES);
                URI url = URI.create("//" + host + text.substring(links.start(2), end));
                if (url.getHost() == null || url.getPort() == 0 || url.getPort() > 65535) continue;
                if (locator(url.getPath()) || locator(url.getQuery()) || locator(url.getFragment())) return true;
            } catch (IllegalArgumentException malformed) {
                // A later reference in the same field can still locate the paper.
            }
        }
        return false;
    }

    private static boolean locator(String part) {
        return part != null && !part.equals("/待填") && LOCATOR.matcher(part).find();
    }

    private static String optional(JsonNode item, String field) {
        JsonNode node = item.path(field);
        if (node.isMissingNode()) {
            return "";
        }
        if (!node.isTextual() || node.textValue().contains("\0") || !UTF_8.newEncoder().canEncode(node.textValue())) {
            throw new IllegalArgumentException("字段无效 " + field);
        }
        return TopicRatingTable.strip(node.textValue());
    }

    static String text(JsonNode item, String field) {
        String value = optional(item, field);
        if (value.isBlank() || value.equals("待填") || value.equals("—")) {
            throw new IllegalArgumentException("缺少 " + field);
        }
        return value;
    }

    private static String choice(JsonNode item, String field, Set<String> choices) {
        String value = text(item, field);
        if (!choices.contains(value)) {
            throw new IllegalArgumentException("字段无效 " + field);
        }
        return value;
    }

    private static String line(List<String> values) {
        return "\"" + String.join("\"\t\"", values.stream().map(v -> v.replace("\"", "\"\"")).toList())
                + "\"\n";
    }

    private record Review(Row row, String decision) {}

    private List<Review> checkDecisions(List<Row> proposals, List<String> issues) throws IOException {
        // Keep rejected rows in the pool's freeze check, even if a second recommendation contradicts the veto.
        List<Row> rows = new ArrayList<>();
        for (Row row : proposals) {
            if (row.mode() == DecisionMode.INVALID) {
                issues.add(row.key() + " 委托本机判定须填 localDecision 为 true 且省略 decision");
            } else {
                rows.add(row);
            }
        }
        if (rows.stream().allMatch(row -> row.mode() == DecisionMode.EXPLICIT && row.decision().equals("未入选"))) {
            return rows.stream().map(row -> new Review(row, row.decision())).toList();
        }
        String submitted = TopicRatingTable.header(REVIEWS) + String.join("", rows.stream()
                .map(row -> row.reviewLine(row.decision())).toList());
        Path table = Files.writeString(folder.resolve("proposals.tsv"), submitted, StandardOpenOption.CREATE_NEW);
        String output = TopicRating.bands(folder);
        verify(table, submitted);
        verify(Files.writeString(folder.resolve("bands.tsv"), output, StandardOpenOption.CREATE_NEW), output);
        List<String> bands = output.lines().toList();
        if (bands.size() != rows.size()) throw new IOException("选题预核行数不符");
        List<Review> eligible = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            String[] result = bands.get(i).split("\\t", -1);
            if (result.length != 2 || !result[0].equals(row.key())
                    || !Set.of("A", "B", "C", "D", "X", "待补").contains(result[1])) {
                throw new IOException("选题预核编号或档位无效");
            }
            String band = result[1];
            String decision = row.decisionFor(band);
            if (TopicRating.accepts(decision, band)) {
                eligible.add(new Review(row, decision));
            } else {
                issues.add(row.key() + " 的处置 " + row.decision() + " 与 " + band + " 档不符");
            }
        }
        return eligible;
    }

    Map<String, Assessment> review(List<Row> proposals, List<String> issues) throws IOException {
        Path log = folder.resolve("review.log");
        try (var writer = Files.newBufferedWriter(log, StandardOpenOption.CREATE_NEW)) {
            try {
                List<Review> rows = checkDecisions(proposals, issues);
                // The original tool used platform newlines for headers and the game wrote quoted rows with LF.
                String candidates = TopicRatingTable.header(CANDIDATES) + String.join("", rows.stream()
                        .map(r -> r.row().candidateLine()).toList());
                String reviews = TopicRatingTable.header(REVIEWS) + String.join("", rows.stream()
                        .map(r -> r.row().reviewLine(r.decision())).toList());
                Path registered = Files.writeString(folder.resolve("candidates.tsv"), candidates, StandardOpenOption.CREATE_NEW);
                Path reviewed = Files.writeString(folder.resolve("reviews.tsv"), reviews, StandardOpenOption.CREATE_NEW);
                if (rows.isEmpty()) return Map.of();
                Path report = folder.resolve("topic-review.md");
                String rendered = TopicRating.render(folder).replace("\n", System.lineSeparator());
                Files.writeString(report, rendered, StandardOpenOption.CREATE_NEW);
                writer.write(report + System.lineSeparator());
                verify(registered, candidates);
                verify(reviewed, reviews);
                verify(report, rendered);
                writer.write(report + System.lineSeparator());
                return assessments(rows, rendered);
            } catch (IOException failure) {
                writer.write("审核失败 " + failure.getMessage() + System.lineSeparator());
                throw new IOException("选题工具未通过，请查看 " + log, failure);
            }
        }
    }

    private static void verify(Path path, String expected) throws IOException {
        if (!RecoveryFiles.matches(path.toAbsolutePath().normalize(), expected.getBytes(UTF_8))) {
            throw new IOException("选题表与审核结果不一致");
        }
    }

    private static Map<String, Assessment> assessments(List<Review> rows, String rendered) throws IOException {
        Map<String, Assessment> grades = new HashMap<>();
        for (var lines = rendered.lines().iterator(); lines.hasNext();) {
            var match = GRADE.matcher(lines.next());
            if (!match.matches()) continue;
            var assessment = new Assessment(match.group(2), match.group(3), match.group(4));
            if (grades.put(match.group(1), assessment) != null) {
                throw new IOException("审核报告重复编号");
            }
        }
        if (grades.size() != rows.size()) throw new IOException("审核报告编号不符");
        for (Review review : rows) {
            var assessment = grades.get(review.row().key());
            if (assessment == null) throw new IOException("审核报告编号不符");
            if (!review.decision().equals(review.row().decisionFor(assessment.grade()))) {
                throw new IOException("本机处置与审核报告不符");
            }
        }
        return grades;
    }
}
