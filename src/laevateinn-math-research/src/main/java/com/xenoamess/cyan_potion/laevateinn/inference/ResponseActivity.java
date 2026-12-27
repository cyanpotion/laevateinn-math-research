package com.xenoamess.cyan_potion.laevateinn.inference;

import java.util.function.Consumer;

/**
 * Receives visible text and payload-free activity updates on the requesting thread.
 * After the headers, a stream stops after 150 seconds without bytes or 10 minutes
 * without a recognized response event. Keepalives only extend the byte deadline.
 * The terminal frame allows 150 seconds for a clean end. Stalls never cause a retry.
 */
public interface ResponseActivity extends Consumer<String> {
    enum Phase {
        CONNECTING, CONNECTED, ACCEPTED, SEARCHING, SEARCHED, GENERATING, COMPLETED, HEARTBEAT, STALLED
    }

    /** Text is provisional until COMPLETED, which requires a clean end and a validated result. */
    void activity(Phase phase);
}
