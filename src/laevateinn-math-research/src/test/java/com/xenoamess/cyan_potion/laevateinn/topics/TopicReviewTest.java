package com.xenoamess.cyan_potion.laevateinn.topics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicReviewTest {
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String TOOL = "analysis/review_topics.py";

    @TempDir Path root;

    @Test
    void searchSkipsInvalidEntriesAndKeepsQuotedWindowsDirectories() throws IOException {
        Path bin = Files.createDirectories(root.resolve("Python Tools"));
        String executable = WINDOWS ? "python.exe" : "python3";
        Path file = Files.writeString(bin.resolve(executable), "only a discovery fixture");
        if (!WINDOWS) assertTrue(file.toFile().setExecutable(true));
        Path empty = Files.createDirectories(root.resolve("alias"));
        Files.createFile(empty.resolve(executable));
        String entry = WINDOWS ? "  \"" + bin + "\"  " : bin.toString();
        String search = String.join(File.pathSeparator, "", ".", "bad\0entry", "\"invalid", empty.toString(), entry);
        assertEquals(file, TopicReview.python("", search));
        assertEquals(file, TopicReview.python(file.toString(), null));
        for (String invalid : List.of("bad\0entry", "relative", empty.resolve(executable).toString())) {
            var error = assertThrows(IOException.class, () -> TopicReview.python(invalid, search));
            assertTrue(error.getMessage().contains("laevateinn.python"));
            assertFalse(error.getMessage().contains(invalid));
        }
        assertThrows(IOException.class, () -> TopicReview.python("", null));
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void anExecutableThatCannotRunThePythonProbeIsRejected() {
        Path java = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
        String key = "laevateinn.python";
        String previous = System.setProperty(key, java.toString());
        try {
            var error = assertThrows(IOException.class, TopicReview::preflight);
            assertTrue(error.getMessage().contains("Python 3.11"));
            assertFalse(error.getMessage().contains(java.toString()));
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    @Test
    void snapshotUsesRawBytesButStagingVerifiesAndWritesTheTrustedNormalizedTool() throws Exception {
        String lf = Files.readString(Path.of("math_research_public", TOOL)).replace("\r\n", "\n");
        Path source = root.resolve(TOOL);
        Files.createDirectories(source.getParent());
        Files.writeString(source, lf);
        String digest = sha256(source);
        TopicReview.preflight(root, digest);
        Files.writeString(source, lf.replace("\n", "\r\n"));
        assertThrows(IOException.class, () -> TopicReview.preflight(root, null));
        assertThrows(IOException.class, () -> TopicReview.preflight(root, digest));
        TopicReview.preflight(root, sha256(source));
        Path batch = Files.createDirectory(root.resolve("batch"));
        new TopicReview(root, batch);
        assertArrayEquals(lf.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Files.readAllBytes(batch.resolve("review_topics.py")));

        Files.writeString(source, "# modified after preflight");
        assertThrows(IOException.class, () -> TopicReview.preflight(root, sha256(source)));
        Path blocked = Files.createDirectory(root.resolve("blocked"));
        assertThrows(IOException.class, () -> new TopicReview(root, blocked));
        assertFalse(Files.exists(blocked.resolve("review_topics.py")));
    }

    @Test
    void missingScriptDoesNotDiscloseTheInstallationDirectory() {
        var error = assertThrows(IOException.class, () -> TopicReview.preflight(root, "0".repeat(64)));
        assertTrue(error.getMessage().contains("选题工具"));
        assertFalse(error.getMessage().contains(root.toString()));
    }

    private static String sha256(Path source) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source)));
    }
}
