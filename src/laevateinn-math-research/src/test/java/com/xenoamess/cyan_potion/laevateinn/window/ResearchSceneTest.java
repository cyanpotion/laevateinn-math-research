package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.base.game_window_components.AbstractGameWindowComponent;
import com.xenoamess.cyan_potion.base.io.input.keyboard.TextEvent;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class ResearchSceneTest {
    @Test void functionKeysAreIndependentFromTheDigitsWithoutStealingAltF4() {
        for (int i = 0; i < 9; i++) {
            String command = ResearchScene.shortcut(GLFW_KEY_1 + i, GLFW_MOD_ALT);
            assertEquals("ALT+" + (i + 1), command);
        }
        for (int i = 0; i < 12; i++) {
            String command = "F" + (i + 1);
            assertEquals(command, ResearchScene.shortcut(GLFW_KEY_F1 + i, 0));
            assertEquals(command, ResearchScene.shortcut(GLFW_KEY_F1 + i, GLFW_MOD_CAPS_LOCK));
        }
        for (var key : java.util.Map.of(GLFW_KEY_HOME, "HOME", GLFW_KEY_END, "END",
                GLFW_KEY_PAGE_UP, "PAGE_UP", GLFW_KEY_PAGE_DOWN, "PAGE_DOWN").entrySet()) {
            assertEquals(key.getValue(), ResearchScene.shortcut(key.getKey(), 0));
            assertNull(ResearchScene.shortcut(key.getKey(), GLFW_MOD_ALT));
        }
        assertNull(ResearchScene.shortcut(GLFW_KEY_F13, 0));
        assertNull(ResearchScene.shortcut(GLFW_KEY_0, GLFW_MOD_ALT));
        assertNull(ResearchScene.shortcut(GLFW_KEY_F4, GLFW_MOD_ALT));
        assertNull(ResearchScene.shortcut(GLFW_KEY_F1, GLFW_MOD_CONTROL));
        assertNull(ResearchScene.shortcut(GLFW_KEY_F2, GLFW_MOD_SHIFT));
    }

    @Test void wheelUsesTheArrowKeyPathForEachFiniteVerticalGesture() {
        for (double offset : new double[]{0.25, 1, 3}) {
            assertEquals(ResearchScene.shortcut(GLFW_KEY_UP, 0), ResearchScene.wheelKey(offset));
            assertEquals(ResearchScene.shortcut(GLFW_KEY_DOWN, 0), ResearchScene.wheelKey(-offset));
        }
        for (double offset : new double[]{0, -0.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertNull(ResearchScene.wheelKey(offset));
        }
    }

    @Test void readerZoomAccumulatesFractionalNotchesWithoutScrollingThePage() {
        var active = new AtomicBoolean(true);
        var keys = new ArrayList<String>();
        var local = new ResearchScene.LocalInput(() -> false, () -> 0, keys::add, Runnable::run,
                (key, mods) -> fail(), text -> fail(), offset -> fail(), new ResearchScene.ZoomWheel(active::get));
        for (int i = 0; i < 9; i++) local.wheel(0.1);
        for (double offset : new double[]{0, Double.NaN, Double.POSITIVE_INFINITY}) local.wheel(offset);
        assertTrue(keys.isEmpty());
        local.wheel(0.1);
        local.wheel(1.25);
        local.wheel(0.75);
        assertEquals(List.of("ZOOM_IN", "ZOOM_IN", "ZOOM_IN"), keys);
        keys.clear();
        local.wheel(0.75);
        local.wheel(-0.25);
        assertTrue(keys.isEmpty());
        local.wheel(-0.75);
        local.wheel(-3);
        assertEquals(List.of("ZOOM_OUT", "ZOOM_OUT"), keys);
        keys.clear();
        active.set(false);
        local.wheel(0.1);
        local.wheel(-0.1);
        assertEquals(List.of("UP", "DOWN"), keys);
    }

    @Test void readerZoomRemainderCannotCrossControlReleaseFocusLossOrTextEntry() {
        var open = new AtomicBoolean();
        var keys = new ArrayList<String>();
        var wheel = new ArrayList<Double>();
        var zoom = new ResearchScene.ZoomWheel(() -> true);
        var local = new ResearchScene.LocalInput(open::get, () -> 1, keys::add, Runnable::run,
                (key, mods) -> fail(), text -> fail(), wheel::add, zoom);
        throughEngine(local, game -> {
            var scroll = game.getCallbackManager().getScrollCallback();
            var keyboard = game.getCallbackManager().getKeyCallback();
            for (int key : List.of(GLFW_KEY_LEFT_CONTROL, GLFW_KEY_RIGHT_CONTROL)) {
                scroll.invoke(0, 0, 0.75);
                keyboard.invoke(0, key, 0, GLFW_RELEASE, 0);
                keyboard.invoke(0, key, 0, GLFW_PRESS, GLFW_MOD_CONTROL);
                scroll.invoke(0, 0, 0.25);
                game.solveEvents();
                assertTrue(keys.isEmpty());
                zoom.reset(); // The room lost focus between polls.
            }
            scroll.invoke(0, 0, 0.75);
            game.solveEvents();
            open.set(true);
            scroll.invoke(0, 0, -0.125);
            scroll.invoke(0, 0, 2);
            game.solveEvents();
            assertEquals(List.of(-0.125, 2.0), wheel);
            open.set(false);
            scroll.invoke(0, 0, 0.25);
            game.solveEvents();
            assertTrue(keys.isEmpty());
            scroll.invoke(0, 0, 0.75);
            scroll.invoke(0, 0, -1);
            game.solveEvents();
            assertEquals(List.of("ZOOM_IN", "ZOOM_OUT"), keys);
        });
    }

    @Test void aCommittedChinesePhraseAndSupplementaryCharactersReachChatOnceInKeyOrder() {
        var pending = new ArrayList<Runnable>();
        String phrase = "你好 博士𠀀🙂";
        var draft = new StringBuilder();
        var commits = new ArrayList<String>();
        var local = new ResearchScene.LocalInput(() -> true, () -> 1, name -> fail("Room shortcut " + name),
                pending::add,
                (key, mods) -> {
                    if (key == GLFW_KEY_V) {
                        assertEquals(GLFW_MOD_CONTROL, mods);
                        draft.append("粘贴");
                    } else {
                        assertEquals(GLFW_KEY_ENTER, key);
                        assertEquals(GLFW_MOD_SHIFT, mods);
                        draft.append('\n');
                    }
                }, text -> {
                    commits.add(text);
                    draft.append(text);
                }, offset -> {
                    assertEquals(-0.25, offset);
                    assertEquals(phrase + "\n粘贴", draft.toString());
                }, new ResearchScene.ZoomWheel(() -> fail("Text input must bypass reader zoom")));
        throughEngine(local, game -> {
            var key = game.getCallbackManager().getKeyCallback();
            var character = game.getCallbackManager().getCharCallback();
            var scroll = game.getCallbackManager().getScrollCallback();
            key.invoke(0, GLFW_KEY_N, 0, GLFW_PRESS, 0);
            key.invoke(0, GLFW_KEY_SPACE, 0, GLFW_PRESS, 0);
            phrase.codePoints().forEach(point -> character.invoke(0, point));
            key.invoke(0, GLFW_KEY_ENTER, 0, GLFW_PRESS, GLFW_MOD_SHIFT);
            key.invoke(0, GLFW_KEY_ENTER, 0, GLFW_REPEAT, GLFW_MOD_SHIFT);
            key.invoke(0, GLFW_KEY_V, 0, GLFW_PRESS, GLFW_MOD_CONTROL);
            key.invoke(0, GLFW_KEY_V, 0, GLFW_REPEAT, GLFW_MOD_CONTROL);
            scroll.invoke(0, 0, -0.25);
            game.eventListAdd(new TextEvent(0, "\r\n\u000b\u0016\ud800A\u0301\udcff"));
            game.solveEvents();
        });
        assertEquals(5, pending.size());
        assertTrue(draft.isEmpty());
        pending.forEach(Runnable::run);
        assertEquals(phrase + "\n粘贴A\u0301", draft.toString());
        assertEquals(List.of(phrase, "A\u0301"), commits);
    }

    // Dispatch the engine's real callbacks without creating a native window.
    private static void throughEngine(ResearchScene.LocalInput local, Consumer<GameManager> scenario) {
        try (var game = new GameManager() {
            final GameWindow window = new GameWindow(this) {
                @Override public void pollEvents() {}
            };
            @Override public GameWindow getGameWindow() { return window; }
        }) {
            var tree = game.getGameWindowComponentTree();
            tree.init();
            var receiver = new AbstractGameWindowComponent(game.getGameWindow()) {
                @Override protected void initProcessors() {}
            };
            tree.getRoot().newNode(receiver);
            var callbacks = game.getCallbackManager();
            var key = callbacks.getKeyCallback();
            var character = callbacks.getCharCallback();
            var scroll = callbacks.getScrollCallback();
            local.attach(receiver);
            assertSame(key, callbacks.getKeyCallback());
            assertSame(character, callbacks.getCharCallback());
            assertSame(scroll, callbacks.getScrollCallback());
            scenario.accept(game);
        }
    }

    @Test void accountValidatorReceivesTheWholeCommitIncludingInvalidSeparators() {
        var delivered = new ArrayList<String>();
        var local = new ResearchScene.LocalInput(() -> true, () -> -1, shortcut -> fail(shortcut),
                Runnable::run, (key, mods) -> fail(), delivered::add, offset -> fail());
        local.text(new TextEvent(0, "退\n出"));
        assertEquals(List.of("退\n出"), delivered);
    }

    @Test void queuedAliasInputCannotBePastedOrConfirmedInTheNextAccountOrChat() {
        var scope = new AtomicInteger(-1);
        var pending = new ArrayList<Runnable>();
        var delivered = new ArrayList<String>();
        var local = new ResearchScene.LocalInput(() -> true, scope::get, shortcut -> fail(shortcut),
                pending::add, (key, mods) -> {
                    assertEquals(GLFW_KEY_ENTER, key);
                    delivered.add("confirm");
                    scope.set(-2);
                }, delivered::add, offset -> fail("Stale wheel event"));
        local.text(new TextEvent(0, "莱雯婷𠀀"));
        local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
        local.text(new TextEvent(0, "未上屏"));
        local.key(GLFW_KEY_V, GLFW_PRESS, GLFW_MOD_CONTROL);
        local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
        pending.forEach(Runnable::run);
        assertEquals(List.of("莱雯婷𠀀", "confirm"), delivered);

        pending.clear();
        local.text(new TextEvent(0, "本地别名"));
        local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
        local.wheel(1);
        scope.set(1);
        pending.forEach(Runnable::run);
        assertEquals(List.of("莱雯婷𠀀", "confirm"), delivered);
    }

    @Test void queuedInputCannotReachADraftRevealedByClickOrEscape(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            click(room, "chat");
            room.chatText("原有草稿");
            int original = room.chatInputScope();
            var typed = new StringBuilder();
            var pending = new ArrayList<Runnable>();
            var local = new ResearchScene.LocalInput(room::chatOpen, room::chatInputScope,
                    name -> fail("Room shortcut " + name), pending::add, (key, mods) -> {
                        assertEquals(GLFW_KEY_ESCAPE, key, "Unexpected send or paste");
                        room.chatKey(key, mods);
                    }, typed::append, offset -> fail("Wrong conversation"));
            pending.add(() -> click(room, "chat_new"));
            local.text(new TextEvent(0, "甲"));
            local.key(GLFW_KEY_V, GLFW_PRESS, GLFW_MOD_CONTROL);
            local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
            local.wheel(1);
            pending.forEach(Runnable::run);
            pending.clear();
            assertNotEquals(original, room.chatInputScope());

            click(room, "chat_history");
            assertEquals(0, room.chatInputScope());
            pending.add(() -> click(room, "chat_pick_" + original));
            local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
            local.text(new TextEvent(0, "乙"));
            pending.forEach(Runnable::run);
            pending.clear();
            assertEquals(original, room.chatInputScope());

            click(room, "chat_history");
            local.key(GLFW_KEY_ESCAPE, GLFW_PRESS, 0);
            local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
            local.key(GLFW_KEY_SPACE, GLFW_PRESS, 0);
            pending.forEach(Runnable::run);
            assertTrue(room.chatOpen());
            assertEquals(original, room.chatInputScope());
            assertTrue(typed.isEmpty());

            pending.clear();
            pending.add(() -> click(room, "chat_input"));
            local.text(new TextEvent(0, "同一草稿"));
            pending.forEach(Runnable::run);
            assertEquals("同一草稿", typed.toString());
        }
    }

    @Test void historyNavigationNeverSendsAnEnterOrTextIntoTheOpenedDraft(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            click(room, "chat");
            room.chatText("旧草稿");
            int first = room.chatInputScope();
            click(room, "chat_new");
            click(room, "chat_history");
            var pending = new ArrayList<Runnable>();
            var delivered = new ArrayList<Integer>();
            var local = new ResearchScene.LocalInput(room::chatOpen, room::chatInputScope,
                    name -> fail("Unexpected room shortcut"), pending::add, (key, mods) -> {
                        delivered.add(key);
                        room.chatKey(key, mods);
                    }, text -> fail("History leaked text into a draft"), offset -> fail("Unexpected scroll"));
            local.key(GLFW_KEY_DOWN, GLFW_PRESS, 0);
            local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
            local.key(GLFW_KEY_ENTER, GLFW_REPEAT, 0);
            local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
            local.text(new TextEvent(0, "未上屏"));
            pending.forEach(Runnable::run);
            assertEquals(List.of(GLFW_KEY_DOWN, GLFW_KEY_ENTER), delivered);
            assertEquals(first, room.chatInputScope());
            pending.clear();
            local.key(GLFW_KEY_ENTER, GLFW_REPEAT, 0);
            assertFalse(room.state().path("chatHistory").asBoolean());
            assertTrue(pending.isEmpty());
        }
    }

    private static void click(ResearchSession room, String id) {
        for (var control : room.state().get("controls")) {
            if (id.equals(control.get("id").textValue())) {
                var position = JSON.createObjectNode().put("x", control.get("x").intValue())
                        .put("y", control.get("y").intValue());
                assertTrue(room.input("ui_click", position).path("ok").asBoolean(), id);
                return;
            }
        }
        fail("Missing control " + id);
    }

    @Test void repeatsMoveAndDeleteButCannotSendPasteOrDismissTwice() {
        var edits = new ArrayList<Integer>();
        var local = new ResearchScene.LocalInput(() -> true, () -> 1, name -> fail("Room shortcut " + name),
                Runnable::run,
                (key, mods) -> {
                    if (key == GLFW_KEY_V) assertEquals(GLFW_MOD_CONTROL | GLFW_MOD_CAPS_LOCK, mods);
                    edits.add(key);
                }, point -> fail("Unexpected character"), offset -> fail("Unexpected wheel event"));
        for (int key : List.of(GLFW_KEY_LEFT, GLFW_KEY_RIGHT, GLFW_KEY_UP, GLFW_KEY_DOWN, GLFW_KEY_DELETE,
                GLFW_KEY_BACKSPACE, GLFW_KEY_HOME, GLFW_KEY_END, GLFW_KEY_PAGE_UP, GLFW_KEY_PAGE_DOWN)) {
            edits.clear();
            for (int action : List.of(GLFW_PRESS, GLFW_REPEAT, GLFW_RELEASE)) local.key(key, action, GLFW_MOD_SHIFT);
            assertEquals(List.of(key, key), edits);
        }
        for (int key : List.of(GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER, GLFW_KEY_ESCAPE, GLFW_KEY_V)) {
            edits.clear();
            int mods = key == GLFW_KEY_V ? GLFW_MOD_CONTROL | GLFW_MOD_CAPS_LOCK : 0;
            for (int action : List.of(GLFW_PRESS, GLFW_REPEAT, GLFW_RELEASE)) local.key(key, action, mods);
            assertEquals(List.of(key), edits);
        }
        edits.clear();
        local.key(GLFW_KEY_V, GLFW_PRESS, GLFW_MOD_ALT | GLFW_MOD_CONTROL);
        local.key(GLFW_KEY_ENTER, GLFW_PRESS, GLFW_MOD_ALT);
        local.key(GLFW_KEY_V, GLFW_PRESS, 0);
        local.key(GLFW_KEY_SPACE, GLFW_PRESS, 0);
        local.key(GLFW_KEY_F1, GLFW_PRESS, 0);
        local.key(GLFW_KEY_2, GLFW_PRESS, GLFW_MOD_ALT);
        assertTrue(edits.isEmpty());
    }

    @Test void embeddedFormReceivesLineJumpScrollingAndConfirmation(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            click(room, "more");
            click(room, "guide");
            assertFalse(room.state().path("shortcuts").isEmpty());
            click(room, "keymap");
            assertTrue(room.formOpen());
            var pending = new ArrayList<Runnable>();
            var input = new ResearchScene.LocalInput(room::textOpen, room::textScope, name -> fail(name),
                    pending::add, room::chatKey, room::chatText, room::chatWheel);
            input.key(GLFW_KEY_G, GLFW_PRESS, 0);
            input.key(GLFW_KEY_G, GLFW_PRESS, GLFW_MOD_ALT | GLFW_MOD_CONTROL);
            input.key(GLFW_KEY_G, GLFW_PRESS, GLFW_MOD_CONTROL);
            input.key(GLFW_KEY_G, GLFW_REPEAT, GLFW_MOD_CONTROL);
            input.wheel(-0.5);
            assertEquals(2, pending.size());
            pending.forEach(Runnable::run);
            assertTrue(room.state().path("controls").valueStream()
                    .anyMatch(control -> "form_line".equals(control.path("id").asText())));
            pending.clear();
            input.text(new TextEvent(0, "2"));
            input.key(GLFW_KEY_KP_ENTER, GLFW_PRESS, 0);
            // A line jump changes the focused field. Keys queued for that field cannot edit the document.
            input.key(GLFW_KEY_ENTER, GLFW_PRESS, GLFW_MOD_CONTROL);
            pending.forEach(Runnable::run);
            assertTrue(room.formOpen());
            pending.clear();
            input.key(GLFW_KEY_A, GLFW_PRESS, GLFW_MOD_CONTROL);
            input.text(new TextEvent(0, "清空全部"));
            input.key(GLFW_KEY_ENTER, GLFW_PRESS, GLFW_MOD_CONTROL);
            pending.forEach(Runnable::run);
            assertFalse(room.formOpen());
            assertTrue(room.state().path("shortcuts").isEmpty());
        }
    }

    @Test void wheelRetainsFractionalMotionDuringTextInputAndRoomShortcutsResumeAfterwards() {
        var open = new AtomicBoolean(true);
        var room = new ArrayList<String>();
        var wheel = new ArrayList<Double>();
        var local = new ResearchScene.LocalInput(open::get, () -> 1, room::add, Runnable::run,
                (key, mods) -> fail("Unexpected edit"), point -> fail("Unexpected character"), wheel::add);
        for (double amount : new double[]{0, 0.25, -3, Double.NaN, Double.NEGATIVE_INFINITY}) local.wheel(amount);
        assertTrue(room.isEmpty());
        open.set(false);
        local.wheel(-0.25);
        local.key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
        local.key(GLFW_KEY_KP_ENTER, GLFW_PRESS, 0);
        local.key(GLFW_KEY_KP_ENTER, GLFW_REPEAT, 0);
        local.text(new TextEvent(1, "不应输入"));
        local.key(GLFW_KEY_SPACE, GLFW_PRESS, 0);
        local.key(GLFW_KEY_SPACE, GLFW_REPEAT, 0);
        local.key(GLFW_KEY_V, GLFW_PRESS, GLFW_MOD_CONTROL);
        local.key(GLFW_KEY_F1, GLFW_PRESS, 0);
        local.key(GLFW_KEY_2, GLFW_PRESS, GLFW_MOD_ALT);
        assertEquals(List.of(0.25, -3.0), wheel);
        assertEquals(List.of("DOWN", "ENTER", "ENTER", "SPACE", "CTRL+V", "F1", "ALT+2"), room);
    }

    @Test void catchUpPollsSkipOnlyStationaryHoversWithinOnePresentation() {
        var pointer = new ResearchScene.FramePointer();
        for (int frame = 0; frame < 8; frame++) {
            assertTrue(pointer.sample(0, 0), "Refresh targets even during continuous animation");
            for (int update = 1; update < 5; update++) assertFalse(pointer.sample(0, 0));
            pointer.reset();
        }
    }

    @Test void motionAndNewInputStillReachHoverBeforeTheNextDraw() {
        var pointer = new ResearchScene.FramePointer();
        assertTrue(pointer.sample(20, 25));
        assertTrue(pointer.sample(21, 25));
        assertTrue(pointer.sample(21, 26));
        assertTrue(pointer.sample(20, 25));
        assertFalse(pointer.sample(20, 25));
        pointer.reset(); // A new input or a restored window can expose another control here.
        assertTrue(pointer.sample(20, 25));
    }

    @Test void localInputRequiresTheCurrentRoomToBeVisibleAndNoPendingExitWarning() {
        assertTrue(ResearchScene.acceptsInput(false, true, 0, 0));
        assertFalse(ResearchScene.acceptsInput(true, true, 4, 4));
        assertFalse(ResearchScene.acceptsInput(false, false, 4, 4));
        assertFalse(ResearchScene.acceptsInput(false, true, Long.MIN_VALUE, 0));
        assertFalse(ResearchScene.acceptsInput(false, true, 4, 5));
        assertTrue(ResearchScene.acceptsInput(false, true, 5, 5));
    }

    @Test void textPollsBetweenUploadsStayWithTheDisplayedEditor() {
        for (int scope : new int[]{-100000001, -1, 7}) {
            assertTrue(ResearchScene.acceptsEditorInput(false, true, 41, 42, scope, scope));
            assertTrue(ResearchScene.acceptsEditorInput(false, true, 41, 120, scope, scope));
            assertFalse(ResearchScene.acceptsEditorInput(false, true, 41, 42, scope, scope + 1));
            assertFalse(ResearchScene.acceptsEditorInput(false, true, 41, 42, 0, scope));
            assertFalse(ResearchScene.acceptsEditorInput(false, true, Long.MIN_VALUE, 42, scope, scope));
            assertFalse(ResearchScene.acceptsEditorInput(false, false, 41, 42, scope, scope));
            assertFalse(ResearchScene.acceptsEditorInput(true, true, 41, 42, scope, scope));
        }
        assertFalse(ResearchScene.acceptsEditorInput(false, true, 41, 42, 0, 0));
        assertTrue(ResearchScene.acceptsEditorInput(false, true, 42, 42, 0, 0));
    }

    @Test void anotherWindowOrAPendingExitWarningInterruptsActiveRoomEffects() {
        assertTrue(ResearchScene.roomFocused(false, GLFW_TRUE));
        assertFalse(ResearchScene.roomFocused(false, GLFW_FALSE));
        assertFalse(ResearchScene.roomFocused(true, GLFW_TRUE));
        assertFalse(ResearchScene.roomFocused(true, GLFW_FALSE));
    }
}
