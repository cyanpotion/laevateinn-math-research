package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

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
        for (var bad : List.of("", " ", "\n\r\n", "a\0b", "\ud800", "x".repeat(257) + "\udc00")) {
            assertThrows(IOException.class, () -> ResearchFiles.search(root, bad));
        }
    }

    @Test void longFormulasMatchExactlyAcrossChunksAndNeverAcrossLines() throws Exception {
        String left = "(𝔸 ∧ 𝔹) ∨ ".repeat(80);
        String right = "(C ∧ D)".repeat(90);
        String term = left + right;
        write("formula", left + "\r\n" + right + "\n" + left + "X" + right + "\n"
                + "x".repeat(8191) + term + " := rfl\n");
        assertEquals("formula:4: …" + "x".repeat(80) + term + " := rfl\n", ResearchFiles.search(root, term));
        assertEquals("[no matches]", ResearchFiles.search(root, left + "x" + right));
    }

    @Test void hitsLargerThanAPageKeepTheirLineNumbersAndUnicodeContext() throws Exception {
        String start = "a".repeat(79) + "𝔸";
        String end = "𝔹" + "b".repeat(79);
        String term = start + "(𝜋 + 1) * ".repeat(4400) + end;
        String row = "have " + term + " := by\n";
        write("a", row + "\0binary");
        write("b", term.replace("𝜋", "x") + "\n" + row.repeat(100));
        int offset = 0;
        while (offset < 100) {
            String page = ResearchFiles.search(root, term, offset);
            assertTrue(UTF_8.newEncoder().canEncode(page));
            assertTrue(page.getBytes(UTF_8).length <= CodexToolBudget.TEXT_BYTES);
            int prior = offset;
            for (String line : page.lines().toList()) {
                if (line.startsWith("b:")) {
                    assertEquals("b:" + (offset + 2) + ": have " + start + "…" + end + " := by", line);
                    offset++;
                }
            }
            assertTrue(offset > prior);
            assertFalse(page.contains("a:1:"));
            if (offset < 100) assertTrue(page.endsWith("[next offset=" + offset + "]\n[truncated]"));
            else assertFalse(page.contains("[truncated]"));
        }
        assertEquals("[no matches]", ResearchFiles.search(root, term, offset));
    }

    @Test void repetitiveFormulaCanStartLateOnASingleGeneratedLine() throws Exception {
        String term = "a".repeat(65_536) + "b";
        write("generated", "a".repeat(1_000_000) + term + " suffix\n" + "a".repeat(65_536) + "X" + term);
        String hit = "a".repeat(80) + "…" + "a".repeat(79) + "b";
        assertEquals("generated:1: …" + "a".repeat(80) + hit + " suffix\n"
                + "generated:2: …" + "a".repeat(79) + "X" + hit + "\n", ResearchFiles.search(root, term));
    }

    @Test void searchSkipsMalformedUtf8AndSparseBinaryFilesWithoutLosingLaterHits() throws Exception {
        Files.write(root.resolve("bad"), new byte[]{'o', 'k', (byte) 0xc3});
        write("binary", "ok\0data");
        write("late-binary", "ok\n".repeat(10_000) + "\0");
        try (var large = FileChannel.open(root.resolve("large"), CREATE_NEW, WRITE)) {
            large.write(ByteBuffer.wrap("ok".getBytes(UTF_8)), 8 * 1024 * 1024);
        }
        write("last.txt", "ok");
        assertEquals("last.txt:1: ok\n", ResearchFiles.search(root, "ok"));
    }

    @Test void bothToolsBudgetUtf8BytesIncludingTheTruncationMarker() throws Exception {
        for (int i = 0; i < 270; i++) write("文".repeat(64) + i, "🙂".repeat(50) + "hit");
        for (var output : List.of(ResearchFiles.list(root), ResearchFiles.search(root, "hit"))) {
            assertTrue(output.endsWith("\n[truncated]"));
            assertTrue(output.getBytes(UTF_8).length <= CodexToolBudget.TEXT_BYTES);
            assertTrue(UTF_8.newEncoder().canEncode(output));
        }
    }

    @Test void longLineClippingKeepsTheHitAndWholeSupplementaryCharacters() throws Exception {
        var near = "🙂" + "a".repeat(79) + "hit" + "b".repeat(79) + "𝕏";
        write("generated", "a".repeat(100_000) + near + "b".repeat(100_000));
        assertEquals("generated:1: …" + near + "…\n", ResearchFiles.search(root, "hit"));
    }

    @Test void deepProjectsAndPersistentToolsAreSearchableWithoutIncludingPrivateState() throws Exception {
        String name = "d/".repeat(15) + "deep";
        write(name, "needle");
        write("packages/example.txt", "needle");
        write("tools/example.txt", "needle");
        for (String hidden : List.of("auth.json", "credentials.json", "node_modules/lib", ".env.prod"))
            write("tools/" + hidden, "needle private");
        assertEquals(name + "\n", ResearchFiles.list(root));
        assertEquals(name + ":1: needle\n", ResearchFiles.search(root, "needle"));
        assertEquals(name + "\npackages/example.txt\ntools/example.txt\n", ResearchFiles.list(root, 0, true));
        assertEquals(name + ":1: needle\npackages/example.txt:1: needle\ntools/example.txt:1: needle\n",
                ResearchFiles.search(root, "needle", 0, true));
    }

    @Test void multilineMatchesNormalizeBreaksAndKeepOverlappingLineRangesAndOffsets() throws Exception {
        write("a", "x".repeat(8190) + "a\r\na\ra\na");
        write("binary", "a\na\n".repeat(4000) + "\0");
        write("z", "a\n𝔸");
        String second = "a:2-3: a\\na\na:3-4: a\\na\n";
        for (var query : List.of("a\na", "a\ra", "a\r\na")) {
            assertEquals("a:1-2: a\\na\n" + second, ResearchFiles.search(root, query));
            assertEquals(second, ResearchFiles.search(root, query, 1));
        }
        assertEquals("z:1-2: a\\n𝔸\n", ResearchFiles.search(root, "a\n𝔸"));
        assertEquals("[no matches]", ResearchFiles.search(root, "𝔸\n"));
    }

    @Test void aWideDirectoryDoesNotHideLateModules() throws Exception {
        for (int i = 10_000; i < 11_025; i++) Files.createFile(root.resolve(Integer.toString(i)));
        write("last.lean", "last declaration");
        assertEquals("last.lean\n", ResearchFiles.list(root, 1025));
        assertEquals("last.lean:1: last declaration\n", ResearchFiles.search(root, "last declaration"));
    }

    @Test void wideScansKeepNameOrderAndExcludeUnsafeEntriesAcrossInspectionBatches() throws Exception {
        var expected = new ArrayList<String>();
        for (int i = 70; i >= 1; i--) {
            String name = "m" + (100 + i);
            if (i == 33) name += "/part";
            write(name, i % 2 == 0 ? "" : "hit");
            expected.addFirst(name);
        }
        Files.createLink(root.resolve("m132-link"), Files.writeString(temp.resolve("outside"), "hit secret"));
        if (java.io.File.separatorChar == '\\') Files.setAttribute(write("m135-private", "hit secret"), "dos:hidden", true);
        assertEquals(String.join("\n", expected.subList(30, 70)) + "\n[truncated]", ResearchFiles.list(root, 30));
        var hits = new StringBuilder();
        for (int i = 30; i < 70; i += 2) hits.append(expected.get(i)).append(":1: hit\n");
        assertEquals(hits + "[truncated]", ResearchFiles.search(root, "hit", 15));
    }

    @Test void ordinaryWideDirectoriesFitOnePassAndOverflowResumesInOrder() throws Exception {
        // Exercise the real batch selector without thousands of filesystem writes in the test.
        var entries = new ArrayList<Path>();
        for (int i = 0; i < 20_001; i++) entries.add(root.resolve("module-" + (100_000 + i)));
        Collections.shuffle(entries, new Random(42));
        var one = ResearchFiles.batch(entries, "");
        assertFalse(one.more());
        assertEquals(20_001, one.names().size());
        assertEquals(Path.of("module-120000"), one.names().lastEntry().getValue());
        for (int i = 20_001; i < 40_000; i++) entries.add(root.resolve("module-" + (100_000 + i)));
        Collections.shuffle(entries, new Random(43));
        var first = ResearchFiles.batch(entries, "");
        assertTrue(first.more());
        var second = ResearchFiles.batch(entries, first.names().lastKey());
        assertFalse(second.more());
        int number = 100_000;
        for (var batch : List.of(first, second)) {
            for (var name : batch.names().keySet()) assertEquals("module-" + number++, name);
        }
        assertEquals(140_000, number);
    }

    @Test void aLongNameBatchDoesNotLoseTheShortNamesThatFollowIt() throws Exception {
        var entries = new ArrayList<Path>();
        entries.add(Path.of("z"));
        String prefix = "x".repeat(180);
        for (int i = 0; i < 6_000; i++) entries.add(Path.of(prefix + (10_000 + i)));
        entries.add(Path.of("a"));
        var first = ResearchFiles.batch(entries, "");
        assertTrue(first.more());
        assertEquals("a", first.names().firstKey());
        var second = ResearchFiles.batch(entries, first.names().lastKey());
        assertFalse(second.more());
        assertEquals("z", second.names().lastKey());
        assertEquals(entries.size(), first.names().size() + second.names().size());
    }

    @Test void interruptionStopsEnumerationBeforeAnotherEntryIsRequested() {
        Iterable<Path> entries = () -> List.of(root.resolve("one"), root.resolve("two"), root.resolve("late"))
                .stream().peek(path -> {
                    if (path.endsWith("two")) Thread.currentThread().interrupt();
                    if (path.endsWith("late")) fail("Read another directory entry after cancellation");
                }).iterator();
        try {
            assertThrows(InterruptedException.class, () -> ResearchFiles.batch(entries, ""));
        } finally {
            Thread.interrupted();
        }
    }

    @Test void emptyFilesStillCountForListingAndUnsafeEmptyLinksStillMarkSearchIncomplete() throws Exception {
        var empty = write("empty", "");
        Files.createLink(root.resolve("alias"), Files.createFile(temp.resolve("outside")));
        write("one", "x");
        assertEquals("empty\none\n[truncated]", ResearchFiles.list(root));
        assertEquals("one:1: x\n[truncated]", ResearchFiles.search(root, "x"));
        Files.writeString(empty, "x");
        assertEquals("empty:1: x\none:1: x\n[truncated]", ResearchFiles.search(root, "x"));
    }

    @Test void searchesTheLastLineAcrossLargeModulesWithoutLoadingTheWholeFile() throws Exception {
        write("a", "\n".repeat(60_000));
        write("b", "\n".repeat(40_000) + "needle");
        String body = ("x".repeat(160) + "\n").repeat(110_000);
        write("lean/Solution.lean", body + "last needle");
        assertEquals("b:40001: needle\nlean/Solution.lean:110001: last needle\n", ResearchFiles.search(root, "needle"));
    }

    @Test void matchesAcrossChunkAndCrLfBoundaries() throws Exception {
        write("long", "x".repeat(8191) + "\r\n" + "a".repeat(8190) + "before-🙂-after\r\nlast");
        String expected = "long:2: …" + "a".repeat(80) + "before-🙂-after\n";
        assertEquals(expected, ResearchFiles.search(root, "before-🙂-after"));
        assertEquals("long:3: last\n", ResearchFiles.search(root, "last"));
    }

    @Test void matchingLineOffsetsPageWithoutRepeatingOrOmittingResults() throws Exception {
        write("hits", "hit\n".repeat(5500));
        int count = 0;
        do {
            String page = ResearchFiles.search(root, "hit", count);
            assertTrue(page.getBytes(UTF_8).length <= CodexToolBudget.TEXT_BYTES);
            for (var row : page.lines().toList()) {
                if (row.startsWith("hits:")) assertEquals("hits:" + (++count) + ": hit", row);
            }
            if (!page.contains("[truncated]")) break;
            assertTrue(page.endsWith("[next offset=" + count + "]\n[truncated]"));
        } while (count < 5500);
        assertEquals(5500, count);
        assertThrows(IOException.class, () -> ResearchFiles.search(root, "hit", -1));
        assertThrows(IOException.class, () -> ResearchFiles.list(root, -1));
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
