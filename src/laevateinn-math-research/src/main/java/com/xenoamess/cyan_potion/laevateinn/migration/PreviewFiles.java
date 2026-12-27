package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** All reads stay on the explicitly selected local tree. Never consult Git or launch a process. */
final class PreviewFiles {
    static final int MAX_METADATA = 1 << 20;
    private static final int OVERLAP = 512 * 4; // bytes for up to 512 UTF-8 or UTF-16 characters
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

    record Snapshot(String prefix, String digest, boolean possibleIdentity) {
        @Override public String toString() { return "Private migration snapshot"; }
    }

    // A Windows hard link is not a reparse point. Check the native link count before
    // reading any content (including INDEX.md and .gitmodules) and again on completion.
    private static Object singleLinkKey(Path path) throws IOException {
        try {
            return RecoveryFiles.fileKey(path);
        } catch (java.nio.file.NoSuchFileException changed) {
            throw new Rejected(Issue.FILE_CHANGED);
        } catch (IOException unsafe) {
            throw new Rejected(Issue.LINK_OR_SPECIAL);
        }
    }

    private static Charset encoding(byte[] prefix) {
        if (prefix.length >= 2) {
            if (prefix[0] == -1 && prefix[1] == -2) return StandardCharsets.UTF_16LE;
            if (prefix[0] == -2 && prefix[1] == -1) return StandardCharsets.UTF_16BE;
        }
        return StandardCharsets.UTF_8;
    }

    // A short read can split a UTF-16 code unit. Start the next window at an even byte offset.
    private static int overlap(int length, Charset charset) {
        int extra = charset == StandardCharsets.UTF_8 ? 0 : length % 2;
        return Math.min(length, OVERLAP + extra);
    }

    static Snapshot snapshot(Path path, BasicFileAttributes before, int maxPrefix) throws IOException {
        Object key = singleLinkKey(path);
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
        byte[] prefix = new byte[(int) Math.min(before.size(), maxPrefix)];
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        boolean scanText = !(name.endsWith(".pdf") || name.endsWith(".png")
                || name.endsWith(".jpg") || name.endsWith(".jpeg"));
        Charset charset;
        boolean sensitiveTail = false;
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            if (input.readNBytes(prefix, 0, prefix.length) != prefix.length) throw new Rejected(Issue.FILE_CHANGED);
            charset = encoding(prefix);
            digest.update(prefix);
            long left = before.size() - prefix.length;
            if (left > 0) {
                // Keep a short overlap so a declaration split across two reads is still visible.
                byte[] buffer = new byte[OVERLAP + 32 * 1024];
                int carry = scanText ? overlap(prefix.length, charset) : 0;
                System.arraycopy(prefix, prefix.length - carry, buffer, 0, carry);
                while (left > 0) {
                    int n = input.read(buffer, carry, (int) Math.min(left, buffer.length - carry));
                    if (n < 0) throw new Rejected(Issue.FILE_CHANGED);
                    digest.update(buffer, carry, n);
                    left -= n;
                    if (scanText) {
                        int end = carry + n;
                        sensitiveTail = sensitive(new String(buffer, 0, end, charset), sensitiveTail);
                        carry = overlap(end, charset);
                        System.arraycopy(buffer, end - carry, buffer, 0, carry);
                    }
                }
            }
            if (input.read() != -1) throw new Rejected(Issue.FILE_CHANGED);
        }
        var after = inspect(path);
        if (!key.equals(singleLinkKey(path)) || !Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
            throw new Rejected(Issue.FILE_CHANGED);
        }
        // Old Windows exports may carry either UTF-8 or UTF-16 BOMs. A complete
        // source must decode strictly before it can be used for dependency checks.
        boolean complete = before.size() == prefix.length;
        boolean strict = complete && (maxPrefix == MAX_METADATA || name.endsWith(".tex")
                || name.equals("lean-toolchain"));
        String text;
        try {
            text = strict ? charset.newDecoder().decode(ByteBuffer.wrap(prefix)).toString() : new String(prefix, charset);
            if (strict && text.indexOf(0) >= 0) throw new CharacterCodingException();
            if (text.startsWith("\uFEFF")) text = text.substring(1);
        } catch (CharacterCodingException badEncoding) {
            throw new Rejected(maxPrefix == MAX_METADATA ? Issue.BAD_METADATA : Issue.UNREADABLE);
        }
        return new Snapshot(text, HexFormat.of().formatHex(digest.digest()),
                sensitive(text, sensitiveTail));
    }

    // An author warning can skip further identity matching, but every window still needs the privacy check.
    private static boolean sensitive(String text, boolean identityFound) throws IOException {
        if (ProfileRecords.contains(text)) throw new Rejected(Issue.PRIVATE_OMITTED);
        return identityFound || SENSITIVE.matcher(text).find();
    }
}
