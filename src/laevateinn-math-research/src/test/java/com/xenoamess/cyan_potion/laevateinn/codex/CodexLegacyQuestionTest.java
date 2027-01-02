package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CodexLegacyQuestionTest {
    private static final String LEGACY = """
            {"id":71,"method":"tool/requestUserInput","params":{"threadId":"T","turnId":"A","itemId":"old","questions":[{"id":"case","question":"Which tree?"}]}}
            """;
    private static final String CURRENT = """
            {"id":"71","method":"item/tool/requestUserInput","params":{"threadId":"T","turnId":"A","itemId":"new","isBlocking":false,"questions":[{"id":"case","question":"Which path?"}]}}
            """;
    private static final String FINISH = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"end","phase":"final_answer","text":"done"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    @Test void matchingDigitsKeepDistinctRpcIdsAndSkipDoesNotSendText(@TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var confirmations = new ArrayList<String>();
            var cards = new ArrayList<CodexQuestions.Card>();
            server.questions(card -> {
                cards.add(card);
                card.onConfirmation(confirmations::add);
                assertFalse(card.async());
                assertTrue(card.submit(card.blocking() ? List.of("Star") : List.of()));
                assertFalse(card.submit(List.of("Duplicate")));
            }, CodexQuestions.Send::run);
            wire.send(LEGACY + LEGACY + CURRENT + CURRENT + FINISH);
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).text());
            assertEquals(List.of(CodexQuestions.Status.SENT, CodexQuestions.Status.DISMISSED),
                    cards.stream().map(CodexQuestions.Card::status).toList());
            assertEquals(List.of("> Which tree?\n\nStar"), confirmations);
            var answered = wire.sent(4);
            assertTrue(answered.path("id").isIntegralNumber());
            assertEquals(71, answered.path("id").intValue());
            assertEquals("Star", answered.at("/result/answers/case/answers/0").textValue());
            var skipped = wire.sent(5);
            assertEquals("71", skipped.path("id").textValue());
            assertTrue(skipped.at("/result/answers").isObject());
            assertTrue(skipped.at("/result/answers").isEmpty());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(6));
        }
    }

    @Test void resolutionOnlyExpiresTheMatchingRequest(@TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var cards = new ArrayList<CodexQuestions.Card>();
            server.questions(card -> {
                cards.add(card);
                if (!card.blocking()) {
                    assertEquals(CodexQuestions.Status.EXPIRED, cards.getFirst().status());
                    assertFalse(cards.getFirst().submit(List.of("Late")));
                    assertTrue(card.submit(List.of("Short")));
                }
            }, CodexQuestions.Send::run);
            wire.send(LEGACY + """
                    {"method":"serverRequest/resolved","params":{"threadId":"T","requestId":71}}
                    """ + CURRENT + FINISH);
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).text());
            assertEquals(2, cards.size());
            assertEquals("71", wire.sent(4).path("id").textValue());
            assertEquals("Short", wire.sent(4).at("/result/answers/case/answers/0").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(5));
        }
    }
}
