package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.LocalReproduction;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Synthetic player records only. Never open a keyring, credential store or login client. */
class LocalLoginExclusionTest {
    private static final String ACCOUNT = "accounts/17fc72ac-dd27-4804-a0c1-2430f0caa7ae";
    private static final String REGISTRATION = "chatgpt-registration.json";
    private static final String GUARD = ".renewal.lock";
    private static final String RENEWAL = "session/renewal.bin";
    private static final String CLIENT = "synthetic-local-client";
    private static final String MARKER = "synthetic-renewal-bytes";
    private static final String DRAW_ID = "6b897c22-8c8a-4654-918c-5498c44a89ff";
    private static final String DRAW = DRAW_ID + "\tDIRECT\t1\treq_local_draw\tresp_local_draw\t17\t\t";
    private static final String STOP_REASON = "ACCEPTED:GENERATING:SEARCH:INTERRUPTED_STREAM";
    private static final String STOP = "v1\t" + DRAW_ID + "\t" + STOP_REASON + "\t" + "ca".repeat(32);
    private static final String BINDING = "{\"host\":\"urn:uuid:62940f6c-0d26-4705-b334-5c7733f30fc5\","
            + "\"client\":\"" + CLIENT + "\",\"subjectHash\":\"" + "a".repeat(64) + "\"}";
    @TempDir Path root;

    private static Path registration(Path directory) throws IOException {
        Files.createDirectories(directory.resolve("session"));
        Files.writeString(directory.resolve(REGISTRATION), BINDING);
        Files.writeString(directory.resolve(RENEWAL), MARKER);
        Files.createFile(directory.resolve(GUARD));
        return directory;
    }

    private static void checkPublic(String value) {
        for (String label : List.of(GUARD, REGISTRATION, "renewal.bin", CLIENT, MARKER,
                "draw-requests", "draw-stops", DRAW_ID, "req_local_draw", "resp_local_draw", STOP_REASON)) {
            assertFalse(value.contains(label), label);
        }
    }

    private static void writeDrawRecords(Path profile) throws IOException {
        ProfileFiles.write(profile, "draw-requests", DRAW_ID, DRAW.getBytes(UTF_8));
        ProfileFiles.write(profile, "draw-stops", DRAW_ID, STOP.getBytes(UTF_8));
    }

    private static void checkDrawRecords(Path profile) throws IOException {
        assertEquals(DRAW, Files.readString(profile.resolve("draw-requests").resolve(DRAW_ID)));
        assertEquals(STOP, Files.readString(profile.resolve("draw-stops").resolve(DRAW_ID)));
    }

