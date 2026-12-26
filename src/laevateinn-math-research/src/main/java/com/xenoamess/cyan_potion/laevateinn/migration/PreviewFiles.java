package com.xenoamess.cyan_potion.laevateinn.migration;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** All reads stay on the explicitly selected local tree. Never consult Git or launch a process. */
final class PreviewFiles {
    static final int MAX_METADATA = 1 << 20;
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)\\\\(?:author|affil|thanks|address|email|institute)\\b|orcid|pdfauthor|"
                    + "@[a-z0-9.-]+\\.[a-z]+|\"(?:authors?|affiliation|email|address)\"\\s*:|"
                    + "api[_-]?key|(?:access|refresh)[_-]?token|-----begin [a-z ]*private key");

    private PreviewFiles() {}

    private static final class Rejected extends IOException {
        private static final long serialVersionUID = 1L;
        final Issue issue;

        Rejected(Issue issue) {
            super(issue.name());
            this.issue = issue;
        }
    }

    static Issue reason(Exception failure) {
        return failure instanceof Rejected rejected ? rejected.issue : Issue.UNREADABLE;
    }

    static Path root(Path supplied, boolean allowMissing) throws IOException {
        Path absolute = supplied.toAbsolutePath();
        if (!absolute.equals(absolute.normalize()) || absolute.getParent() == null
                || WINDOWS && absolute.toString().startsWith("\\\\")) {
            throw new IOException("请选择规范的本机目录");
        }
        Path current = absolute.getRoot();
        for (Path part : absolute) {
            current = current.resolve(part);
            if (allowMissing && Files.notExists(current, NOFOLLOW_LINKS)) break;
            if (!inspect(current).isDirectory()) throw new IOException("请选择目录");
        }
        return absolute;
    }

    static BasicFileAttributes inspect(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if ((!attrs.isDirectory() && !attrs.isRegularFile()) || attrs.isOther() || attrs.isSymbolicLink()
                || WINDOWS && ((int) Files.getAttribute(path, "dos:attributes", NOFOLLOW_LINKS) & 0x400) != 0
                || !path.toRealPath().equals(path)
                || !WINDOWS && attrs.isRegularFile()
                && !Integer.valueOf(1).equals(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS))) {
            throw new Rejected(Issue.LINK_OR_SPECIAL);
        }
        return attrs;
    }

    static String metadata(Path path) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return "";
        var attrs = inspect(path);
        if (!attrs.isRegularFile()) throw new Rejected(Issue.BAD_METADATA);
        if (attrs.size() > MAX_METADATA) throw new Rejected(Issue.TOO_LARGE);
        return snapshot(path, attrs, MAX_METADATA).prefix();
    }

    record Snapshot(String prefix, String digest, boolean possibleIdentity) {}

    static Snapshot snapshot(Path path, BasicFileAttributes before, int maxPrefix) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
        byte[] prefix = new byte[(int) Math.min(before.size(), maxPrefix)];
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            if (input.readNBytes(prefix, 0, prefix.length) != prefix.length) throw new Rejected(Issue.FILE_CHANGED);
            digest.update(prefix);
            long left = before.size() - prefix.length;
            if (left > 0) {
                byte[] buffer = new byte[32 * 1024];
                while (left > 0) {
                    int n = input.read(buffer, 0, (int) Math.min(left, buffer.length));
                    if (n < 0) throw new Rejected(Issue.FILE_CHANGED);
                    digest.update(buffer, 0, n);
                    left -= n;
                }
            }
            if (input.read() != -1) throw new Rejected(Issue.FILE_CHANGED);
        }
        var after = inspect(path);
        if (!Objects.equals(before.fileKey(), after.fileKey()) || before.size() != after.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
            throw new Rejected(Issue.FILE_CHANGED);
        }
        String text = maxPrefix == MAX_METADATA
                ? StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(prefix)).toString()
                : new String(prefix, StandardCharsets.UTF_8);
        return new Snapshot(text, HexFormat.of().formatHex(digest.digest()), SENSITIVE.matcher(text).find());
    }
}
