package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk.Availability;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.SSLSession;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static com.xenoamess.cyan_potion.laevateinn.sources.DmtcsArticleTest.*;
import static org.junit.jupiter.api.Assertions.*;

class DmtcsSourceTest {
    static final String TITLE = "Paths in finite trees";
    private static final String QUOTE = "Every tree has a unique path between any two distinct vertices.";
    private static final String LINK = "https://doi.org/" + DOI;
    private static final String FRENCH = "https://dmtcs.episciences.org/fr/articles/3543/download";
    private static final String BODY = "See [1].\n# References\n[1] Example. " + TITLE + ". 2025. ";
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String paper;

    private record Reply(HttpRequest request, URI uri, int statusCode, HttpHeaders headers, byte[] body)
            implements HttpResponse<byte[]> {
        @Override public Optional<HttpResponse<byte[]>> previousResponse() { return Optional.empty(); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
    }

    static CompletableFuture<HttpResponse<byte[]>> response(HttpRequest request, URI uri, int statusCode,
                                                            HttpHeaders headers, byte[] body) {
        return CompletableFuture.completedFuture(new Reply(request, uri, statusCode, headers, body));
    }

    static CompletableFuture<HttpResponse<byte[]>> response(HttpRequest request, String contentType, byte[] body) {
        var headers = HttpHeaders.of(Map.of("Content-Type", List.of(contentType)), (_, _) -> true);
        return response(request, request.uri(), 200, headers, body);
    }

    static PublicPreprint download(String origin) throws IOException, InterruptedException {
        byte[] record = metadata(TITLE);
        byte[] article = DmtcsPdfTest.article(TITLE);
        var requests = new ArrayList<String>();
        var result = PublicPreprint.fetch(origin, () -> true, (request, _) -> {
            requests.add(request.uri().toString());
            return switch (request.uri().toString()) {
                case JSON -> response(request, "application/json", record);
                case PDF -> response(request, "application/pdf", article);
                default -> fail("Unexpected additional request");
            };
        }, Duration.ofSeconds(1)).orElseThrow();
        assertEquals(List.of(JSON, PDF), requests);
        assertEquals(VERSION, result.version());
        assertArrayEquals(article, result.pdf());
        assertNotNull(result.receipt());
        assertEquals(SourceDesk.hash(record), result.receipt().abstractSha256());
        return result;
    }

    @BeforeEach void create() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        paper = book.start(book.topics().add("Trees", "A question about trees").id(), "stable").id();
    }

    private boolean eligible(int edition, String origin) throws IOException {
        return SourceDesk.canRegisterPublic(book, paper, edition, profile, origin);
    }

    private boolean attach(int edition, String origin, PublicPreprint file) throws IOException {
        return SourceDesk.registerPublic(book, paper, edition, profile, origin, file);
    }

    private Path cache() throws IOException {
        try (var files = Files.list(profile.resolve("sources"))) {
            var copies = files.filter(path -> path.toString().endsWith(".pdf")).toList();
            assertEquals(1, copies.size());
            return copies.getFirst();
        }
    }