    @Test void registeredPlayerCanCopyAndExportWithoutBundlingTheLocalLogin() throws Exception {
        Path profile = root.resolve("player");
        Path account = registration(profile.resolve(ACCOUNT));
        writeDrawRecords(profile);
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable").id();
        book.saveDraft(id, "Trees", "A tree has no cycles.");
        Path notes = Files.createDirectories(book.store().open(id).directory().resolve("research/notes"));
        Files.writeString(notes.resolve("renewal.md"), "A renewal process.");
        Files.writeString(notes.resolve("registration.json"), "{}");
        Path backup = root.resolve("副本");
        var plan = CollectionMigration.preview(book.collection(), backup, profile);
        checkPublic(plan.report());
        var copy = plan.copy();
        assertEquals(backup, copy.verifyForSwitch());
        checkPublic(copy.report());
        try (var files = Files.walk(backup)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                checkPublic(file.getFileName().toString());
                checkPublic(Files.readString(file, ISO_8859_1));
            }
        }
        var restored = new Notebook(root, profile, backup);
        Path copiedNotes = restored.store().open(id).directory().resolve("research/notes");
        assertEquals("A renewal process.", Files.readString(copiedNotes.resolve("renewal.md")));
        assertEquals("{}", Files.readString(copiedNotes.resolve("registration.json")));
        var preview = ReproductionBundle.preview(restored.store(), id, 1, EnumSet.allOf(ReproductionBundle.Material.class));
        Path output = root.resolve("article.zip");
        String digest = preview.receipt().archiveSha256();
        preview.export(output, new ReproductionBundle.Approval(digest, true));
        assertEquals(preview.receipt(), ReproductionBundle.verify(output, digest));
        checkArchive(output);
        checkDrawRecords(profile);
        assertEquals(BINDING, Files.readString(account.resolve(REGISTRATION)));
        assertEquals(MARKER, Files.readString(account.resolve(RENEWAL)));
        assertEquals(0, Files.size(account.resolve(GUARD)));
    }

    @Test void anonymousRebuildCannotCarryTheRegistrationOrRenewal() throws Exception {
        assumeTrue(TexCompiler.available());
        Path profile = root.resolve("player");
        Path account = registration(profile.resolve(ACCOUNT));
        writeDrawRecords(profile);
        Path game = Path.of(".");
        var book = new Notebook(game, profile, root.resolve("shelf"));
        String id = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable").id();
        book.saveDraft(id, "Trees", "A tree has no cycles.");
        var preview = LocalReproduction.preview(book, id, 1, game);
        Path output = root.resolve("anonymous.zip");
        String report = LocalReproduction.export(book, id, game, preview, output);
        assertTrue(report.contains(LocalReproduction.archiveDigest(output)));
        checkPublic(report);
        checkArchive(output);
        checkDrawRecords(profile);
        assertEquals(MARKER, Files.readString(account.resolve(RENEWAL)));
    }

    private static void checkArchive(Path output) throws IOException {
        try (var zip = new ZipFile(output.toFile(), UTF_8)) {
            assertEquals(List.of("manifest.json", "README.md", "paper/main.tex", "paper/main.pdf"),
                    zip.stream().map(ZipEntry::getName).toList());
            for (var entry : zip.stream().toList()) {
                checkPublic(new String(zip.getInputStream(entry).readAllBytes(), ISO_8859_1));
            }
        }
    }

    @Test void looseLoginFilesCannotBeCopiedWithThePaper() throws Exception {
        Path profile = root.resolve("player");
        Path account = registration(profile.resolve(ACCOUNT));
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Paths", "Count the vertices.").id(), "stable");
        Path folder = paper.directory();
        assertAll(() -> checkMisplaced(book, profile, account.resolve(GUARD), folder.resolve("notes/" + GUARD)),
                () -> checkMisplaced(book, profile, account.resolve(REGISTRATION), folder.resolve(REGISTRATION)),
                () -> checkMisplaced(book, profile, account.resolve(RENEWAL), folder.resolve("notes/RENEWAL.BIN")),
                () -> checkMisplaced(book, profile, account.resolve(RENEWAL), folder.resolve(RENEWAL)));
    }

    private void checkMisplaced(Notebook book, Path profile, Path file, Path destination) throws IOException {
        Files.createDirectories(destination.getParent());
        Files.copy(file, destination);
        try {
            assertPrivate(book, profile);
            assertEquals(-1, Files.mismatch(file, destination));
        } finally {
            Files.delete(destination);
        }
    }

    @Test void historicalLoginFileStillBlocksCopyAfterItLeavesTheWorkingTree() throws IOException {
        Path profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Leaves", "Count leaves.").id(), "stable");
        book.store().saveEvidence(paper.id(), "research/" + RENEWAL, MARKER.getBytes(UTF_8));
        Files.move(paper.directory().resolve("research/session"), root.resolve("removed"));
        assertPrivate(book, profile);
    }

    private void assertPrivate(Notebook book, Path profile) {
        Path target = root.resolve("copy");
        var failure = assertThrows(IOException.class, () -> CollectionMigration.preview(book.collection(), target, profile));
        assertEquals(CollectionMigration.PRIVATE, failure.getMessage());
        assertFalse(Files.exists(target));
    }

    @Test void legacyImportLeavesMisplacedLoginDataOutOfTheHistoricalArchive() throws IOException {
        Path workspace = root.resolve("old");
        Path paper = Files.createDirectories(workspace.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "A historical note.");
        registration(paper.resolve("research"));
        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        assertEquals(List.of("main.tex"), candidate.items().stream().map(LegacyPreview.Item::path).toList());
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        var material = LegacyCopy.prepare(workspace, candidate);
        Path archive = Files.createDirectory(root.resolve("history"));
        material.copyTo(archive);
        assertEquals(material.fingerprint(), LegacyCopy.verify(archive));
        checkPublic(Files.readString(archive.resolve("history.json")));
    }
}
