package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic loopback service only. Never calls the default Zotero port. */
class ZoteroBridgeTest {
    private static final String PERSONAL = "库=个人\n分类键=ABC23456\n检索=Tree & 林+1\n页码=1";
    private static final String ARTICLE = """
            {"key":"AAAABBBB","version":12,"library":{"id":0,"type":"user","name":"PRIVATE user"},
             "data":{"key":"AAAABBBB","version":12,"collections":["ABC23456"],"itemType":"journalArticle",
                "title":"Tree counting","date":"2020-02-29","publicationTitle":"Synthetic Journal",
                "DOI":"https://doi.org/10.1234/Test","volume":"3","issue":"2","pages":"6–8",
                "creators":[{"creatorType":"author","lastName":"Lee","firstName":"Sue"},
                            {"creatorType":"author","name":"Example Society"},{"creatorType":"reviewer","name":"PRIVATE"}],
                "abstractNote":"PRIVATE abstract","notes":["PRIVATE note"],"extra":"PRIVATE custom field",
                "url":"file:///PRIVATE","tags":[{"tag":"PRIVATE"}],"path":"C:/PRIVATE"},
             "links":{"attachment":{"href":"file:///PRIVATE"}}}
            """;
    private static final String BOOK = """
            {"key":"CCCCDDDD","version":0,"library":{"id":0,"type":"user"},
             "data":{"key":"CCCCDDDD","version":0,"collections":["ABC23456"],"itemType":"book",
                "title":"Synthetic book","date":"2026","publisher":"Demo Press",
                "creators":[{"creatorType":"editor","lastName":"Editor"}]}}
            """;
    @TempDir Path profile;
    private HttpServer service;
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<String> bindings = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String serverId = "privateInstance";
    private volatile String pageId = serverId;
    private volatile String version = "3";
    private volatile String body = "[" + ARTICLE + "," + BOOK + "]";

    @BeforeEach void start() throws IOException {
        service = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        service.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                boolean root = path.equals("/api/");
                var request = exchange.getRequestHeaders();
                calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                bindings.add(request.getFirst("Zotero-API-Version") + ":" + request.getFirst("Zotero-Server-ID"));
                int code = root ? 200 : status;
                if (request.containsKey("Authorization") || request.containsKey("Zotero-API-Key")
                        || request.containsKey("Cookie") || exchange.getRequestBody().read() != -1) code = 400;
                var response = exchange.getResponseHeaders();
                response.set("Zotero-API-Version", version);
                String sid = root ? serverId : pageId;
                if (!sid.isEmpty()) response.set("Zotero-Server-ID", sid);
                if (code == 302) response.set("Location", "/PRIVATE");
                byte[] bytes = (root ? "{}" : body).getBytes(UTF_8);
                exchange.sendResponseHeaders(code, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        service.start();
    }

    @AfterEach void stop() {
        service.stop(0);
    }

    private String preview(String form) throws IOException, InterruptedException {
        return ZoteroBridge.preview(form, service.getAddress().getPort());
    }

    private String save(String form) throws IOException {
        return BibDesk.save(null, "unused", 0, profile, profile, form);
    }

    private ZoteroBridge.Notice rejected(String form) {
        var error = assertThrows(ZoteroBridge.Notice.class, () -> preview(form));
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains("PRIVATE"));
        assertFalse(error.getMessage().contains("Tree"));
        assertFalse(error.getMessage().contains("privateInstance"));
        return error;
    }

    @Test void oneScopedReadGivesEditableEntriesAndOnlyTheSecondActionWritesTheSelectedItem() throws Exception {
        String form = ZoteroBridge.template().replace("库=\n", "库=个人\n")
                .replace("分类键=\n", "分类键=ABC23456\n").replace("检索=\n", "检索=Tree & 林+1\n");
        assertTrue(calls.isEmpty());
        String preview = preview(form);
        assertEquals(2, calls.size());
        assertEquals("GET /api/", calls.getFirst());
        String query = calls.getLast();
        assertTrue(query.startsWith("GET /api/users/0/collections/ABC23456/items/top?"));
        assertTrue(query.contains("qmode=titleCreatorYear&q=Tree%20%26%20%E6%9E%97%2B1&limit=10&start=0"), query);
        assertTrue(URLDecoder.decode(query, UTF_8).contains("journalArticle"));
        assertFalse(query.contains("key="));
        assertEquals(List.of("3:null", "3:privateInstance"), bindings);
        assertFalse(Files.exists(profile.resolve("bibdesk")));
        assertTrue(preview.contains("本机条目版本 12"));
        assertTrue(preview.contains("Lee, Sue and Example Society"));
        assertTrue(preview.contains("journal = {Synthetic Journal}"));
        assertTrue(preview.contains("year = {2020}"));
        assertTrue(preview.contains("doi = {10.1234/test}"));
        assertTrue(preview.contains("editor = {Editor}"));
        for (String restricted : List.of("privateInstance", "PRIVATE", "AAAABBBB", "ABC23456", "file:", "Tree & 林"))
            assertFalse(preview.contains(restricted));
        var works = new BibText(preview).parse();
        assertEquals(2, works.size());
        String selected = preview.replace(works.getFirst().bib(), "");
        assertTrue(save(selected).contains("新增 1 条"));
        assertEquals(List.of(works.getLast()), List.copyOf(new LocalLibrary(profile).read().values()));
        assertTrue(save(preview).contains("新增 1 条，重复 1 条"));
        assertTrue(save(preview).contains("新增 0 条，重复 2 条"));
        assertTrue(save("引用=" + works.getFirst().key()).contains("\\cite{" + works.getFirst().key() + "}"));
        assertEquals(2, calls.size());
    }

