package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class ResearchFilesTest {
    @TempDir Path temp;
    private Path root;

    @BeforeEach void workspace() throws IOException {
        root = Files.createDirectory(temp.resolve("copy"));
    }

    private Path write(String name, String text) throws IOException {
        var target = root.resolve(name);
        Files.createDirectories(target.getParent());
        return Files.writeString(target, text);
    }

    @Test void pathsAreRelativeAndSearchIsLiteralCaseSensitiveAndLineNumbered() throws Exception {
        assertEquals("[no files]", ResearchFiles.list(root));
        write("request.txt", "ABC\nabc");
        write("lean/证明.lean", "first\r\n-- (a.*[b]) 𝕏\rnext\n-- a.*[b] a.*[b]");
        write("alpha", "axxb");
        assertEquals(List.of("alpha", "lean/证明.lean", "request.txt"), ResearchFiles.list(root).lines().toList());
        assertEquals(List.of("lean/证明.lean:2: -- (a.*[b]) 𝕏", "lean/证明.lean:4: -- a.*[b] a.*[b]"),
                ResearchFiles.search(root, "a.*[b]").lines().toList());
        assertEquals("request.txt:2: abc\n", ResearchFiles.search(root, "abc"));
        assertEquals("[no matches]", ResearchFiles.search(root, "AbC"));
    }

    @Test void hiddenSystemAndToolTreesAreExcludedAtEveryLevel() throws Exception {
        for (var name : List.of(".GiT/config", "lean/Tools/bin/lean", "PACKAGES/data", "lean/.cache/x",
                "nested/System Volume Information/data", "nested/$Recycle.Bin/data", ".env", "proc/self/file")) {
            write(name, "forbidden");
        }
        write("ok.txt", "visible");
        if (java.io.File.separatorChar != '\\') {
            for (var bad : List.of("fake\nname", "x\\y", "bad:stream", "LPT².txt", "NUL")) write(bad, "forbidden");
        }
        assertEquals("ok.txt\n", ResearchFiles.list(root));
        assertEquals("[no matches]", ResearchFiles.search(root, "forbidden"));
        assertEquals("ok.txt:1: visible\n", ResearchFiles.search(root, "visible"));
        if (java.io.File.separatorChar == '\\') {
            var special = write("special/data", "forbidden").getParent();
            Files.setAttribute(special, "dos:system", true);
            try {
                assertEquals("ok.txt\n", ResearchFiles.list(root));
                assertEquals("[no matches]", ResearchFiles.search(root, "forbidden"));
            } finally {
                Files.setAttribute(special, "dos:system", false);
            }
        }
    }

    @Test void directoryAliasesAndHardLinksCannotExposeExternalNamesOrContent() throws Exception {
        var outside = Files.createDirectory(temp.resolve("outside"));
        var source = Files.writeString(outside.resolve("private.txt"), "needle secret");
        Files.createLink(root.resolve("second-name"), source);
        write("safe.txt", "needle allowed");
        var alias = root.resolve("redirect");
        if (java.io.File.separatorChar == '\\') {
            var create = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), outside.toString()).start();
            assertEquals(0, create.waitFor());
        } else {
            Files.createSymbolicLink(alias, outside);
        }
        try {
            for (var output : List.of(ResearchFiles.list(root), ResearchFiles.search(root, "needle"))) {
                assertTrue(output.contains("safe.txt"));
                for (var denied : List.of("second-name", "redirect", "private.txt", "secret", temp.toString())) {
                    assertFalse(output.contains(denied));
                }
            }
            assertThrows(IOException.class, () -> ResearchFiles.list(alias));
            assertThrows(IOException.class, () -> ResearchFiles.search(alias, "needle"));
            assertEquals("needle secret", Files.readString(source));
        } finally {
            Files.delete(alias);
        }
    }

    @Test void invalidRootsAndSearchTermsAreRejectedBeforeTraversal() throws Exception {
        var file = write("one", "needle");
        for (var bad : List.of(file, root.resolve("missing"), root.resolve(".."), Path.of("relative"))) {
            assertThrows(IOException.class, () -> ResearchFiles.list(bad));
            assertThrows(IOException.class, () -> ResearchFiles.search(bad, "needle"));
        }
        assertThrows(IOException.class, () -> ResearchFiles.search(root, null));
        for (var bad : List.of("", " ", "a\nb", "a\rb", "a\0b", "\ud800", "x".repeat(257))) {
            assertThrows(IOException.class, () -> ResearchFiles.search(root, bad));
        }
    }

    @Test void searchSkipsMalformedUtf8BinaryAndOversizedFilesWithoutLosingLaterHits() throws Exception {
        Files.write(root.resolve("bad"), new byte[]{'o', 'k', (byte) 0xc3});
        write("binary", "ok\0data");
        try (var large = FileChannel.open(root.resolve("large"), CREATE_NEW, WRITE)) {
            large.write(ByteBuffer.wrap("ok".getBytes(UTF_8)), 8 * 1024 * 1024);
        }
        write("last.txt", "ok");
        assertEquals("last.txt:1: ok\n[truncated]", ResearchFiles.search(root, "ok"));
    }

    @Test void bothToolsBudgetUtf8BytesIncludingTheTruncationMarker() throws Exception {
        for (int i = 0; i < 90; i++) write("文".repeat(64) + i, "🙂".repeat(50) + "hit");
        for (var output : List.of(ResearchFiles.list(root), ResearchFiles.search(root, "hit"))) {
            assertTrue(output.endsWith("\n[truncated]"));
            assertTrue(output.getBytes(UTF_8).length <= 12 * 1024);
            assertTrue(UTF_8.newEncoder().canEncode(output));
        }
    }

    @Test void longLineClippingKeepsTheHitAndWholeSupplementaryCharacters() throws Exception {
        var near = "🙂" + "a".repeat(79) + "hit" + "b".repeat(79) + "𝕏";
        write("generated", "a".repeat(100_000) + near + "b".repeat(100_000));
        assertEquals("generated:1: …" + near + "…\n", ResearchFiles.search(root, "hit"));
    }

    @Test void depthLimitsReportAnIncompleteScanInsteadOfClaimingAbsence() throws Exception {
        write("d/".repeat(15) + "deep", "needle");
        assertEquals("[truncated]", ResearchFiles.list(root));
        assertEquals("[truncated]", ResearchFiles.search(root, "needle"));
    }

    @Test void lineBudgetIsSharedAcrossFiles() throws Exception {
        write("a", "\n".repeat(60_000));
        write("b", "\n".repeat(40_000) + "needle");
        assertEquals("[truncated]", ResearchFiles.search(root, "needle"));
    }

    @Test void bothScansHonorCancellation() throws Exception {
        write("one", "needle");
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> ResearchFiles.list(root));
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> ResearchFiles.search(root, "needle"));
        } finally {
            Thread.interrupted();
        }
    }
}
