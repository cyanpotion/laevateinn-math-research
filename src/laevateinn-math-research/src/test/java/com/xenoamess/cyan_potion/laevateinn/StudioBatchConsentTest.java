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

    private Prompt batch(StudioConsent consent, Profile selected, List<String> scopes) throws IOException {
        int before = dialogs.size();
        consent.requestBatch(() -> List.of(selected), editor, notices::add, scopes, PAYLOAD,
                value -> handoffs.add(selected.alias() + value));
        assertEquals(before + 1, dialogs.size());
        return dialogs.getLast();
    }

    private Prompt single(StudioConsent consent, String scope, Profile selected) throws IOException {
        consent.request(() -> List.of(selected), editor, notices::add, scope, "核对单篇", PAYLOAD, handoffs::add);
        return dialogs.getLast();
    }

    @Test void onlyCanonicalDistinctPaperIdsAndNonemptyPreviewsCanBeApproved() throws IOException {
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
        assertThrows(IOException.class,
                () -> consent.requestBatch(() -> List.of(A), editor, notices::add, BOTH, "  ", handoffs::add));
        assertTrue(dialogs.isEmpty());
        assertFalse(Files.exists(index()));
        var dialog = batch(consent, A, papers);
        assertTrue(dialog.title().contains("101 篇"));
        dialog.confirm();
        var bound = JSON.readTree(index().toFile());
        assertEquals(101, bound.size());
        assertEquals(A.id().toString(), bound.path(papers.getLast()).textValue());
    }

    @Test void previewPinsTheListAndDisplaysOnlyTheSelectedAliasCountAndOriginalPayload() throws IOException {
        var consent = new StudioConsent(profile);
        var mutable = new ArrayList<>(BOTH);
        var prompt = batch(consent, A, mutable);
        assertTrue(prompt.title().contains(A.alias()));
        assertTrue(prompt.title().contains("2 篇"));
        assertFalse(prompt.title().contains("example.test"));
        assertEquals(PAYLOAD, prompt.text());
        assertFalse(Files.exists(index()));
        mutable.clear();
        mutable.add("topics");
        prompt.confirm();
        prompt.confirm();
        assertEquals(List.of(A.alias() + PAYLOAD), handoffs);
        var stored = JSON.readTree(index().toFile());
        assertEquals(2, stored.size());
        for (String key : BOTH) assertEquals(A.id().toString(), stored.path(key).textValue());
        assertFalse(stored.toString().contains("Private") || stored.toString().contains(A.alias()));
        batch(consent, A, BOTH).confirm();
        assertEquals(2, handoffs.size());
    }

    @Test void editedOrSupersededDialogsCannotAuthorizeAnySubmission() throws IOException {
        var consent = new StudioConsent(profile);
        var edited = batch(consent, A, BOTH);
        edited.action().accept(PAYLOAD.strip());
        edited.confirm();
        var oldBatch = batch(consent, A, BOTH);
        var oldSingle = single(consent, FIRST, A);
        oldBatch.confirm();
        var latest = batch(consent, A, BOTH);
        oldSingle.confirm();
        assertTrue(handoffs.isEmpty());
        assertFalse(Files.exists(index()));
        latest.confirm();
        assertEquals(List.of(A.alias() + PAYLOAD), handoffs);
    }

    @Test void ambiguousRevokedPausedOrReauthenticatedRegistrationsNeverDelegate() throws IOException {
        var consent = new StudioConsent(profile);
        var revoked = new Profile(A.id(), A.alias(), Optional.of(new Account("same@example.test", false)),
                Optional.empty(), true, false);
        for (var unavailable : List.of(List.<Profile>of(), List.of(A, B), List.of(revoked), List.of(PAUSED))) {
            consent.requestBatch(() -> unavailable, editor, notices::add, BOTH, PAYLOAD, handoffs::add);
        }
        assertTrue(dialogs.isEmpty());
        for (var replacement : List.of(B, PAUSED, revoked, account(A.id(), A.alias()))) {
            var rows = new ArrayList<>(List.of(A));
            consent.requestBatch(() -> rows, editor, notices::add, BOTH, PAYLOAD, handoffs::add);
            rows.set(0, replacement);
            dialogs.getLast().confirm();
            assertTrue(notices.getLast().contains("重新预览"));
        }
        assertTrue(handoffs.isEmpty());
        assertFalse(Files.exists(index()));
    }

    @Test void sameOwnerAndUnrelatedScopesArePreservedButConflictsRejectTheWholeBatch() throws IOException {
        var consent = new StudioConsent(profile);
        single(consent, "topics", B).confirm();
        single(consent, FIRST, A).confirm();
        var before = Files.readString(index());
        consent.requestBatch(() -> List.of(B), editor, notices::add, BOTH, PAYLOAD, handoffs::add);
        assertEquals(2, dialogs.size());
        assertTrue(notices.getLast().contains("逐篇"));
        assertEquals(before, Files.readString(index()));
        batch(consent, A, BOTH).confirm();
        var data = JSON.readTree(index().toFile());
        assertEquals(3, data.size());
        assertEquals(B.id().toString(), data.path("topics").textValue());
        for (String id : BOTH) assertEquals(A.id().toString(), data.path(id).textValue());
    }

    @Test void simultaneousWindowsCanOnlyCommitOneOfTwoOverlappingBatches() throws Exception {
        var left = batch(new StudioConsent(profile), A, BOTH);
        var third = UUID.randomUUID().toString();
        var right = batch(new StudioConsent(profile), B, List.of(SECOND, third));
        var barrier = new CyclicBarrier(2);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = threads.submit(() -> { barrier.await(5, TimeUnit.SECONDS); left.confirm(); return null; });
            var two = threads.submit(() -> { barrier.await(5, TimeUnit.SECONDS); right.confirm(); return null; });
            one.get();
            two.get();
        }
        assertEquals(1, handoffs.size());
        assertTrue(notices.getLast().contains("逐篇"));
        var data = JSON.readTree(index().toFile());
        var winner = handoffs.getFirst().equals(A.alias() + PAYLOAD) ? A : B;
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
        consent.requestBatch(duringWrite, editor, notices::add, BOTH, PAYLOAD, handoffs::add);
        dialogs.getLast().confirm();
        assertFalse(Files.exists(index()));
        assertTrue(handoffs.isEmpty());
        single(consent, "topics", B).confirm();
        single(consent, FIRST, A).confirm();
        var original = Files.readString(index());
        consent.requestBatch(duringWrite, editor, notices::add, BOTH, PAYLOAD, handoffs::add);
        dialogs.getLast().confirm();
        assertEquals(original, Files.readString(index()));
        assertEquals(2, handoffs.size());
    }

    @Test void damagedStorageAndWriterLockFailureDoNotHandOffTheBatch() throws IOException {
        var consent = new StudioConsent(profile);
        var pending = batch(consent, A, BOTH);
        Files.createDirectory(profile.resolve("send-accounts.lock"));
        assertThrows(IOException.class, pending::confirm);
        assertFalse(Files.exists(index()));
        Files.writeString(index(), "{bad data}");
        assertThrows(IOException.class, () -> batch(consent, A, BOTH));
        assertEquals("{bad data}", Files.readString(index()));
        assertTrue(handoffs.isEmpty());
    }
}
