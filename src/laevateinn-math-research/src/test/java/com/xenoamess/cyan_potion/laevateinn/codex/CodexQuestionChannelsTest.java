package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpForm.Action;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Pending;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Question;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class CodexQuestionChannelsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void onlyPlansExposeDraftActionsEvenWhenOtherCardsHaveNoFields() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        var cards = new ArrayList<Card>();
        try (var rpc = new CodexStdio(wire);
             var channel = new CodexQuestions(rpc, cards::add, CodexQuestions.Send::run, _ -> fail())) {
            channel.offerPlan("Discussion only");
            channel.mcpNotice("Unavailable");
            var server = new CodexMcp.Server("library", null, Set.of(), Set.of("library.example.org"), Set.of(), Set.of());
            var form = new CodexMcpForm(JSON.readTree("""
                    {"mode":"url","message":"Continue","url":"https://library.example.org/?token=private","elicitationId":"link"}
                    """), server);
            channel.mcp(JSON.readTree("42"), form, () -> true);
            assertEquals(List.of(true, false, false), cards.stream().map(Card::plan).toList());
            assertTrue(cards.get(1).mcpNotice());
            for (var card : cards) {
                assertTrue(card.questions().isEmpty());
                assertFalse(card.submit(List.of()));
                assertFalse(card.notice().contains("private"));
                card.onConfirmation(_ -> fail());
            }
            var link = cards.getLast();
            assertTrue(link.respond(Action.ACCEPT, List.of()));
            assertEquals(Status.SENT, link.status());
            assertEquals("accept", wire.reply("42").at("/result/action").textValue());
        }
    }

    @Test void onlyConfirmedDirectAnswersReachTheTranscript() {
        var transcript = new ArrayList<String>();
        for (var expected : List.of(Status.SENT, Status.EXPIRED, Status.UNCERTAIN, Status.DISMISSED)) {
            var prompt = new Pending("ask", List.of(new Question("q", "", "Which?", List.of(), true, false)),
                    true, "", value -> !value.equals("private"));
            var card = prompt.card();
            card.onConfirmation(transcript::add);
            assertFalse(card.submit(List.of("private")));
            assertEquals(Status.OPEN, card.status());
            if (expected == Status.DISMISSED) assertTrue(card.submit(List.of()));
            else {
                assertTrue(card.submit(List.of("Mint")));
                assertEquals(Status.SENDING, card.status());
                assertFalse(card.submit(List.of("duplicate")));
                if (expected == Status.SENT) {
                    assertTrue(transcript.isEmpty());
                    prompt.delivered();
                }
            }
            prompt.end(expected == Status.UNCERTAIN);
            prompt.delivered();
            assertEquals(expected, card.status());
            assertEquals(List.of("> Which?\n\nMint"), transcript);
        }
    }

    @Test void hiddenAnswersNeverBecomeFollowUpsOrChatHistory() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        var cards = new ArrayList<Card>();
        try (var rpc = new CodexStdio(wire);
             var channel = new CodexQuestions(rpc, cards::add, CodexQuestions.Send::run, _ -> fail())) {
            channel.request(JSON.readTree("8"), JSON.readTree("""
                    {"itemId":"call","questions":[{"id":"q","question":"Hidden?","isSecret":true}]}
                    """), true);
            var card = cards.getFirst();
            card.onConfirmation(_ -> fail());
            assertTrue(card.submit(List.of("private")));
            assertEquals("private", wire.reply("8").at("/result/answers/q/answers/0").textValue());
            channel.message(JSON.readTree("""
                    {"id":"bad","questions":[{"title":"Hidden?","isSecret":true}]}
                    """), true);
            assertEquals(1, cards.size());
        }
    }
}
