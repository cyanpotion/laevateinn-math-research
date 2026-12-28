package com.xenoamess.cyan_potion.laevateinn;

import java.awt.FontMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Complete local preview shared by authorization and account handoff. Only the game thread publishes pages. */
final class StudioPreviewLayout {
    private static final int BATCH = 4_096;
    private static final Pattern BREAK = Pattern.compile("\\R");

    private record Pages(List<String> notes, List<String> rows) {}

    private Pages content;
    private Thread worker;
    private boolean failed;

    boolean ready() { return content != null; }
    boolean failed() { return failed; }
    List<String> notes() { return ready() ? content.notes() : List.of(); }
    List<String> rows() { return ready() ? content.rows() : List.of(); }

    void cancel() {
        if (worker != null) worker.interrupt();
        worker = null;
        content = null;
        failed = false;
    }

    // Only split at complete hard breaks. A chunk ending in a newline has exactly the
    // same rows as it would inside wrap(), including intentional blank paragraphs.
    private static List<String> wrap(FontMetrics metrics, String text) {
        if (text.length() <= BATCH) return StudioTransferPanel.wrap(metrics, text);
        var rows = new ArrayList<String>();
        var breaks = BREAK.matcher(text);
        for (int start = 0; start < text.length();) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            int end = text.length() - start > BATCH && breaks.find(start + BATCH) ? breaks.end() : text.length();
            rows.addAll(StudioTransferPanel.wrap(metrics, text.substring(start, end)));
            start = end;
        }
        return rows;
    }

    private static Pages layout(FontMetrics metrics, String title, String payload) {
        var titleRows = wrap(metrics, title);
        var body = wrap(metrics, payload);
        int pinned = Math.min(2, titleRows.size());
        if (pinned < titleRows.size()) body.addAll(0, titleRows.subList(pinned, titleRows.size()));
        return new Pages(List.copyOf(titleRows.subList(0, pinned)), body);
    }

    void prepare(FontMetrics metrics, String title, String payload, Consumer<Runnable> onGameThread) {
        if (ready() || worker != null || failed) return;
        if (onGameThread == null || (long) title.length() + payload.length() <= BATCH) {
            content = layout(metrics, title, payload);
            return;
        }
        // Snapshot the chosen text here. A new choice may be active by the time the result is delivered.
        worker = Thread.ofVirtual().name("preview-layout").unstarted(() -> {
            Thread job = Thread.currentThread();
            try {
                Pages result = layout(metrics, title, payload);
                if (!job.isInterrupted()) onGameThread.accept(() -> publish(job, result));
            } catch (CancellationException cancelled) {
                // Closing the panel or changing its material revoked this job's right to publish.
            } catch (RuntimeException failure) {
                onGameThread.accept(() -> publish(job, null));
            }
        });
        worker.start();
    }

    private void publish(Thread job, Pages result) {
        if (worker != job) return;
        worker = null;
        content = result;
        failed = result == null;
    }
}
