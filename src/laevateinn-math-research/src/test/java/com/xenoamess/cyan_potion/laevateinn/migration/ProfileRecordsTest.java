package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ProfileRecordsTest {
    private static final String HOST = "private-proxy.example.invalid:9123";
    private static final String MARK = "v1\t" + "ab".repeat(32) + "\t0\t18\n";
    private static final String ARCHIVE_FILE = "ab".repeat(32) + ".tsv";
    private static final String NOTE = Base64.getEncoder().encodeToString("私人批注".getBytes(UTF_8));
    private static final String ARCHIVE = "v1\t" + "ef".repeat(32) + "\t1\n1\t1\t" + "cd".repeat(32)
            + "\t\t" + NOTE + "\t\n";
    private static final String POSITION = "v1\t" + "ab".repeat(32) + "\t0\tparallel\n";
    private static final String LAST = "v2\tpaper\t2\t3\t" + "cd".repeat(32) + "\n";
    private static final String CONSENT = "{\"topics\":\"0ad234de-2222-45d3-86d0-8afdc8ddaaeb\"}";
    private static final String DRAW_ID = "773ed69e-62b2-4778-bf73-91660099419f";
    private static final String DIRECT = DRAW_ID + "\tDIRECT\t1\treq_draw\tresp_draw\t7\t\t";
    private static final String STOP = "v1\t" + DRAW_ID + "\tACCEPTED:SEARCHING:SEARCH:INTERRUPTED_STREAM\t"
            + "ef".repeat(32);
    private static final String CODEX = DRAW_ID + "\tCODEX\t10\t\t\t-1\t0833f7df-f715-49d5-bd07-207957bbb0d3"
            + "\t78652e37-2014-46de-a2ea-f753d4ae947d";
    private static final String BATCH_HEADER = "{\"key\":\"" + "ab".repeat(32) + "\",\"sha256\":\""
            + "cd".repeat(32) + "\",\"prefix\":[";
    @TempDir Path root;

    @Test void loosePlayerDataIsOmittedFromLegacyAttachmentsWithoutExcludingRealTables() throws Exception {
        Path workspace = root.resolve("old");
        Path paper = Files.createDirectories(workspace.resolve("papers/chapter"));
        Files.writeString(paper.resolve("main.tex"), "A synthetic note.");
        Path local = paper.resolve("local-data");
        new NetworkProxy(local).save(HOST);
        Path proxy = local.resolve("network/proxy.tsv");
        Files.copy(proxy, local.resolve("other.tsv"));
        Files.writeString(paper.resolve("attached.txt"), "x".repeat(8190) + "\n" + Files.readString(proxy));
        Files.writeString(local.resolve("last-reading.tsv"), LAST);
        Files.writeString(Files.createDirectory(local.resolve("reading-bookmarks"))
                .resolve("ab".repeat(32) + ".tsv"), MARK);
        Files.writeString(Files.createDirectory(paper.resolve("research")).resolve("send-accounts.json"), CONSENT);
        Files.writeString(Files.createDirectory(paper.resolve("tables")).resolve("proxy.tsv"), "x\ty\n1\t2\n");

        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex", "tables/proxy.tsv"), candidate.items().stream()
                .map(LegacyPreview.Item::path).sorted().toList());
        var material = LegacyCopy.prepare(workspace, candidate);
        Path history = Files.createDirectory(root.resolve("archive"));
        material.copyTo(history);
        assertEquals(material.fingerprint(), LegacyCopy.verify(history));
        assertFalse(Files.readString(history.resolve("history.json")).contains("local-data"));
        assertEquals(HOST, new NetworkProxy(local).setting());
        assertEquals(LAST, Files.readString(local.resolve("last-reading.tsv")));
    }

    @Test void mixedInRecordsAndOldGitBlobsStopBeforeAnyNewCopyAndLeaveTheProfileAlone() throws Exception {
        Path profile = root.resolve("player");
        Path target = root.resolve("copy");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.saveDraft(id, "Trees", "Trees have no cycles.");
        Path paper = book.store().open(id).directory();
        new NetworkProxy(profile).save(HOST);
        String proxy = Files.readString(profile.resolve("network/proxy.tsv"));
        for (String record : List.of(proxy, LAST, MARK, POSITION, CONSENT, DIRECT, CODEX, STOP,
                DRAW_ID + "\tDIRECT\t1\t\t\t-1\t\t")) {
            Path copied = Files.writeString(paper.resolve("table.tsv"), record);
            assertPrivate(book, target, profile);
            assertEquals(record, Files.readString(copied));
            Files.delete(copied);
        }
        // Even malformed records at known locations must not migrate.
        Path misplaced = Files.writeString(Files.createDirectory(paper.resolve("network")).resolve("proxy.tsv"), "torn");
        assertPrivate(book, target, profile);
        Files.delete(misplaced);
        Files.writeString(paper.resolve("proxy.tsv"), "x\ty\n1\t2\n");
        var safe = CollectionMigration.preview(book.collection(), root.resolve("safe"), profile).copy();
        assertEquals(root.resolve("safe"), safe.verifyForSwitch());
        assertFalse(Files.exists(root.resolve("safe").resolve(paper.getFileName()).resolve("network/proxy.tsv")));

        book.store().saveEvidence(id, "research/details.txt", proxy.getBytes(UTF_8));
        book.store().saveEvidence(id, "research/details.txt", "corrected".getBytes(UTF_8));
        assertPrivate(book, target, profile);
        assertEquals(HOST, new NetworkProxy(profile).setting());
        assertEquals(proxy, Files.readString(profile.resolve("network/proxy.tsv")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"draw-requests", "draw-stops"})
    void drawRecordsStayOutOfLegacyCopiesEvenWhenRenamedOrSplitAcrossReads(String directory) throws Exception {
        Path workspace = root.resolve("old");
        Path paper = Files.createDirectories(workspace.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        String upper = directory.toUpperCase(Locale.ROOT);
        Files.writeString(Files.createDirectory(paper.resolve(upper)).resolve("torn.txt"), "partial");
        Files.writeString(Files.createDirectory(paper.resolveSibling(directory)).resolve("main.tex"), "partial");
        Files.writeString(paper.resolve("notes.txt"), "x".repeat(8190) + DIRECT);
        Files.writeString(paper.resolve("status.txt"), "x".repeat(8190) + STOP);
        Files.writeString(paper.resolve("other.tsv"), CODEX);
        Files.writeString(paper.resolve("draw-requests.tsv"), DRAW_ID + "\tDIRECT\t1\tcontrol\tresult\t7\t\t");
        Files.writeString(paper.resolve("draw-stops.tsv"), "v1\t" + DRAW_ID + "\tACCEPTED\tcontrol\n");
        var preview = LegacyPreview.scan(workspace);
        assertEquals(1, preview.papers().size());
        var candidate = preview.papers().getFirst();
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("draw-requests.tsv", "draw-stops.tsv", "main.tex"), candidate.items().stream()
                .map(LegacyPreview.Item::path).sorted().toList());
        var material = LegacyCopy.prepare(workspace, candidate);
        Path history = Files.createDirectory(root.resolve("archive"));
        material.copyTo(history);
        assertEquals(material.fingerprint(), LegacyCopy.verify(history));
        assertEquals(CODEX, Files.readString(paper.resolve("other.tsv")));
        assertEquals("x".repeat(8190) + STOP, Files.readString(paper.resolve("status.txt")));

        // An existing archive is verified without the original workspace or its preview filters.
        Path index = history.resolve("history.json");
        Files.writeString(index, Files.readString(index).replace(directory + ".tsv", upper + "/table.tsv"));
        assertThrows(IOException.class, () -> LegacyCopy.verify(history));
    }

    @Test void readingArchiveStaysOutOfPreviewAndIndependentArchiveVerification() throws Exception {
        Path workspace = root.resolve("old");
        Path paper = Files.createDirectories(workspace.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        Files.writeString(Files.createDirectory(paper.resolve("Reading-Archive")).resolve(ARCHIVE_FILE), "partial");
        Files.writeString(paper.resolve("status.txt"), "x".repeat(8190) + POSITION);
        String record = "x".repeat(32766) + ARCHIVE;
        Path renamed = Files.writeString(paper.resolve("notes.txt"), record);
        String table = "v1\tclass\t0\tgroup\n";
        Files.writeString(Files.createDirectory(paper.resolve("reading-archive-study")).resolve(ARCHIVE_FILE), table);

        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex", "reading-archive-study/" + ARCHIVE_FILE),
                candidate.items().stream().map(LegacyPreview.Item::path).sorted().toList());
        var material = LegacyCopy.prepare(workspace, candidate);
        Path history = Files.createDirectory(root.resolve("history"));
        material.copyTo(history);
        assertEquals(material.fingerprint(), LegacyCopy.verify(history));
        assertEquals(record, Files.readString(renamed));

        // A pre-existing archive may have a private path or a renamed record with a valid digest.
        Path index = history.resolve("history.json");
        String clean = Files.readString(index);
        Files.writeString(index, clean.replace("reading-archive-study", "reading-archive"));
        assertThrows(IOException.class, () -> LegacyCopy.verify(history));
        byte[] bytes = record.getBytes(UTF_8);
        Files.write(history.resolve("item-00002.bin"), bytes);
        Files.writeString(index, clean.replace(LegacyCopyIndex.sha(table.getBytes(UTF_8)), LegacyCopyIndex.sha(bytes))
                .replace("\"bytes\":" + table.length(), "\"bytes\":" + bytes.length));
        var error = assertThrows(IOException.class, () -> LegacyCopy.verify(history));
        assertFalse(error.getMessage().contains(NOTE));
    }

    @Test void looseProofBatchesAreOmittedWithoutExcludingDeclarationsOrResearchTables() throws Exception {
        Path workspace = root.resolve("old");
        Path paper = Files.createDirectories(workspace.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        Path research = Files.createDirectory(paper.resolve("research"));
        String file = "ab".repeat(32) + ".json";
        String declaration = "{\"target\":\"Example.first\",\"statement\":\"(n : Nat) : n = n\",\"proof\":\"rfl\"}";
        String record = BATCH_HEADER + declaration + "]}";
        Files.writeString(Files.createDirectory(research.resolve("Proof-Batches")).resolve(file), "torn");
        Files.writeString(research.resolve("notes.json"), record);
        Files.writeString(research.resolve("other.txt"), "x".repeat(8190) + record);
        Files.writeString(research.resolve("proof-batches.json"), "[" + declaration + "]");
        Files.writeString(research.resolve(file), BATCH_HEADER + "{\"count\":2}]}");

        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex", "research/" + file, "research/proof-batches.json"),
                candidate.items().stream().map(LegacyPreview.Item::path).sorted().toList());
    }

    @Test void renamedProofBatchBlocksMigrationEvenAfterItsGitBlobIsSuperseded() throws Exception {
        Path profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable");
        String path = "research/other.json";
        // ProofBatchStore preserves the order of fields in each declaration.
        String record = BATCH_HEADER + "{\"proof\":\"rfl\",\"target\":\"Example.first\","
                + "\"statement\":\"(n : Nat) : n = n\"}]}";
        book.store().saveEvidence(paper.id(), path, record.getBytes(UTF_8));
        assertPrivate(book, root.resolve("copy"), profile);
        book.store().saveEvidence(paper.id(), path, "{}".getBytes(UTF_8));
        assertPrivate(book, root.resolve("copy"), profile);
    }

    @Test void findingASplitPrivateRecordDrainsTheRemainingGitOutputWithoutAcceptingIt() throws IOException {
        var blob = "x".repeat(64 * 1024 - 4) + "\n" + ARCHIVE + "tail".repeat(80_000);
        var input = new ByteArrayInputStream(blob.getBytes(UTF_8));
        var result = CollectionHistory.scan(input, "cat-file");
        assertTrue(result.privateRecord());
        assertEquals(0, input.available());
        assertFalse(result.toString().contains(NOTE));
    }

    @Test void rejectedHistoricalBlobReleasesThePaperDirectoryBeforeReturning() throws Exception {
        var book = new Notebook(root, root.resolve("profile"));
        var paper = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable");
        String path = "research/notes.txt";
        // More than a pipe buffer follows the private marker in this superseded object.
        book.store().saveEvidence(paper.id(), path, (ARCHIVE + "a".repeat(1 << 20)).getBytes(UTF_8));
        book.store().saveEvidence(paper.id(), path, "corrected".getBytes(UTF_8));
        var blocked = assertThrows(IOException.class, () -> CollectionHistory.check(paper.directory()));
        var moved = Files.move(paper.directory(), root.resolve("after-rejection"));
        assertEquals(CollectionMigration.PRIVATE, blocked.getMessage());
        assertEquals("corrected", Files.readString(moved.resolve(path)));
    }

    @Test void renamedReadingArchiveBlocksMigrationEvenAfterItsGitBlobIsSuperseded() throws Exception {
        Path profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable");
        String path = "research/notes.txt";
        book.store().saveEvidence(paper.id(), path, ARCHIVE.getBytes(UTF_8));
        assertPrivate(book, root.resolve("copy"), profile);
        book.store().saveEvidence(paper.id(), path, "corrected".getBytes(UTF_8));
        assertPrivate(book, root.resolve("copy"), profile);
    }

    private static byte[] chats(int version) {
        // Migration must recognize the header without decoding a possibly incomplete private body.
        String body = "\0private conversation";
        return ("chat-history-v" + version + "\t" + LegacyCopyIndex.sha(body.getBytes(UTF_8)) + "\n" + body)
                .getBytes(UTF_8);
    }

    @ParameterizedTest @ValueSource(ints = {1, 2})
    void excludeChatsByOriginalNamesAndRenamedContentAcrossReadBoundaries(int version) throws Exception {
        assertTrue(ProfileRecords.named(Path.of("Chat-History")));
        assertTrue(ProfileRecords.named(Path.of("Conversations.BIN")));
        assertTrue(ProfileRecords.contains("40000 Chat-History\0"));
        assertTrue(ProfileRecords.contains("100644 Conversations.BIN\0"));
        assertTrue(ProfileRecords.contains("100755 conversations.bin\0"));
        assertFalse(ProfileRecords.named(Path.of("chat-history-notes")));
        assertFalse(ProfileRecords.named(Path.of("conversations.bin.bak")));
        assertFalse(ProfileRecords.contains("A note on chat-history-v" + version));
        assertFalse(ProfileRecords.contains("v2\t" + "a".repeat(64) + "\n"));
        var scanner = new CollectionHistory.CredentialCheck();
        var blocked = assertThrows(IOException.class, () -> {
            for (byte b : chats(version)) scanner.accept(new byte[]{b}, 1);
        });
        assertEquals(CollectionMigration.PRIVATE, blocked.getMessage());

        Path old = root.resolve("old");
        Path paper = Files.createDirectories(old.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        Files.writeString(paper.resolve("Conversations.BIN"), "torn");
        Files.writeString(Files.createDirectory(paper.resolve("Chat-History")).resolve("partial.txt"), "torn");
        Files.write(paper.resolve("renamed.txt"), chats(version));
        var preview = LegacyPreview.scan(old).papers().getFirst();
        assertTrue(preview.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex"), preview.items().stream().map(LegacyPreview.Item::path).toList());
        var material = LegacyCopy.prepare(old, preview);
        Path history = Files.createDirectory(root.resolve("history"));
        material.copyTo(history);
        assertEquals(material.fingerprint(), LegacyCopy.verify(history));
    }

    @ParameterizedTest
    @CsvSource({"1,research/notes.txt", "2,research/notes.txt",
            "1,research/Conversations.BIN", "2,research/Conversations.BIN"})
    void chatsRemainLocalAndCannotMigrateEvenInGitHistory(int version, String path) throws Exception {
        Path profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable");
        ProfileFiles.updateChats(profile, old -> chats(version));
        Path target = root.resolve("copy");
        CollectionMigration.preview(book.collection(), target, profile);
        byte[] record = path.endsWith(".txt") ? ProfileFiles.readChats(profile).orElseThrow() : "torn".getBytes(UTF_8);
        book.store().saveEvidence(paper.id(), path, record);
        assertPrivate(book, target, profile);
        Files.delete(paper.directory().resolve(path));
        assertPrivate(book, target, profile);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DRAW-REQUESTS", "DRAW-STOPS", "READING-ARCHIVE", "PROOF-BATCHES", "CHAT-HISTORY"})
    void incompleteRecordsBlockMigrationByDirectoryAndHistoricalTreeName(String directory) throws Exception {
        Path profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable");
        String path = "research/" + directory;
        String file = directory.equals("READING-ARCHIVE") ? ARCHIVE_FILE : DRAW_ID;
        book.store().saveEvidence(paper.id(), path + "-study/" + file, "table".getBytes(UTF_8));
        CollectionMigration.preview(book.collection(), root.resolve("copy"), profile);
        book.store().saveEvidence(paper.id(), path + "/" + file, "torn".getBytes(UTF_8));
        assertPrivate(book, root.resolve("copy"), profile);
        Files.move(paper.directory().resolve(path), root.resolve("removed"));
        assertPrivate(book, root.resolve("copy"), profile);
    }

    private static void assertPrivate(Notebook book, Path target, Path profile) {
        var blocked = assertThrows(IOException.class, () -> CollectionMigration.preview(book.collection(), target, profile));
        assertEquals(CollectionMigration.PRIVATE, blocked.getMessage());
        assertFalse(Files.exists(target));
    }

    @Test void overlappingReadsRecognizeAnAddressWithoutPrintingIt() {
        var scanner = new CollectionHistory.CredentialCheck();
        byte[] record = ("v1\t0ad234de-2222-45d3-86d0-8afdc8ddaaeb\t" + HOST + "\t" + "de".repeat(32) + "\n")
                .getBytes(UTF_8);
        var error = assertThrows(IOException.class, () -> {
            for (byte b : record) scanner.accept(new byte[]{b}, 1);
        });
        assertEquals(CollectionMigration.PRIVATE, error.getMessage());
    }

    @Test void anOldConsentMapWithANonUuidPaperIdIsStillIdentifiedInTheGitTree() throws Exception {
        Path profile = root.resolve("player");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.saveDraft(id, "Trees", "Trees have no cycles.");
        String name = "research/send-accounts.json";
        book.store().saveEvidence(id, name, CONSENT.replace("topics", "short").getBytes(UTF_8));
        Files.delete(book.store().open(id).directory().resolve(name));
        assertPrivate(book, root.resolve("copy"), profile);
    }
}
