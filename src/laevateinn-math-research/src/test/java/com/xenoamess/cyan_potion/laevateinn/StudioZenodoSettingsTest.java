package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.ZenodoCredentialDialog.Choice.SAVE;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.PRODUCTION;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the real room controls and vault, substituting only the desktop password prompt. */
class StudioZenodoSettingsTest {
    @TempDir Path root;
    private static final String ACCOUNT = "本机甲";
    private static final String SANDBOX_FORM = "站点=沙盒\r\n本机账号=" + ACCOUNT;

    private Path profile() { return root.resolve("玩家 档案"); }

    private ResearchSession room() throws IOException {
        var room = new ResearchSession(root.resolve("数学 研究室"), profile(), true);
        press(room, "settings");
        return room;
    }

    private static void press(ResearchSession room, String key) {
        room.execute("press", JSON.createObjectNode().put("id", key));
    }

    private static ObjectNode button(ResearchSession room) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals("zenodo_settings")).findFirst().orElseThrow();
        assertTrue(control.path("nativeOnly").asBoolean());
        return JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
    }

    private static void finish(ResearchSession room) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!room.progress.isEmpty() && System.nanoTime() < deadline) {
            room.tick();
            Thread.sleep(5);
        }
        assertTrue(room.progress.isEmpty(), room.progress);
    }

    @Test void localSettingsManageDistinctSitesBeforeAnyPaperWithoutLeakingOrPublishing() throws Exception {
        try (var room = room()) {
            var vault = room.zenodoCredentials;
            var click = button(room);
            assertNull(room.paper);
            room.editor = (title, form, accept) -> fail("Remote command entered the native editor");
            assertThrows(IllegalArgumentException.class, () -> press(room, "zenodo_settings"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", click));
            assertTrue(room.state().path("controls").valueStream().noneMatch(c ->
                    List.of("zenodo_publish", "zenodo_credentials").contains(c.path("id").asText())));
            room.zenodoSettingsPrompt = (site, account, guard) -> vault.apply(site, account, 0, SAVE,
                    (site == SANDBOX ? "mock-sandbox" : "mock-production").toCharArray(), guard);
            for (var site : List.of(SANDBOX, PRODUCTION)) {
                room.editor = (title, form, accept) -> {
                    assertTrue(title.contains("请勿在这里输入令牌"));
                    assertTrue(form.endsWith("站点=沙盒\n本机账号="));
                    assertFalse(form.contains("私有身份"));
                    assertFalse(form.contains(ACCOUNT));
                    if (site == PRODUCTION) form = form.replace("站点=沙盒", "站点=正式站");
                    accept.accept((form + ACCOUNT).replace("\n", "\r\n"));
                };
                assertTrue(room.input("ui_click", click).path("ok").asBoolean());
                finish(room);
                assertTrue(vault.revision(site, ACCOUNT) > 0, room.message);
                if (site == SANDBOX) {
                    assertEquals(0, vault.revision(PRODUCTION, ACCOUNT));
                    new IdentityBook(profile()).save("别名=私有身份");
                }
            }
            assertNotEquals(vault.revision(SANDBOX, ACCOUNT), vault.revision(PRODUCTION, ACCOUNT));
            String state = room.state() + room.message;
            assertFalse(state.contains(ACCOUNT) || state.contains("mock-") || state.contains("私有身份"));
            assertFalse(Files.exists(profile().resolve("publications")));
            assertFalse(Files.exists(profile().resolve("preprint-drafts")));
        }
        try (var fresh = room()) {
            assertEquals(0, fresh.zenodoCredentials.revision(SANDBOX, ACCOUNT));
            assertEquals(0, fresh.zenodoCredentials.revision(PRODUCTION, ACCOUNT));
        }
    }

    @Test void malformedTargetsOrStaleFormsNeverReachThePasswordDialog() throws Exception {
        try (var room = room()) {
            var opened = new AtomicInteger();
            room.zenodoSettingsPrompt = (site, account, guard) -> "opened " + opened.incrementAndGet();
            var pending = new AtomicReference<Consumer<String>>();
            room.editor = (title, form, accept) -> pending.set(accept);
            var click = button(room);
            for (String form : List.of("", "站点=沙盒\n本机账号=", "站点=未知\n本机账号=a",
                    "站点=正式站\n本机账号=sk-mock", SANDBOX_FORM + "\n站点=正式站", SANDBOX_FORM + "\n令牌=mock")) {
                assertTrue(room.input("ui_click", click).path("ok").asBoolean());
                pending.get().accept(form);
                assertTrue(room.progress.isEmpty());
                assertFalse(room.message.contains("mock"));
            }
            room.input("ui_click", click);
            press(room, "room");
            press(room, "settings");
            pending.get().accept(SANDBOX_FORM);
            assertTrue(room.progress.isEmpty());
            room.input("ui_click", click);
            new IdentityBook(profile()).save("别名=另一张");
            pending.get().accept(SANDBOX_FORM);
            assertTrue(room.progress.isEmpty());
            assertEquals(0, opened.get());
        }
    }

    @Test void settingsNeitherInheritNorReplaceTheCurrentPapersDestination() throws Exception {
        try (var room = room()) {
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Paths").put("question", "How many edges?"));
            press(room, "start");
            room.execute("save_draft", JSON.createObjectNode().put("title", "Paths").put("body", "A path has two ends."));
            Path home = root.resolve("数学 研究室");
            String id = room.paper.id();
            String form = PreprintDesk.template(room.notebook, id, 1, home, profile())
                    .replace("站点=沙盒", "站点=正式站").replace("本机账号=", "本机账号=paperLabel");
            assertTrue(PreprintDesk.save(room.notebook, id, 1, home, profile(), form).startsWith("已保存"));
            press(room, "settings");
            room.editor = (title, initial, accept) -> {
                assertTrue(initial.endsWith("站点=沙盒\n本机账号="));
                assertFalse(initial.contains("paperLabel"));
                accept.accept("站点=沙盒\n本机账号=paperLabel");
            };
            var vault = room.zenodoCredentials;
            room.zenodoSettingsPrompt = (site, account, guard) ->
                    vault.apply(site, account, 0, SAVE, "mock-only".toCharArray(), guard);
            assertTrue(room.input("ui_click", button(room)).path("ok").asBoolean());
            finish(room);
            var target = PreprintDesk.destination(room.notebook, id, 1, profile());
            assertEquals(PRODUCTION, target.site());
            assertEquals("paperLabel", target.account());
            assertEquals(0, vault.revision(target.site(), target.account()));
            assertTrue(vault.revision(SANDBOX, target.account()) > 0);
        }
    }

    @Test void leavingSettingsWhileTheNativePromptIsOpenDiscardsAndClearsItsInput() throws Exception {
        try (var room = room()) {
            var opened = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            char[] typed = "mock-only".toCharArray();
            room.editor = (title, form, accept) -> accept.accept(SANDBOX_FORM);
            room.zenodoSettingsPrompt = (site, account, guard) -> {
                opened.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) throw new IOException();
                } catch (InterruptedException interrupted) {
                    throw new IOException(interrupted);
                }
                return room.zenodoCredentials.apply(site, account, 0, SAVE, typed, guard);
            };
            try {
                assertTrue(room.input("ui_click", button(room)).path("ok").asBoolean());
                assertTrue(opened.await(10, TimeUnit.SECONDS));
                press(room, "room");
                press(room, "settings");
            } finally {
                resume.countDown();
            }
            finish(room);
            assertArrayEquals(new char[typed.length], typed);
            assertEquals(0, room.zenodoCredentials.revision(SANDBOX, ACCOUNT));
        }
    }
}
