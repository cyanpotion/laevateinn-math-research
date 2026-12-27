package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools;

import java.io.File;
import java.io.IOException;
import java.net.IDN;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Validates untrusted model rows and runs the audited public tool in a new batch directory. */
final class TopicReview {
    private static final String TOOL_SHA256 = "59a384d1765f2bd0ab26787d1ba777157f8f08bed5c20f0af87e96028ee3d60d";
    // Only the pinned tool computes grades. No model text, filenames or TSV values enter the command.
    private static final String CHECK_DECISIONS = """
            from pathlib import Path
            import runpy
            tool = runpy.run_path('review_topics.py')
            proposals = tool['read_table'](Path('proposals.tsv'), tool['REVIEWS'])
            with Path('bands.tsv').open('x', encoding='utf-8') as out:
                for key, row in proposals.items():
                    points = [int(row[d]) if row[d] else None for d in tool['DIMENSIONS']]
                    frozen = row['冻结理由'] not in ('', '—')
                    band = tool['rate'](points, frozen)[-1]
                    print(key, band, sep='\\t', file=out)
            """;
    private static final Pattern GRADE = Pattern.compile(
            "^\\| (T\\d+) \\| [^|]* \\| (\\d+|—) \\| ([ABCDX]|待补) \\| (\\d+ [ABCDX]|—) \\| .*", Pattern.DOTALL);
    private static final List<String> DIMENSIONS = List.of(
            "问题动机", "新增内容", "数学后果", "适用范围", "文献排查", "先导证据", "证明路线", "形式化可行性");
    // Keep the authority within one citation, even next to punctuation in Chinese prose.
    private static final Pattern SOURCE = Pattern.compile(
            "https?://(\\[[^\\]\\s/]+\\]|[\\p{L}\\p{N}\\p{M}.-]+)((?::[0-9]+)?/[^\\s<>\"\\]),;|，。；、（）《》“”]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern LOCATOR = Pattern.compile("[\\p{L}\\p{N}\\p{S}]");
    private final Path folder;
    private final Path interpreter;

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
        interpreter = python();
        // Recheck after the request. Only stage the exact bytes verified here.
        Files.write(folder.resolve("review_topics.py"), verifiedScript(publicRules, null), StandardOpenOption.CREATE_NEW);
    }

    static void preflight(Path publicRules, String expectedScriptDigest) throws IOException {
        if (expectedScriptDigest == null) throw new IOException("第 0 步规范中缺少选题工具，请检查公共包。");
        verifiedScript(publicRules, expectedScriptDigest);
        preflight();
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
        JsonNode points = item.path("points");
        if (!points.isArray() || points.size() != DIMENSIONS.size()) {
            throw new IllegalArgumentException("缺少八维原分");
        }
        List<String> levels = new ArrayList<>();
        for (JsonNode point : points) {
            if (point.isNull()) {
                levels.add("");
            } else if (point.isIntegralNumber() && point.canConvertToInt()
                    && point.intValue() >= 0 && point.intValue() <= 5) {
                levels.add(point.asText());
            } else {
                throw new IllegalArgumentException("原分须为 0–5 的整数或 null");
            }
        }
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
                List.copyOf(levels), line(List.of(key, title, source)));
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

