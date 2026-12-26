package com.xenoamess.cyan_potion.laevateinn.staging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PaperStagingTest {
    private static final String MAIN = "manuscript/main.tex";
    private static final String PROOF = "lean/Proof.lean";
    private static final String ORIGINAL = "\\author{Anonymous}\r\n\\section{四叶树}\r\nA ∩ B\r\n";

    @TempDir
    Path temp;
    Path paper;
    Path copies;

    @BeforeEach
    void initialize() throws IOException {
        paper = Files.createDirectory(temp.resolve("论文 æ"));
        copies = Files.createDirectory(temp.resolve("独立副本"));
        Files.createDirectory(paper.resolve("manuscript"));
        Files.writeString(paper.resolve(MAIN), ORIGINAL);
    }

    private PaperStaging prepare() throws IOException {
        return PaperStaging.prepare(paper, copies, Map.of(MAIN, ORIGINAL));
    }

    @Test
    void onlyApprovedTextIsCopiedAndNeitherScriptsNorMetadataAreActivated() throws IOException {
        Files.writeString(Files.createDirectory(paper.resolve(".git")).resolve("config"), "private account");
        Files.writeString(Files.createDirectory(paper.resolve("private")).resolve("name"), "personal");
        Files.writeString(paper.resolve("paper.json"), "private title");
        Files.writeString(paper.resolve("manuscript/supplement.tex"), "unapproved");
        String program = "open('executed', 'w').write('should not run')";
        Files.writeString(Files.createDirectory(paper.resolve("experiments")).resolve("main.py"), program);
        var stage = PaperStaging.prepare(paper, copies, Map.of(MAIN, ORIGINAL, "experiments/main.py", program));
        Path copy = stage.directory();
        assertArrayEquals(Files.readAllBytes(paper.resolve(MAIN)), Files.readAllBytes(copy.resolve(MAIN)));
        assertNotEquals(paper, copy);
        try (var files = Files.walk(copy)) {
            assertEquals(2, files.filter(Files::isRegularFile).count());
        }
        assertFalse(Files.exists(copy.resolve(".git")));
        assertFalse(Files.exists(copy.resolve("private")));
        assertFalse(Files.exists(copy.resolve("executed")));
        assertTrue(stage.review().changes().isEmpty());
        assertEquals(program, Files.readString(copy.resolve("experiments/main.py")));
    }

    @Test
    void comparesBothSidesAndBindsApprovalToTheExactCopyAndProposal() throws IOException {
        var stage = prepare();
        Path copy = stage.directory();
        Files.writeString(copy.resolve(MAIN), "new draft");
        Files.createDirectory(copy.resolve("lean"));
        Files.writeString(copy.resolve(PROOF), "theorem a : True := True.intro");
        var review = stage.review();
        assertTrue(review.conflicts().isEmpty());
        assertEquals(List.of(PROOF, MAIN), review.changes().stream().map(PaperStaging.Change::path).toList());
        assertTrue(review.changes().getFirst().original().isEmpty());
        assertEquals(ORIGINAL, review.changes().getLast().original().orElseThrow());
        assertEquals("new draft", review.changes().getLast().proposed());
        assertFalse(review.changes().getLast().toString().contains("new draft"));
        assertEquals(review.changes(), stage.verifiedChanges(review));

        var other = prepare();
        assertThrows(IOException.class, () -> other.verifiedChanges(review));
        Files.writeString(copy.resolve(MAIN), "late change");
        assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        assertEquals(ORIGINAL, Files.readString(paper.resolve(MAIN)));
        assertFalse(Files.exists(paper.resolve(PROOF)));
    }

    @Test
    void reportsUnchangedInputsWithExternalEditsAndNeverOverwritesUnselectedTargets() throws IOException {
        var stage = prepare();
        Path copy = stage.directory();
        Files.createDirectory(copy.resolve("lean"));
        Files.writeString(copy.resolve(PROOF), "generated");
        var review = stage.review();
        Files.createDirectory(paper.resolve("lean"));
        Files.writeString(paper.resolve(PROOF), "external proof");
        Files.writeString(paper.resolve(MAIN), "external manuscript");
        assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        var conflicting = stage.review();
        assertEquals(List.of(PROOF, MAIN), conflicting.conflicts());
        assertThrows(IOException.class, () -> stage.verifiedChanges(conflicting));
        assertEquals("generated", Files.readString(copy.resolve(PROOF)));
        assertEquals("external proof", Files.readString(paper.resolve(PROOF)));
        assertEquals("external manuscript", Files.readString(paper.resolve(MAIN)));
    }

    @Test
    void bindsManifestWithoutExposingItAndAllowsPublicUrls() throws IOException {
        Path manifest = Files.writeString(paper.resolve("paper.json"), "{\"paper_id\":\"a\"}");
        String referenced = ORIGINAL + "\\url{https://example.invalid/article}";
        Files.writeString(paper.resolve(MAIN), referenced);
        var stage = PaperStaging.prepare(paper, copies, Map.of(MAIN, referenced));
        var review = stage.review();
        assertFalse(Files.exists(stage.directory().resolve("paper.json")));
        Files.writeString(manifest, "{\"paper_id\":\"b\"}");
        assertEquals(List.of("paper.json"), stage.review().conflicts());
        assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        Files.delete(manifest);
        assertThrows(IOException.class, () -> stage.verifiedChanges(review));
    }

    @Test
    void rejectsReplacedRootsEvenWhenSelectedContentsAndManifestAreIdentical() throws IOException {
        Files.writeString(paper.resolve("paper.json"), "same");
        var stage = prepare();
        Files.writeString(stage.directory().resolve(MAIN), "edited");
        var review = stage.review();
        Files.move(paper, temp.resolve("old"));
        Files.createDirectories(paper.resolve("manuscript"));
        Files.writeString(paper.resolve("paper.json"), "same");
        Files.writeString(paper.resolve(MAIN), ORIGINAL);
        assertThrows(IOException.class, () -> stage.verifiedChanges(review));

        var other = prepare();
        var approved = other.review();
        Files.move(other.directory(), temp.resolve("old-copy"));
        Files.createDirectories(other.directory().resolve("manuscript"));
        Files.writeString(other.directory().resolve(MAIN), ORIGINAL);
        assertThrows(IOException.class, () -> other.verifiedChanges(approved));
    }

    @Test
    void proofOnlyCopyDetectsChangedDraftWithoutCopyingOrDecodingIt() throws IOException {
        Files.write(paper.resolve(MAIN), new byte[]{(byte) 0xff});
        Files.createDirectory(paper.resolve("lean"));
        Files.writeString(paper.resolve(PROOF), "original");
        var stage = PaperStaging.prepare(paper, copies, Map.of(PROOF, "original"));
        assertFalse(Files.exists(stage.directory().resolve(MAIN)));
        Files.writeString(stage.directory().resolve(PROOF), "proposal");
        var review = stage.review();
        assertEquals(review.changes(), stage.verifiedChanges(review));
        var original = Files.move(paper.resolve(MAIN), temp.resolve("original"));
        var replacement = Files.write(paper.resolve(MAIN), new byte[]{(byte) 0xfe});
        Files.setLastModifiedTime(replacement, Files.getLastModifiedTime(original));
        assertEquals(List.of(MAIN), stage.review().conflicts());
        assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        var next = PaperStaging.prepare(paper, copies, Map.of(PROOF, "original"));
        Files.writeString(replacement, "changed in place");
        assertEquals(List.of(MAIN), next.review().conflicts());
    }

    @Test
    void locallyRemovedSupplementCannotReappearAsAnUncontestedAddition() throws IOException {
        String supplement = "manuscript/supplement.tex";
        // Unapproved material may be signed or undecodable. The comparison needs only metadata.
        Path removed = Files.write(paper.resolve(supplement), new byte[]{(byte) 0xff});
        try (var stage = prepare()) {
            assertFalse(Files.exists(stage.directory().resolve(supplement)));
            Files.delete(removed);
            Files.writeString(stage.directory().resolve(supplement), "replacement");
            var review = stage.review();
            assertEquals(List.of(supplement), review.conflicts());
            assertThrows(IOException.class, () -> stage.verifiedChanges(review));
            assertFalse(Files.exists(removed));
        }
    }

    @Test
    void reviewedChaptersAndBibliographiesRemainBoundToTheLivePaper() throws IOException {
        String chapter = "manuscript/chapter2.tex";
        String references = "manuscript/references.bib";
        String bib = "@book{tree, title={Trees}}";
        Files.writeString(paper.resolve(chapter), "old chapter");
        Files.writeString(paper.resolve(references), bib);
        try (var stage = PaperStaging.prepare(paper, copies, Map.of(MAIN, ORIGINAL, chapter, "old chapter",
                references, bib))) {
            Files.writeString(stage.directory().resolve(chapter), "revised chapter");
            Files.writeString(stage.directory().resolve(references), bib.replace("Trees", "Forests"));
            var review = stage.review();
            assertEquals(List.of(chapter, references), stage.verifiedChanges(review).stream()
                    .map(PaperStaging.Change::path).toList());
            Files.writeString(paper.resolve(chapter), "local draft");
            Files.writeString(paper.resolve(references), bib.replace("Trees", "Paths"));
            assertEquals(List.of(chapter, references), stage.review().conflicts());
            assertThrows(IOException.class, () -> stage.verifiedChanges(review));
            assertEquals("local draft", Files.readString(paper.resolve(chapter)));
        }
        try (var stage = prepare()) {
            Files.writeString(stage.directory().resolve(MAIN), "affected manuscript");
            var review = stage.review();
            assertTrue(review.conflicts().isEmpty());
            Files.writeString(paper.resolve(references), bib + "\n% corrected");
            assertEquals(List.of(references), stage.review().conflicts());
            assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        }
    }

    @Test
    void unfinishedLocalSaveSuspendsPreparationAndExistingApprovals() throws IOException {
        Path local = Files.createDirectory(paper.resolve(".local"));
        try (var stage = prepare()) {
            Files.writeString(stage.directory().resolve(MAIN), "revision");
            var review = stage.review();
            for (var marker : List.of("save-pending.json", "evidence-pending.json")) {
                var file = Files.createFile(local.resolve(marker));
                assertThrows(IOException.class, this::prepare);
                assertThrows(IOException.class, () -> stage.verifiedChanges(review));
                assertTrue(Files.exists(file));
                Files.delete(file);
            }
            assertEquals(ORIGINAL, Files.readString(paper.resolve(MAIN)));
        }
    }

    @Test
    void rechecksConflictsWhenTwoCopiesProposeTheSameNewProof() throws IOException {
        var first = prepare();
        var second = prepare();
        for (var stage : List.of(first, second)) Files.createDirectory(stage.directory().resolve("lean"));
        Files.writeString(first.directory().resolve(PROOF), "first");
        Files.writeString(second.directory().resolve(PROOF), "second");
        var a = first.review();
        var b = second.review();
        Files.createDirectory(paper.resolve("lean"));
        Files.writeString(paper.resolve(PROOF), first.verifiedChanges(a).getFirst().proposed());
        assertThrows(IOException.class, () -> second.verifiedChanges(b));
        assertEquals("first", Files.readString(paper.resolve(PROOF)));
        assertEquals("second", Files.readString(second.directory().resolve(PROOF)));
    }

    @Test
    void refusesCommonAuthorAndInstitutionMacrosOnBothSides() throws IOException {
        var stage = prepare();
        for (String text : List.of("\\authors{Private Person}", "\\institution{Private University}",
                "\\authorrunning{Private Person}", "\\IEEEauthorblockN{Private Person}")) {
            Files.writeString(stage.directory().resolve(MAIN), text);
            assertThrows(IOException.class, stage::review);
            Files.writeString(paper.resolve(MAIN), text);
            assertThrows(IOException.class, () -> PaperStaging.prepare(paper, copies, Map.of(MAIN, text)));
            Files.writeString(paper.resolve(MAIN), ORIGINAL);
        }
    }

    @Test
    void rejectsUnapprovedDataAndPathsBeforePublishingAnyCopy() throws IOException {
        for (String name : List.of("../manuscript/main.tex", "private/name", "paper.json", ".git/config",
                "manuscript/../lean/Main.lean", "manuscript/main.tex:key", "manuscript\\main.tex",
                "manuscript/author.tex", "lean/lakefile.lean", "experiments/config.py",
                "experiments/main.exe", "research/workflow/profile.json")) {
            assertThrows(IOException.class, () -> PaperStaging.prepare(paper, copies, Map.of(name, ORIGINAL)));
        }
        for (String text : List.of("\\author{Private Person}", "\\affiliation{Private}", "hello@example.invalid", "orcid identifier",
                "OPENAI_API_KEY=fixture", "Bearer fixture", "refresh_token=fixture", "user.name = someone",
                "github_pat_fixture", "https://user:fixture@intranet/",
                "C:\\Users\\Someone", "a\u0000b", "x".repeat(512 * 1024 + 1))) {
            Files.writeString(paper.resolve(MAIN), text);
            assertThrows(IOException.class, () -> PaperStaging.prepare(paper, copies, Map.of(MAIN, text)));
        }
        Files.write(paper.resolve(MAIN), new byte[]{(byte) 0xff});
        assertThrows(IOException.class, this::prepare);
        Files.writeString(paper.resolve(MAIN), "modified before copying");
        assertThrows(IOException.class, this::prepare);
        Files.writeString(paper.resolve(MAIN), ORIGINAL);
        Files.createDirectory(paper.resolve("manuscript/.git"));
        assertThrows(IOException.class, this::prepare);
        try (var directories = Files.list(copies)) {
            assertEquals(0, directories.count());
        }
    }

    @Test
    void rejectsMalformedOrUnapprovedChangesAndMissingInputs() throws IOException {
        assertThrows(IOException.class, () -> PaperStaging.prepare(paper, paper, Map.of(MAIN, ORIGINAL)));
        assertThrows(IOException.class, () -> PaperStaging.prepare(paper, temp, Map.of(MAIN, ORIGINAL)));
        var stage = prepare();
        Path copy = stage.directory();
        Path nestedRepository = Files.createFile(copy.resolve("manuscript/.git"));
        assertThrows(IOException.class, stage::review);
        Files.delete(nestedRepository);
        Path script = Files.createFile(copy.resolve("setup.ps1"));
        assertThrows(IOException.class, stage::review);
        Files.delete(script);
        Files.writeString(copy.resolve(MAIN), "x".repeat(512 * 1024 + 1));
        assertThrows(IOException.class, stage::review);
        Files.writeString(copy.resolve(MAIN), "access_token: fixture");
        assertThrows(IOException.class, stage::review);
        Files.delete(copy.resolve(MAIN));
        assertThrows(IOException.class, stage::review);
        assertEquals(ORIGINAL, Files.readString(paper.resolve(MAIN)));
    }

    @Test
    void limitsBothTotalBytesAndFileCount() throws IOException {
        var approved = new HashMap<String, String>();
        String block = "a".repeat(512 * 1024);
        Files.createDirectory(paper.resolve("lean"));
        for (int i = 1; i <= 9; i++) {
            String name = "lean/Lemma" + i + ".lean";
            approved.put(name, block);
            Files.writeString(paper.resolve(name), block);
        }
        assertThrows(IOException.class, () -> PaperStaging.prepare(paper, copies, approved));
        for (int i = 10; i <= 33; i++) {
            approved.put("lean/Lemma" + i + ".lean", "");
        }
        assertThrows(IOException.class, () -> PaperStaging.prepare(paper, copies, approved));
    }

    @Test
    void rejectsHardLinksOnEitherSide() throws IOException {
        var stage = prepare();
        Path alias = Files.createLink(temp.resolve("alias"), paper.resolve(MAIN));
        assertThrows(IOException.class, this::prepare);
        assertThrows(IOException.class, stage::review);
        Files.delete(alias);
        Files.createLink(temp.resolve("other"), stage.directory().resolve(MAIN));
        assertThrows(IOException.class, stage::review);
    }

    @Test
    void rejectsDirectoryLinksAndWindowsJunctions() throws Exception {
        Path external = Files.createDirectory(temp.resolve("elsewhere"));
        Files.writeString(external.resolve("Proof.lean"), "external");
        Path link = paper.resolve("lean");
        if (java.io.File.separatorChar == '\\') {
            var process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", link.toString(),
                    external.toString()).start();
            assertEquals(0, process.waitFor());
        } else {
            Files.createSymbolicLink(link, external);
        }
        try {
            assertThrows(IOException.class, () -> PaperStaging.prepare(paper, copies, Map.of(PROOF, "external")));
            var stage = prepare();
            Files.createDirectory(stage.directory().resolve("lean"));
            Files.writeString(stage.directory().resolve(PROOF), "new");
            assertThrows(IOException.class, stage::review);
            assertEquals("external", Files.readString(external.resolve("Proof.lean")));
        } finally {
            Files.delete(link);
        }
    }
}
