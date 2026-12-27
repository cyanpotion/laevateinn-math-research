package com.xenoamess.cyan_potion.laevateinn.review;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools;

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
            def rows(item):
                if item is None:
                    return []
                result = []
                for source, scores in [('foundation', item.foundation), ('verified_contribution', item.verified_contribution),
                                       ('composite', item.exact)]:
                    for key, exact in scores.items():
                        label = ('已验证贡献 · ' if source == 'verified_contribution' else '') + labels[key]
                        if not label.isprintable():
                            raise ValueError('invalid score label')
                        display = item.display[key] if source == 'composite' else exact
                        result.append(dict(source=source, key=key, label=label, exact=exact, display=display))
                return result
            print(json.dumps(dict(scores=rows(now), priorScores=rows(before),
                                  sameScores=same_scores(before, now)), default=str))
            """;

    private record Request(String policy, ReviewScorer.Input current, ReviewScorer.Input previous) {}
    record Output(List<ReviewScorer.Score> scores, List<ReviewScorer.Score> priorScores, boolean sameScores) {}

    // Preflight and scoring use the same snapshot check and line-ending normalization.
    // Always re-read at execution time, even if a check succeeded before the remote review.
    private static String checkedScript(Path root, RuleLoader.Snapshot snapshot) throws IOException {
        String script = read(root, snapshot, SCRIPT).replace("\r\n", "\n");
        if (!SHA256.equals(hash(script.getBytes(UTF_8)))) {
            throw new IOException("审稿工具版本与已核验的公共包不符，已停止评分");
        }
        return script;
    }

    static void checkAvailable(Path root, RuleLoader.Snapshot snapshot) throws IOException {
        checkedScript(root, snapshot);
        interpreter();
    }

    static Output run(Path root, RuleLoader.Snapshot snapshot, ReviewScorer.Input current,
                      ReviewScorer.Input previous) throws IOException {
        String script = checkedScript(root, snapshot);
        var request = new Request(read(root, snapshot, POLICY), current, previous);
        byte[] input = JSON.writeValueAsBytes(request);
        if (input.length > LIMIT) {
            throw new IOException("量表与评分记录过大");
        }
        byte[] result = execute(script + ADAPTER, input);
        if (result.length > LIMIT) {
            throw new IOException("评分报告过大");
        }
        try {
            Output output = JSON.readValue(result, Output.class);
            if (output == null || output.scores() == null || output.scores().isEmpty() || output.priorScores() == null
                    || (previous == null) != output.priorScores().isEmpty()) throw new IOException();
            return output;
        } catch (IOException invalid) {
            throw new IOException("审稿工具未返回有效评分，请核对 Python 版本和公共规范包");
        }
    }

    private static String read(Path root, RuleLoader.Snapshot snapshot, String name) throws IOException {
        Path file = root.resolve(name);
        try {
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.toRealPath().startsWith(root.toRealPath())) {
                throw new IOException();
            }
            try (var stream = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                byte[] bytes = stream.readNBytes(LIMIT + 1);
                if (bytes.length <= LIMIT && hash(bytes).equals(snapshot.hashes().get(name))) {
                    return new String(bytes, UTF_8).replaceFirst("^\uFEFF", "");
                }
            }
        } catch (IOException inaccessible) {
            throw new IOException("无法读取第 5 步公共文件 " + name + "，请核对规范包和读取权限");
        }
        throw new IOException("第 5 步公共文件过大或已变化，请重新加载 " + name);
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Path python(String override, String search) throws IOException {
        String executable = File.separatorChar == '\\' ? "python.exe" : "python3";
        boolean fromPath = override.isBlank();
        String[] paths = fromPath ? (search == null ? "" : search).split(File.pathSeparator) : new String[]{override};
        for (String item : paths) {
            Path entry = ResearchTools.searchDirectory(item);
            if (entry == null) continue;
            Path path = fromPath ? entry.resolve(executable) : entry;
            try {
                if (Files.isRegularFile(path) && Files.isExecutable(path) && Files.size(path) > 0) return path;
            } catch (IOException ignored) {
                // Skip unreadable PATH entries. An explicit selection never falls back to another interpreter.
            }
        }
        String reason = fromPath ? "未找到可用的 Python" : "指定的 Python 路径无效或文件不可执行";
        throw new IOException(reason + "，请用 -Dlaevateinn.python 指定受信任的 Python 3.11 或更新版本的绝对路径");
    }

    private static Path interpreter() throws IOException {
        return python(System.getProperty("laevateinn.python", ""), System.getenv("PATH"));
    }

    private static byte[] execute(String program, byte[] input) throws IOException {
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath();
        // Windows parses the embedded quotes of a multi-line -c argument a second time.
        if (File.separatorChar == '\\') {
            program = program.replace("\"", "\\\"");
        }
        if (Thread.currentThread().isInterrupted()) throw new IOException("已中断审稿评分");
        Path interpreter = interpreter();
        var builder = new ProcessBuilder(interpreter.toString(), "-I", "-S", "-B", "-X", "utf8", "-c", program)
                .directory(temp.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var environment = builder.environment();
        environment.keySet().removeIf(name -> !name.equalsIgnoreCase("SystemRoot"));
        for (String name : List.of("TMPDIR", "TEMP", "TMP")) {
            environment.put(name, temp.toString());
        }
        Process process;
        try {
            process = builder.start();
        } catch (IOException failed) {
            throw new IOException("无法启动审稿工具，请核对 -Dlaevateinn.python、Python 版本和临时目录权限");
        }
        return exchange(process, input, 30_000);
    }

    static byte[] exchange(Process process, byte[] input, long timeoutMillis) throws IOException {
        var exchange = new FutureTask<>(() -> {
            try (var in = process.getInputStream()) {
                try (var out = process.getOutputStream()) {
                    out.write(input);
                }
                return in.readNBytes(LIMIT + 1);
            }
        });
        try {
            Thread.startVirtualThread(exchange);
            byte[] result = exchange.get(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!process.waitFor(1, TimeUnit.SECONDS)) throw new TimeoutException();
            if (process.exitValue() != 0) {
                throw new IOException("评分未通过（退出码 " + process.exitValue()
                        + "），请核对量表、适用维度、0 至 5 的半分原分和 Python 版本");
            }
            return result;
        } catch (TimeoutException failed) {
            throw new IOException("审稿工具超时，未取得有效评分");
        } catch (ExecutionException failed) {
            throw new IOException("审稿工具读写中断，请核对解释器与公共规范包");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("已中断审稿评分", interrupted);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            exchange.cancel(true);
            // Wait for abnormal termination without consuming the caller's cancellation flag.
            boolean interrupted = Thread.interrupted();
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    throw new IOException("审稿工具未能及时退出，请检查残留进程");
                }
            } catch (InterruptedException retry) {
                interrupted = true;
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }
}
