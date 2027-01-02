package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexDeviceLogin;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.window.ChatFilePicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
final class StudioMediaTest {
    @TempDir Path root;

    @Test void previewAndSendEachRequireTheirOwnDesktopActionInBothLanguages() throws Exception {
        var profile = root.resolve("profile");
        try (var s = new ResearchSession(root, profile, false, SyntheticAdvisor.open(root, profile, 0))) {
            s.accounts.refresh.close();
            var id = s.advisor.addAccount("fixture");
            s.advisor.login(id);
            s.advisor.followPriority();
            s.advisor.seedModels(s.advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
            var image = root.resolve("private.png");
            ImageIO.write(new BufferedImage(11, 9, BufferedImage.TYPE_INT_RGB), "png", image.toFile());
            var c = new StudioCanvas();
            c.g = c.frame.createGraphics();
            c.language = s.language;
            try {
                for (String language : List.of("zh-CN", "en")) {
                    s.language.texts().setLanguage(language);
                    s.media.open(s);
                    s.media.paint(c, s);
                    assertNull(c.find("media_view"));
                    assertNull(c.find("media_generate"));
                    s.media.chooser = reply -> reply.complete(List.of(image), "");
                    s.media.press(s, "media_choose");
                    while (s.media.busy()) { s.tick(); Thread.sleep(5); }
                    s.media.press(s, "media_prompt");
                    assertTrue(s.form.showing());
                    s.form.type("Private prompt");
                    s.form.click("form_confirm", 0, 0);
                    assertFalse(s.form.showing());
                    s.media.paint(c, s);
                    assertTrue(c.controls.stream().allMatch(StudioCanvas.Control::nativeOnly));
                    assertNotNull(c.find("media_view"));
                    assertNotNull(c.find("media_generate"));
                    assertEquals(0, c.frame.getRGB(300, 440) & 0xffffff);
                    assertFalse(s.state().toString().contains("Private prompt"));
                    var masked = ImageIO.read(new ByteArrayInputStream(s.screenshot()));
                    assertEquals(0x153f38, masked.getRGB(300, 440) & 0xffffff);
                    for (String action : List.of("media_view", "media_generate")) {
                        s.media.press(s, action);
                        assertTrue(s.approval.showing());
                        assertFalse(s.media.busy());
                        s.approval.press(s, "approval_cancel");
                        assertFalse(s.deviceLogin.showing());
                        assertFalse(s.media.busy());
                    }
                    s.media.press(s, "media_remove");
                    s.media.paint(c, s);
                    assertNull(c.find("media_view"));
                    assertNotNull(c.find("media_generate"));
                    s.media.close();
                }
            } finally {
                c.g.dispose();
            }
        }
    }

    @Test void aLateChooserCannotPopulateAReopenedDesk() throws Exception {
        try (var s = new ResearchSession(root, root.resolve("profile"), false)) {
            var chooser = new AtomicReference<ChatFilePicker.Reply>();
            s.media.chooser = chooser::set;
            s.media.open(s);
            s.media.press(s, "media_choose");
            var stale = chooser.get();
            s.media.close();
            s.media.open(s);
            s.media.press(s, "media_choose");
            stale.complete(List.of(root.resolve("old.png")), "");
            s.tick();
            assertTrue(s.media.busy());
            chooser.get().complete(List.of(), "");
            s.tick();
            assertFalse(s.media.busy());
        }
    }

    @Test void codeAndConfirmationArePrivateAndOnlyTheCurrentWorkerReceivesConsent() throws Exception {
        try (var s = new ResearchSession(root, root.resolve("profile"), false)) {
            var page = s.deviceLogin;
            var code = new CodexDeviceLogin.Code("https://auth.openai.com/codex/device", "TEST-12345");
            var account = new CodexDeviceLogin.Account("a***@e***", "plus");
            var c = new StudioCanvas();
            c.g = c.frame.createGraphics();
            try {
                page.show(s, code);
                s.tick();
                assertTrue(page.showing());
                page.paint(c);
                assertNull(c.find("device_confirm"));
                assertTrue(c.find("device_cancel").nativeOnly());
                assertFalse(s.state().toString().contains("TEST-12345"));
                assertFalse(page.confirm(s, account));
                page.show(s, null);
                s.tick();
                assertFalse(page.showing());
                for (boolean allow : List.of(false, true)) {
                    var worker = new FutureTask<>(() -> page.confirm(s, account));
                    Thread.startVirtualThread(worker);
                    while (!page.showing()) { s.tick(); Thread.sleep(5); }
                    page.paint(c);
                    assertTrue(c.find("device_confirm").nativeOnly());
                    assertFalse(page.confirm(s, account));
                    page.press(allow ? "device_confirm" : "device_cancel");
                    assertEquals(allow, worker.get(3, TimeUnit.SECONDS));
                    s.tick();
                    assertFalse(page.showing());
                }
            } finally {
                c.g.dispose();
            }
        }
    }
}
