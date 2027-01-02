package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.StudioLanguage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Codex 0.180.0 notifications only. No external profiles, hook handlers or import requests. */
class CodexHookAndImportTest {
    @TempDir Path root;

    private void verify(String events, String... notices) throws Exception {
        var activity = new ArrayList<String>();
        var reply = new ArrayList<String>();
        String end = """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"answer","phase":"final_answer","text":"OK"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """;
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, events + events + end)) {
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            var result = server.awaitCompletion(Duration.ofSeconds(4), new ResponseActivity() {
                @Override public void activity(Phase phase) { }
                @Override public void accept(String text) { reply.add(text); }
                @Override public void chatActivity(String action, String detail) {
                    assertEquals("Codex", action);
                    activity.add(detail);
                }
            });
            assertTrue(result.successful());
            assertEquals("OK", result.text());
            assertEquals(List.of("OK"), reply);
            assertTrue(result.searchSources().isEmpty());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }

        var zh = StudioLanguage.chinese();
        var en = StudioLanguage.chinese();
        assertTrue(en.setLanguage("en"));
        assertEquals(notices.length, activity.size());
        for (int i = 0; i < notices.length; i++) {
            String key = "caption.codex.extensions." + notices[i];
            boolean hook = notices[i].startsWith("hook");
            assertEquals(zh.get(key), activity.get(i));
            assertTrue(zh.get(key).contains(hook ? "未启用钩子" : "未应用配置"), key);
            assertTrue(en.get(key).contains(hook ? "disabled" : "has not applied"), key);
        }
    }

    @Test void threadHooksAndEveryTerminalStatusStayInformational() throws Exception {
        verify("""
                {"method":"hook/started","emittedAtMs":1,"params":{"threadId":"T","turnId":null,"run":{"id":"session","scope":"thread","status":"running","sourcePath":"private path"}}}
                {"method":"hook/completed","params":{"threadId":"T","turnId":null,"run":{"id":"session","scope":"thread","status":"completed","statusMessage":"private result"}}}
                {"method":"hook/completed","params":{"threadId":"T","turnId":"A","run":{"id":"a","status":"failed","entries":[{"kind":"error","text":"private error"}]}}}
                {"method":"hook/completed","params":{"threadId":"T","turnId":"A","run":{"id":"b","status":"blocked"}}}
                {"method":"hook/completed","params":{"threadId":"T","turnId":"A","run":{"id":"c","status":"stopped"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"hookPrompt","id":"p","fragments":[{"hookRunId":"a","text":"private prompt"}]}}}
                """, "hookStart", "hookEnd", "hookFailed", "hookStopped", "hookStopped", "hookPrompt");
    }

    @Test void separateImportsDistinguishProgressCompletionAndPartialFailure() throws Exception {
        verify("""
                {"method":"externalAgentConfig/import/progress","params":{"importId":"first","itemTypeResults":[]}}
                {"method":"externalAgentConfig/import/progress","params":{"importId":"second","itemTypeResults":[]}}
                {"method":"externalAgentConfig/import/completed","params":{"importId":"first","itemTypeResults":[{"itemType":"HOOKS","successes":[{"itemType":"HOOKS","source":"private path","target":"private target"}],"failures":[]}]}}
                {"method":"externalAgentConfig/import/completed","params":{"importId":"second","itemTypeResults":[{"itemType":"CONFIG","successes":[{"itemType":"CONFIG","source":"private file"}],"failures":[]},{"itemType":"HOOKS","successes":[],"failures":[{"itemType":"HOOKS","message":"private reason"}]}]}}
                """, "configProgress", "configProgress", "configEnd", "configFailed");
    }

    @Test void mismatchedOrUnscopedReportsAreIgnoredWithoutLosingTheAnswer() throws Exception {
        verify("""
                {"method":"hook/started","params":{"threadId":"other","turnId":null,"run":{"id":"a","status":"running"}}}
                {"method":"hook/started","params":{"threadId":"T","turnId":"A","run":{"id":"a","status":"failed"}}}
                {"method":"hook/completed","params":{"threadId":"T","turnId":"A","run":{"id":"a","status":"running"}}}
                {"method":"externalAgentConfig/import/completed","params":{"accountId":"other","importId":"other","itemTypeResults":[]}}
                {"method":"externalAgentConfig/import/progress","params":{"importId":"","itemTypeResults":[]}}
                """);
    }
}
