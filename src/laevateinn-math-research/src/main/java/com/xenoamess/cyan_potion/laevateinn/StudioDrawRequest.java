package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Receipts identify an already authorized draw. No prompts, tokens or retry authority are stored. */
final class StudioDrawRequest implements ResponseActivity {
    private final Path profile;
    private final Consumer<String> output;
    private final boolean codex;
    private final int count;
    private UUID id;
    private String request = "", response = "", thread = "", turn = "";
    private long sequence = -1, persisted = -1;
    private boolean finished, saveFailed, started;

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
