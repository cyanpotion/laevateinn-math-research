package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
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
        assertTrue(room.advisor.selectedAccount().isEmpty());
        assertFalse(room.message.contains("local-fixture"));
        assertThrows(IOException.class, () -> callback.open(LINK));
    }

    @Test void localRecopyAndSuccessfulLoginRetireTheLinkWithoutSelectingAnAccount() throws Exception {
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
        }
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
            assertTrue(room.advisor.profiles().stream().allMatch(p -> p.identity().isEmpty()));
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
            assertTrue(room.advisor.profiles().stream().allMatch(p -> p.identity().isEmpty()));
            assertNull(busy.getContents(null));
        }
    }
}
