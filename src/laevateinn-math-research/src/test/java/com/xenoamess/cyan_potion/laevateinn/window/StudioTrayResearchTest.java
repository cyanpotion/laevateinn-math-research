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
        try (var warning = new ResearchScene.ExitWarning(task -> fail())) {
            assertFalse(warning.deferExit(false, () -> fail()));
            assertFalse(warning.showing());
            EventQueue.invokeAndWait(() -> {
                var prompt = ResearchScene.ExitWarning.prompt();
                assertEquals("继续运行", prompt.getInitialValue());
                assertArrayEquals(new Object[]{"继续运行", "退出游戏"}, prompt.getOptions());
                assertTrue(prompt.getMessage().toString().contains("最小化"));
            });
            warning.close();
            assertTrue(warning.deferExit(false, () -> fail()));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "java.awt.headless", matches = "true")
    void failureToOpenConfirmationNeverExitsTheRoom() throws Exception {
        var game = new LinkedBlockingQueue<Runnable>();
        try (var warning = new ResearchScene.ExitWarning(game::add)) {
            assertTrue(warning.deferExit(true, () -> fail()));
            assertTrue(warning.showing());
            assertTrue(warning.deferExit(false, () -> fail()));
            finish(game);
            assertFalse(warning.showing());
            assertFalse(warning.deferExit(false, () -> fail()));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.tray", matches = "true")
    void onlyExplicitExitTakesEffectOnceOnTheGameThread() throws Exception {
        var game = new LinkedBlockingQueue<Runnable>();
        var exits = new AtomicInteger();
        try (var warning = new ResearchScene.ExitWarning(game::add)) {
            for (String choice : new String[]{null, "继续运行", "退出游戏"}) {
                assertTrue(warning.deferExit(true, exits::incrementAndGet));
                assertTrue(warning.deferExit(false, () -> fail()));
                choose(choice);
                assertTrue(warning.showing());
                assertEquals(0, exits.get());
                finish(game);
                assertFalse(warning.showing());
                assertTrue(game.isEmpty());
            }
            assertEquals(1, exits.get());
            assertTrue(warning.deferExit(true, exits::incrementAndGet));
            choose("退出游戏");
            warning.close();
            finish(game);
            assertEquals(1, exits.get());
        }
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
