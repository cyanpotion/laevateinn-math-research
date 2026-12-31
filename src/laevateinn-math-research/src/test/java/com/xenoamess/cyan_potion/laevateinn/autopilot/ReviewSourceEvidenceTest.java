package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewSourceEvidence.evidence;
import static org.junit.jupiter.api.Assertions.*;

class ReviewSourceEvidenceTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final String PAGE = "https://publisher.test/Paper/changes";
    private static final String OTHER = "https://index.test/123";
    private static final String PRIVATE = "hidden-fixture";

    private static String rejected(JsonNode urls, List<String> observed) {
        var error = assertThrows(StageReply.Invalid.class, () -> evidence(urls, observed));
        assertNull(error.getCause());
        String message = error.getMessage();
        assertTrue(message.contains("sourceUrls"));
        assertFalse(message.contains(PRIVATE) || message.contains("://"));
        return message;
    }

    @Test void correctionsSeeOnlyEligibleAddressesAsData() {
        var request = new Message("复核", "本轮资料");
        var unsafe = List.of(OTHER + "?token=" + PRIVATE, OTHER + "#" + PRIVATE,
                "https://localhost/" + PRIVATE, "https://user:pass@index.test/" + PRIVATE);
        assertSame(request, ReviewSourceEvidence.forRepair(request, unsafe));
        var observed = new ArrayList<>(unsafe);
        observed.add(PAGE);
        observed.add(PAGE);
        var input = ReviewSourceEvidence.forRepair(request, observed);
        assertEquals(request.instructions(), input.instructions());
        assertTrue(input.input().startsWith(request.input()));
        assertFalse(input.input().contains(PRIVATE));
        assertEquals(List.of(PAGE), input.input().lines().filter(s -> s.startsWith("https://")).toList());
    }

    @Test void recordsOnlySelectedPublicSearchPagesInSubmissionOrder() throws Exception {
        String encoded = "https://index.test/%E6%96%87/A%2Fb";
        var observed = List.of("https://publisher.test:443/Paper/changes", OTHER, PAGE, encoded);
        var selected = JSON.arrayNode().add("HTTPS://Index.Test/文/A%2fb").add(PAGE);
        assertEquals("本轮主笔公开检索记录 " + encoded + " " + PAGE, evidence(selected, observed));
        assertEquals("HTTPS://Index.Test/文/A%2fb", selected.get(0).textValue());
    }

    @Test void needsANonemptyArrayOfUniquePageStrings() {
        rejected(null, List.of(PAGE));
        for (var invalid : List.of(JSON.nullNode(), JSON.textNode(PAGE), JSON.objectNode(), JSON.arrayNode())) {
            rejected(invalid, List.of(PAGE));
        }
        var urls = JSON.arrayNode().add(PAGE);
        for (var bad : List.of(JSON.nullNode(), JSON.numberNode(1), JSON.objectNode().put("url", OTHER),
                JSON.arrayNode().add(OTHER), JSON.textNode(" "))) {
            assertTrue(rejected(urls.deepCopy().add(bad), List.of(PAGE, OTHER)).contains("第 2 项"));
        }
        var repeated = urls.add(OTHER).add("https://Publisher.test.:443/Paper/changes");
        String reason = rejected(repeated, List.of(OTHER, PAGE, PAGE));
        assertTrue(reason.contains("第 3 项") && reason.contains("重复"));
    }

    @Test void everyClaimNeedsEvidenceFromThisResponse() {
        var selected = JSON.arrayNode().add(PAGE);
        rejected(selected, null);
        rejected(selected, List.of());
        for (String different : List.of(PAGE.toLowerCase(java.util.Locale.ROOT), PAGE + "/more",
                PAGE.replace("Paper/", "Paper%2F"), PAGE + "?token=" + PRIVATE, OTHER)) {
            assertTrue(rejected(selected, List.of(different)).contains("第 1 项"));
        }
        var partlyObserved = selected.add(OTHER + "/" + PRIVATE);
        assertTrue(rejected(partlyObserved, List.of(PAGE, OTHER)).contains("第 2 项"));
    }

    @Test void evenMatchingMetadataCannotAuthorizeNonpublicOrRecordBreakingInput() {
        for (String invalid : List.of("http://publisher.test/Paper/changes", "file:///tmp/" + PRIVATE,
                "https://127.0.0.1/" + PRIVATE, "https://office.internal/" + PRIVATE,
                "https://" + PRIVATE + "@publisher.test/Paper/changes", PAGE + "/%74oken/" + PRIVATE,
                PAGE + "?id=" + PRIVATE, PAGE + "?X-Amz-Signature=" + PRIVATE, PAGE + "#page=4%7C" + PRIVATE,
                PAGE + "|", PAGE + "%7c", PAGE + "｜", PAGE + "%EF%BD%9C",
                PAGE + "\n" + PRIVATE, PAGE + "%0D%0A" + PRIVATE, PAGE + "%E2%80%A8", PAGE + "\ud800")) {
            String message = rejected(JSON.arrayNode().add(OTHER).add(invalid), List.of(OTHER, PAGE, invalid));
            assertTrue(message.contains("第 2 项"));
        }
    }

    @Test void explicitDocumentIdentifiersAndLocationsMustMatchTheActualObservation() throws Exception {
        String page = PAGE + "?id=2#page=4";
        String linked = OTHER + "?doi=10.1234%2Fgraphs#theorem-2.5";
        var observed = List.of(page, linked);
        assertEquals("本轮主笔公开检索记录 " + page + " " + linked,
                evidence(JSON.arrayNode().add(page).add(linked), observed));
        for (String changed : List.of(PAGE, PAGE + "?id=3#page=4", PAGE + "?id=2#page=5", PAGE + "#page=4",
                PAGE + "?id=2&note=" + PRIVATE + "#page=4", PAGE + "?id=2&api_key=" + PRIVATE + "#page=4"))
            rejected(JSON.arrayNode().add(changed), observed);
    }

    @Test void blindAndAuthorRepairsDoNotReissuePersonalQueriesOrSignedLocations() {
        String page = PAGE + "?article=71#section-3";
        var observed = List.of(page, OTHER + "?q=" + PRIVATE, PAGE + "?id=2&draft=" + PRIVATE,
                PAGE + "?id=3&sig=" + PRIVATE, PAGE + "?id=3#session=" + PRIVATE);
        assertEquals(List.of(page), ReviewSourceEvidence.checkedPages(observed));
        var request = new Message("修正", "原答复");
        for (var input : List.of(ReviewSourceEvidence.forAuthorRepair(request, observed),
                ReviewSourceEvidence.forRepair(request, observed))) {
            assertTrue(input.input().contains(page));
            assertFalse(input.input().contains(PRIVATE));
        }
    }

    @Test void independentReviewRepairKeepsOnlyItsPublicReceiptWhenTheDraftRepeatsAPrivateQuery() throws Exception {
        var request = new Message("独审", "匿名材料");
        String link = PAGE + "?article=12#page=4";
        String search = OTHER + "?q=" + PRIVATE;
        var response = new ResearchPilot.Response("请查 " + search, List.of(link, search));
        var fixed = FormatRepair.readBlind(request, UUID.randomUUID(), response, StageReply::parse,
                (id, message, attempt) -> {
                    assertTrue(message.input().contains(link));
                    assertFalse(message.input().contains(PRIVATE));
                    assertFalse(message.instructions().contains(PRIVATE));
                    assertTrue(message.instructions().contains("原文已隐藏"));
                    return """
                            {"status":"INCOMPLETE","summary":"仍待核","quote":"仍待核","gaps":["仍待核"],"data":{}}
                            """;
                });
        assertEquals(1, fixed.corrections());
    }

    @Test void noPageCountOrPathTruncation() throws Exception {
        var observed = new ArrayList<String>();
        var pages = JSON.arrayNode();
        for (int i = 0; i < 20_000; ++i) observed.add(OTHER + "/" + i);
        observed.add(PAGE + "/" + "a".repeat(65_536));
        observed.forEach(pages::add);
        assertEquals("本轮主笔公开检索记录 " + String.join(" ", observed), evidence(pages, observed));
    }
}
