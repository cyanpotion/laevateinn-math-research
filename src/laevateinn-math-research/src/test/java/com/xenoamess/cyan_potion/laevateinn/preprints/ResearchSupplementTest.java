package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ResearchSupplementTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path home;

    @Test void archiveIsPortableImmutableAndBoundToTheSelectedEdition() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        var paper = book.store().create("test", "private title");
        String source = ArticleSource.write("Paths", "The first article costs \\$1.");
        byte[] pdf = "%PDF-test".getBytes(UTF_8);
        book.store().saveDraft("test", source, pdf);
        book.store().saveDraft("test", "different edition", null);
        book.store().saveEvidence("test", "experiments/raw.csv", "private data".getBytes(UTF_8));
        book.store().saveEvidence("test", "lean/Solution.lean", "unverified proof".getBytes(UTF_8));
        var head = paper.directory().resolve(".git/refs/heads/master");
        String before = Files.readString(head);
        var snapshot = ResearchSupplement.build(book, "test", 1);
        var files = files(snapshot);
        assertEquals(Set.of("README.md", "SHA256SUMS", "paper/main.tex"), files.keySet());
        assertArrayEquals(source.getBytes(UTF_8), files.get("paper/main.tex"));
        String readme = new String(files.get("README.md"), UTF_8);
        assertTrue(readme.contains(hash(pdf)));
        assertTrue(readme.contains("MiKTeX") && readme.contains("TeX Live"));
        String input = "\"\\DeclareTextSymbol{\\textdollar}{OT1}{36}\\input{main.tex}\"";
        assertEquals(List.of(
                "pdflatex --miktex-disable-maintenance --miktex-disable-diagnose "
                        + "--disable-installer --disable-write18 --dont-parse-first-line "
                        + "-halt-on-error -interaction=nonstopmode " + input,
                "pdflatex -no-shell-escape -no-parse-first-line -halt-on-error -interaction=nonstopmode " + input),
                readme.lines().map(String::strip).filter(line -> line.startsWith("pdflatex ")).toList());
        assertTrue(snapshot.description().contains("缺少可核对的同版 Lean"));
        assertTrue(snapshot.description().contains("未附支撑数据"));
        assertFalse(new String(snapshot.zip(), UTF_8).contains("private"));
        snapshot.zip()[0] = 0;
        assertArrayEquals(snapshot.zip(), ResearchSupplement.build(book, "test", 1).zip());
        assertEquals(before, Files.readString(head));
        assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 0));
        Files.writeString(book.store().open("test").versions().getFirst().source(), "changed");
        assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 1));
    }

    @Test void onlyExplicitPublicDataIsIncludedAndTheOrderDoesNotMatter() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        book.store().create("test", "Test");
        book.store().saveDraft("test", "Source", null);
        var selected = Files.writeString(home.resolve("计数 A.csv"), "x,y\n3,4\n");
        var bytes = Files.write(home.resolve("array.dat"), new byte[]{0, 10, -1, 42});
        var archive = ResearchSupplement.build(book, "test", 1, List.of(selected, bytes));
        var files = files(archive);
        assertArrayEquals(Files.readAllBytes(selected), files.get("data/计数 A.csv"));
        assertArrayEquals(Files.readAllBytes(bytes), files.get("data/array.dat"));
        assertArrayEquals(archive.zip(), ResearchSupplement.build(book, "test", 1, List.of(bytes, selected)).zip());
        assertFalse(archive.description().contains(home.toString()));
        assertFalse(new String(archive.zip(), UTF_8).contains(home.toString()));
        assertTrue(archive.description().contains("缺少主 PDF"));
        assertTrue(archive.description().contains("公开数据 2 份"));
        Files.writeString(selected, "new data");
        assertNotEquals(archive.sha256(), ResearchSupplement.build(book, "test", 1, List.of(bytes, selected)).sha256());
        assertArrayEquals(files.get("data/计数 A.csv"), files(archive).get("data/计数 A.csv"));
    }

    @Test void errorsNeverDisplayPrivateContentOrPaths() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        var root = book.store().create("test", "Test").directory();
        book.store().saveDraft("test", "Source", null);
        var first = Files.writeString(home.resolve("table.csv"), "example");
        var second = Files.writeString(Files.createDirectory(home.resolve("other")).resolve("TABLE.csv"), "other");
        assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 1, List.of(first, second)));
        assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 1, List.of(home)));
        assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 1, List.of(root.resolve("paper.json"))));
        var alias = Files.createLink(home.resolve("other.csv"), second);
        assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 1, List.of(alias)));
        for (String text : List.of("{\"token\":\"private\"}", "C:\\Users\\private", "{\"path\":\"/home/private\"}",
                "api_key=private", "assistant: private", "{\"role\":\"user\",\"content\":\"private\"}")) {
            Files.writeString(first, text);
            var error = assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 1, List.of(first)));
            assertFalse(error.getMessage().contains("private"));
            assertFalse(error.getMessage().contains(home.toString()));
            assertNull(error.getCause());
        }
        book.store().saveDraft("test", ArticleSource.write("Test", "api_key=private"), null);
        assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 2));
    }

    @Test void pdfImportPlaceholderIsReportedAsMissingSource() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        book.store().create("test", "Test");
        book.store().saveDraft("test", Notebook.PDF_IMPORT_SOURCE, "%PDF-test".getBytes(UTF_8));
        var snapshot = ResearchSupplement.build(book, "test", 1);
        assertTrue(snapshot.description().contains("缺少论文源码"));
        assertEquals(Set.of("README.md", "SHA256SUMS"), files(snapshot).keySet());
    }

    @Test void onlyReceiptBoundProofFilesAndPublicAxiomResultsTravel() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        var paper = book.start(book.topics().add("Identity", "Is each n equal to itself?").id(), "4.29.0", 1);
        var id = paper.id();
        book.saveDraft(id, "Identity", "Each n equals n.");
        var proof = ProofDraft.assemble(List.of("Result.self"), JSON.readTree("""
                [{"target":"Result.self","statement":"(n : Nat) : n = n","proof":"rfl"}]
                """)).files();
        var store = book.store();
        for (var file : proof.entrySet()) store.saveEvidence(id, file.getKey(), file.getValue());
        store.saveEvidence(id, "lean/lakefile.toml", "private script".getBytes(UTF_8));
        saveSyntheticReport(book, id, proof);
        var raw = Files.writeString(home.resolve("samples.csv"), "n,m\n1,1\n");
        var archive = ResearchSupplement.build(book, id, 1, List.of(raw));
        var files = files(archive);
        String readme = new String(files.get("README.md"), UTF_8);
        assertTrue(readme.contains("Linux with bubblewrap") && readme.contains("Native Windows"));
        assertTrue(readme.contains("lake comparator") && readme.contains("lean Audit.lean"));
        assertTrue(readme.contains("-interaction=nonstopmode main.tex"));
        proof.forEach((path, bytes) -> assertArrayEquals(bytes, files.get(path), path));
        assertEquals("leanprover/lean4:v4.29.0\n", new String(files.get("lean/lean-toolchain"), UTF_8));
        assertTrue(new String(files.get("lean/Audit.lean"), UTF_8).endsWith("#print axioms Result.self\n"));
        var claims = JSON.readTree(files.get("lean/claims.json")).get(0);
        assertTrue(claims.path("axioms").isArray());
        assertEquals(JSON.readTree("[\"L1\"]"), claims.path("locations"));
        assertFalse(new String(archive.zip(), UTF_8).contains("private"));
        assertFalse(archive.description().contains("private"));
        var manifest = paper.directory().resolve("lean/lake-manifest.json");
        Files.delete(manifest);
        var incomplete = ResearchSupplement.build(book, id, 1, List.of(raw));
        var remaining = files(incomplete);
        assertEquals(Set.of("README.md", "SHA256SUMS", "paper/main.tex", "data/samples.csv"), remaining.keySet());
        assertArrayEquals(Files.readAllBytes(raw), remaining.get("data/samples.csv"));
        assertTrue(incomplete.description().contains("缺少可核对的同版 Lean"));
        assertTrue(new String(remaining.get("README.md"), UTF_8).contains("No matching verified Lean inputs"));
        Files.write(manifest, proof.get("lean/lake-manifest.json"));
        assertArrayEquals(archive.zip(), ResearchSupplement.build(book, id, 1, List.of(raw)).zip());

        store.saveEvidence(id, "lean/Solution.lean", "private replacement".getBytes(UTF_8));
        var changed = ResearchSupplement.build(book, id, 1);
        assertFalse(files(changed).containsKey("lean/Solution.lean"));
        assertTrue(changed.description().contains("缺少可核对的同版 Lean"));
        store.saveEvidence(id, "lean/Solution.lean", proof.get("lean/Solution.lean"));
        book.saveDraft(id, "Identity", "Each n equals n.");
        assertFalse(files(ResearchSupplement.build(book, id, 2)).containsKey("lean/Solution.lean"));
    }

    /** Synthetic local check receipts, including deliberately private session names, logs and ledger fields. */
    private static void saveSyntheticReport(Notebook book, String id, Map<String, byte[]> files) throws IOException {
        var store = book.store();
        String revision = LessonBook.archivedRevision(store, id, 1);
        String source = hash(store.readVersion(id, 1).getBytes(UTF_8));
        String session = "private-session";
        byte[] ledger = """
                {"claims":[{"id":"A","target":"Result.self","locations":["L1","private path"],"notes":"private remarks"}]}
                """.getBytes(UTF_8);
        store.saveEvidence(id, "research/claims.json", ledger);
        String statement = LocalProofVerifier.challengeHeaders(files.get("lean/Challenge.lean")).get("Result.self");
        var claims = List.of(new Formalization.Claim("A", "Result.self", statement, true));
        byte[] inventory = JSON.writeValueAsBytes(new Formalization.Inventory(revision, session, hash(ledger),
                Map.of("main.tex", source), true, List.of(), claims));
        var targets = List.of(new Formalization.Target("A", "Result.self", statement, true, true, true, true, false,
                List.of(), List.of()));
        var runs = new java.util.ArrayList<Formalization.Run>();
        for (var tool : Formalization.Tool.values()) {
            boolean lean = tool == Formalization.Tool.LEAN;
            var inputs = new Formalization.Inputs("leanprover/lean4:v4.29.0", hash(files.get("lean/lake-manifest.json")),
                    "Challenge", hash(files.get("lean/Challenge.lean")), "Solution", hash(files.get("lean/Solution.lean")),
                    lean ? "" : hash(files.get("lean/comparator.json")));
            runs.add(new Formalization.Run(tool, inputs, lean ? "4.29.0" : "5.0", "5.0", "Linux", "Linux",
                    true, true, true, List.of("lake", lean ? "check" : "comparator"), "private output", 0, false, targets));
        }
        byte[] replay = JSON.writeValueAsBytes(new Formalization.Replay(revision, session, hash(inventory), runs));
        for (byte[] bytes : List.of(inventory, replay)) store.saveEvidence(id, "research/proofs/" + hash(bytes) + ".json", bytes);
        var result = Formalization.verify(store.open(id).directory(), revision, session, inventory, replay);
        assertTrue(result.passed(), result.gaps().toString());
        var run = book.run(id).orElseThrow();
        for (int step = 1; step < 4; step++) {
            run = run.dispatch(revision, "rules");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "private replies")).skip();
        }
        run = run.dispatch(revision, "rules");
        String done = "本版全文所有数学结论均已完成形式化证明。";
        var report = new StepReport(revision, done, StepReport.Meaning.COMPLETE, done, List.of(), result.receipts());
        assertEquals(5, book.saveRun(id, run.finish(run.pending().id(), report)).step());
    }

    private static Map<String, byte[]> files(ResearchSupplement snapshot) throws IOException {
        var files = new TreeMap<String, byte[]>();
        assertEquals(hash(snapshot.zip()), snapshot.sha256());
        try (var zip = new ZipInputStream(new ByteArrayInputStream(snapshot.zip()), UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                byte[] bytes = zip.readAllBytes();
                assertNull(files.put(entry.getName(), bytes));
                assertTrue(snapshot.description().contains(entry.getName() + " · " + bytes.length + " 字节 · SHA-256 " + hash(bytes)));
            }
        }
        var sums = new StringBuilder();
        files.forEach((name, bytes) -> {
            if (!name.equals("SHA256SUMS")) sums.append(hash(bytes)).append("  ").append(name).append('\n');
        });
        assertEquals(sums.toString(), new String(files.get("SHA256SUMS"), UTF_8));
        return files;
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
