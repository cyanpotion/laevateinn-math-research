package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.DrawSources;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Receipts identify an already authorized draw. No prompts, tokens or retry authority are stored. */
final class StudioDrawRequest implements ResponseActivity, DrawSources {
    private final Path profile;
    private final Consumer<String> output;
    private final boolean codex;
    private final int count;
    private UUID id;
    private String request = "", response = "", thread = "", turn = "";
    private long sequence = -1, persisted = -1;
    private boolean finished, saveFailed, started;
    private List<String> opened, references = List.of();

    StudioDrawRequest(Path profile, Consumer<String> output, boolean codex, int count) {
        this.profile = profile;
        this.output = output;
        this.codex = codex;
        this.count = count;
    }

    void bind(UUID value) {
        if (id != null || finished) throw new IllegalStateException();
        id = Objects.requireNonNull(value);
    }

    @Override public UUID clientRequestId() { return id; }

    @Override public void accept(String text) { output.accept(text); }

    // Keep page evidence separate from the durable request identifiers and the public text stream.
    @Override public synchronized void drawSources(List<String> pages, List<String> cited) {
        if (finished || id == null || opened != null) return;
        opened = publicPages(pages);
        references = publicPages(cited).stream().filter(page -> !opened.contains(page)).toList();
    }

    private static List<String> publicPages(List<String> pages) {
        return pages.stream().flatMap(page -> ResponsesClient.publicPage(page).stream())
                .distinct().limit(128).toList();
    }

    synchronized List<String> searchSources() { return opened == null ? List.of() : opened; }

    synchronized List<String> searchReferences() { return references; }

    @Override public void activity(Phase phase) {
        if (phase == Phase.CONNECTING) start();
        if (output instanceof ResponseActivity listener) listener.activity(phase);
    }

    private synchronized void start() {
        if (!finished && id != null && !started) save();
    }

    @Override public synchronized void receipt(Receipt value) {
        if (finished || codex || id == null || !id.equals(value.clientRequestId())
                || value.sequenceNumber() < sequence
                || !request.isEmpty() && !request.equals(value.requestId())
                || !response.isEmpty() && !response.equals(value.responseId())) return;
        boolean changed = !request.equals(value.requestId()) || !response.equals(value.responseId());
        request = value.requestId();
        response = value.responseId();
        sequence = value.sequenceNumber();
        if (!started || changed || sequence >= persisted + 128) save();
        if (output instanceof ResponseActivity listener) listener.receipt(value);
    }

    synchronized void nativeTurn(String threadId, String turnId) {
        if (finished || !codex || id == null || !thread.isEmpty()
                || !valid(threadId) || !valid(turnId)) return;
        thread = threadId;
        turn = turnId;
        save();
    }

    private static boolean valid(String text) {
        if (text == null || text.length() != 36) return false;
        try {
            return UUID.fromString(text).toString().equalsIgnoreCase(text);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    synchronized void finish() {
        if (!finished && started && (saveFailed || persisted != sequence)) save();
        finished = true;
    }

    synchronized boolean saveFailed() { return saveFailed; }

    private void save() {
        started = true;
        String row = String.join("\t", id.toString(), codex ? "CODEX" : "DIRECT", Integer.toString(count),
                request, response, Long.toString(sequence), thread, turn);
        try {
            ProfileFiles.write(profile, "draw-requests", id.toString(), row.getBytes(UTF_8));
            persisted = sequence;
            saveFailed = false;
        } catch (IOException | RuntimeException unavailable) {
            saveFailed = true; // A diagnostic failure must not discard a valid answer.
        }
    }
}
