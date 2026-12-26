package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioRestTest {
    private static final long TWENTY_MINUTES = Duration.ofMinutes(20).toNanos();
    private long now;
    private final StudioRest rest = new StudioRest(() -> now);

    @Test void exactExpiryIsDeliveredOnceEvenIfTheButtonWasReadFirst() {
        assertFalse(rest.resting());
        assertFalse(rest.expire());
        String idle = rest.label();
        assertTrue(rest.toggle().contains("20 分钟"));
        now += TWENTY_MINUTES - 1;
        assertTrue(rest.resting());
        assertEquals("结束休息", rest.label());
        assertFalse(rest.expire());
        now++;
        assertFalse(rest.resting());
        assertEquals(idle, rest.label());
        assertTrue(rest.expire());
        assertFalse(rest.expire());
    }

    @Test void endingEarlyCancelsTheReminderAndNewBreaksHaveTheirOwnDeadline() {
        rest.toggle();
        now += TWENTY_MINUTES / 2;
        assertTrue(rest.toggle().contains("结束"));
        assertFalse(rest.resting());
        now += TWENTY_MINUTES;
        assertFalse(rest.expire());
        rest.toggle();
        now += TWENTY_MINUTES;
        rest.toggle(); // Player already started another break before the next frame.
        assertTrue(rest.resting());
        assertFalse(rest.expire());
        now += Duration.ofDays(3).toNanos();
        assertTrue(rest.expire());
        assertFalse(rest.expire());
    }

    @Test void restingNeverResumesPausedResearchOrRevertsAnExplicitResume(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("player"), false)) {
            press(session, "pool");
            session.execute("add_topic", JSON.createObjectNode().put("title", "Paths").put("question", "Count edges."));
            press(session, "start");
            session.execute("save_draft", JSON.createObjectNode().put("title", "Paths").put("body", "A path."));
            press(session, "pause");
            String paper = session.paper.id();
            var paused = session.notebook.run(paper).orElseThrow();
            var draft = session.notebook.draft(paper, 1).orElseThrow();
            assertEquals("PAUSED", session.state().path("status").asText());
            press(session, "room");
            press(session, "daily");
            press(session, "rest");
            assertTrue(session.message.contains("后台任务继续"));
            assertTrue(session.message.contains("已暂停的仍暂停"));
            assertTrue(session.message.contains("重要提醒"));
            assertEquals(paused, session.notebook.run(paper).orElseThrow());

            press(session, "room");
            press(session, "desk");
            assertTrue(session.rest.resting());
            assertEquals("PAUSED", session.state().path("status").asText());
            press(session, "resume");
            var resumed = session.notebook.run(paper).orElseThrow();
            assertEquals("READY", session.state().path("status").asText());
            press(session, "room");
            press(session, "daily");
            press(session, "rest");
            assertFalse(session.rest.resting());
            assertEquals(resumed, session.notebook.run(paper).orElseThrow());
            assertEquals(draft, session.notebook.draft(paper, 1).orElseThrow());
            assertEquals(1, session.state().path("versions").asInt());
            assertFalse(session.state().path("busy").asBoolean());
        }
    }

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    @Test void elapsedTimeIsStableAcrossNanoTimeRollover() {
        now = Long.MAX_VALUE - 3;
        rest.toggle();
        now += TWENTY_MINUTES - 1;
        assertTrue(rest.resting());
        now++;
        assertTrue(rest.expire());
    }
}
