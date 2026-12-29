package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ZoteroEdgeTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String FORM = "库=个人\n分类键=ABC23456\n检索=Counting\n页码=";
    @TempDir Path profile;

    private static ObjectNode article(int id, int version) {
        String key = "KEY" + (10000 + id);
        var item = JSON.createObjectNode().put("key", key).put("version", version);
        item.putObject("library").put("type", "user").put("id", 0);
        item.putObject("data").put("key", key).put("version", version)
                .put("itemType", "journalArticle").put("title", "Counting " + id)
                .put("DOI", "10.1234/item" + id).putArray("collections").add("ABC23456");
        return item;
    }

    private String save(String page) throws IOException {
        return BibDesk.save(null, "", 0, profile, profile, page);
    }

    @Test void longResolverLinkSurvivesPreviewImportAndReopeningAsACanonicalDoi() throws Exception {
        String doi = "10.1234/" + "part-".repeat(900) + "final";
        var item = article(1, 1);
        item.withObject("data").put("DOI", "https://doi.org/" + doi).put("url", "file:///private");
        String preview = ZoteroMetadata.render(JSON.createArrayNode().add(item), "", "ABC23456", "", 1);
        assertFalse(preview.contains("private"));
        assertTrue(save(preview).contains("新增 1 条"));
        var stored = new LocalLibrary(profile).read().values().iterator().next();
        assertEquals(doi, stored.fields().get("doi"));
        assertEquals(List.of(stored), new BibText(stored.bib()).parse());
    }

    @Test void overlappingPagesAndAnUnchangedNewVersionKeepTheOriginalCitation() throws Exception {
        var first = JSON.createArrayNode();
        for (int i = 0; i < 10; i++) first.add(article(i, 1));
        var copy = article(10, 2);
        copy.withObject("data").put("DOI", "https://doi.org/10.1234/ITEM9");
        var second = JSON.createArrayNode().add(article(9, 2)).add(copy);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/", exchange -> {
            try (exchange) {
                String query = exchange.getRequestURI().getRawQuery();
                String body = query == null ? "{}" : query.endsWith("&limit=10&start=0") ? first.toString()
                        : query.endsWith("&limit=10&start=10") ? second.toString() : "[]";
                byte[] bytes = body.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Zotero-API-Version", "3");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String page = ZoteroBridge.preview(FORM + "1", port);
            String original = new BibText(page).parse().getLast().key();
            assertTrue(save(page).contains("新增 10 条"));
            var file = profile.resolve("bibdesk/library.bib");
            byte[] before = Files.readAllBytes(file);
            String next = ZoteroBridge.preview(FORM + "2", port);
            assertTrue(next.contains("第 2 页"));
            assertTrue(next.contains("本机条目版本 2"));
            assertEquals(original, new BibText(next).parse().getFirst().key());
            String report = save(next);
            assertTrue(report.contains("新增 0 条，重复 2 条"), report);
            assertTrue(report.contains("沿用 \\cite{" + original + "}"), report);
            assertThrows(ZoteroBridge.Notice.class, () -> ZoteroBridge.preview(FORM + "3", port));
            assertArrayEquals(before, Files.readAllBytes(file));
        } finally {
            server.stop(0);
        }
    }

    @Test void changedMetadataForTheSameKeyRejectsTheWholeLaterPage() throws Exception {
        var first = JSON.createArrayNode().add(article(1, 1));
        save(ZoteroMetadata.render(first, "", "ABC23456", "", 1));
        var file = profile.resolve("bibdesk/library.bib");
        byte[] before = Files.readAllBytes(file);
        var update = article(1, 2);
        update.withObject("data").put("title", "Revised counting");
        var next = JSON.createArrayNode().add(article(2, 1)).add(update);
        String feedback = save(ZoteroMetadata.render(next, "", "ABC23456", "", 2));
        assertTrue(feedback.contains("引用键冲突"), feedback);
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void unusableTitlesAndMalformedDoisNeverBecomeRecordsOrDuplicates() throws Exception {
        var bad = JSON.createArrayNode();
        for (int i = 0; i < 5; i++) bad.add(article(i, 1));
        bad.get(0).withObject("data").putNull("title");
        bad.get(1).withObject("data").put("title", " \u00a0\u202f ");
        bad.get(2).withObject("data").put("title", false);
        bad.get(3).withObject("data").put("title", 0);
        bad.get(4).withObject("data").putArray("DOI").add("10.1234/item9");
        assertThrows(ZoteroBridge.Notice.class, () -> ZoteroMetadata.render(bad, "", "ABC23456", "", 1));
        var valid = article(9, 1);
        valid.withObject("data").put("title", "1984");
        String preview = ZoteroMetadata.render(bad.add(valid), "", "ABC23456", "", 1);
        assertTrue(preview.contains("跳过 5 条"));
        assertTrue(save(preview).contains("新增 1 条"));
        var works = new LocalLibrary(profile).read().values();
        assertEquals(List.of("1984"), works.stream().map(work -> work.fields().get("title")).toList());
    }

    @Test void malformedCreatorDataCannotBecomeANameOrSilentlyLoseAnAuthor() throws Exception {
        var creators = JSON.readTree("""
                [
                  [{"creatorType":"author","name":false}],
                  [{"creatorType":"author","lastName":0,"firstName":"Ming"}],
                  [{"creatorType":"author","lastName":"Lin","firstName":17}],
                  [{"creatorType":"author","lastName":"Lin","firstName":[]}],
                  [{"creatorType":"editor","name":"\u00a0\u202f"}],
                  [{"creatorType":"author","name":"Valid"},{"creatorType":"author","lastName":" "}],
                  {"creatorType":"author","name":"Wrong shape"},
                  [false]
                ]
                """);
        var page = JSON.createArrayNode();
        for (var invalid : creators) {
            var item = article(page.size(), 1);
            item.withObject("data").set("creators", invalid);
            page.add(item);
        }
        assertThrows(ZoteroBridge.Notice.class, () -> ZoteroMetadata.render(page, "", "ABC23456", "", 1));
        String preview = ZoteroMetadata.render(page.add(article(9, 1)), "", "ABC23456", "", 1);
        assertTrue(preview.contains("跳过 8 条"));
        assertTrue(save(preview).contains("新增 1 条"));
        assertFalse(new LocalLibrary(profile).read().firstEntry().getValue().fields().containsKey("author"));
    }

    @Test void sameNameAuthorsKeepTheirOrderAndDistinctCoauthorsPreventMergingWithoutADoi() throws Exception {
        var page = JSON.createArrayNode();
        for (int i = 0; i < 3; i++) {
            var item = article(i, 1);
            var data = item.withObject("data").put("title", "Counting");
            data.remove("DOI");
            var creators = data.putArray("creators");
            creators.addObject().put("creatorType", "author").put("name", "林心");
            creators.addObject().put("creatorType", "author").put("name", i == 1 ? "林星" : "林心");
            creators.addObject().put("creatorType", "editor").put("name", "Counting Society");
            creators.addObject().put("creatorType", "author").put("lastName", "Lee").put("firstName", "Sue");
            creators.addObject().put("creatorType", "author").put("name", "\u00a0")
                    .put("lastName", "Lee").put("firstName", i == 2 ? "Sam" : "Sue");
            page.add(item);
        }
        String preview = ZoteroMetadata.render(page, "", "ABC23456", "", 1);
        assertTrue(save(preview).contains("新增 3 条"));
        var works = new LocalLibrary(profile).read().values();
        assertEquals(List.of("林心 and 林心 and Lee, Sue and Lee, Sue", "林心 and 林星 and Lee, Sue and Lee, Sue",
                "林心 and 林心 and Lee, Sue and Lee, Sam"), works.stream().map(w -> w.fields().get("author")).toList());
        assertTrue(works.stream().allMatch(w -> "Counting Society".equals(w.fields().get("editor"))));
    }
}