    @Test void olderServiceAndExplicitGroupUseDistinctKeysWithoutRetainingLibraryIds() throws Exception {
        serverId = pageId = "";
        body = "[" + BOOK + "]";
        String personal = preview(PERSONAL);
        body = body.replace("\"id\":0,\"type\":\"user\"", "\"id\":2751,\"type\":\"group\"");
        String group = preview(PERSONAL.replace("个人", "群组2751").replace("页码=1", "页码=2"));
        assertTrue(calls.getLast().startsWith("GET /api/groups/2751/collections/ABC23456/items/top?"));
        assertTrue(calls.getLast().endsWith("&start=10"));
        assertEquals("3:null", bindings.getLast());
        assertNotEquals(new BibText(personal).parse().getFirst().key(), new BibText(group).parse().getFirst().key());
        assertTrue(save(personal).contains("新增 1"));
        assertTrue(save(group).contains("新增 0"));
    }

    @Test void invalidSelectionCannotContactAnyService() {
        for (String bad : List.of(ZoteroBridge.template(), PERSONAL.replace("ABC23456", "../items"),
                PERSONAL + "\nAPI-Key=PRIVATE", PERSONAL + "\n库=个人", PERSONAL.replace("库=个人", "库=全部"),
                PERSONAL.replace("Tree & 林+1", " "), PERSONAL.replace("Tree & 林+1", "http://PRIVATE/"),
                PERSONAL.replace("页码=1", "页码=0"), PERSONAL.replace("个人", "群组0"))) {
            rejected(bad);
        }
        assertTrue(calls.isEmpty());
    }

    @Test void serviceDisabledRedirectedReplacedOrUnrecognizedNeverImports() {
        body = "PRIVATE";
        status = 403;
        assertTrue(rejected(PERSONAL).getMessage().contains("高级设置"));
        status = 302;
        rejected(PERSONAL);
        assertEquals(4, calls.size());
        status = 412;
        assertTrue(rejected(PERSONAL).getMessage().contains("切换"));
        status = 200;
        pageId = "PRIVATE";
        assertTrue(rejected(PERSONAL).getMessage().contains("切换"));
        version = "4";
        rejected(PERSONAL);
        assertEquals(9, calls.size());
        assertFalse(Files.exists(profile.resolve("bibdesk")));
    }

    @Test void itemsOutsideTheScopeOrMalformedVersionsCannotBeMixedWithValidOnes() {
        for (String bad : List.of(BOOK.replace("ABC23456", "ZZZZZZZZ"), BOOK.replace("\"user\"", "\"group\""),
                BOOK.replaceFirst("\"version\":0", "\"version\":1"), ARTICLE)) {
            body = "[" + ARTICLE + "," + bad + "]";
            rejected(PERSONAL);
        }
        for (String bad : List.of("[]", "PRIVATE", "[{}] trailing", "[" + BOOK.replace("\"title\":",
                "\"title\":\"PRIVATE\",\"title\":") + "]", "[\"" + "X".repeat(1024 * 1024) + "\"]")) {
            body = bad;
            rejected(PERSONAL);
        }
        assertFalse(Files.exists(profile.resolve("bibdesk")));
    }

    @Test void standaloneNotesChildrenAndUnsafeTextAreSkippedBeforeThePlayerSeesThem() throws Exception {
        body = "[" + ARTICLE + ","
                + BOOK.replace("\"book\"", "\"note\"").replace("Synthetic book", "PRIVATE note") + ","
                + BOOK.replace("\"book\"", "\"attachment\"") + ","
                + BOOK.replace("\"title\":", "\"parentItem\":\"AAAA1234\",\"title\":") + ","
                + BOOK.replace("Synthetic book", "PRIVATE } } @book{Other,title={fake") + ","
                + BOOK.replace("CCCCDDDD", "QQQQBBBB").replace("Synthetic book", "/home/PRIVATE/data") + ","
                + BOOK.replace("CCCCDDDD", "QQQQCCCC").replace("Synthetic book", "\\\\input{PRIVATE}") + "]";
        String page = preview(PERSONAL);
        assertFalse(page.contains("PRIVATE"));
        assertTrue(page.contains("跳过 6 条"));
        assertEquals(1, new BibText(page).parse().size());
    }
}
