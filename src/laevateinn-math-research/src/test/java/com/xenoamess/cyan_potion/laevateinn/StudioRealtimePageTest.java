package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.StudioRealtime.Caption;
import com.xenoamess.cyan_potion.laevateinn.StudioRealtime.State;
import com.xenoamess.cyan_potion.laevateinn.StudioRealtime.View;
import com.xenoamess.cyan_potion.laevateinn.advisor.RealtimeAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Native input routing on an offscreen canvas, synthetic keys and a device-free call fixture. */
class StudioRealtimePageTest {
    @TempDir Path root;

    private static final class Call implements RealtimeClient {
        State state = State.IDLE;
        List<String> inputs = List.of("Private mic A", "Private mic B");
        List<String> outputs = List.of("Speaker A", "Speaker B");
        List<Caption> captions = List.of();
        int input, output, starts, resumes, reconnects;
        long revision;
        boolean closed;
        RealtimeAccount env;

        void change(State next) { state = next; revision++; }
        public void refreshDevices() { revision++; }
        public void selectInput(int index) { input = index; revision++; }
        public void selectOutput(int index) { output = index; revision++; }
        public void start(RealtimeAccount account) {
            assertTrue(account.current());
            account.close();
            starts++;
            change(State.STARTING);
        }
        public void reconnect(RealtimeAccount account) {
            assertTrue(account.current());
            account.close();
            reconnects++;
            change(State.STARTING);
        }
        public void pause() { change(State.PAUSED); }
        public void resume() { resumes++; change(State.STARTING); }
        public void stop() { change(State.CLOSED); }
        public void close() { closed = true; }
        public View view() { return new View(state, inputs, outputs, input, output, captions, revision); }
        public long revision() { return revision; }
    }

    private ResearchSession open(Call call) throws Exception {
        Path profile = root.resolve("profile");
        var room = new ResearchSession(root, profile, false);
        room.realtime.open(call, () -> call.env);
        room.tick();
        return room;
    }

    private static JsonNode control(ResearchSession room, String id) {
        return room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElse(null);
    }

