package com.xenoamess.cyan_potion.laevateinn.inference;

import java.util.function.Consumer;

/**
 * Receives visible text and payload-free activity updates on the requesting thread.
 * Opts in to a 150-second body idle limit after the HTTP headers. Heartbeats count
 * as activity. A stalled stream is closed without retrying.
 */
public interface ResponseActivity extends Consumer<String> {
    enum Phase {
        CONNECTING, CONNECTED, ACCEPTED, SEARCHING, SEARCHED, GENERATING, COMPLETED, HEARTBEAT, STALLED
    }

    /** Text is provisional until COMPLETED, which requires a clean end and a validated result. */
    void activity(Phase phase);
}
