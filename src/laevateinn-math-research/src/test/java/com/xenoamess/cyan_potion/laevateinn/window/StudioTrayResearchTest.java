package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.Container;
import java.awt.EventQueue;
import java.awt.Window;
import java.awt.event.WindowEvent;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JDialog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

final class StudioTrayResearchTest {
    @Test void idleExitIsImmediateAndOngoingResearchDefaultsToContinue() throws Exception {
        try (var editor = new TextEditor(task -> fail())) {
            assertFalse(editor.deferExit(false, () -> fail()));
            assertFalse(editor.editing());
            EventQueue.invokeAndWait(() -> {
                var warning = TextEditor.exitPrompt();
                assertEquals("继续运行", warning.getInitialValue());
                assertArrayEquals(new Object[]{"继续运行", "退出游戏"}, warning.getOptions());
                assertTrue(warning.getMessage().toString().contains("最小化"));
            });
            editor.close();
            assertTrue(editor.deferExit(false, () -> fail()));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "java.awt.headless", matches = "true")
    void failureToOpenConfirmationNeverExitsTheRoom() throws Exception {
        var game = new LinkedBlockingQueue<Runnable>();
        try (var editor = new TextEditor(game::add)) {
            assertTrue(editor.deferExit(true, () -> fail()));
            assertTrue(editor.editing());
            assertTrue(editor.deferExit(false, () -> fail()));
            finish(game);
            assertFalse(editor.editing());
            assertFalse(editor.deferExit(false, () -> fail()));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.tray", matches = "true")
    void onlyExplicitExitTakesEffectOnceOnTheGameThread() throws Exception {
        var game = new LinkedBlockingQueue<Runnable>();
        var exits = new AtomicInteger();
        try (var editor = new TextEditor(game::add)) {
            for (String choice : new String[]{null, "继续运行", "退出游戏"}) {
                assertTrue(editor.deferExit(true, exits::incrementAndGet));
                assertTrue(editor.deferExit(false, () -> fail()));
                choose(choice);
                assertTrue(editor.editing());
                assertEquals(0, exits.get());
                finish(game);
                assertFalse(editor.editing());
                assertTrue(game.isEmpty());
            }
            assertEquals(1, exits.get());
            assertTrue(editor.deferExit(true, exits::incrementAndGet));
            choose("退出游戏");
            editor.close();
            finish(game);
            assertEquals(1, exits.get());
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.tray", matches = "true")
    void completedPreflightWaitsForContinueAndIsNeverAcceptedByExit() throws Exception {
        var game = new LinkedBlockingQueue<Runnable>();
        var exits = new AtomicInteger();
        for (boolean quit : new boolean[]{false, true}) {
            try (var editor = new TextEditor(game::add)) {
                assertTrue(editor.deferExit(true, exits::incrementAndGet));
                editor.request("测试预览", "仅供本机核对", value -> fail());
                choose(quit ? "退出游戏" : "继续运行");
                finish(game);
                assertEquals(!quit, editor.editing());
                if (!quit) {
                    assertEquals(0, exits.get());
                    EventQueue.invokeAndWait(() -> {
                        var preview = find("测试预览");
                        preview.dispatchEvent(new WindowEvent(preview, WindowEvent.WINDOW_CLOSING));
                    });
                    finish(game);
                    assertFalse(editor.editing());
                }
            }
        }
        assertEquals(1, exits.get());
    }

    private static void finish(LinkedBlockingQueue<Runnable> game) throws Exception {
        var action = game.poll(5, TimeUnit.SECONDS);
        assertNotNull(action);
        action.run();
    }

    private static JDialog find(String title) {
        var prompts = Arrays.stream(Window.getWindows())
                .filter(w -> w instanceof JDialog d && d.isShowing() && title.equals(d.getTitle()))
                .toList();
        assertEquals(1, prompts.size());
        return (JDialog) prompts.getFirst();
    }

    private static void choose(String choice) throws Exception {
        EventQueue.invokeAndWait(() -> {
            var dialog = find("确认退出研究室");
            if (choice == null) {
                dialog.dispatchEvent(new WindowEvent(dialog, WindowEvent.WINDOW_CLOSING));
            } else {
                assertEquals("继续运行", dialog.getRootPane().getDefaultButton().getText());
                assertTrue(click(dialog, choice));
            }
        });
    }

    private static boolean click(Container parent, String label) {
        for (var component : parent.getComponents()) {
            if (component instanceof JButton button && label.equals(button.getText())) {
                button.doClick(0);
                return true;
            }
            if (component instanceof Container child && click(child, label)) return true;
        }
        return false;
    }
}
