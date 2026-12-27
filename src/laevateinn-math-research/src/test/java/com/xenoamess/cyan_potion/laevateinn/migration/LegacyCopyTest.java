package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class LegacyCopyTest {
    @TempDir Path root;

    private Path workspace() { return root.resolve("来源"); }

    private Path file(String relative) throws IOException {
        Path file = workspace().resolve("papers/chapter").resolve(relative);
        Files.createDirectories(file.getParent());
        return file;
    }

    private Path history() throws IOException {
        return Files.createDirectories(root.resolve("copy/research/legacy"));
    }

    private LegacyPreview.Candidate selected() throws IOException {
        return LegacyPreview.scan(workspace()).papers().getFirst();
    }

    @Test void copiesOnlyReviewedBytesAndRecoversPartialCopiesWithoutExecutingHistoricalMaterial() throws Exception {
        var original = Files.writeString(file("src/main.tex"), "\\input{chapter}\n", StandardCharsets.UTF_16);
        Files.writeString(file("src/chapter.tex"), "A tree has no cycles.");
        Files.writeString(file("research/state.json"), "{\"title\":\"Trees\",\"paper_id\":\"demo\",\"stage\":\"passed\"}");
        Files.writeString(file("research/claims.json"), "{\"claim\":\"not a local result\"}");
        Files.writeString(file("lean/Old.lean"), "theorem imported : True := by trivial");
        Files.writeString(file("lean/lean-toolchain"), "leanprover/lean4:v4.28.0");
        Files.writeString(file("experiments/test.py"), "raise RuntimeError('never executed')");
        Files.writeString(file("private/contacts.txt"), "not for import");
        Files.writeString(file(".git/config"), "private remote");
        var selected = selected();
        assertEquals(7, selected.items().size());
        var material = LegacyCopy.prepare(workspace(), selected);
        assertEquals("Trees", material.title());
        assertEquals("\\input{chapter}\n", material.source().orElseThrow());
        assertTrue(material.pdf().isEmpty());
        assertEquals(LegacyCopy.fingerprint(selected), material.fingerprint());
        Path history = history();
        Files.copy(file("experiments/test.py"), history.resolve("item-00001.bin"));
        material.copyTo(history);
        material.copyTo(history);
        try (var files = Files.list(history)) {
            var all = files.toList();
            assertEquals(8, all.size());
            long bytes = 0;
            for (Path p : all) {
                bytes += Files.size(p);
                assertTrue(p.getFileName().toString().matches("item-[0-9]{5}\\.bin|history\\.json"));
            }
            assertEquals(LegacyCopy.copyBytes(selected), bytes);
        }
        String index = Files.readString(history.resolve("history.json"));
        assertTrue(index.contains("只读历史"));
        assertTrue(index.contains("research/claims.json") && index.contains("experiments/test.py"));
        assertFalse(index.contains("private") || index.contains(".git") || index.contains(root.toString()));
        assertEquals("\\input{chapter}\n", Files.readString(original, StandardCharsets.UTF_16));
        Files.writeString(original, "A later change");
        assertEquals(material.fingerprint(), LegacyCopy.verify(history, "Trees", "\\input{chapter}\n", null));
        assertThrows(IOException.class, () -> LegacyCopy.verify(history, "Trees", "wrong", null));
        assertThrows(IOException.class, () -> LegacyCopy.prepare(workspace(), selected));
        assertThrows(IOException.class, () -> material.copyTo(history));
        Files.writeString(history.resolve("item-00001.bin"), "edited");
        assertThrows(IOException.class, () -> material.verify(history));
        assertThrows(IOException.class, () -> material.copyTo(history));
        assertEquals("edited", Files.readString(history.resolve("item-00001.bin")));
    }

    @Test void pdfOnlyValidatesExactBytesAndReturnsDefensiveCopies() throws Exception {
        byte[] pdf = PaperPdf.draft("Example", "A test");
        Path saved = Files.write(file("main.pdf"), pdf);
        var material = LegacyCopy.prepare(workspace(), selected());
        assertTrue(material.source().isEmpty());
        material.pdf().orElseThrow()[0] = 0;
        assertArrayEquals(pdf, material.pdf().orElseThrow());
        Path history = history();
        material.copyTo(history);
        assertEquals(material.fingerprint(), LegacyCopy.verify(history, "chapter", null, pdf));
        assertThrows(IOException.class, () -> LegacyCopy.verify(history, "chapter", null, null));
        Files.writeString(saved, "%PDF-1.7\ninvalid");
        assertThrows(IOException.class, () -> LegacyCopy.prepare(workspace(), selected()));
    }

    @Test void rejectChangedSourceAndNeverResolveUnapprovedOrForgedPaths() throws Exception {
        var source = Files.writeString(file("main.tex"), "A tree");
        var reviewed = selected();
        var material = LegacyCopy.prepare(workspace(), reviewed);
        assertThrows(IOException.class, () -> material.checkTarget(root));
        assertThrows(IOException.class, () -> material.checkTarget(workspace().resolve("sub")));
        assertThrows(IOException.class, () -> material.checkTarget(root.resolve("copy/../x")));
        Path destination = history();
        Files.writeString(source, "A changed tree");
        assertThrows(IOException.class, () -> material.copyTo(destination));
        assertFalse(Files.exists(destination.resolve("history.json")));
        for (String path : List.of("../escape.tex", ".git/config", "private/contact.txt", "main.tex", "x\\y", "x:stream")) {
            var item = new LegacyPreview.Item(path, LegacyPreview.Kind.MAIN, 6, reviewed.items().getFirst().sha256());
            var candidate = new LegacyPreview.Candidate("chapter", false, false, true, "", "", "", "",
                    List.of(item), Set.of());
            assertThrows(IOException.class, () -> LegacyCopy.prepare(workspace(), candidate));
        }
    }

    @Test void noReclassificationOfDependenciesOrUnrelatedPrivateFiles() throws Exception {
        Path main = Files.writeString(file("main.tex"), "A tree");
        var clean = selected();
        Files.writeString(file("research/notes.txt"), "access_token=synthetic");
        var changed = selected();
        assertThrows(IOException.class, () -> LegacyCopy.prepare(workspace(), clean));
        assertThrows(IOException.class, () -> LegacyCopy.prepare(workspace(), changed));
        Files.writeString(main, "\\input{../../outside}");
        assertThrows(IOException.class, () -> LegacyCopy.fingerprint(selected()));
        Files.writeString(main, "\\write18{external}");
        assertThrows(IOException.class, () -> LegacyCopy.fingerprint(selected()));
    }

    @Test void rejectLinksOnEitherSideAndAnUnrelatedPartialFile() throws Exception {
        Files.writeString(file("main.tex"), "A tree");
        var candidate = selected();
        var material = LegacyCopy.prepare(workspace(), candidate);
        Path history = history();
        Path external = Files.writeString(root.resolve("external"), "A tree");
        Path link = Files.createLink(history.resolve("item-00001.bin"), external);
        assertThrows(IOException.class, () -> material.copyTo(history));
        assertFalse(Files.exists(history.resolve("history.json")));
        Files.delete(link);
        Path other = Files.writeString(history.resolve("unknown.txt"), "Keep");
        assertThrows(IOException.class, () -> material.copyTo(history));
        assertEquals("Keep", Files.readString(other));
        Files.createLink(file("notes.txt"), external);
        assertThrows(IOException.class, () -> LegacyCopy.prepare(workspace(), candidate));
        assertEquals("A tree", Files.readString(external));
    }

    @Test void escapedKeysAndLargeLogChunkBoundariesCannotHideCredentials() throws Exception {
        Files.writeString(file("main.tex"), "A tree");
        Path record = Files.writeString(file("research/state.json"), "{\"t\\u006fken\":\"synthetic\"}");
        assertThrows(IOException.class, () -> LegacyCopy.prepare(workspace(), selected()));
        Files.writeString(record, "{}");
        Files.writeString(file("research/notes.md"), "x".repeat(32763) + "\nauthorization=synthetic");
        assertThrows(IOException.class, () -> LegacyCopy.prepare(workspace(), selected()));
    }
}
