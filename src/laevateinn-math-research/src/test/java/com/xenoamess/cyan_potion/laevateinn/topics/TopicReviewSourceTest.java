package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TopicReviewSourceTest {
    private static final JsonMapper JSON = new JsonMapper();

    @Test void malformedAuthoritiesAndEmptyLocatorsDoNotCountInEitherField() {
        for (String invalid : List.of("未查明", "https:///paper", "https://:443/paper", "https://?#/paper",
                "https://.../...", "https://example.org:0/paper", "https://example.org:-1/paper",
                "https://example.org:XYZ/paper", "https://example.org:65536/paper", "https://example.org:/paper",
                "https://example.org/", "https://example.org/...", "https://example.org/待填",
                "https://example.org/—", "https://example.org/。", "https://example.org/\u00a0第 2 节",
                "https://example.org。见附录/第二节", "https://example.org/%zz", "https://example.org/%20",
                "https://example.org/#", "https://example.org/?")) {
            assertFalse(hasSource(invalid, "第 2 节"), invalid);
            assertFalse(hasSource("未知", "见前作（" + invalid + "），第 2 节"), invalid);
        }
    }

    @Test void publishedLinksRemainUsableInCitationsAndLongEvidence() {
        for (String valid : List.of("[论文](https://doi.org/10.1000/test(2))", "HTTPS://dx.doi.org/10.1234/abc.def",
                "http://example.org:8080/paper", "https://[2001:db8::1]:443/section",
                "原文见https://学报.中国/研究/第三节，尤其是引理二。", "https://example.org/第2章",
                "https://example.org/?id=10&lang=zh", "https://example.org/archives/A%20B#page=5")) {
            assertTrue(hasSource(valid, "第 2 节"), valid);
            assertTrue(hasSource("未知", "前文。".repeat(1800) + "另见 " + valid + "。"), valid);
        }
        assertTrue(hasSource("https://:443/a", "旧址 https://example.org:65536/b，现见https://example.org/c"));
    }

    @Test void referencesKeepTheWholeDoiAndDropOnlyThePageAnchorAndCitationDelimiters() {
        String doi = "https://doi.org/10.1016/0097-3165(90)90018-R";
        String other = "https://doi.org/10.1016/0097-3165(90)90019-S";
        String evidence = "[定理](" + doi + "#page=2)、[后作](" + other + ")，另见 (" + doi + ")";
        assertEquals(Set.of(doi, other), TopicReview.references(evidence));
        String nested = "https://example.org/paper(a(b)c)?version=2";
        assertEquals(Set.of(nested), TopicReview.references("[原文](" + nested + ")"));
    }

    @Test void locatorsAreValidatedPastTheDoiParentheses() {
        String malformed = "https://doi.org/10.1000/test(2)%zz";
        assertFalse(hasSource(malformed, "第 2 节"));
        assertFalse(hasSource("未知", "[原文](" + malformed + ")"));
        assertTrue(hasSource("未知", "[原文](" + malformed + ")另见https://example.org/paper"));
    }

    @Test void onlyLocatableRowsUseDrawSlotsAndKeepTheOriginalEvidence(@TempDir Path profile) throws IOException {
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        String evidence = "参见[原文](https://doi.org/10.1000/test)，第 3 节。";
        var response = JSON.createObjectNode().put("cutoff", "2025-01-01");
        response.putArray("candidates")
                .add(candidate("Trees", "https://:443/paper", "https://example.org:65536/paper"))
                .add(candidate("Cycles", "论文第 3 节", evidence));
        var batch = pool.accept(10, "", List.of(), response.toString());
        assertEquals(2, batch.registered());
        assertEquals(9, batch.deficit());
        assertEquals(List.of("T1 缺少可定位的前作链接"), batch.issues());
        assertEquals(evidence, pool.cards().getFirst().evidence());
    }

    private static boolean hasSource(String source, String evidence) {
        return TopicReview.hasSource(TopicReview.parse("T1", candidate("Trees", source, evidence)));
    }

    private static ObjectNode candidate(String title, String source, String evidence) {
        var row = JSON.createObjectNode().put("title", title).put("question", "Count " + title)
                .put("source", source).put("evidence", evidence).put("field", "图论").put("overlap", "clear")
                .put("confidence", "中").put("decision", "未入选").put("reason", "待核实").put("condition", "核对前提");
        var points = row.putArray("points");
        for (int i = 0; i < 8; i++) points.add(4);
        return row;
    }
}