    @ParameterizedTest @ValueSource(strings = {ARTICLE, LINK})
    void onlyTheOfficialReceiptCanRegisterTheCopyAndFollowARenumberedReference(String origin) throws Exception {
        book.saveDraft(paper, "Original", BODY + origin);
        assertTrue(eligible(1, origin));
        var file = download(origin);
        assertFalse(SourceDesk.registerPublic(book, paper, 1, profile, origin, VERSION, file.pdf()));
        assertFalse(PublicPreprint.verifyCached(origin, VERSION, 1, file.pdf(), null));
        assertTrue(PublicPreprint.verifyCached(origin, VERSION, 1, file.pdf(), file.receipt()));
        assertFalse(Files.exists(profile.resolve("sources")));
        assertTrue(attach(1, origin, file));
        assertFalse(eligible(1, origin));
        assertFalse(attach(1, origin, file));

        book = new Notebook(home, profile);
        assertArrayEquals(file.pdf(), Files.readAllBytes(cache()));
        var details = SourceDesk.template(book, paper, 1, home, profile);
        assertTrue(details.contains(origin) && details.contains(VERSION));
        var excerpt = SourceDesk.excerpt(book, paper, 1, home, profile);
        assertTrue(excerpt.contains("第 1 页"));
        for (String omitted : List.of(origin, VERSION, TITLE, QUOTE, profile.toString())) {
            assertFalse(excerpt.contains(omitted));
        }
        String locator = "sha256:" + SourceDesk.hash(file.pdf()) + "#page=1";
        assertEquals(locator, SourceDesk.matchQuote(book, paper, 1, profile, origin, QUOTE, 1).orElseThrow());

        book.saveDraft(paper, "Revised", BODY.replace("[1]", "[2]") + origin);
        assertEquals(1, SourceDesk.carryUnchanged(book, paper, 2, profile));
        book = new Notebook(home, profile);
        assertEquals(locator, SourceDesk.matchQuote(book, paper, 2, profile, origin, QUOTE, 1).orElseThrow());
        Files.write(cache(), DmtcsPdfTest.article("A different paper"));
        assertEquals(Availability.STALE, SourceDesk.probe(book, paper, 2, profile, origin));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, origin, QUOTE, 1).isEmpty());
    }

    @ParameterizedTest @ValueSource(strings = {PDF, FRENCH, LINK})
    void twoAliasesInOneBibliographyCannotChooseAnOriginal(String alias) throws Exception {
        book.saveDraft(paper, "Duplicate", BODY + ARTICLE + "\n[2] Other. 2025. " + alias);
        var file = download(ARTICLE);
        for (String origin : List.of(ARTICLE, alias)) {
            assertFalse(eligible(1, origin));
            assertFalse(attach(1, origin, file));
        }
        assertFalse(Files.exists(profile.resolve("sources")));
    }

    @Test void aLateDownloadCannotAttachToAnOldEditionOrAnotherArticle() throws Exception {
        book.saveDraft(paper, "Original", BODY + ARTICLE);
        assertTrue(eligible(1, ARTICLE));
        var file = download(ARTICLE);
        String other = ARTICLE.replace("3543", "3544");
        book.saveDraft(paper, "Another work", BODY + other);
        assertFalse(attach(1, ARTICLE, file));
        assertFalse(attach(2, ARTICLE, file));
        assertTrue(eligible(2, other));
        assertFalse(attach(2, other, file));
        assertFalse(Files.exists(profile.resolve("sources")));
    }

    @ParameterizedTest @ValueSource(strings = {ARTICLE, LINK})
    void changingTheDescriptionOrLinkCannotSilentlyReuseTheDeposit(String revised) throws Exception {
        book.saveDraft(paper, "Original", BODY + ARTICLE);
        var file = download(ARTICLE);
        assertTrue(attach(1, ARTICLE, file));
        String body = revised.equals(ARTICLE) ? BODY.replace("Example.", "Another.") : BODY;
        book.saveDraft(paper, "Corrected", body + revised);
        book = new Notebook(home, profile);
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 2, profile));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, revised));
        assertFalse(eligible(2, revised));
        assertFalse(attach(2, revised, file));
        assertArrayEquals(file.pdf(), Files.readAllBytes(cache()));
    }

    @Test void aRemovedManualDoiStillVetoesOtherLinksAfterDeletingAndRestoringTheBibliography() throws Exception {
        book.saveDraft(paper, "Original", BODY + ARTICLE);
        var file = download(ARTICLE);
        var local = Files.write(home.resolve("manual.pdf"), DmtcsPdfTest.article("Local notes"));
        String manual = "操作=登记\n编号=S1\n题名=Manual\n来源=doi:" + DOI + "\n版本=local\n页码=1\nPDF=" + local;
        assertTrue(SourceDesk.save(book, paper, 1, home, profile, manual).contains("已登记 S1"));
        assertFalse(eligible(1, ARTICLE));
        assertFalse(attach(1, ARTICLE, file));
        String remove = "操作=移除\n编号=S1";
        String code = SourceDesk.save(book, paper, 1, home, profile, remove).lines()
                .filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
        assertTrue(SourceDesk.save(book, paper, 1, home, profile, remove + "\n" + code).contains("已移除 S1"));
        assertTrue(Files.exists(local));
        assertFalse(eligible(1, ARTICLE));

        book.saveDraft(paper, "No sources", "No references.");
        String other = ARTICLE.replace("3543", "3544");
        book.saveDraft(paper, "Restored", BODY + FRENCH + "\n[2] Another. 2025. " + other);
        book = new Notebook(home, profile);
        assertTrue(eligible(3, other));
        assertFalse(eligible(3, FRENCH));
        assertFalse(attach(3, FRENCH, file));
    }
}
