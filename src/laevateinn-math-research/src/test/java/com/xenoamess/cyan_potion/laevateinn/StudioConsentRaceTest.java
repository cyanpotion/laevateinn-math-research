package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.dispatch.DiscussionLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
final class StudioConsentRaceTest {
    private static final String PAPER = "one-paper";
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path profile;

    private record Prompt(String title, String text, ResearchSession.Edit submit) {
        void confirm() throws IOException { submit.accept(text); }
    }

    /** Two windows share the files, but each holds its own selection, pending dialog and ledger instance. */
    private final class Window {
        final Profile account = new Profile(UUID.randomUUID(), "local", Optional.of(new Account("same@example.test", true)),
                Optional.empty(), true, false);
        final StudioConsent consent = new StudioConsent(profile);
        final DiscussionLedger ledger = new DiscussionLedger(profile);
        Prompt dialog;
        String status = "";

        Prompt preview(String scope) throws IOException {
            consent.request(() -> List.of(account), (title, text, accept) -> dialog = new Prompt(title, text, accept),
                    message -> status = message, scope, "test", "synthetic sample", approved -> ledger.begin(account.id(), scope));
            return dialog;
        }

        Optional<UUID> pending() throws IOException { return ledger.pending(account.id(), PAPER); }
    }

    private Path index() { return profile.resolve("send-accounts.json"); }

    private static void together(Prompt left, Prompt right) throws Exception {
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> { gate.await(); left.confirm(); return null; });
            var second = pool.submit(() -> { gate.await(); right.confirm(); return null; });
            first.get();
            second.get();
        }
    }

    @Test void concurrentFirstApprovalCreatesOneReceiptAndTheOtherWindowMustReconfirm() throws Exception {
        var left = new Window();
        var right = new Window();
        together(left.preview(PAPER), right.preview(PAPER));
        Window winner = left.pending().isPresent() ? left : right;
        Window other = winner == left ? right : left;
        UUID receipt = winner.pending().orElseThrow();
        assertTrue(other.pending().isEmpty());
        assertTrue(other.status.contains("重新预览"));
        assertEquals(winner.account.id().toString(), JSON.readTree(index().toFile()).path(PAPER).textValue());

        other.preview(PAPER).confirm();
        assertTrue(other.dialog.title().contains("新账号"));
        assertTrue(other.pending().isEmpty());
        other.dialog.confirm();
        assertTrue(other.pending().isPresent());
        assertEquals(receipt, winner.pending().orElseThrow());
    }

    @Test void simultaneousApprovalsForDifferentScopesNeverLoseABinding() throws Exception {
        var first = new Window();
        var second = new Window();
        together(first.preview(PAPER), second.preview("topics"));
        var saved = JSON.readTree(index().toFile());
        assertEquals(2, saved.size());
        assertEquals(first.account.id().toString(), saved.path(PAPER).textValue());
        assertEquals(second.account.id().toString(), saved.path("topics").textValue());
    }

    @Test void oldSwitchConfirmationCannotOverwriteAnotherRegistrationOrCreateAReceipt() throws Exception {
        var original = new Window();
        original.preview(PAPER).confirm();
        var waiting = new Window();
        waiting.preview(PAPER).confirm();
        var stale = waiting.dialog;
        var switched = new Window();
        switched.preview(PAPER).confirm();
        switched.dialog.confirm();
        stale.confirm();
        stale.confirm();
        assertTrue(waiting.pending().isEmpty());
        assertTrue(waiting.status.contains("重新预览"));
        assertEquals(switched.account.id().toString(), JSON.readTree(index().toFile()).path(PAPER).textValue());
    }

    @Test void corruptionBetweenPreviewAndConfirmationNeverResetsTheOwner() throws Exception {
        var original = new Window();
        original.preview(PAPER).confirm();
        String saved = Files.readString(index());
        for (String broken : List.of("{}", "null", "{", saved + saved, saved.replace(original.account.id().toString(), "bad"))) {
            var other = new Window();
            other.preview(PAPER).confirm();
            Files.writeString(index(), broken);
            assertThrows(IOException.class, other.dialog::confirm);
            assertThrows(IOException.class, () -> new Window().preview(PAPER));
            assertTrue(other.pending().isEmpty());
            assertEquals(broken, Files.readString(index()));
            Files.writeString(index(), saved);
        }
    }

    @Test void aReplayedApprovalCannotStartAnotherRequestAfterTheFirstWasReconciled() throws Exception {
        var window = new Window();
        Prompt prompt = window.preview(PAPER);
        together(prompt, prompt);
        var otherLedger = new DiscussionLedger(profile);
        UUID first = window.pending().orElseThrow();
        otherLedger.resolve(window.account.id(), PAPER, first);
        prompt.confirm();
        assertTrue(window.pending().isEmpty());
        window.preview(PAPER).confirm();
        UUID next = window.pending().orElseThrow();
        assertNotEquals(first, next);
        assertThrows(IOException.class, () -> otherLedger.resolve(window.account.id(), PAPER, first));
        assertEquals(next, window.pending().orElseThrow());
    }
}
