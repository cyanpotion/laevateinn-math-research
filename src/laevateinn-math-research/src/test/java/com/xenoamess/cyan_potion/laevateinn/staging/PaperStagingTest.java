package com.xenoamess.cyan_potion.laevateinn.staging;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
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
    void onlyTheCanonicalGeneratedAcknowledgmentsPassOnBothSides() throws IOException {
        String body = "We use [1].\r\n# References\r\n[1] A source.";
        String source = ArticleSource.write("Bounds", body);
        assertFalse(source.contains("\\section*{AI Use}"));
        checkGeneratedCredit(source, ArticleSource.write("Bounds", "A revised claim."));

        var models = List.of("gpt-5.4");
        String disclosed = ArticleSource.write("Bounds", body, models);
        assertTrue(disclosed.indexOf("\n\\section*{AI Use}\n") > ArticleSource.bodyEnd(disclosed));
        checkGeneratedCredit(disclosed, ArticleSource.write("Bounds", "A revised claim.", models));
    }

    private void checkGeneratedCredit(String source, String revision) throws IOException {
        String heading = "\n\\section*{Acknowledgments}\n";
        assertTrue(source.startsWith(heading, ArticleSource.bodyEnd(source)));
        Files.writeString(paper.resolve(MAIN), source);
        try (var stage = PaperStaging.prepare(paper, copies, Map.of(MAIN, source))) {
            Path file = stage.directory().resolve(MAIN);
            assertEquals(source, Files.readString(file));
            assertTrue(stage.review().changes().isEmpty());
            Files.writeString(file, revision);
            assertEquals(revision, stage.review().changes().getFirst().proposed());
            Files.writeString(file, revision.replace(heading, heading + "Private dedication. "));
            assertThrows(IOException.class, stage::review);
            assertEquals(source, Files.readString(paper.resolve(MAIN)));
        }
    }

    @Test
    void copiedHeadingsOtherVersionsAndSensitiveDraftsAreStillRejected() throws IOException {
        String source = ArticleSource.write("Bounds", "A claim.");
        var models = List.of("gpt-5.4");
        String disclosed = ArticleSource.write("Bounds", "A claim.", models);
        String heading = "\n\\section*{Acknowledgments}\n";
        String disclosure = "\n\\section*{AI Use}\n";
        String legacy = """
                % Mathematical Days article v1
                \\documentclass[11pt]{article}
                \\usepackage{amsmath,amssymb}
                \\title{Bounds}
                \\author{}
                \\date{}
                \\begin{document}
                \\maketitle
                \\section*{Acknowledgments}
                A claim.
                \\end{document}
                %!""" + Base64.getEncoder().encodeToString("Bounds\n# Acknowledgments\nA claim.".getBytes(UTF_8)) + "\n";
        assertTrue(ArticleSource.read(legacy).isPresent());
        for (String text : List.of(legacy, source.replace("article v5", "article v4"),
                source.replace("A claim.", "Another claim."),
                source.replace(heading, heading + "A different paragraph. "),
                source.replace("\n\\end{document}", disclosure + "Unrecorded tool.\n\\end{document}"),
                disclosed.replace(disclosure, disclosure + "Additional author statement. "),
                ArticleSource.forMultipleAuthors(source),
                source.replace("\\author{}", "\\author{Private Person}"),
                source + "% Bearer fixture", ORIGINAL + source.substring(ArticleSource.bodyEnd(source)),
                ArticleSource.write("Bounds", "# Acknowledgments\nA private note."),
                ArticleSource.write("Bounds", "# Acknowledgments\nA private note.", models),
                ArticleSource.write("Acknowledgements", "A claim."),
                ArticleSource.write("Bounds", "hello@example.invalid"),
                ArticleSource.write("Bounds", "OPENAI_API_KEY=fixture"),
                ArticleSource.write("Bounds", "OPENAI_API_KEY=fixture", models),
                ArticleSource.write("access_token", "A claim."))) {
            var failure = assertThrows(IOException.class, () -> StagingFiles.checkText(text));
            assertFalse(failure.getMessage().contains("fixture"));
        }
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
        assertThrows(IOException.class, () -> PaperStaging.prepare(paper, copies, Map.of()));
        for (String name : List.of("../manuscript/main.tex", "private/name", "paper.json", ".git/config",
                "manuscript/../lean/Main.lean", "manuscript/main.tex:key", "manuscript\\main.tex",
                "manuscript/author.tex", "lean/lakefile.lean", "experiments/config.py",
                "lean/Lemma12345.lean:extra", "lean/Lemma１２３４５.lean", "lean/Lemma1/Proof.lean",
                "experiments/main.exe", "research/workflow/profile.json")) {
            assertThrows(IOException.class, () -> PaperStaging.prepare(paper, copies, Map.of(name, ORIGINAL)));
        }
        for (String text : List.of("\\author{Private Person}", "\\affiliation{Private}", "hello@example.invalid", "orcid identifier",
                "OPENAI_API_KEY=fixture", "Bearer fixture", "refresh_token=fixture", "user.name = someone",
                "github_pat_fixture", "https://user:fixture@intranet/",
                "C:\\Users\\Someone", "a\u0000b", "x".repeat(512 * 1024) + "Bearer fixture")) {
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
        Files.writeString(copy.resolve(MAIN), "x".repeat(512 * 1024 - 3) + "client_secret: fixture");
        assertThrows(IOException.class, stage::review);
        Files.writeString(copy.resolve(MAIN), "access_token: fixture");
        assertThrows(IOException.class, stage::review);
        Files.delete(copy.resolve(MAIN));
        assertThrows(IOException.class, stage::review);
        assertEquals(ORIGINAL, Files.readString(paper.resolve(MAIN)));
    }

    @Test
    void largeProofsAndNumberedFilesRemainBoundToTheirExactText() throws IOException {
        var approved = new HashMap<String, String>();
        String block = "-- " + "a".repeat(512 * 1024 - 4) + "𝔸\r\n";
        Files.createDirectory(paper.resolve("lean"));
        for (int i = 0; i < 65; i++) {
            String name = "lean/Lemma" + (10000 + i) + ".lean";
            String text = (i < 9 ? block : "") + "theorem part" + i + " : True := by trivial\n";
            approved.put(name, text);
            Files.writeString(paper.resolve(name), text);
        }
        String first = "lean/Lemma10000.lean";
        String last = "lean/Lemma10064.lean";
        try (var stage = PaperStaging.prepare(paper, copies, approved)) {
            Path copy = stage.directory();
            assertEquals(-1, Files.mismatch(paper.resolve(first), copy.resolve(first)));
            assertEquals(approved.get(last), Files.readString(copy.resolve(last)));
            String extended = block + "theorem newPart : True := by trivial\n";
            Files.writeString(copy.resolve(first), extended);
            Files.writeString(copy.resolve(last), "");
            Files.writeString(Files.createDirectory(copy.resolve("manuscript")).resolve("chapter10001.tex"), "A");
            Files.writeString(Files.createDirectory(copy.resolve("experiments")).resolve("experiment10001.py"), "a=1");
            var review = stage.review();
            assertTrue(review.conflicts().isEmpty());
            var changes = stage.verifiedChanges(review);
            assertEquals(List.of("experiments/experiment10001.py", first, last, "manuscript/chapter10001.tex"),
                    changes.stream().map(PaperStaging.Change::path).toList());
            assertEquals(extended, changes.get(1).proposed());
            assertEquals("", changes.get(2).proposed());
            Files.writeString(paper.resolve(last), "local edit");
            assertEquals(List.of(last), stage.review().conflicts());
            assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        }
    }

    @Test
    void wideProposalChecksTheFinalFileForLinksMalformedInputAndDeletion() throws IOException {
        try (var stage = prepare()) {
            Path folder = Files.createDirectory(stage.directory().resolve("lean"));
            for (int i = 10000; i <= 10127; i++) Files.createFile(folder.resolve("Lemma" + i + ".lean"));
            Path last = folder.resolve("Proof.lean");
            Files.writeString(last, "proposal");
            var review = stage.review();
            assertEquals(129, review.changes().size());
            assertEquals(PROOF, review.changes().getLast().path());
            Files.write(last, new byte[]{(byte) 0xff}, java.nio.file.StandardOpenOption.APPEND);
            assertThrows(IOException.class, stage::review);
            Files.writeString(last, "safe\n".repeat(2048) + "Bearer fixture");
            assertThrows(IOException.class, stage::review);
            Files.delete(last);
            Path external = Files.writeString(temp.resolve("external"), "safe");
            Files.createLink(last, external);
            assertThrows(IOException.class, stage::review);
            Files.delete(last);
            assertEquals("safe", Files.readString(external));
            assertThrows(IOException.class, () -> stage.verifiedChanges(review));
            Files.createFile(folder.resolve("ZZZ.tmp"));
            assertThrows(IOException.class, stage::review);
            assertEquals(ORIGINAL, Files.readString(paper.resolve(MAIN)));
        }
    }

    @Test
    void streamsTheEntireManifestAndDetectsAnEditInItsLastBlock() throws IOException {
        Path manifest = paper.resolve("paper.json");
        try (var writer = Files.newBufferedWriter(manifest)) {
            String whitespace = " ".repeat(8192);
            for (int i = 0; i < 1025; i++) writer.write(whitespace);
            writer.write("{}");
        }
        try (var stage = prepare()) {
            var review = stage.review();
            assertTrue(review.conflicts().isEmpty());
            assertFalse(Files.exists(stage.directory().resolve("paper.json")));
            try (var channel = Files.newByteChannel(manifest, java.nio.file.StandardOpenOption.WRITE)) {
                channel.position(channel.size() - 3);
                channel.write(ByteBuffer.wrap(new byte[]{'\n'}));
            }
            assertEquals(List.of("paper.json"), stage.review().conflicts());
            assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        }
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
