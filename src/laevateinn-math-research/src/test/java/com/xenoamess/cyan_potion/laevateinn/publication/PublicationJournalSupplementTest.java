package com.xenoamess.cyan_potion.laevateinn.publication;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal.Checkpoint;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal.Recovery;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.*;
import static org.junit.jupiter.api.Assertions.*;

class PublicationJournalSupplementTest {
    private static final Metadata METADATA = new Metadata("Trees", "Two vertices.", "Editing only.",
            List.of(new Author("Example, Alice", "", "")), List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0");
    private static final String CREATE = "POST /api/deposit/depositions";
    private final Sandbox server = new Sandbox();
    @TempDir Path home;
    private Path pdf;
    private byte[] original, revised;

    @BeforeEach void files() throws IOException {
        pdf = Files.write(home.resolve("private.pdf"), PaperPdf.draft("Trees", "Two vertices."));
        original = archive(1);
        revised = archive(2);
    }

    private static byte[] archive(int version) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("proof.txt"));
            zip.write(version);
        }
        return bytes.toByteArray();
    }

    private ZenodoClient connect() {
        return server.apply(Site.SANDBOX, "mock-token".toCharArray());
    }

    private Plan preview(ZenodoClient client) throws IOException {
        return client.prepare("private-paper", "v1", pdf, METADATA);
    }

    private PublicationJournal journal(Plan plan) throws IOException {
        return new PublicationJournal(home.resolve("journal"), "private-account", Site.SANDBOX, "private-paper",
                "v1", plan.sha256());
    }

    private Path log() throws IOException {
        try (var files = Files.list(home.resolve("journal"))) {
            return files.findFirst().orElseThrow();
        }
    }

    private static Review review(Plan plan) {
        return new Review(plan.sha256(), "private-evidence", "private-audit", true);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void bothRecoveryAndCachedReceiptsRequireExactlyTheOriginalFiles(boolean withArchive) throws IOException {
        server.lost = true;
        try (var client = connect()) {
            var plan = withArchive ? preview(client).withSupplement(original) : preview(client);
            assertEquals("", journal(plan).supplementSha256());
            assertThrows(IOException.class, () -> journal(plan).publish(client, plan, review(plan),
                    Confirmation.PUBLIC_RELEASE));
            assertEquals(Recovery.CHECK_PUBLICATION, journal(plan).recovery());
            assertEquals(plan.supplementSha256(), journal(plan).supplementSha256());
            var text = Files.readString(log());
            assertTrue(text.contains(withArchive ? "\"format\":2" : "\"format\":1"));
            assertEquals(withArchive, text.contains("supplementSha256"));
            assertFalse(text.contains("private-") || text.contains("mock-token") || text.contains("proof.txt"));
            var switched = new PublicationJournal(home.resolve("journal"), "other", Site.SANDBOX, "private-paper",
                    "v1", plan.sha256());
            assertThrows(IOException.class, switched::supplementSha256);
        }
        for (boolean cached : List.of(false, true)) {
            try (var client = connect()) {
                var single = preview(client);
                var paired = single.withSupplement(original);
                var approved = withArchive ? paired : single;
                var journal = journal(approved);
                var history = journal.history();
                assertTrue(history.stream().allMatch(c -> c.supplementSha256().equals(approved.supplementSha256())));
                var sent = server.requests.size();
                for (var other : List.of(withArchive ? single : paired, single.withSupplement(revised))) {
                    assertThrows(IOException.class, () -> journal.verifyPublic(client, other));
                    assertThrows(IOException.class, () -> journal.publish(client, other, review(other),
                            Confirmation.PUBLIC_RELEASE, history));
                }
                assertEquals(sent, server.requests.size());
                assertEquals(Stage.VERIFIED, journal.verifyPublic(client, approved, history).stage());
                if (cached) assertEquals(sent, server.requests.size());
                else assertTrue(server.requests.subList(sent, server.requests.size()).stream()
                        .allMatch(request -> request.startsWith("GET /api/records/")));
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void deniedAttemptKeepsItsDigestButANewConfirmationCanChooseAnotherArchive(boolean withArchive)
            throws IOException {
        server.forbidden = CREATE;
        try (var client = connect()) {
            var plan = withArchive ? preview(client).withSupplement(original) : preview(client);
            assertThrows(IOException.class, () -> journal(plan).publish(client, plan, review(plan),
                    Confirmation.PUBLIC_RELEASE));
            assertEquals(Recovery.CONFIRM_NEW, journal(plan).recovery());
            assertEquals("", journal(plan).supplementSha256());
            assertEquals(plan.supplementSha256(), journal(plan).history().getLast().supplementSha256());
        }
        server.forbidden = null;
        server.unknown = true;
        try (var client = connect()) {
            var plan = preview(client).withSupplement(revised);
            var journal = journal(plan);
            var confirmed = journal.history();
            var stale = confirmed.stream().map(c -> new Checkpoint(c.recordedAt(), c.receipt(),
                    plan.supplementSha256())).toList();
            for (var unapproved : List.of(List.<Checkpoint>of(), stale)) {
                assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan),
                        Confirmation.PUBLIC_RELEASE, unapproved));
            }
            assertEquals(List.of(CREATE), server.requests);
            assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan),
                    Confirmation.PUBLIC_RELEASE, confirmed));
            assertEquals(List.of(CREATE, CREATE), server.requests);
            assertEquals(Recovery.LOCATE_DRAFT, journal(plan).recovery());
            assertEquals(plan.supplementSha256(), journal(plan).supplementSha256());
            assertEquals(confirmed, journal(plan).history().subList(0, confirmed.size()));
        }
    }

    private List<String> alternateHistory(boolean duringUpload) throws IOException {
        var alternate = new Sandbox();
        alternate.supplementLost = duringUpload;
        alternate.lost = !duringUpload;
        Path directory = home.resolve("alternate");
        try (var client = alternate.apply(Site.SANDBOX, "mock".toCharArray())) {
            var plan = preview(client).withSupplement(revised);
            var journal = new PublicationJournal(directory, "private-account", Site.SANDBOX, "private-paper",
                    "v1", plan.sha256());
            assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan), Confirmation.PUBLIC_RELEASE));
            assertEquals(duringUpload ? Recovery.INSPECT_DRAFT : Recovery.CHECK_PUBLICATION, journal.recovery());
            assertEquals(plan.supplementSha256(), journal.supplementSha256());
        }
        return Files.readAllLines(directory.resolve(log().getFileName()));
    }

    @Test void restoringAnotherArchiveDuringReadbackDoesNotVerifyIt() throws IOException {
        server.lost = true;
        try (var client = connect()) {
            var plan = preview(client).withSupplement(original);
            assertThrows(IOException.class, () -> journal(plan).publish(client, plan, review(plan),
                    Confirmation.PUBLIC_RELEASE));
            assertEquals(Recovery.CHECK_PUBLICATION, journal(plan).recovery());
        }
        Path file = log();
        var alternate = alternateHistory(false);
        try (var client = connect()) {
            var plan = client.prepare("private-paper", "v1", pdf, METADATA, null, () -> Files.write(file, alternate))
                    .withSupplement(original);
            var journal = journal(plan);
            var confirmed = journal.history();
            assertThrows(IOException.class, () -> journal.verifyPublic(client, plan, confirmed));
            assertEquals(alternate, Files.readAllLines(file));
            assertEquals(Recovery.CHECK_PUBLICATION, journal.recovery());
            assertEquals(plan.withSupplement(revised).supplementSha256(), journal.supplementSha256());
        }
    }

    @Test void validRowsFromAnotherArchiveCannotBeSplicedIntoAnAttempt() throws IOException {
        server.supplementLost = true;
        try (var client = connect()) {
            var plan = preview(client).withSupplement(original);
            var journal = journal(plan);
            assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan), Confirmation.PUBLIC_RELEASE));
            assertEquals(Recovery.INSPECT_DRAFT, journal.recovery());
            Path file = log();
            String valid = Files.readString(file);
            var rows = alternateHistory(true);
            var digest = plan.supplementSha256();
            var field = ",\"supplementSha256\":\"" + digest + "\"";
            for (String damaged : List.of(valid.replace(digest, plan.withSupplement(revised).supplementSha256()),
                    valid.replace(field, ""), valid.replace(field, field + field), valid.replace(digest, ""),
                    valid.replace("\"format\":2", "\"format\":1"), valid.lines().findFirst().orElseThrow()
                            + "\n" + rows.getLast() + "\n")) {
                assertNotEquals(valid, damaged);
                Files.writeString(file, damaged);
                assertThrows(IOException.class, journal::supplementSha256);
                assertThrows(IOException.class, () -> journal.verifyPublic(client, plan));
                assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan),
                        Confirmation.PUBLIC_RELEASE));
                assertEquals(damaged, Files.readString(file));
            }
        }
    }
}