    private static void click(ResearchSession room, String id) {
        var c = control(room, id);
        assertNotNull(c, id);
        assertTrue(c.path("nativeOnly").asBoolean(), id);
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", c.path("x").asInt())
                .put("y", c.path("y").asInt())).path("ok").asBoolean(), id);
    }

    @Test void bothEntriesRejectRemoteInputAndHeadlessModeCannotOpenAudio() throws Exception {
        try (var room = new ResearchSession(root, root.resolve("player"), false)) {
            for (String entry : List.of("settings", "chat")) {
                room.execute("press", JSON.createObjectNode().put("id", entry));
                if (entry.equals("settings")) click(room, "capabilities");
                assertThrows(IllegalArgumentException.class, () ->
                        room.execute("press", JSON.createObjectNode().put("id", "realtime")));
                click(room, "realtime");
                assertTrue(room.realtime.showing());
                assertNull(control(room, "realtime_start"));
                assertThrows(IllegalArgumentException.class, () ->
                        room.execute("ui_key", JSON.createObjectNode().put("key", "ESCAPE")));
                assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
                assertFalse(room.realtime.showing());
                if (entry.equals("settings")) {
                    click(room, "capabilities_back");
                    room.execute("press", JSON.createObjectNode().put("id", "room"));
                }
            }
        }
    }

    @Test void startingResumingAndReconnectingRequireFreshLocalConsent() throws Exception {
        var call = new Call();
        try (var room = open(call)) {
            click(room, "realtime_input_prev");
            click(room, "realtime_output_next");
            assertEquals(1, call.input);
            assertEquals(1, call.output);
            var start = control(room, "realtime_start");
            click(room, "realtime_start");
            assertNotEquals(start.path("x"), control(room, "realtime_use_key").path("x"));
            assertTrue(room.textOpen());
            assertTrue(room.textScope() < 0);
            assertNull(control(room, "realtime_refresh"));
            click(room, "realtime_cancel");
            click(room, "realtime_start");
            room.audioVisible(false);
            assertNull(control(room, "realtime_allow"));
            assertEquals(0, call.starts);

            click(room, "realtime_start");
            room.chatText("sk-synthetic-a");
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertNull(control(room, "realtime_allow"));
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("sk-synthetic-b");
            assertFalse(room.state().toString().contains("sk-synthetic"));
            var entered = control(room, "realtime_use_key");
            click(room, "realtime_use_key");
            assertFalse(room.textOpen());
            assertNotEquals(entered.path("x"), control(room, "realtime_allow").path("x"));
            assertEquals(0, call.starts);
            click(room, "realtime_allow");
            assertEquals(1, call.starts);
            room.audioVisible(false);
            assertEquals(State.CLOSED, call.state);

            call.change(State.ACTIVE);
            room.tick();
            assertNull(control(room, "realtime_input_next"));
            click(room, "realtime_pause");
            click(room, "realtime_input_next");
            assertEquals(0, call.input);
            click(room, "realtime_resume");
            assertEquals(0, call.resumes);
            click(room, "realtime_allow");
            assertEquals(1, call.resumes);
            call.change(State.ACTIVE);
            room.audioVisible(false);
            assertEquals(State.PAUSED, call.state);
            call.change(State.DISCONNECTED);
            room.tick();
            click(room, "realtime_reconnect");
            assertTrue(room.realtime.enteringKey());
            click(room, "realtime_use_key");
            assertNull(control(room, "realtime_allow"));
            call.env = RealtimeAccount.capture("sk-test");
            click(room, "realtime_env");
            assertEquals(0, call.reconnects);
            click(room, "realtime_allow");
            assertFalse(call.env.current());
            assertEquals(1, call.reconnects);
            click(room, "realtime_stop");
            assertEquals(State.CLOSED, call.state);
            click(room, "realtime_close");
            assertTrue(call.closed);
            assertFalse(room.realtime.showing());
        }
    }

    @Test void staleDevicesAndRevokedKeysCannotReuseAReview() throws Exception {
        var call = new Call();
        try (var room = open(call)) {
            click(room, "realtime_start");
            call.env = RealtimeAccount.capture("sk-first");
            click(room, "realtime_env");
            assertNotNull(control(room, "realtime_allow"));
            call.inputs = List.of("Replacement mic");
            call.change(State.IDLE);
            click(room, "realtime_allow");
            assertEquals(0, call.starts);
            assertFalse(call.env.current());
            call.input = -1;
            call.change(State.NO_INPUT);
            room.tick();
            assertNull(control(room, "realtime_start"));
            click(room, "realtime_input_next");
            assertEquals(0, call.input);
            click(room, "realtime_start");
            call.env = RealtimeAccount.capture("sk-second");
            click(room, "realtime_env");
            call.env.close();
            click(room, "realtime_allow");
            assertEquals(0, call.starts);
        }
        assertTrue(call.closed);
    }

    @Test void differentKeysRenderTheSameMaskAndAreDiscardedOnCancelOrFocusLoss() throws Exception {
        var call = new Call();
        try (var room = open(call)) {
            click(room, "realtime_start");
            int scope = room.textScope();
            room.chatText("sk-" + "a".repeat(120));
            int[] mask = room.render().getRGB(96, 505, 730, 62, null, 0, 730);
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("sk-" + "b".repeat(120));
            assertArrayEquals(mask, room.render().getRGB(96, 505, 730, 62, null, 0, 730));
            room.chatText("\n");
            click(room, "realtime_use_key");
            assertNull(control(room, "realtime_allow"));
            room.chatKey(GLFW_KEY_ESCAPE, 0);
            assertFalse(room.realtime.enteringKey());

            click(room, "realtime_start");
            assertNotEquals(scope, room.textScope());
            click(room, "realtime_use_key");
            click(room, "realtime_env");
            assertNull(control(room, "realtime_allow"));
            call.env = RealtimeAccount.capture("sk-first");
            click(room, "realtime_env");
            click(room, "realtime_cancel");
            assertFalse(call.env.current());

            click(room, "realtime_start");
            call.env = RealtimeAccount.capture("sk-second");
            click(room, "realtime_env");
            room.audioVisible(false);
            assertFalse(call.env.current());
            assertNull(control(room, "realtime_allow"));
            assertEquals(0, call.starts);
            click(room, "realtime_start");
            call.env = RealtimeAccount.capture("sk-third");
            click(room, "realtime_env");
        }
        assertFalse(call.env.current());
    }

    @Test void anInterveningFormPausesAudioEvenIfTheWindowStillHasFocus() throws Exception {
        var call = new Call();
        call.change(State.ACTIVE);
        try (var room = open(call)) {
            room.form.request("Other task", "", text -> {});
            room.tick();
            assertEquals(State.PAUSED, call.state);
        }
    }

    @Test void previewCanScrollAwayFromTheLiveTailAndNeverLeavesTheLocalCanvas() throws Exception {
        var call = new Call();
        call.captions = IntStream.range(0, 48)
                .mapToObj(i -> new Caption(i % 2 == 0, "Private caption " + i, i < 47)).toList();
        call.change(State.ACTIVE);
        try (var room = open(call)) {
            assertNull(control(room, "realtime_latest"));
            room.chatWheel(1);
            assertNotNull(control(room, "realtime_latest"));
            call.captions = IntStream.range(0, 49)
                    .mapToObj(i -> new Caption(i % 2 == 0, "Private caption " + i, true)).toList();
            call.change(State.ACTIVE);
            room.tick();
            click(room, "realtime_latest");
            assertNull(control(room, "realtime_latest"));
            assertFalse(room.state().toString().contains("Private"));
            assertTrue(room.state().path("controls").valueStream().allMatch(c -> c.path("nativeOnly").asBoolean()));
            var mask = ImageIO.read(new ByteArrayInputStream(room.screenshot()));
            assertEquals(0x153f38, mask.getRGB(248, 471) & 0xffffff);
            assertThrows(IllegalArgumentException.class, () ->
                    room.execute("press", JSON.createObjectNode().put("id", "realtime_pause")));
        }
    }

    @Test void allStatusAndConsentMessagesFitInBothLanguages() throws Exception {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            for (String tag : List.of("zh-CN", "en")) {
                c.language.texts().setLanguage(tag);
                for (State state : State.values()) {
                    fits(c, "realtime.state." + state.name(), 730, 18, 2);
                }
                fits(c, "realtime.changed", 730, 18, 2);
                fits(c, "realtime.reviewHint", 730, 18, 2);
                fits(c, "realtime.keyIntro", 764, 18, 2);
                fits(c, "realtime.keyLifetime", 764, 18, 2);
                fits(c, "realtime.media", 764, 19, 3);
                fits(c, "realtime.usage", 764, 19, 3);
                fits(c, "realtime.newSession", 764, 19, 2);
                fits(c, "realtime.sameSession", 764, 19, 2);
                assertTrue(c.language.texts().missing().isEmpty());
            }
        } finally {
            c.g.dispose();
        }
    }

    private static void fits(StudioCanvas c, String key, int width, int size, int rows) {
        var wrapped = c.wrap(c.tr(key), width, size, Integer.MAX_VALUE);
        assertTrue(wrapped.size() <= rows, () -> key + " " + wrapped);
    }
}
