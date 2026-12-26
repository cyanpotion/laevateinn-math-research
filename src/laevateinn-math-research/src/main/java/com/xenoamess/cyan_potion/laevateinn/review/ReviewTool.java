package com.xenoamess.cyan_potion.laevateinn.review;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The command contains only pinned tool bytes and a fixed adapter. All variable data uses stdin. */
final class ReviewTool {
    static final String SCRIPT = "analysis/render_review_zh.py";
    static final String POLICY = "docs/research/RESEARCH_REVIEW_V2.json";
    private static final String SHA256 = "7c9b1b33adb879f7d7b8c535fa37b8e0689a0ffa176fd239d729a7f4161a1738";
    private static final JsonMapper JSON = new JsonMapper();
    private static final int LIMIT = 256 * 1024;
    private static final String ADAPTER = """

            import sys
            data = json.load(sys.stdin, parse_float=Decimal)
            policy = json.loads(data['policy'], parse_float=Decimal, object_pairs_hook=_unique_fields)

            def assess(item):
                if item is None:
                    return None
                primary, verified = item['foundation'], item['verifiedContribution']
                result = research_assessment(policy, primary, verified,
                                             evidence_basis=item['evidenceBasis'], applicable=item['applicable'])
                if primary.keys() - result.foundation.keys() or verified.keys() - result.verified_contribution.keys():
                    raise ValueError('unexpected score key')
                return result

            now = assess(data['current'])
            before = assess(data['previous'])
            labels = {d['key']: d['label_zh'] for d in policy['foundation'] + policy['composite']}
            rows = []
            for source, scores in [('foundation', now.foundation), ('verified_contribution', now.verified_contribution),
                                   ('composite', now.exact)]:
                for key, exact in scores.items():
                    label = ('已验证贡献 · ' if source == 'verified_contribution' else '') + labels[key]
                    if not label.isprintable():
                        raise ValueError('invalid score label')
                    display = now.display[key] if source == 'composite' else exact
                    rows.append(dict(source=source, key=key, label=label, exact=exact, display=display))
            print(json.dumps(dict(scores=rows, sameScores=same_scores(before, now)), default=str))
            """;

    private record Request(String policy, ReviewScorer.Input current, ReviewScorer.Input previous) {}
    record Output(List<ReviewScorer.Score> scores, boolean sameScores) {}

    static Output run(Path root, RuleLoader.Snapshot snapshot, ReviewScorer.Input current,
                      ReviewScorer.Input previous) throws IOException {
        String script = read(root, snapshot, SCRIPT).replace("\r\n", "\n");
        if (!SHA256.equals(hash(script.getBytes(UTF_8)))) {
            throw new IOException("审稿工具版本与已核验的公共包不符，已停止评分");
        }
        var request = new Request(read(root, snapshot, POLICY), current, previous);
        byte[] input = JSON.writeValueAsBytes(request);
        if (input.length > LIMIT) {
            throw new IOException("量表与评分记录过大");
        }
        byte[] result = execute(script + ADAPTER, input);
        if (result.length > LIMIT) {
            throw new IOException("评分报告过大");
        }
        return JSON.readValue(result, Output.class);
    }

    private static String read(Path root, RuleLoader.Snapshot snapshot, String name) throws IOException {
        Path file = root.resolve(name);
        if (!file.toRealPath().startsWith(root.toRealPath()) || !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            throw new IOException("审稿资料路径无效");
        }
        try (var stream = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(LIMIT + 1);
            if (bytes.length > LIMIT || !hash(bytes).equals(snapshot.hashes().get(name))) {
                throw new IOException("第 5 步工具或量表缺失、过大或已变化");
            }
            return new String(bytes, UTF_8).replaceFirst("^\uFEFF", "");
        }
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Path python() throws IOException {
        String override = System.getProperty("laevateinn.python", "");
        String executable = File.separatorChar == '\\' ? "python.exe" : "python3";
        String search = System.getenv("PATH");
        String[] paths = override.isBlank() ? (search == null ? "" : search).split(File.pathSeparator)
                : new String[]{override};
        for (String item : paths) {
            Path path = override.isBlank() ? Path.of(item, executable) : Path.of(item);
            if (path.isAbsolute() && Files.isRegularFile(path) && Files.isExecutable(path) && Files.size(path) > 0) {
                return path;
            }
        }
        throw new IOException("请用 -Dlaevateinn.python 指定受信任的 Python 3.11 或更新版本的绝对路径");
    }

    private static byte[] execute(String program, byte[] input) throws IOException {
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath();
        // Windows parses the embedded quotes of a multi-line -c argument a second time.
        if (File.separatorChar == '\\') {
            program = program.replace("\"", "\\\"");
        }
        var builder = new ProcessBuilder(python().toString(), "-I", "-S", "-B", "-X", "utf8", "-c", program)
                .directory(temp.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var environment = builder.environment();
        environment.keySet().removeIf(name -> !name.equalsIgnoreCase("SystemRoot"));
        for (String name : List.of("TMPDIR", "TEMP", "TMP")) {
            environment.put(name, temp.toString());
        }
        Process process = builder.start();
        var exchange = new FutureTask<>(() -> {
            try (var out = process.getOutputStream()) {
                out.write(input);
            }
            try (var in = process.getInputStream()) {
                return in.readNBytes(LIMIT + 1);
            }
        });
        Thread.startVirtualThread(exchange);
        try {
            byte[] result = exchange.get(30, TimeUnit.SECONDS);
            if (!process.waitFor(1, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("评分未通过，请核对量表、适用维度、0 至 5 的半分原分和 Python 版本");
            }
            return result;
        } catch (TimeoutException | ExecutionException failed) {
            throw new IOException("审稿工具超时或无法读写", failed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("已中断审稿评分", interrupted);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }
}
