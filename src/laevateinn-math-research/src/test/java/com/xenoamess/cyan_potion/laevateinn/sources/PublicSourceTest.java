package com.xenoamess.cyan_potion.laevateinn.sources;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk.Availability;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PublicSourceTest {
    private static final String ORIGIN = "https://arxiv.org/abs/2401.12345";
    private static final String ALIAS = "https://arxiv.org/pdf/2401.12345v2.pdf";
    private static final String VERSION = "2401.12345v2";
    private static final String FIRST = "Every tree is connected.";
    private static final String SECOND = "A tree has no cycles.";
    private static final String ROW = "Example. Trees. 2024. " + ORIGIN;
    private static final String BODY = "See [1].\n# References\n[1] " + ROW;
    private static final String PINNED = BODY.replace(ORIGIN, ALIAS);
    private static final String CORRECTED = PINNED.replace("Example.", "Another.");
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String paper;
    private byte[] pdf;

    @BeforeEach void create() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        paper = book.start(book.topics().add("Trees", "A question about trees").id(), "stable").id();
        pdf = original(2);
    }

    private static byte[] original(int pages) throws IOException {
        try (var document = Loader.loadPDF(PublicPreprintTest.stamped(VERSION, FIRST))) {
            for (int i = 2; i < pages; i++) document.addPage(new PDPage());
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(75, 710);
                content.showText(SECOND);
                content.endText();
            }
            var bytes = new ByteArrayOutputStream();
            document.save(bytes);
            return bytes.toByteArray();
        }
    }

    private boolean eligible(int edition, String origin) throws IOException {
        return SourceDesk.canRegisterPublic(book, paper, edition, profile, origin);
    }

    private boolean attach(int edition, String origin) throws IOException {
        return SourceDesk.registerPublic(book, paper, edition, profile, origin, VERSION, pdf);
    }

    private Path cache() throws IOException {
        try (var paths = Files.list(profile.resolve("sources"))) {
            var copies = paths.filter(path -> path.toString().endsWith(".pdf")).toList();
            assertEquals(1, copies.size());
            return copies.getFirst();
        }
    }

    private String save(String form) throws IOException {
        return SourceDesk.save(book, paper, 1, home, profile, form);
    }

    private void manual(String id, String origin, byte[] bytes) throws IOException {
        Path source = Files.write(home.resolve(id + ".pdf"), bytes);
        String form = "操作=登记\n编号=" + id + "\n题名=Manual\n来源=" + origin + "\n版本=local\n页码=1\nPDF=" + source;
        assertTrue(save(form).contains("已登记 " + id));
    }

    private void removeFirst() throws IOException {
        String remove = "操作=移除\n编号=S1";
        String code = save(remove).lines().filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
        assertTrue(save(remove + "\n" + code).contains("已移除"));
    }

    @Test void publicMathSpacingIsOnlyAnEditHintAndRequiresAnUnchangedCopy() throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        pdf = PublicPreprintTest.stamped(VERSION, "Case (n+ 1)st.");
        assertTrue(attach(1, ALIAS));
        var mismatch = SourceDesk.checkQuote(book, paper, 1, profile, ALIAS, "(n + 1)st", 1);
        assertTrue(mismatch.locator().isEmpty());
        assertEquals(List.of(-2), mismatch.spaces());
        assertTrue(SourceDesk.checkQuote(book, paper, 1, profile, ALIAS, "(n - 1)st", 1).spaces().isEmpty());
        var exact = SourceDesk.checkQuote(book, paper, 1, profile, ALIAS, "(n+ 1)st", 1);
        assertTrue(exact.locator().isPresent());
        assertTrue(exact.spaces().isEmpty());
        Files.write(cache(), original(2));
        assertTrue(SourceDesk.checkQuote(book, paper, 1, profile, ALIAS, "(n + 1)st", 1).spaces().isEmpty());
    }

    @Test void verifiedCopyCoversAllPagesAndCarriesOnlyToTheUnchangedReference() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        Path head = book.store().open(paper).directory().resolve(".git/refs/heads/master");
        String commit = Files.readString(head);
        assertTrue(eligible(1, ORIGIN));
        assertFalse(Files.exists(profile.resolve("sources")));
        assertTrue(attach(1, ORIGIN));
        assertFalse(eligible(1, ORIGIN));
        assertFalse(attach(1, ORIGIN));
        assertArrayEquals(pdf, Files.readAllBytes(cache()));
        assertEquals(commit, Files.readString(head));
        book = new Notebook(home, profile);
        assertTrue(SourceDesk.template(book, paper, 1, home, profile).contains(VERSION));
        String excerpt = SourceDesk.excerpt(book, paper, 1, home, profile);
        assertTrue(excerpt.contains("1-2"));
        for (String secret : List.of(profile.toString(), FIRST, SECOND, ORIGIN, VERSION)) assertFalse(excerpt.contains(secret));
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ORIGIN, FIRST).orElseThrow().endsWith("#page=1"));
        book.saveDraft(paper, "Revised", "See [2].\n# References\n[1] Paths. 2025. https://example.org/p\n[2] " + ROW);
        assertEquals(1, SourceDesk.carryUnchanged(book, paper, 2, profile));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, ORIGIN, SECOND).orElseThrow().endsWith("#page=2"));
        assertFalse(attach(1, ORIGIN));
        assertArrayEquals(pdf, Files.readAllBytes(cache()));
    }

    @Test void longCachedOriginalKeepsExactPageAndDigestAcrossRestartAndCarry() throws Exception {
        pdf = original(1001);
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        book = new Notebook(home, profile);
        assertArrayEquals(pdf, Files.readAllBytes(cache()));
        assertTrue(SourceDesk.excerpt(book, paper, 1, home, profile).contains("1-1001"));
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf));
        String locator = "sha256:" + digest + "#page=1001";
        assertEquals(locator, SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, SECOND, 1001).orElseThrow());
        for (int page : new int[]{301, 1000, 1002}) {
            assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, SECOND, page).isEmpty());
        }
        book.saveDraft(paper, "Corrected", CORRECTED);
        assertEquals(1, SourceDesk.carryUnchanged(book, paper, 2, profile));
        assertEquals(locator, SourceDesk.matchQuote(book, paper, 2, profile, ALIAS, SECOND, 1001).orElseThrow());
        Files.write(cache(), original(1000));
        assertEquals(Availability.STALE, SourceDesk.probe(book, paper, 2, profile, ALIAS));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, ALIAS, FIRST, 1).isEmpty());
    }

    @Test void unstampedOfficialCopyRequiresItsOriginalReceiptAndSurvivesRestartAndCorrection() throws Exception {
        var download = PublicPreprintTest.unstampedDownload();
        book.saveDraft(paper, "Original", PINNED);
        assertFalse(SourceDesk.registerPublic(book, paper, 1, profile, ALIAS, VERSION, download.pdf()));
        assertFalse(SourceDesk.registerPublic(book, paper, 1, profile, ALIAS,
                PublicPreprint.verify(ORIGIN, PublicPreprintTest.stamped("2401.12345v1", FIRST))));
        assertTrue(eligible(1, ALIAS));
        assertTrue(SourceDesk.registerPublic(book, paper, 1, profile, ALIAS, download));
        assertArrayEquals(download.pdf(), Files.readAllBytes(cache()));
        book = new Notebook(home, profile);
        var locator = "sha256:" + SourceDesk.hash(download.pdf()) + "#page=1";
        assertEquals(locator, SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, SECOND, 1).orElseThrow());
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, FIRST, 1).isEmpty());
        assertFalse(SourceDesk.excerpt(book, paper, 1, home, profile).contains(FIRST));
        book.saveDraft(paper, "Corrected", CORRECTED);
        assertEquals(1, SourceDesk.carryUnchanged(book, paper, 2, profile));
        book = new Notebook(home, profile);
        assertEquals(locator, SourceDesk.matchQuote(book, paper, 2, profile, ALIAS, SECOND, 1).orElseThrow());
        Files.write(cache(), pdf);
        assertEquals(Availability.STALE, SourceDesk.probe(book, paper, 2, profile, ALIAS));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, ALIAS, SECOND, 1).isEmpty());
    }

    @Test void evenAChecksummedReceiptCannotBeMovedToAnotherVersionOrFile() throws Exception {
        var download = PublicPreprintTest.unstampedDownload();
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(SourceDesk.registerPublic(book, paper, 1, profile, ALIAS, download));
        Path index;
        try (var files = Files.list(profile.resolve("sources"))) {
            index = files.filter(file -> file.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        var mapper = new JsonMapper();
        byte[] original = Files.readAllBytes(index);
        for (String field : List.of("version", "pdfSha256", "abstractSha256", "title", "origin", "count")) {
            var root = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(original);
            var items = root.path("items");
            var source = (com.fasterxml.jackson.databind.node.ObjectNode) items.elements().next();
            var receipt = (com.fasterxml.jackson.databind.node.ObjectNode) source.path("receipt");
            assertEquals(VERSION, receipt.path("version").textValue());
            assertEquals(download.receipt().abstractSha256(), receipt.path("abstractSha256").textValue());
            switch (field) {
                case "version" -> receipt.put(field, "2401.12345v3");
                case "pdfSha256" -> receipt.put(field, SourceDesk.hash(pdf));
                case "origin", "count" -> source.remove(field);
                default -> receipt.remove(field);
            }
            root.put("checksum", SourceDesk.hash(mapper.writeValueAsBytes(items)));
            Files.write(index, mapper.writeValueAsBytes(root));
            book = new Notebook(home, profile);
            assertEquals(Availability.STALE, SourceDesk.probe(book, paper, 1, profile, ALIAS), field);
        }
    }

    @Test void noIndexOrPdfForUnverifiedBytesVersionOrBibliography() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        assertFalse(attach(1, ALIAS));
        assertFalse(SourceDesk.registerPublic(book, paper, 1, profile, ORIGIN, "2401.12345v1", pdf));
        for (var invalid : List.of(new byte[]{1, 2}, PublicPreprintTest.stamped(VERSION, ""),
                PublicPreprintTest.stamped("2401.12346v2", FIRST))) {
            assertFalse(SourceDesk.registerPublic(book, paper, 1, profile, ORIGIN, VERSION, invalid));
        }
        book.saveDraft(paper, "Repeat", BODY + "\n[2] " + ROW);
        assertFalse(attach(2, ORIGIN));
        book.saveDraft(paper, "Alias", BODY + "\n[2] Alternate. 2024. " + ALIAS);
        assertFalse(eligible(3, ORIGIN));
        assertFalse(attach(3, ALIAS));
        assertFalse(Files.exists(profile.resolve("sources")));
    }

    @Test void fiveDigitBibliographyNumbersAllowRegistrationAndCarryWhenRenumbered() throws IOException {
        book.saveDraft(paper, "Numbered", BODY.replace("[1]", "[10000]"));
        assertTrue(eligible(1, ORIGIN));
        assertTrue(attach(1, ORIGIN));
        book.saveDraft(paper, "Renumbered", BODY.replace("[1]", "[10001]"));
        assertEquals(1, SourceDesk.carryUnchanged(book, paper, 2, profile));
        assertEquals(Availability.READY, SourceDesk.probe(book, paper, 2, profile, ORIGIN));
        book.saveDraft(paper, "Invalid", BODY.replace("[1]", "[010001]"));
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 3, profile));
    }

    @Test void restoredIndexNeverReadsAnotherProfilesManagedCopyButKeepsManualPointers() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        String external = "https://example.org/manual";
        manual("S1", external, PublicPreprintTest.stamped("2401.12346v1", FIRST));
        assertTrue(attach(1, ORIGIN));
        Path original = cache();
        Path index;
        try (var files = Files.list(profile.resolve("sources"))) {
            index = files.filter(file -> file.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        var items = new JsonMapper().readTree(Files.readAllBytes(index)).path("items");
        String id = items.properties().stream().filter(entry -> !entry.getKey().equals("S1"))
                .findFirst().orElseThrow().getKey();
        assertEquals(original.getFileName().toString(), items.path(id).path("path").textValue());
        assertEquals(home.resolve("S1.pdf").toString(), items.path("S1").path("path").textValue());

        Path firstProfile = profile;
        profile = home.resolve("restored");
        Path dir = Files.createDirectories(profile.resolve("sources"));
        Files.copy(index, dir.resolve(index.getFileName()));
        book = new Notebook(home, profile);
        assertEquals(Availability.STALE, SourceDesk.probe(book, paper, 1, profile, ORIGIN));
        assertEquals(Availability.READY, SourceDesk.probe(book, paper, 1, profile, external));
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ORIGIN, SECOND).isEmpty());
        assertTrue(save("操作=定位\n编号=" + id + "\n关键词=cycles").contains("不可读"));
        assertTrue(eligible(1, ORIGIN));
        Path restored = dir.resolve(original.getFileName());
        Files.write(restored, PublicPreprintTest.stamped(VERSION, "Altered copy."));
        assertEquals(Availability.STALE, SourceDesk.probe(book, paper, 1, profile, ORIGIN));
        assertArrayEquals(pdf, Files.readAllBytes(original));
        Files.delete(restored);
        Files.move(original, restored);
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ORIGIN, SECOND).orElseThrow().endsWith("#page=2"));
        assertEquals(Availability.STALE, SourceDesk.probe(book, paper, 1, firstProfile, ORIGIN));
    }

    @Test void noWideningAfterManualRegistrationEvenWhenCarrySkipsTheNewEdition() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        manual("S1", ORIGIN, pdf);
        assertFalse(eligible(1, ORIGIN));
        assertFalse(attach(1, ORIGIN));
        assertThrows(SourceDesk.UnregisteredPage.class,
                () -> SourceDesk.matchQuote(book, paper, 1, profile, ORIGIN, SECOND, 2));
        book.saveDraft(paper, "Changed source label", BODY.replace(ORIGIN, ALIAS));
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 2, profile));
        book = new Notebook(home, profile);
        assertFalse(eligible(2, ALIAS));
        assertFalse(attach(2, ALIAS));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, ALIAS));
    }

    private void updateManaged(String fields) throws IOException {
        String id = SourceDesk.template(book, paper, 1, home, profile).lines()
                .filter(line -> line.contains(VERSION)).findFirst().orElseThrow().split(" ")[1];
        String edit = "操作=登记\n编号=" + id + "\n" + fields;
        String code = save(edit).lines().filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
        assertTrue(save(edit + "\n" + code).contains("已登记"));
    }

    @Test void narrowingTheManagedCopyByHandSurvivesCarryAndRestart() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        assertTrue(attach(1, ORIGIN));
        updateManaged("页码=1");
        book.saveDraft(paper, "Revised", BODY);
        assertEquals(1, SourceDesk.carryUnchanged(book, paper, 2, profile));
        book = new Notebook(home, profile);
        assertFalse(attach(2, ORIGIN));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, ORIGIN, FIRST).isPresent());
        assertThrows(SourceDesk.UnregisteredPage.class,
                () -> SourceDesk.matchQuote(book, paper, 2, profile, ORIGIN, SECOND, 2));
        assertArrayEquals(pdf, Files.readAllBytes(cache()));
    }

    @Test void correctedAuthorKeepsOnlyTheAuthorizedPagesOfTheSamePinnedCopy() throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        updateManaged("页码=1");
        String original = SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, FIRST).orElseThrow();
        book.saveDraft(paper, "Corrected", CORRECTED);
        assertEquals(1, SourceDesk.carryUnchanged(book, paper, 2, profile));
        book = new Notebook(home, profile);
        assertTrue(SourceDesk.template(book, paper, 2, home, profile).contains("Another."));
        assertEquals(original, SourceDesk.matchQuote(book, paper, 2, profile, ALIAS, FIRST).orElseThrow());
        assertThrows(SourceDesk.UnregisteredPage.class,
                () -> SourceDesk.matchQuote(book, paper, 2, profile, ALIAS, SECOND, 2));
        assertFalse(eligible(2, ALIAS));
        assertArrayEquals(pdf, Files.readAllBytes(cache()));
    }

    private void assertNoCarry(String corrected, String origin) throws IOException {
        book.saveDraft(paper, "Corrected", corrected);
        book = new Notebook(home, profile);
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 2, profile));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, origin));
        assertFalse(eligible(2, origin));
    }

    @Test void correctingAnUnversionedReferenceCannotPinItToAnEarlierDownload() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        assertTrue(attach(1, ORIGIN));
        assertNoCarry(CORRECTED.replace(ALIAS, ORIGIN), ORIGIN);
    }

    @ParameterizedTest
    @ValueSource(strings = {ORIGIN + "v2", "https://ARXIV.ORG/pdf/2401.12345v2.pdf",
            "https://arxiv.org/pdf/2401.12345v3.pdf", ALIAS + "\n[2] Other. " + ORIGIN})
    void correctionsMustKeepOneIdenticalUrlAndVersion(String replacement) throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        assertNoCarry(CORRECTED.replace(ALIAS, replacement), replacement.lines().findFirst().orElseThrow());
    }

    @Test void correctedDescriptionDoesNotCarryAManuallySelectedPdfEvenWithTheSameBytesAndUrl() throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        updateManaged("PDF=" + cache());
        assertNoCarry(CORRECTED, ALIAS);
    }

    @Test void correctingAnAuthorCannotResolveTwoRegistrationsOfTheSameBytes() throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        manual("S1", "https://example.org/other", pdf);
        assertNoCarry(CORRECTED, ALIAS);
    }

    @Test void confirmingNewFileBytesDoesNotVerifyTheirVersionStamp() throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        Files.write(cache(), PublicPreprintTest.stamped("2401.12345v3", FIRST));
        updateManaged("页码=1");
        assertEquals(Availability.READY, SourceDesk.probe(book, paper, 1, profile, ALIAS));
        assertNoCarry(CORRECTED, ALIAS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"页码=2", "版本=2401.12345v3\n页码=1", "题名=Manual"})
    void correctedDescriptionCannotOverrideThePlayersMetadataOrReadAnExcludedStamp(String edit) throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        updateManaged(edit);
        assertNoCarry(CORRECTED, ALIAS);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void conflictingAndRemovedAliasesBothPreventCarryingACorrection(boolean remove) throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        manual("S1", ORIGIN, PublicPreprintTest.stamped(VERSION, SECOND));
        if (remove) removeFirst();
        assertNoCarry(CORRECTED, ALIAS);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void correctedDescriptionNeedsBothTheOriginalIdentityAndDigest(boolean replace) throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        assertTrue(attach(1, ALIAS));
        Path saved = cache();
        var modified = Files.getLastModifiedTime(saved);
        if (replace) Files.move(saved, home.resolve("original.pdf"));
        else pdf[pdf.length - 1] ^= 1;
        Files.write(saved, pdf);
        Files.setLastModifiedTime(saved, modified);
        assertNoCarry(CORRECTED, ALIAS);
    }

    @Test void confirmedRemovalBlocksThisWorkAcrossAliasesEditionsAndRestartWithoutDeletingOtherEntries() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        manual("S1", "doi:10.48550/arXiv.2401.12345", pdf);
        manual("S2", "https://example.org/p", PublicPreprintTest.stamped("2401.12346v1", FIRST));
        removeFirst();
        assertArrayEquals(pdf, Files.readAllBytes(home.resolve("S1.pdf")));
        assertTrue(SourceDesk.report(book, paper, 1, home, profile).contains("S2"));
        assertFalse(eligible(1, ORIGIN));
        assertFalse(attach(1, ORIGIN));
        book.saveDraft(paper, "Different", "No references.");
        book.saveDraft(paper, "Restored", BODY.replace(ORIGIN, ALIAS));
        book = new Notebook(home, profile);
        assertFalse(eligible(3, ALIAS));
        assertFalse(attach(3, ALIAS));
    }

    @Test void unrelatedWorkIsAllowedAfterKnownRemovalButNotAfterAnUnidentifiedLegacyRemoval() throws IOException {
        String other = "https://arxiv.org/abs/2401.12346";
        book.saveDraft(paper, "Original", BODY + "\n[2] Paths. 2024. " + other);
        manual("S1", ORIGIN, pdf);
        removeFirst();
        assertFalse(eligible(1, ORIGIN));
        assertTrue(eligible(1, other));
        try (var files = Files.list(profile.resolve("sources"))) {
            Files.delete(files.filter(p -> p.toString().endsWith(".cleared")).findFirst().orElseThrow());
        }
        assertFalse(eligible(1, other));
    }

    @Test void existingFileOrManualIdentifierCannotBeReplacedByACacheEntry() throws Exception {
        book.saveDraft(paper, "Original", BODY);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((paper + "\n2401.12345").getBytes(UTF_8)));
        Path dir = Files.createDirectories(profile.resolve("sources"));
        Path conflict = Files.writeString(dir.resolve("public-" + hash + ".pdf"), "manual");
        assertFalse(attach(1, ORIGIN));
        assertEquals("manual", Files.readString(conflict));
        Files.delete(conflict);
        String id = "P" + hash.substring(0, 15);
        manual(id, "https://example.org/p", PublicPreprintTest.stamped("2401.12346v1", SECOND));
        assertFalse(eligible(1, ORIGIN));
        assertFalse(attach(1, ORIGIN));
        assertTrue(SourceDesk.template(book, paper, 1, home, profile).contains(id + " · Manual"));
        assertFalse(Files.exists(conflict));
    }

    @Test void staleCacheIsReplacedOnlyByAVerifiedCopyAndRetainsItsPreviousRecordAndBytes() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        assertTrue(attach(1, ORIGIN));
        Path saved = cache();
        var replacement = PublicPreprintTest.stamped(VERSION, "Different contents.");
        Files.write(saved, replacement);
        assertEquals(Availability.STALE, SourceDesk.probe(book, paper, 1, profile, ORIGIN));
        assertTrue(eligible(1, ORIGIN));
        assertFalse(SourceDesk.registerPublic(book, paper, 1, profile, ORIGIN, VERSION,
                PublicPreprintTest.stamped("2401.12346v2", "Another paper.")));
        assertTrue(attach(1, ORIGIN));
        assertFalse(eligible(1, ORIGIN));
        book = new Notebook(home, profile);
        assertTrue(SourceDesk.template(book, paper, 1, home, profile).contains("已失效，保留旧版记录"));
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ORIGIN, SECOND).isPresent());
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ORIGIN, "Different contents.").isEmpty());
        assertFalse(SourceDesk.needsReview(SourceDesk.excerpt(book, paper, 1, home, profile)));
        book.saveDraft(paper, "Revised", BODY);
        assertEquals(1, SourceDesk.carryUnchanged(book, paper, 2, profile));
        assertFalse(attach(2, ORIGIN));
        assertArrayEquals(replacement, Files.readAllBytes(saved));
    }

    @Test void missingOriginalOnPreviousEditionPreservesThePlayersNarrowerRange() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        manual("S1", ORIGIN, pdf);
        Files.delete(home.resolve("S1.pdf"));
        book.saveDraft(paper, "Revised", BODY);
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 2, profile));
        assertTrue(eligible(2, ORIGIN));
        assertTrue(attach(2, ORIGIN));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, ORIGIN, FIRST, 1).isPresent());
        assertThrows(SourceDesk.UnregisteredPage.class,
                () -> SourceDesk.matchQuote(book, paper, 2, profile, ORIGIN, SECOND, 2));
        assertFalse(Files.exists(home.resolve("S1.pdf")));
    }

    @Test void workspaceStampRegistersThisPaperOnlyAndWithdrawalSurvivesRestartAndRevisions() throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        Path workspace = Files.createDirectories(book.store().open(paper).directory().resolve("private/workspace/sources"));
        Files.write(workspace.resolve("source.pdf"), pdf);
        Files.writeString(workspace.resolve("source.pdf.url"), ALIAS + "\n");
        Files.writeString(workspace.resolve("broken.pdf"), "Incomplete download");
        var other = book.start(book.topics().add("Other", "Another question").id(), "stable").id();
        book.saveDraft(other, "Other", PINNED);
        assertEquals(0, SourceDesk.collectWorkspace(book, other, 1, profile));
        assertEquals(1, SourceDesk.collectWorkspace(book, paper, 1, profile));
        assertEquals(0, SourceDesk.collectWorkspace(book, paper, 1, profile));
        assertArrayEquals(pdf, Files.readAllBytes(cache()));
        assertEquals("sha256:" + SourceDesk.hash(pdf) + "#page=2",
                SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, SECOND).orElseThrow());
        String id = SourceDesk.template(book, paper, 1, home, profile).lines()
                .filter(line -> line.contains(ALIAS)).findFirst().orElseThrow().split(" ")[1];
        String remove = "操作=移除\n编号=" + id;
        String code = save(remove).lines().filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
        assertTrue(save(remove + "\n" + code).contains("已移除"));
        Files.delete(workspace.resolve("source.pdf.url"));
        book.saveDraft(paper, "Revised", BODY);
        book = new Notebook(home, profile);
        assertEquals(0, SourceDesk.collectWorkspace(book, paper, 2, profile));
        assertFalse(eligible(2, ORIGIN));
        assertFalse(SourceDesk.canRegisterPublic(book, paper, 2, profile, ORIGIN, "https://example.org/trees.pdf"));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, ORIGIN));
    }

    @Test void aWorkspaceUrlAloneCannotProveAnUnrelatedOrUnverifiedPdf() throws IOException {
        book.saveDraft(paper, "Original", PINNED);
        Path folder = Files.createDirectories(book.store().open(paper).directory().resolve("private/workspace"));
        byte[] unrelated = PublicPreprintTest.stamped("2401.12346v2", "Another paper about paths.");
        Files.write(folder.resolve("other.pdf"), unrelated);
        Files.writeString(folder.resolve("other.pdf.url"), ALIAS);
        Files.write(folder.resolve("unknown.pdf"), PublicPreprintTest.stamped("2401.12347v1", FIRST));
        Files.writeString(folder.resolve("unknown.pdf.url"), "https://example.org/x?token=private");
        Path linked = Files.write(home.resolve("private.pdf"), pdf);
        Files.createLink(folder.resolve("hardlink.pdf"), linked);
        assertEquals(2, SourceDesk.collectWorkspace(book, paper, 1, profile));
        assertEquals(0, SourceDesk.collectWorkspace(book, paper, 1, profile));
        String template = SourceDesk.template(book, paper, 1, home, profile);
        assertTrue(template.contains("出处待核，仅供阅读"));
        assertTrue(template.contains("出处未知"));
        assertTrue(template.contains(ALIAS));
        assertTrue(template.contains(SourceDesk.hash(unrelated)));
        assertFalse(template.contains("token="));
        assertFalse(template.contains("other.pdf"));
        String id = "W" + SourceDesk.hash(unrelated).substring(0, 15);
        assertTrue(save("操作=定位\n编号=" + id + "\n关键词=paths").contains("匹配 PDF 第 1 页"));
        assertTrue(save("操作=登记\n编号=" + id + "\n页码=1").contains("仅供查阅"));
        assertTrue(SourceDesk.excerpt(book, paper, 1, home, profile).isEmpty());
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 1, profile, ALIAS));
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, "Another paper").isEmpty());
        assertTrue(eligible(1, ALIAS));
        assertTrue(attach(1, ALIAS));
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, FIRST).isPresent());
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, ALIAS, "Another paper").isEmpty());
    }

    @Test void authorSuggestedAlternateMustIdentifyTheWorkAndWithdrawalBlocksBothEndpoints() throws IOException {
        String doi = "https://doi.org/10.1234/trees";
        book.saveDraft(paper, "Original", BODY.replace(ORIGIN, doi));
        assertTrue(SourceDesk.canRegisterPublic(book, paper, 1, profile, doi, ALIAS));
        for (String text : List.of(FIRST, "doi:10.1234/trees-erratum", "Abstract\nWe cite 10.1234/trees",
                "doi:10.1234/trees\n10.1234/conflict")) {
            var other = PublicPreprint.verify(ALIAS, PublicPreprintTest.stamped(VERSION, text));
            assertFalse(SourceDesk.registerPublic(book, paper, 1, profile, doi, ALIAS, other), text);
        }
        byte[] copy = PublicPreprintTest.stamped(VERSION, "doi:10.1234/Trees\n" + FIRST);
        assertTrue(SourceDesk.registerPublic(book, paper, 1, profile, doi, ALIAS, PublicPreprint.verify(ALIAS, copy)));
        book = new Notebook(home, profile);
        assertTrue(SourceDesk.matchQuote(book, paper, 1, profile, doi, FIRST).isPresent());
        String display = SourceDesk.template(book, paper, 1, home, profile);
        assertTrue(display.contains("副本 " + ALIAS));
        String id = display.lines().filter(line -> line.contains(doi)).findFirst().orElseThrow().split(" ")[1];
        String remove = "操作=移除\n编号=" + id;
        String code = save(remove).lines().filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
        assertTrue(save(remove + "\n" + code).contains("已移除"));
        book.saveDraft(paper, "Revised", BODY);
        assertFalse(eligible(2, ORIGIN));
    }

    @Test void cancellationAndAnUnsafeProfileCannotLeaveACopyBehind() throws IOException {
        book.saveDraft(paper, "Original", BODY);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> attach(1, ORIGIN));
        } finally {
            Thread.interrupted();
        }
        Path paperRoot = book.store().open(paper).directory();
        assertFalse(SourceDesk.registerPublic(book, paper, 1, paperRoot, ORIGIN, VERSION, pdf));
        assertFalse(Files.exists(paperRoot.resolve("sources")));
        assertFalse(Files.exists(profile.resolve("sources")));
    }
}
