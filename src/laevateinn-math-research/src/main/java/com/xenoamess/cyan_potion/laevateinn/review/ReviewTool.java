package com.xenoamess.cyan_potion.laevateinn.review;

import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.core.util.Separators;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Ties in-process scoring to the same trusted public inputs as earlier archived reports. */
final class ReviewTool {
    static final String SCRIPT = "analysis/render_review_zh.py";
    static final String POLICY = "docs/research/RESEARCH_REVIEW_V2.json";
    private static final String SHA256 = "7c9b1b33adb879f7d7b8c535fa37b8e0689a0ffa176fd239d729a7f4161a1738";
    private static final JsonMapper JSON = new JsonMapper();
    // Earlier reports used ASCII JSON with decimal strings and a space after each separator.
    // Keep the format and decoder's number-length checks, including compact zeroes.
    private static final ObjectWriter REPORT = JSON.writer(new DefaultPrettyPrinter(new Separators()
            .withObjectFieldValueSpacing(Separators.Spacing.AFTER)
            .withObjectEntrySpacing(Separators.Spacing.AFTER)
            .withArrayValueSpacing(Separators.Spacing.AFTER)
            .withArrayEmptySeparator(""))
            .withObjectIndenter(null).withArrayIndenter(null))
            .with(JsonWriteFeature.ESCAPE_NON_ASCII).with(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS);
    record Output(List<ReviewScorer.Score> scores, List<ReviewScorer.Score> priorScores, boolean sameScores) {}

    // Keep checking the pinned reference source as data. Never execute a bundled or selected script.
    private static String policy(Path root, RuleLoader.Snapshot snapshot) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("评分已中断");
        String script = read(root, snapshot, SCRIPT).replace("\r\n", "\n");
        if (!SHA256.equals(hash(script.getBytes(UTF_8)))) {
            throw new IOException("审稿工具版本与已核验的公共包不符，已停止评分");
        }
        return read(root, snapshot, POLICY);
    }

    static void checkAvailable(Path root, RuleLoader.Snapshot snapshot) throws IOException {
        ReviewMetrics.parse(policy(root, snapshot));
    }

    static Output run(Path root, RuleLoader.Snapshot snapshot, ReviewScorer.Input current,
                      ReviewScorer.Input previous) throws IOException {
        var output = ReviewMetrics.parse(policy(root, snapshot)).score(current, previous);
        byte[] report = encode(output);
        if (Thread.currentThread().isInterrupted()) throw new IOException("评分已中断");
        try {
            return JSON.readValue(report, Output.class);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("评分超出本机记录可读取的范围。");
        }
    }

    private static byte[] encode(Output value) throws IOException {
        try {
            return REPORT.writeValueAsBytes(value);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("审稿评分记录格式无效。");
        }
    }

    private static String read(Path root, RuleLoader.Snapshot snapshot, String name) throws IOException {
        try {
            byte[] bytes = RecoveryFiles.read(root.toAbsolutePath().normalize().resolve(name));
            if (hash(bytes).equals(snapshot.hashes().get(name))) {
                return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().replaceFirst("^\uFEFF", "");
            }
        } catch (IOException | SecurityException inaccessible) {
            throw new IOException("无法读取第 5 步公共文件 " + name + "，请核对规范包和读取权限");
        }
        throw new IOException("第 5 步公共文件已变化，请重新加载 " + name);
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
