package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ProfileRecordsTest {
    private static final String HOST = "private-proxy.example.invalid:9123";
    private static final String MARK = "v1\t" + "ab".repeat(32) + "\t0\t18\n";
    private static final String LAST = "v2\tpaper\t2\t3\t" + "cd".repeat(32) + "\n";
    private static final String CONSENT = "{\"topics\":\"0ad234de-2222-45d3-86d0-8afdc8ddaaeb\"}";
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
        for (String record : List.of(proxy, LAST, MARK, CONSENT)) {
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
