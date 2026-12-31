package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResponseContinuationTest {
    @Test void aFullLookingAnswerWithoutCompletionIsIdentifiedAsThisRequestsOwnDraftOnly() {
        var request = JsonNodeFactory.instance.objectNode();
        var input = request.putArray("input");
        input.addObject().put("role", "assistant").put("content", "上轮已经交付的报告");
        input.addObject().put("role", "user").put("content", "独立查阅原文");
        var turn = new ResponseContinuation(false);
        String report = "{\"status\":\"COMPLETE\",\"reply\":\"R1 至 R5，C1 至 C7\"}";
        assertSame(request, turn.resume(request, ""));
        turn.resume(request, report.substring(0, 10));
        for (String progress : new String[]{ report, "" }) {
            var resumed = turn.resume(request, progress).required("input");
            assertEquals(4, resumed.size());
            assertEquals(input.get(0), resumed.get(0));
            assertEquals(input.get(1), resumed.get(1));
            assertEquals(report, resumed.at("/2/content").textValue());
            String guidance = resumed.at("/3/content").textValue();
            assertTrue(guidance.contains("紧邻本提示的上一条 assistant 消息"));
            assertTrue(guidance.contains("你本人在本轮生成、尚未交付完毕的答复"));
            assertTrue(guidance.contains("仍须如实报告证据缺口"));
        }
        assertSame(request, new ResponseContinuation(false).resume(request, ""));
        assertEquals(2, input.size());
    }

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
        for (String term : new String[]{"draft", "unpublished"}) {
            action.put("url", "https://example.org/paper/512?q=" + term + "&page=2#page=4");
            continuation.observeSearch(item);
        }
        action.put("url", "https://example.org/private?token=redacted");
        continuation.observeSearch(item);
        var request = JsonNodeFactory.instance.objectNode();
        request.putArray("input").addObject().put("role", "user").put("content", "question");
        var input = continuation.resume(request, "").required("input");
        var pages = input.required(1).required("content").textValue().lines()
                .filter(line -> line.startsWith("https://")).toList();
        assertFalse(input.at("/2/content").textValue().contains("你本人在本轮生成"));
        assertEquals(515, pages.size());
        assertEquals("https://example.org/paper/512#abstract", pages.get(513));
        assertEquals("https://example.org/paper/512?page=2#page=4", pages.getLast());
        assertFalse(input.toString().contains("unpublished"));
        assertFalse(input.toString().contains("redacted"));
        assertEquals(1, request.required("input").size());
    }
}