    private static boolean hasSource(String text) {
        var links = SOURCE.matcher(text);
        while (links.find()) {
            try {
                // IDN and URI validate locally without resolving a host or following a link.
                String host = links.group(1);
                if (!host.startsWith("[")) host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES);
                URI url = URI.create("//" + host + links.group(2));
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
        if (!node.isTextual() || node.textValue().length() > 8192 || node.textValue().contains("\0")) {
            throw new IllegalArgumentException("字段无效 " + field);
        }
        // Match the Python reviewer's str.strip(), including non-breaking spaces and NEL.
        // Otherwise one padded placeholder can invalidate the whole TSV, or a blank veto can freeze a card.
        String value = node.textValue();
        int start = 0, end = value.length();
        while (start < end && reviewSpace(value.charAt(start))) start++;
        while (end > start && reviewSpace(value.charAt(end - 1))) end--;
        return value.substring(start, end);
    }

    private static boolean reviewSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085';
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
        String header = Files.readString(folder.resolve("reviews.tsv"));
        Files.writeString(folder.resolve("proposals.tsv"), header + String.join("", rows.stream()
                .map(row -> row.reviewLine(row.decision())).toList()), StandardOpenOption.CREATE_NEW);
        execute(List.of("-c", CHECK_DECISIONS));
        List<String> bands = Files.readAllLines(folder.resolve("bands.tsv"));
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
            if (decision.equals("未入选") || band.equals("A")
                    || (decision.equals("条件预研") && band.equals("B"))) {
                eligible.add(new Review(row, decision));
            } else {
                issues.add(row.key() + " 的处置 " + row.decision() + " 与 " + band + " 档不符");
            }
        }
        return eligible;
    }

    Map<String, Assessment> review(List<Row> proposals, List<String> issues) throws IOException {
        run("--init");
        List<Review> rows = checkDecisions(proposals, issues);
        if (rows.isEmpty()) return Map.of();
        Files.writeString(folder.resolve("candidates.tsv"), String.join("", rows.stream()
                .map(r -> r.row().candidateLine()).toList()), StandardOpenOption.APPEND);
        Files.writeString(folder.resolve("reviews.tsv"), String.join("", rows.stream()
                .map(r -> r.row().reviewLine(r.decision())).toList()), StandardOpenOption.APPEND);
        run();
        run("--check");

        Map<String, Assessment> grades = new HashMap<>();
        for (String line : Files.readAllLines(folder.resolve("topic-review.md"))) {
            var match = GRADE.matcher(line);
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

    private static Path python() throws IOException {
        return python(System.getProperty("laevateinn.python", ""), System.getenv("PATH"));
    }

    static Path python(String override, String searchPath) throws IOException {
        if (!override.isBlank()) {
            Path path = ResearchTools.searchDirectory(override);
            if (!executable(path)) {
                throw new IOException("laevateinn.python 须指向可执行的 Python 3.11 或更高版本的绝对路径。");
            }
            return path;
        }
        String executable = File.separatorChar == '\\' ? "python.exe" : "python3";
        for (String entry : (searchPath == null ? "" : searchPath).split(File.pathSeparator)) {
            Path directory = ResearchTools.searchDirectory(entry);
            if (directory == null) continue;
            Path path = directory.resolve(executable);
            if (executable(path)) return path;
        }
        throw new IOException("未找到 Python 3.11 或更高版本，可用 -Dlaevateinn.python 指定解释器绝对路径。");
    }

    private static boolean executable(Path path) {
        try {
            return path != null && Files.isRegularFile(path) && Files.isExecutable(path) && Files.size(path) > 0;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static ArrayList<String> command(Path interpreter) {
        return new ArrayList<>(List.of(interpreter.toString(), "-I", "-S", "-B", "-X", "utf8"));
    }

    // Check the interpreter and the modules used by the grader, without executing the script or writing a batch.
    static void preflight() throws IOException {
        var command = command(python());
        command.add("-c");
        command.add("import argparse, csv, pathlib, runpy, sys; sys.stdout.write('ready' if sys.version_info >= (3, 11) else '')");
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(8, TimeUnit.SECONDS)) throw new IOException();
            try (var output = process.getInputStream()) {
                if (process.exitValue() != 0 || !"ready".equals(new String(output.readNBytes(6), UTF_8))) {
                    throw new IOException();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已中断选题工具预检。");
        } catch (IOException e) {
            throw new IOException("选题工具无法启动，请确认 Python 3.11 或更高版本及其标准库可用。");
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    private void run(String... flags) throws IOException {
        var args = new ArrayList<>(List.of("review_topics.py", folder.toString()));
        args.addAll(List.of(flags));
        execute(args);
    }

    private void execute(List<String> arguments) throws IOException {
        var command = command(interpreter);
        command.addAll(arguments);
        Path log = folder.resolve("review.log");
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        for (String name : List.of("TMPDIR", "TEMP", "TMP")) {
            builder.environment().put(name, folder.toString());
        }
        Process process = builder.start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                throw new IOException("选题审核超时");
            }
            if (process.exitValue() != 0) {
                throw new IOException("选题工具未通过，请查看 " + log);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已中断选题审核", e);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }
}
