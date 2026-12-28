package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResponseContinuationTest {
    @Test void latePublicSearchPagesSurviveReconnectionWithoutPrivateOrDuplicateLinks() {
        var continuation = new ResponseContinuation(false);
        var item = JsonNodeFactory.instance.objectNode().put("type", "web_search_call").put("status", "completed");
        var action = item.putObject("action").put("type", "open_page");
        for (int i = 0; i < 513; i++) {
            action.put("url", "https://example.org/paper/" + i);
            continuation.observeSearch(item);
        }
        action.put("url", "https://example.org/paper/512#abstract");
        continuation.observeSearch(item);
        action.put("url", "https://example.org/private?token=redacted");
        continuation.observeSearch(item);
        var request = JsonNodeFactory.instance.objectNode();
        request.putArray("input").addObject().put("role", "user").put("content", "question");
        var input = continuation.resume(request, "").required("input");
        var pages = input.required(1).required("content").textValue().lines()
                .filter(line -> line.startsWith("https://")).toList();
        assertEquals(513, pages.size());
        assertEquals("https://example.org/paper/512", pages.getLast());
        assertEquals(1, request.required("input").size());
    }
}
