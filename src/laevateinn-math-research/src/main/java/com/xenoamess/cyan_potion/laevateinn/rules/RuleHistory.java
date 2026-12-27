package com.xenoamess.cyan_potion.laevateinn.rules;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Ordered source fingerprints for comparing public rule revisions after the package changes. */
public final class RuleHistory {
    private static final String CATEGORY = "rules-history";
    private static final int MAX_BYTES = 64 * 1024, MAX_FILES = 256, MAX_PATH = 512;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PART = Pattern.compile("[\\p{L}\\p{N}_-][\\p{L}\\p{N}_. -]*");
    private static final Pattern DEVICE = Pattern.compile("(?i)(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\\..*)?");
    private static final Set<String> EXTRA = Set.of("papers/INDEX.md", "analysis/review_topics.py",
            "analysis/render_review_zh.py", "analysis/AGENTS.md", "analysis/AGENTS.override.md",
            "papers/AGENTS.md", "papers/AGENTS.override.md");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(1).maxTokenCount(2 * MAX_FILES + 2)
                    .maxNameLength(MAX_PATH).maxStringLength(64).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private RuleHistory() {}

    /** Save only the public source map. Never replace a conflicting history record. */
    public static void remember(Path profile, int step, RuleLoader.Snapshot snapshot) throws IOException {
        if (snapshot == null) throw invalid();
        String digest = snapshot.digest();
        verifyKey(step, digest);
        verify(step, digest, snapshot.hashes());
        byte[] bytes = JSON.writeValueAsBytes(snapshot.hashes());
        if (bytes.length > MAX_BYTES) throw invalid();
        try {
            // Most rounds reuse an existing revision. Avoid locking and rewriting it each time.
            String file = digest + ".json";
            var existing = ProfileFiles.read(profile, CATEGORY, file, MAX_BYTES);
            if (existing.isPresent()) {
                if (!Arrays.equals(existing.get(), bytes)) throw invalid();
                return;
            }
            ProfileFiles.update(profile, CATEGORY, file, current -> {
                if (current.isPresent() && !Arrays.equals(current.get(), bytes)) throw invalid();
                return bytes;
            });
        } catch (IOException unavailable) {
            throw new IOException("未能保存公共规范来源记录，请核对本机档案。");
        }
    }

    /** An empty result means that no record was kept. Corrupt records fail without exposing their contents. */
    public static Optional<Map<String, String>> sources(Path profile, int step, String digest) throws IOException {
        verifyKey(step, digest);
        try {
            var stored = ProfileFiles.read(profile, CATEGORY, digest + ".json", MAX_BYTES);
            if (stored.isEmpty()) return Optional.empty();
            // Keep the path limit in the same character units used when saving, including CJK names.
            String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(stored.get())).toString();
            var node = JSON.readTree(text);
            if (!node.isObject()) throw invalid();
            var hashes = new LinkedHashMap<String, String>();
            for (var entry : node.properties()) {
                hashes.put(entry.getKey(), entry.getValue().textValue());
            }
            verify(step, digest, hashes);
            return Optional.of(Collections.unmodifiableMap(hashes));
        } catch (IOException unavailable) {
            throw invalid();
        }
    }

    private static void verifyKey(int step, String digest) throws IOException {
        if (step < 0 || step > 7 || digest == null || !SHA256.matcher(digest).matches()) throw invalid();
    }

    // Match RuleLoader.Read.snapshot exactly, including manifest position and dependency order.
    private static void verify(int step, String digest, Map<String, String> hashes) throws IOException {
        if (hashes.size() < 2 || hashes.size() > MAX_FILES
                || !"rules.json".equals(hashes.keySet().iterator().next())) throw invalid();
        var version = new StringBuilder("public/").append(step);
        var names = new HashSet<String>();
        for (var source : hashes.entrySet()) {
            String path = source.getKey();
            String hash = source.getValue();
            if (!publicPath(path) || !names.add(path.toLowerCase(Locale.ROOT))
                    || hash == null || !SHA256.matcher(hash).matches()) throw invalid();
            version.append('\n').append(path).append('=').append(hash);
        }
        try {
            byte[] actual = MessageDigest.getInstance("SHA-256").digest(version.toString().getBytes(UTF_8));
            if (!digest.equals(HexFormat.of().formatHex(actual))) throw invalid();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean publicPath(String path) {
        if (path == null || path.length() > MAX_PATH) return false;
        if (path.equals("rules.json") || EXTRA.contains(path)) return true;
        if (path.contains("/") && !path.startsWith("docs/")) return false;
        if (!path.endsWith(".md") && !path.endsWith("/RESEARCH_REVIEW_V2.json")) return false;
        String name = path.toLowerCase(Locale.ROOT);
        if (name.contains("author_profile") || name.contains("acknowledgment") || name.contains("author-card")) {
            return false;
        }
        for (String part : path.split("/", -1)) {
            if (!PART.matcher(part).matches() || part.endsWith(".") || part.endsWith(" ")
                    || DEVICE.matcher(part).matches()) return false;
        }
        return true;
    }

    private static IOException invalid() {
        return new IOException("公共规范来源记录无法核对，请检查步骤和规则版本。");
    }
}
