package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** File identities stay in memory. Only program names and content digests belong in a receipt. */
final class NativeToolEvidence {
    static final String MISSING = "未找到与本篇锁匹配的原生 Lean 工具链，请安装同版 Elan 工具链或指定可信的原生工具链根目录。";
    private static final String SUFFIX = File.separatorChar == '\\' ? ".exe" : "";
    private record Image(Object key, String digest) {}

    private final Map<String, Image> images;

    private NativeToolEvidence(Map<String, Image> images) {
        this.images = Collections.unmodifiableMap(images);
    }

    static NativeToolEvidence capture(Path root) throws IOException {
        var images = new LinkedHashMap<String, Image>();
        var buffer = new byte[64 * 1024];
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            for (String command : List.of("lean", "lake", "leanchecker", "leanexport")) {
                String name = command + SUFFIX;
                var file = root.resolve("bin").resolve(name);
                images.put(name, read(file, sha, buffer));
            }
            return new NativeToolEvidence(images);
        } catch (IOException | SecurityException unavailable) {
            throw new LocalProofVerifier.Diagnostic(MISSING);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static Image read(Path file, MessageDigest sha, byte[] buffer) throws IOException {
        var before = RecoveryFiles.attributes(file);
        if (!before.isRegularFile() || !Files.isExecutable(file)) throw new IOException();
        var key = RecoveryFiles.fileKey(file);
        long size = 0;
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            for (int n; (n = in.read(buffer)) != -1;) {
                size += n;
                if (size > before.size()) throw new IOException();
                sha.update(buffer, 0, n);
            }
        }
        var after = RecoveryFiles.attributes(file);
        if (size != before.size() || size != after.size() || !key.equals(RecoveryFiles.fileKey(file))
                || !before.lastModifiedTime().equals(after.lastModifiedTime()) || !Files.isExecutable(file)) {
            throw new IOException();
        }
        return new Image(key, HexFormat.of().formatHex(sha.digest()));
    }

    Map<String, String> digests() {
        var result = new LinkedHashMap<String, String>();
        images.forEach((name, image) -> result.put(name, image.digest()));
        return Collections.unmodifiableMap(result);
    }

    @Override public boolean equals(Object other) {
        return other instanceof NativeToolEvidence evidence && images.equals(evidence.images);
    }

    @Override public int hashCode() {
        return images.hashCode();
    }
}
