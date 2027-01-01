package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.laevateinn.StudioLanguage;
import org.junit.jupiter.api.Test;

import java.awt.EventQueue;
import java.awt.Font;

import static org.junit.jupiter.api.Assertions.*;

final class NativeLanguageTest {
    @Test void promptsUseTheActiveLanguageAndKeepRunningRemainsTheDefault() throws Exception {
        var texts = StudioLanguage.chinese();
        EventQueue.invokeAndWait(() -> {
            assertEquals("继续运行", ResearchScene.ExitWarning.prompt(texts).getInitialValue());
            texts.setLanguage("en");
            var pane = ResearchScene.ExitWarning.prompt(texts);
            assertEquals("Keep running", pane.getInitialValue());
            assertEquals("Quit game", pane.getOptions()[1]);
            assertTrue(pane.getMessage().toString().contains("Sent requests"));
            assertEquals("Paper materials.zip", texts.get("native.file.archive"));
            var style = RoomTray.menuText(texts, Font.DIALOG);
            try (var popup = new TrayPopup(style, () -> {}, () -> {})) {
                assertEquals("Open Research Room", popup.item(0).getText());
                assertEquals("Save and Exit", popup.item(1).getText());
                texts.setLanguage("zh-CN");
                popup.update(new RoomTray.MenuText(style.font(), texts.get("native.tray.open"),
                        texts.get("native.tray.quit")), texts.get("native.tray.title"));
                assertEquals("打开研究室", popup.item(0).getText());
                assertEquals("保存并退出", popup.item(1).getText());
            }
        });
        assertTrue(texts.missing().isEmpty());
    }
}
