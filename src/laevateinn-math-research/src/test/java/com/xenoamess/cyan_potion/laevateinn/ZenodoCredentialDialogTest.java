package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoCredentialFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.laevateinn.ZenodoCredentialDialog.Choice.*;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** In-memory game canvas, synthetic clipboard and a read-only fake Zenodo endpoint. */
@Timeout(20)
class ZenodoCredentialDialogTest {
    private static int[] paint(ZenodoCredentialDialog dialog, boolean configured) throws IOException {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            dialog.paint(c);
            assertTrue(c.controls.stream().allMatch(button -> button.nativeOnly() && button.id().startsWith("secret_")));
            for (String id : new String[]{"secret_input", "secret_link", "secret_save", "secret_test", "secret_cancel"}) {
                assertNotNull(c.find(id));
            }
            assertEquals(configured, c.find("secret_clear") != null);
            return ((DataBufferInt) c.frame.getRaster().getDataBuffer()).getData();
        } finally {
            c.g.dispose();
        }
    }

    @Test void creationLinkIsSiteSpecificPublicAndIndependentOfEnteredToken() throws Exception {
        for (var site : java.util.List.of(SANDBOX, PRODUCTION)) {
            var written = new AtomicReference<String>();
            try (var d = new ZenodoCredentialDialog(site, "private-alias", false, () -> "fake-token", written::set)) {
                d.key(GLFW_KEY_V, GLFW_MOD_CONTROL);
                assertNull(written.get());
                d.press("secret_link");
                assertEquals("https://" + (site == SANDBOX ? "sandbox." : "")
                        + "zenodo.org/account/settings/applications/tokens/new/", written.get());
                assertNotEquals(0, d.scope());
                d.press("secret_save");
                assertEquals(SAVE, d.ask());
                assertArrayEquals("fake-token".toCharArray(), d.takePassword());
                written.set(null);
                d.press("secret_link");
                assertNull(written.get());
            }
        }
    }

    @Test void unavailableClipboardDoesNotDiscardOrBlockAValidToken() throws Exception {
        try (var d = new ZenodoCredentialDialog(PRODUCTION, "lab", true, () -> "",
                address -> { throw new IllegalStateException("private"); })) {
            d.type("test-token");
            d.press("secret_link");
            paint(d, true);
            d.press("secret_test");
            assertEquals(TEST, d.ask());
            assertArrayEquals("test-token".toCharArray(), d.takePassword());
        }
    }

    @Test void identicalMasksForDifferentTokensAndDistinctDestinations() throws Exception {
        try (var dialog = new ZenodoCredentialDialog(SANDBOX, "local", false);
             var other = new ZenodoCredentialDialog(PRODUCTION, "local", false);
             var renamed = new ZenodoCredentialDialog(SANDBOX, "other", false);
             var existing = new ZenodoCredentialDialog(SANDBOX, "local", true)) {
            var empty = paint(dialog, false);
            assertFalse(Arrays.equals(empty, paint(other, false)));
            assertFalse(Arrays.equals(empty, paint(renamed, false)));
            assertFalse(Arrays.equals(empty, paint(existing, true)));
            dialog.type("sensitive-test");
            var masked = paint(dialog, false);
            assertFalse(Arrays.equals(empty, masked));
            dialog.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
            dialog.type("different-text");
            assertTrue(Arrays.equals(masked, paint(dialog, false)));
        }
    }

    private static char[] buffer(ZenodoCredentialDialog dialog, String name) throws ReflectiveOperationException {
        var field = ZenodoCredentialDialog.class.getDeclaredField(name);
        field.setAccessible(true);
        return (char[]) field.get(dialog);
    }

    @Test void pasteIsAtomicAndNoShortcutExportsSubmitsOrRestoresASecret() throws Exception {
        try (var dialog = new ZenodoCredentialDialog(SANDBOX, "local", false, () -> "mock-token")) {
            var input = buffer(dialog, "input");
            dialog.key(GLFW_KEY_V, GLFW_MOD_CONTROL);
            dialog.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
            for (int key : new int[]{GLFW_KEY_C, GLFW_KEY_X, GLFW_KEY_Z, GLFW_KEY_Y, GLFW_KEY_ENTER}) {
                dialog.key(key, GLFW_MOD_CONTROL);
            }
            dialog.key(GLFW_KEY_DELETE, GLFW_MOD_SHIFT);
            dialog.key(GLFW_KEY_ENTER, 0);
            dialog.press("secret_clear");
            assertNotEquals(0, dialog.scope());
            assertArrayEquals("mock-token".toCharArray(), Arrays.copyOf(input, 10));
            for (String invalid : new String[]{"a\nb", "a b", "a\u200bb", "x".repeat(4097)}) {
                dialog.type(invalid);
                dialog.press("secret_test");
                assertNotEquals(0, dialog.scope());
                assertArrayEquals("mock-token".toCharArray(), Arrays.copyOf(input, 10));
            }
            dialog.type("ab");
            dialog.key(GLFW_KEY_LEFT, 0);
            dialog.key(GLFW_KEY_BACKSPACE, 0);
            assertEquals('b', input[0]);
            assertArrayEquals(new char[input.length - 1], Arrays.copyOfRange(input, 1, input.length));
            dialog.press("secret_save");
            assertEquals(SAVE, dialog.ask());
            assertEquals(0, dialog.scope());
            assertArrayEquals(new char[input.length], input);
            char[] accepted = dialog.takePassword();
            assertArrayEquals(new char[]{'b'}, accepted);
            Arrays.fill(accepted, '\0');
            assertNull(dialog.takePassword());
        }
    }

    @Test void cancelAndCloseWipePendingInputIncludingAnUnclaimedAnswer() throws Exception {
        var cancelled = new ZenodoCredentialDialog(SANDBOX, "local", false);
        cancelled.type("mock");
        cancelled.key(GLFW_KEY_ESCAPE, 0);
        assertEquals(CANCEL, cancelled.ask());
        assertArrayEquals(new char[ZenodoCredentials.MAX_LENGTH], buffer(cancelled, "input"));
        assertNull(cancelled.takePassword());
        var submitted = new ZenodoCredentialDialog(SANDBOX, "local", false);
        submitted.type("mock");
        submitted.press("secret_test");
        var pending = buffer(submitted, "password");
        submitted.close();
        assertArrayEquals(new char[4], pending);
        assertNull(submitted.takePassword());
    }

    @Test void interruptingTheWorkerRevokesTheInputScopeAndWipesTheField() throws Exception {
        try (var dialog = new ZenodoCredentialDialog(SANDBOX, "local", false)) {
            dialog.type("mock");
            var pending = new FutureTask<>(() -> {
                IOException stopped = assertThrows(IOException.class, dialog::ask);
                assertNull(stopped.getCause());
                return Thread.currentThread().isInterrupted();
            });
            Thread.startVirtualThread(pending).interrupt();
            assertTrue(pending.get(5, TimeUnit.SECONDS));
            assertEquals(0, dialog.scope());
            dialog.type("late");
            dialog.press("secret_save");
            assertArrayEquals(new char[ZenodoCredentials.MAX_LENGTH], buffer(dialog, "input"));
            assertNull(dialog.takePassword());
        }
    }

    private static FutureTask<String> open(ZenodoCredentials vault, ZenodoCredentials.Guard guard) throws Exception {
        var pending = new FutureTask<>(() -> vault.manage(SANDBOX, "local", guard));
        Thread.startVirtualThread(pending);
        while (!vault.showing() && !pending.isDone()) Thread.sleep(5);
        assertTrue(vault.scope() < 0);
        return pending;
    }

    @Test void workerResumesOnlyForAnExplicitActionAndRetainsTheApprovedAccount() throws Exception {
        var probes = new AtomicInteger();
        var copy = new AtomicReference<char[]>();
        try (var vault = new ZenodoCredentials((site, value) -> {
            assertEquals(SANDBOX, site);
            copy.set(value);
            return ZenodoCredentialFixture.create(site, value, () -> { probes.incrementAndGet(); return 200; });
        })) {
            var save = open(vault, () -> {});
            int scope = vault.scope();
            vault.press("secret_save");
            assertTrue(vault.showing());
            vault.type("mock-one");
            vault.press("secret_save");
            assertTrue(save.get(5, TimeUnit.SECONDS).contains("未联网"));
            assertEquals(0, vault.scope());
            long saved = vault.revision(SANDBOX, "local");
            assertTrue(saved > 0);
            assertEquals(0, vault.revision(PRODUCTION, "local"));
            assertEquals(0, vault.revision(SANDBOX, "other"));
            assertEquals(0, probes.get());
            var cancel = open(vault, () -> {});
            assertNotEquals(scope, vault.scope());
            vault.type("mock-two");
            vault.press("secret_cancel");
            assertTrue(cancel.get(5, TimeUnit.SECONDS).contains("已取消"));
            assertEquals(saved, vault.revision(SANDBOX, "local"));
            var test = open(vault, () -> {});
            vault.type("mock-two");
            vault.press("secret_test");
            assertTrue(test.get(5, TimeUnit.SECONDS).contains("草稿列表可读"));
            assertEquals(1, probes.get());
            assertArrayEquals(new char[8], copy.get());
            assertNotEquals(saved, vault.revision(SANDBOX, "local"));
            var clear = open(vault, () -> {});
            vault.press("secret_clear");
            assertTrue(clear.get(5, TimeUnit.SECONDS).contains("已清除"));
            assertEquals(0, vault.revision(SANDBOX, "local"));
        }
    }

    @Test void lateIdentityChangeBlocksTestingAndShutdownWakesTheNextWaitingWorker() throws Exception {
        var valid = new AtomicBoolean(true);
        try (var vault = new ZenodoCredentials((site, token) -> fail("Unexpected connection"))) {
            var pending = open(vault, () -> { if (!valid.get()) throw new IOException("changed"); });
            vault.type("mock");
            valid.set(false);
            vault.press("secret_test");
            var failed = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, failed.getCause());
            assertEquals(0, vault.revision(SANDBOX, "local"));
            var next = open(vault, () -> {});
            vault.type("mock");
            vault.close();
            assertTrue(next.get(5, TimeUnit.SECONDS).contains("已取消"));
            assertFalse(vault.showing());
        }
    }
}
