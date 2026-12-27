package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
final class StudioConsentHandoffTest {
    private static final String PAPER = "paper_1";
    private final UUID prior = UUID.randomUUID();
    private final Profile target = login(UUID.randomUUID(), true);
    @TempDir Path profile;

    private static Profile login(UUID id, boolean selected) {
        return new Profile(id, "本机账号", Optional.of(new Account("same@example.test", true)),
                Optional.empty(), selected, false);
    }

    private Path index() { return profile.resolve("send-accounts.json"); }

    private StudioConsent bound() throws IOException {
        Files.writeString(index(), "{\"paper_1\":\"" + prior + "\",\"topics\":\"" + prior + "\"}");
        return new StudioConsent(profile);
    }

    @Test void paperNamedTopicsNeverUsesTheTopicPoolBindingOrRequiresTheOldLogin() throws IOException {
        var consent = bound();
        assertNull(consent.binding("topics"));
        Files.writeString(index(), "{\"paper:topics\":\"" + prior + "\",\"topics\":\"" + prior + "\"}");
        var starts = new AtomicInteger();
        consent.handoff("topics", prior, target, () -> List.of(target), () -> {
            assertEquals(target.id(), consent.binding("topics"));
            starts.incrementAndGet();
        });
        assertThrows(IOException.class, () -> consent.handoff("topics", prior, target,
                () -> List.of(target), starts::incrementAndGet));
        assertEquals(1, starts.get());
        assertEquals(target.id(), new StudioConsent(profile).binding("topics"));
        assertTrue(Files.readString(index()).contains("\"topics\":\"" + prior + "\""));
    }

    @Test void missingMalformedAndStaleBindingsCannotAuthorizeAHandoff() throws IOException {
        var consent = new StudioConsent(profile);
        assertNull(consent.binding(PAPER));
        StudioConsent.Transfer blocked = () -> fail("Unexpected transfer");
        assertThrows(IOException.class, () -> consent.handoff(PAPER, prior, target, () -> List.of(target), blocked));
        assertFalse(Files.exists(index()));
        bound();
        for (String invalid : new String[]{null, "", "paper:topics", "../topics", "x".repeat(97)}) {
            assertThrows(IOException.class, () -> consent.binding(invalid));
            assertThrows(IOException.class, () -> consent.handoff(invalid, prior, target, () -> List.of(target), blocked));
        }
        var original = login(prior, true);
        assertThrows(IOException.class, () -> consent.handoff(PAPER, null, target, () -> List.of(target), blocked));
        assertThrows(IOException.class, () -> consent.handoff(PAPER, prior, original, () -> List.of(original), blocked));
        assertEquals(prior, consent.binding(PAPER));
        Files.writeString(index(), "{");
        assertThrows(IOException.class, () -> consent.binding(PAPER));
        assertThrows(IOException.class, () -> consent.handoff(PAPER, prior, target, () -> List.of(target), blocked));
        assertEquals("{", Files.readString(index()));
    }

    @Test void prioritySelectionAndLoginInstanceMustSurviveTheBindingWrite() throws IOException {
        var consent = bound();
        String original = Files.readString(index());
        var replacement = login(target.id(), true);
        assertEquals(target, replacement);
        assertNotSame(target.identity().orElseThrow(), replacement.identity().orElseThrow());
        var paused = new Profile(target.id(), target.alias(), target.identity(), Optional.empty(), true, true);
        for (var changed : List.of(List.of(replacement), List.of(paused), List.of(login(prior, false), target),
                List.of(login(prior, true), target), List.<Profile>of())) {
            for (int validReads : new int[]{0, 1}) {
                var reads = new AtomicInteger();
                assertThrows(IOException.class, () -> consent.handoff(PAPER, prior, target,
                        () -> reads.getAndIncrement() < validReads ? List.of(target) : changed,
                        () -> fail("A stale login started work")));
                assertEquals(original, Files.readString(index()));
            }
        }
    }

    @Test void failedSchedulingRestoresTheBindingButDoesNotReactivateOldDialogs() throws IOException {
        var consent = bound();
        var old = new AtomicReference<ResearchSession.Edit>();
        consent.request(() -> List.of(target), (title, text, accept) -> old.set(accept),
                reason -> fail(reason), "another", "预览", "draft", approved -> fail("Stale preview"));
        var failure = new IOException("Schedule failed");
        assertSame(failure, assertThrows(IOException.class, () -> consent.handoff(PAPER, prior, target,
                () -> List.of(target), () -> { throw failure; })));
        old.get().accept("draft");
        assertNull(consent.binding("another"));
        assertEquals(prior, consent.binding(PAPER));
    }

    @Test void aNewPreviewDuringTheWriteSupersedesThePendingHandoff() throws IOException {
        var consent = bound();
        var next = new AtomicReference<ResearchSession.Edit>();
        var reads = new AtomicInteger();
        assertThrows(IOException.class, () -> consent.handoff(PAPER, prior, target, () -> {
            if (reads.incrementAndGet() == 2) {
                try {
                    assertEquals(target.id(), consent.binding(PAPER));
                    consent.request(() -> List.of(target), (title, text, accept) -> next.set(accept),
                            reason -> fail(reason), "another", "预览", "draft", approved -> {});
                } catch (IOException error) {
                    throw new AssertionError(error);
                }
            }
            return List.of(target);
        }, () -> fail("Superseded handoff started work")));
        next.get().accept("draft");
        assertEquals(target.id(), consent.binding("another"));
        assertEquals(prior, consent.binding(PAPER));
    }

    @Test void failedSchedulingCannotOverwriteANewerBinding() throws IOException {
        var consent = bound();
        UUID newer = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> consent.handoff(PAPER, prior, target, () -> List.of(target), () -> {
            Files.writeString(index(), "{\"paper_1\":\"" + newer + "\"}");
            throw new IllegalStateException("Local state changed");
        }));
        assertEquals(newer, consent.binding(PAPER));
    }

    @Test void twoWindowsCanOnlyStartOneNewDelegationFromTheSameBinding() throws Exception {
        bound();
        var gate = new CyclicBarrier(2);
        var started = new AtomicReference<UUID>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = List.of(target, login(UUID.randomUUID(), true)).stream().map(next -> pool.submit(() -> {
                gate.await();
                try {
                    new StudioConsent(profile).handoff(PAPER, prior, next, () -> List.of(next),
                            () -> assertTrue(started.compareAndSet(null, next.id())));
                    return true;
                } catch (IOException stale) {
                    return false;
                }
            })).toList();
            assertNotEquals(attempts.getFirst().get(), attempts.getLast().get());
        }
        assertNotNull(started.get());
        assertEquals(started.get(), new StudioConsent(profile).binding(PAPER));
    }
}
