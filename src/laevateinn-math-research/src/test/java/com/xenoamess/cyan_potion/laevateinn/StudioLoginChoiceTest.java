package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Browser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class StudioLoginChoiceTest {
    private static final URI LINK = URI.create("https://example.invalid/authorize?state=local-fixture");
    @TempDir Path home;
    private final Clipboard clipboard = new Clipboard("isolated");
    private final CountDownLatch opened = new CountDownLatch(1);
    private final CountDownLatch grant = new CountDownLatch(1);
    private Browser callback;
    private UUID registration;

    private ResearchSession open(Clipboard board) throws IOException {
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> {
            registration = owner;
            callback = browser;
            // Never call a real browser, even if the wrong control was dispatched.
            if (!(browser instanceof StudioLoginLink)) throw new IOException("Unexpected login destination");
            browser.open(LINK);
            opened.countDown();
            grant.await();
        });
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.login.newLink = () -> new StudioLoginLink(board);
        return room;
    }

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals(id)).findFirst().orElseThrow();
        var point = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private UUID start(ResearchSession room) throws IOException {
        room.advisor.addAccount("First");
        var owner = room.advisor.addAccount("Second");
        click(room, "settings");
        click(room, "accounts");
        click(room, "account_login_1");
        assertNull(callback);
        click(room, "account_login_copy");
        return owner;
    }

    private void awaitCopy(ResearchSession room) throws Exception {
        var owner = start(room);
        assertTrue(opened.await(20, TimeUnit.SECONDS));
        assertEquals(owner, registration);
        assertEquals(LINK.toASCIIString(), clipboard.getData(DataFlavor.stringFlavor));
        room.tick();
        assertFalse(room.state().toString().contains("local-fixture"));
    }

    private void awaitClosed(ResearchSession room) throws Exception {
        while (room.accounts.login.active()) {
            room.tick();
            if (room.accounts.login.active()) Thread.sleep(10);
        }
        assertTrue(room.progress.isEmpty());
        assertFalse(room.message.contains("local-fixture"));
        assertThrows(IOException.class, () -> callback.open(LINK));
    }

    @Test void newAccountCancellationNeverCreatesAnEmptyRowOrChangesTheClipboardBeforeConsent() throws Exception {
        try (var room = open(clipboard)) {
            clipboard.setContents(new StringSelection("draft"), null);
            click(room, "settings");
            click(room, "accounts");
            click(room, "account_add");
            assertTrue(room.accounts.login.active());
            assertFalse(room.accounts.alias.active());
            assertNull(callback);
            click(room, "account_login_cancel");
            assertFalse(room.accounts.login.active());
            assertEquals("draft", clipboard.getData(DataFlavor.stringFlavor));
            assertTrue(room.advisor.profiles().isEmpty());
            click(room, "account_add");
            click(room, "account_login_copy");
            assertTrue(opened.await(20, TimeUnit.SECONDS));
            assertTrue(room.advisor.profiles().isEmpty());
            click(room, "cancel");
            awaitClosed(room);
            assertTrue(room.advisor.profiles().isEmpty());
            assertEquals("", clipboard.getData(DataFlavor.stringFlavor));
        }
    }

    @Test void newLoginOpensItsPageOnlyAfterAuthorizationAndKeepsTheDisplayNameOffAutomation() throws Exception {
        try (var room = open(clipboard)) {
            for (int i = 0; i < StudioAccounts.PAGE_SIZE; i++) room.advisor.addAccount("Team " + i);
            click(room, "settings");
            click(room, "accounts");
            click(room, "account_add");
            click(room, "account_login_copy");
            assertTrue(opened.await(20, TimeUnit.SECONDS));
            assertEquals(0, room.accounts.page());
            assertEquals(StudioAccounts.PAGE_SIZE, room.advisor.profiles().size());
            grant.countDown();
            awaitClosed(room);
            assertEquals(1, room.accounts.page());
            var account = room.advisor.profiles().getLast();
            assertEquals(registration, account.id());
            assertTrue(account.automaticName());
            assertEquals("same@example.test", account.displayName());
            assertFalse(room.state().toString().contains("same@example.test"));
            assertFalse(StudioAccounts.usageReport(account, java.time.Instant.now()).contains("same@example.test"));
            click(room, "account_delete_" + StudioAccounts.PAGE_SIZE);
            click(room, "account_delete_cancel");
            assertEquals(account.id(), room.advisor.profiles().getLast().id());
        }
    }

    @Test void loginFormHidesPrivateAliasesFromOlderRosters() throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            int[] hidden = loginLabel(canvas, "");
            assertArrayEquals(hidden, loginLabel(canvas, "Bearer test-hidden-alias"));
            assertArrayEquals(hidden, loginLabel(canvas, "密码＝示例"));
            assertFalse(Arrays.equals(hidden, loginLabel(canvas, "实验室")));
        } finally {
            canvas.g.dispose();
        }
    }

    private static int[] loginLabel(StudioCanvas canvas, String alias) {
        var login = new StudioLoginChoice();
        login.show(0, new Profile(UUID.randomUUID(), alias, Optional.empty(), Optional.empty(), false, false));
        login.paint(canvas, "");
        return canvas.frame.getRGB(96, 320, 720, 40, null, 0, 720);
    }

    @Test void successfulLoginRetiresTheLinkAndExplainsAutomaticPriority() throws Exception {
        try (var room = open(clipboard)) {
            awaitCopy(room);
            clipboard.setContents(new StringSelection("draft"), null);
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "account_login_again")));
            assertEquals("draft", clipboard.getData(DataFlavor.stringFlavor));
            click(room, "account_login_again");
            assertEquals(LINK.toASCIIString(), clipboard.getData(DataFlavor.stringFlavor));
            grant.countDown();
            awaitClosed(room);
            assertEquals("", clipboard.getData(DataFlavor.stringFlavor));
            assertTrue(room.advisor.profiles().getFirst().identity().isEmpty());
            assertTrue(room.advisor.profiles().getLast().identity().isPresent());
            assertEquals(registration, room.advisor.selectedAccount().orElseThrow());
            assertTrue(room.message.contains("按优先级自动使用已启用账号"), room.message);
            assertFalse(room.message.contains("选用账号"));
        }
    }

    @Test void loginDoesNotPromiseAutomaticUseForDisabledPausedOrUnauthorizedAccounts() {
        var id = UUID.randomUUID();
        var authorized = Optional.of(new Account("local@example.test", true));
        var disabled = new Profile(id, "本机", authorized, Optional.empty(),
                false, false, Optional.empty(), Optional.empty(), false);
        var paused = new Profile(id, "本机", authorized, Optional.empty(), false, true);
        var unapproved = new Profile(id, "本机", Optional.of(new Account("local@example.test", false)),
                Optional.empty(), false, false);
        assertTrue(StudioLoginChoice.loginStatus(disabled, true).contains("已禁用"));
        assertTrue(StudioLoginChoice.loginStatus(paused, true).contains("核对用量后恢复"));
        assertTrue(StudioLoginChoice.loginStatus(unapproved, false).contains("请授权"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellingAfterCopyClearsOnlyTheOwnedLink(boolean replaced) throws Exception {
        try (var room = open(clipboard)) {
            awaitCopy(room);
            if (replaced) clipboard.setContents(new StringSelection("draft"), null);
            click(room, "cancel");
            awaitClosed(room);
            assertEquals(replaced ? "draft" : "", clipboard.getData(DataFlavor.stringFlavor));
            assertTrue(room.advisor.selectedAccount().isEmpty());
            assertTrue(room.advisor.profiles().stream().allMatch(p -> p.identity().isEmpty()));
        }
    }

    @Test void cancellationRejectsLateReplacementBeforeTheLoginWorkerUnwinds() throws Exception {
        try (var room = open(clipboard)) {
            awaitCopy(room);
            // Hold the worker in Advisor.run's cleanup after the desktop has issued the interrupt.
            synchronized (room.advisor) {
                click(room, "cancel");
                clipboard.setContents(new StringSelection("draft"), null);
                assertThrows(IOException.class, () -> callback.open(URI.create("https://example.invalid/retry")));
                assertEquals("draft", clipboard.getData(DataFlavor.stringFlavor));
            }
            awaitClosed(room);
            assertEquals("draft", clipboard.getData(DataFlavor.stringFlavor));
            assertTrue(room.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void clipboardFailureRetiresTheCallbackWithoutDisplayingTheLink() throws Exception {
        var busy = new Clipboard("busy") {
            boolean unavailable = true;

            @Override public void setContents(Transferable contents, ClipboardOwner owner) {
                if (unavailable) {
                    unavailable = false;
                    throw new IllegalStateException("clipboard unavailable " + LINK);
                }
                super.setContents(contents, owner);
            }
        };
        try (var room = open(busy)) {
            start(room);
            awaitClosed(room);
            assertFalse(busy.unavailable);
            assertTrue(room.advisor.selectedAccount().isEmpty());
            assertTrue(room.advisor.profiles().stream().allMatch(p -> p.identity().isEmpty()));
            assertNull(busy.getContents(null));
        }
    }
}
