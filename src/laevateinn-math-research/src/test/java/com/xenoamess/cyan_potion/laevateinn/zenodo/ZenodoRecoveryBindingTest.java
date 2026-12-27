package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.*;
import static org.junit.jupiter.api.Assertions.*;

class ZenodoRecoveryBindingTest {
    private static final Metadata METADATA = new Metadata("Trees", "Leaves", "Editing only.",
            List.of(new Author("Example, A", "", "")), List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0");

    @Test void emptyDraftLookupAfterLostCreationCannotAuthorizeAnotherPost(@TempDir Path home)
            throws IOException {
        var pdf = Files.write(home.resolve("draft.pdf"), PaperPdf.draft("Trees", "Leaves"));
        var requests = new ArrayList<String>();
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            requests.add(request.method());
            return new ZenodoApi.Reply(200, new byte[]{'[', ']'});
        })) {
            var plan = client.prepare("paper", "v1", pdf, METADATA);
            client.locateDrafts(plan);
            var restored = client.prepare("paper", "v1", pdf, METADATA);
            assertThrows(IOException.class, () -> client.publish(restored,
                    new Review(plan.sha256(), "work", "check", true), Confirmation.PUBLIC_RELEASE, ignored -> {}));
            assertEquals(List.of("GET"), requests);
        }
    }

    @Test void pendingLookupCannotSwitchRecordOrRepeatCreationInTheSameSession(@TempDir Path home)
            throws IOException {
        var pdf = Files.write(home.resolve("draft.pdf"), PaperPdf.draft("Trees", "Leaves"));
        var reads = new ArrayList<String>();
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            assertEquals("sandbox.zenodo.org", request.uri().getHost());
            assertEquals("GET", request.method());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            reads.add(request.uri().getPath());
            return new ZenodoApi.Reply(404, new byte[0]);
        })) {
            var plan = client.prepare("paper", "v1", pdf, METADATA);
            assertEquals(Stage.PENDING, client.verifyPublic(plan, 123).stage());
            var restored = client.prepare("paper", "v1", pdf, METADATA);
            assertThrows(IOException.class, () -> client.verifyPublic(restored, 124));
            assertThrows(IOException.class, () -> client.publish(restored,
                    new Review(plan.sha256(), "work", "check", true), Confirmation.PUBLIC_RELEASE, ignored -> fail()));
            assertEquals(Stage.PENDING, client.verifyPublic(restored, 123).stage());
            assertEquals(List.of("/api/records/123", "/api/records/123"), reads);
            // An attempted change of ID must not reserve it against its actual edition.
            client.rememberDeposit(client.prepare("paper", "v2", pdf, METADATA), 124);
        }
    }

    @Test void previousSeriesMustBelongToTheSelectedSiteAndHaveItsOwnValidId(@TempDir Path home)
            throws IOException {
        var pdf = Files.write(home.resolve("draft.pdf"), PaperPdf.draft("Trees", "Leaves"));
        for (var site : Site.values()) {
            try (var client = new ZenodoClient(site, "mock".toCharArray(), (request, limit) -> fail())) {
                var other = site == Site.SANDBOX ? Site.PRODUCTION : Site.SANDBOX;
                for (String series : List.of(other.doiPrefix + "122", site.doiPrefix + "123",
                        site.doiPrefix + "9223372036854775808")) {
                    var prior = new Receipt(site, "paper", "v1", "a".repeat(64), Stage.VERIFIED, 123,
                            site.doiPrefix + "123", series);
                    assertThrows(IOException.class, () -> client.prepare("paper", "v2", pdf, METADATA, prior, () -> {}));
                }
            }
        }
    }

    @Test void anOmittedSeriesDoesNotAllowTheOldVersionToBecomeTheSeries(@TempDir Path home)
            throws IOException {
        var pdf = Files.write(home.resolve("draft.pdf"), PaperPdf.draft("Trees", "Leaves"));
        var prior = new Receipt(Site.SANDBOX, "paper", "v1", "a".repeat(64), Stage.VERIFIED, 123,
                "10.5072/zenodo.123", "");
        var draft = ZenodoApi.JSON.createObjectNode().put("id", 124).put("owner", 8).put("submitted", false);
        draft.set("metadata", DepositMetadata.encode(METADATA));
        draft.putArray("files");
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            assertEquals("GET", request.method());
            return new ZenodoApi.Reply(200, ZenodoApi.JSON.writeValueAsBytes(
                    request.uri().getPath().equals(ZenodoApi.DEPOSITS) ? List.of(draft) : draft));
        })) {
            var plan = client.prepare("paper", "v2", pdf, METADATA, prior, () -> {});
            draft.put("conceptrecid", 123);
            assertFalse(client.locateDrafts(plan).contains("124"));
            assertThrows(IOException.class, () -> client.verifyPublic(plan, 124));
            draft.remove("conceptrecid");
            draft.put("conceptdoi", prior.doi());
            assertFalse(client.locateDrafts(plan).contains("124"));
            assertThrows(IOException.class, () -> client.verifyPublic(plan, 124));
            draft.put("conceptdoi", "10.5072/zenodo.122");
            assertTrue(client.locateDrafts(plan).contains("124"));
            assertEquals(Stage.PENDING, client.verifyPublic(plan, 124).stage());
        }
    }
}
