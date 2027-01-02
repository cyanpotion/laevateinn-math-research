package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioQuestions.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Game-thread snapshots. Selection changes never replay requests or transfer drafts to another account. */
final class StudioQuestionHistory implements AutoCloseable {
    private ResearchSession room;
    private UUID account;
    private String owner, shelf;
    private PaperStore store;
    private PaperQuestions papers;

    boolean sync(ResearchSession room, List<Entry> inbox) {
        UUID selected = room.advisor.selectedAccount().orElse(null);
        PaperStore current = room.notebook == null ? null : room.notebook.store();
        if (Objects.equals(account, selected) && current == store) return false;
        close();
        this.room = room;
        account = selected;
        store = current;
        boolean changed = inbox.removeIf(e -> !StudioQuestions.matches(room, e));
        if (account == null || current == null) return changed;
        owner = StudioChatArchive.recipient(account);
        shelf = hash(StudioDeskResume.pathKey(room.collection.toAbsolutePath().normalize()));
        var initial = inbox.size();
        room.chat.dialogue.restoreQuestions((thread, record) -> {
            if (record.owner().equals(owner) && (record.shelf().isEmpty() || record.shelf().equals(shelf))
                    && inbox.stream().noneMatch(e -> e.chatThread == thread && record.equals(e.saved)))
                inbox.add(restore(thread, record));
        });
        try {
            papers = new PaperQuestions(room.profile, owner, shelf);
            for (var record : papers.records.values()) inbox.add(restore(-1, record));
        } catch (IOException | RuntimeException invalid) {
            papers = null;
            room.message = room.language.texts().get("questions.archiveError");
        }
        return changed || initial != inbox.size();
    }

    private Entry restore(int thread, StudioQuestionRecord record) {
        var card = Card.restored(record.item(), record.questions(), record.async(), record.blocking());
        card.restrictInput(record.scope().publication() ? StudioSubmissionModel::safe : StudioDialogue::safe);
        if (record.scope() == StudioQuestionScope.PREPRINT) card.restrictInput(StudioPreprintThread::allowed);
        boolean plain = record.paper().isEmpty();
        var source = plain ? (room.language.english() ? "Chat " : "聊天 ") + thread : record.paper();
        var entry = new Entry(room, account, source, plain ? null : store, card, record.scope(), record.edition(),
                thread, record.documents());
        entry.saved = record;
        entry.embedded = record.embedded();
        entry.question = record.cursor();
        for (int i = 0; i < entry.inputs.size(); i++) entry.inputs.get(i).replace(record.answers().get(i));
        return entry;
    }

    void checkpoint(Entry entry, boolean remove) {
        if (room == null || !entry.owner.equals(account) || entry.store != null && entry.store != store) return;
        var next = remove ? null : snapshot(entry);
        if (Objects.equals(next, entry.saved)) return;
        var record = next == null ? entry.saved : next;
        if (entry.knownChat) room.chat.dialogue.question(entry.chatThread, record, next == null);
        else if (papers != null && entry.scope != StudioQuestionScope.CHAT) papers.update(record, next == null, room);
        entry.saved = next;
    }

    private StudioQuestionRecord snapshot(Entry entry) {
        var card = entry.card;
        if (!entry.drafts || entry.dispatching || card.approval() != null || card.mcp() != null
                || card.itemId() == null || card.questions().isEmpty() || card.questions().stream().anyMatch(q -> q.secret())
                || card.status() != Status.OPEN && !entry.late()
                || entry.scope == StudioQuestionScope.CHAT && !entry.knownChat) return null;
        var answers = entry.inputs.stream().map(StudioChatInput::text)
                .map(text -> StudioQuestionRecord.safe(text) && card.permitted(text) ? text : "").toList();
        try {
            return new StudioQuestionRecord(owner, entry.scope, entry.store == null ? "" : shelf,
                    entry.store == null ? "" : entry.source, entry.edition, entry.embedded, entry.documents, card.itemId(),
                    card.async(), card.blocking(), card.questions(), entry.question, answers);
        } catch (IllegalArgumentException sensitive) {
            return null;
        }
    }

    @Override public void close() {
        if (papers != null) papers.writer.join();
        papers = null;
    }

    private static String hash(String value) { return StudioReadTools.hash(value.getBytes(UTF_8)); }

    /** The paper inbox has no chat history entry. Save it atomically outside the manuscript and its Git tree. */
    private static final class PaperQuestions {
        final LinkedHashMap<List<?>, StudioQuestionRecord> records = new LinkedHashMap<>();
        final Path profile;
        final String key;
        private volatile List<StudioQuestionRecord> latest;
        private CompletableFuture<Void> writer = CompletableFuture.completedFuture(null);
        private byte[] expected;
        private boolean stale;

        PaperQuestions(Path profile, String owner, String shelf) throws IOException {
            this.profile = profile;
            key = hash(owner + "/" + shelf);
            expected = ProfileFiles.readQuestions(profile, key).orElse(null);
            if (expected == null) return;
            var text = new String(expected, UTF_8);
            int newline = text.indexOf('\n');
            String body = text.substring(newline + 1);
            if (!Arrays.equals(expected, encode(body))) throw new IOException();
            for (var record : StudioQuestionRecord.decode(body, false)) {
                if (!record.owner().equals(owner) || !record.shelf().equals(shelf)) throw new IOException();
                records.put(record.key(), record);
            }
        }

        private byte[] encode(String body) {
            return ("pending-questions-v1\t" + hash(key + "\n" + body) + "\n" + body).getBytes(UTF_8);
        }

        void update(StudioQuestionRecord record, boolean remove, ResearchSession room) {
            if (remove) records.remove(record.key());
            else records.put(record.key(), record);
            var snapshot = latest = List.copyOf(records.values());
            writer = writer.thenRunAsync(() -> {
                if (stale || latest != snapshot) return;
                try {
                    var bytes = encode(StudioQuestionRecord.encode(snapshot));
                    ProfileFiles.updateQuestions(profile, key, previous -> {
                        if (!Arrays.equals(expected, previous.orElse(null))) {
                            stale = true;
                            throw new IOException();
                        }
                        return bytes;
                    });
                    expected = bytes;
                } catch (IOException | RuntimeException unavailable) {
                    room.questionUpdate(() -> room.message = room.language.texts().get("questions.archiveError"));
                }
            }, Thread::startVirtualThread);
        }
    }
}
