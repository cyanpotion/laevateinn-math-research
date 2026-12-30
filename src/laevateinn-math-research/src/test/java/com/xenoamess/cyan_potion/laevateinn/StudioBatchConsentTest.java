package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StudioBatchConsentTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PAYLOAD = "请核对以下两篇论文。\nPrivate material\n";
    private static final String FIRST = UUID.randomUUID().toString();
    private static final String SECOND = UUID.randomUUID().toString();
    private static final List<String> BOTH = List.of(FIRST, SECOND);
    private static final Profile A = account(UUID.randomUUID(), "本机甲");
    private static final Profile B = account(UUID.randomUUID(), "本机乙");
    private static final Profile PAUSED = new Profile(A.id(), A.alias(), A.identity(), Optional.empty(), true, true);
    @TempDir Path profile;

    private record Prompt(String title, String text, ResearchSession.Edit action) {
        void confirm() throws IOException { action.accept(text); }
    }

    private final List<Prompt> dialogs = new ArrayList<>();
    private final List<String> handoffs = new CopyOnWriteArrayList<>();
    private final List<String> notices = new CopyOnWriteArrayList<>();
    private final StudioConsent.Dialog editor = (title, text, action) -> dialogs.add(new Prompt(title, text, action));

    private static Profile account(UUID id, String alias) {
        return new Profile(id, alias, Optional.of(new Account("same@example.test", true)), Optional.empty(), true, false);
    }

    private Path index() { return profile.resolve("send-accounts.json"); }

    private void batch(StudioConsent consent, Profile selected, List<String> scopes) throws IOException {
        consent.bindBatch(scopes, selected, () -> List.of(selected), () -> handoffs.add(selected.alias()));
    }

    private Prompt single(StudioConsent consent, String scope, Profile selected) throws IOException {
        consent.request(() -> List.of(selected), editor, notices::add, scope, "核对单篇", PAYLOAD, handoffs::add);
        return dialogs.getLast();
    }

    @Test void onlyCanonicalDistinctPaperIdsCanBeScheduled() throws IOException {
        var consent = new StudioConsent(profile);
        var papers = IntStream.range(0, 101).mapToObj(i -> UUID.randomUUID().toString()).toList();
        var duplicateLast = new ArrayList<>(papers);
        duplicateLast.set(100, papers.getFirst());
        for (var invalid : Arrays.asList(null, List.<String>of(), List.of(FIRST, FIRST),
                Arrays.asList(FIRST, null), List.of("topics"), List.of("paper:topics"),
                List.of("paper_1"), List.of("1-1-1-1-1"), List.of("f".repeat(36)),
                List.of("ABCD1234-ABCD-ABCD-ABCD-123456781234"), duplicateLast)) {
            assertThrows(IOException.class, () -> batch(consent, A, invalid));
        }
        assertTrue(handoffs.isEmpty());
        assertFalse(Files.exists(index()));
        batch(consent, A, papers);
        assertEquals(List.of(A.alias()), handoffs);
        var bound = JSON.readTree(index().toFile());
        assertEquals(101, bound.size());
        assertEquals(A.id().toString(), bound.path(papers.getLast()).textValue());
    }

    @Test void batchUsesTheOriginalIdsAndStoresNoAccountDetails() throws IOException {
        var consent = new StudioConsent(profile);
        var mutable = new ArrayList<>(BOTH);
        consent.bindBatch(mutable, A, () -> {
            mutable.clear();
            mutable.add("topics");
            return List.of(A);
        }, () -> handoffs.add(A.alias()));
        assertEquals(List.of(A.alias()), handoffs);
        var stored = JSON.readTree(index().toFile());
        assertEquals(2, stored.size());
        for (String key : BOTH) assertEquals(A.id().toString(), stored.path(key).textValue());
        assertFalse(stored.toString().contains("example.test") || stored.toString().contains(A.alias()));
        batch(consent, A, BOTH);
        assertEquals(2, handoffs.size());
    }

    @Test void startingABatchInvalidatesAPreviousUnrelatedPreview() throws IOException {
        var consent = new StudioConsent(profile);
        var oldSingle = single(consent, FIRST, A);
        batch(consent, A, BOTH);
        oldSingle.confirm();
        assertEquals(List.of(A.alias()), handoffs);
    }

    @Test void ambiguousRevokedPausedOrReauthenticatedRegistrationsNeverDelegate() {
        var consent = new StudioConsent(profile);
        var revoked = new Profile(A.id(), A.alias(), Optional.of(new Account("same@example.test", false)),
                Optional.empty(), true, false);
        for (var unavailable : List.of(List.<Profile>of(), List.of(A, B), List.of(revoked), List.of(PAUSED),
                List.of(B), List.of(account(A.id(), A.alias())))) {
            assertThrows(IOException.class, () -> consent.bindBatch(BOTH, A,
                    () -> unavailable, () -> handoffs.add(A.alias())));
        }
        assertTrue(handoffs.isEmpty());
        assertFalse(Files.exists(index()));
    }

    @Test void sameOwnerAndUnrelatedScopesArePreservedButConflictsRejectTheWholeBatch() throws IOException {
        var consent = new StudioConsent(profile);
        single(consent, "topics", B).confirm();
        single(consent, FIRST, A).confirm();
        var before = Files.readString(index());
        var conflict = assertThrows(StudioConsent.Unavailable.class, () -> batch(consent, B, BOTH));
        assertEquals(2, dialogs.size());
        assertTrue(conflict.getMessage().contains("逐篇"));
        assertEquals(before, Files.readString(index()));
        batch(consent, A, BOTH);
        var data = JSON.readTree(index().toFile());
        assertEquals(3, data.size());
        assertEquals(B.id().toString(), data.path("topics").textValue());
        for (String id : BOTH) assertEquals(A.id().toString(), data.path(id).textValue());
    }

    private void attempt(CyclicBarrier barrier, Profile owner, List<String> ids) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try {
            batch(new StudioConsent(profile), owner, ids);
        } catch (StudioConsent.Unavailable conflict) {
            notices.add(conflict.getMessage());
        }
    }

    @Test void simultaneousWindowsCanOnlyCommitOneOfTwoOverlappingBatches() throws Exception {
        var third = UUID.randomUUID().toString();
        var barrier = new CyclicBarrier(2);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = threads.submit(() -> { attempt(barrier, A, BOTH); return null; });
            var two = threads.submit(() -> { attempt(barrier, B, List.of(SECOND, third)); return null; });
            one.get();
            two.get();
        }
        assertEquals(1, handoffs.size());
        assertTrue(notices.getLast().contains("逐篇"));
        var data = JSON.readTree(index().toFile());
        var winner = handoffs.getFirst().equals(A.alias()) ? A : B;
        assertEquals(2, data.size());
        assertEquals(winner.id().toString(), data.path(SECOND).textValue());
        assertEquals(winner.id().toString(), data.path(winner == A ? FIRST : third).textValue());
    }

    @Test void lossOfAuthorizationAtHandoffRestoresAllPreviousAssociations() throws IOException {
        var consent = new StudioConsent(profile);
        Supplier<List<Profile>> duringWrite = () -> {
            try {
                return Files.exists(index()) && Files.readString(index()).contains(SECOND) ? List.of(PAUSED) : List.of(A);
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        };
        assertThrows(IOException.class, () -> consent.bindBatch(BOTH, A, duringWrite, () -> handoffs.add(A.alias())));
        assertFalse(Files.exists(index()));
        assertTrue(handoffs.isEmpty());
        single(consent, "topics", B).confirm();
        single(consent, FIRST, A).confirm();
        var original = Files.readString(index());
        assertThrows(IOException.class, () -> consent.bindBatch(BOTH, A, duringWrite, () -> handoffs.add(A.alias())));
        assertEquals(original, Files.readString(index()));
        assertEquals(2, handoffs.size());
    }

    @Test void changedSettingsAtHandoffRestoreEarlierBindings() throws IOException {
        var consent = new StudioConsent(profile);
        batch(consent, A, List.of(FIRST));
        var before = Files.readString(index());
        assertThrows(IOException.class, () -> consent.bindBatch(BOTH, A, () -> List.of(A), () -> {
            assertEquals(A.id(), consent.binding(SECOND));
            throw new IOException("Queue was reordered");
        }));
        assertEquals(before, Files.readString(index()));
    }

    @Test void damagedStorageAndWriterLockFailureDoNotHandOffTheBatch() throws IOException {
        var consent = new StudioConsent(profile);
        Path lock = Files.createDirectory(profile.resolve("send-accounts.lock"));
        assertThrows(IOException.class, () -> batch(consent, A, BOTH));
        assertFalse(Files.exists(index()));
        Files.delete(lock);
        Files.writeString(index(), "{bad data}");
        assertThrows(IOException.class, () -> batch(consent, A, BOTH));
        assertEquals("{bad data}", Files.readString(index()));
        assertTrue(handoffs.isEmpty());
    }
}
