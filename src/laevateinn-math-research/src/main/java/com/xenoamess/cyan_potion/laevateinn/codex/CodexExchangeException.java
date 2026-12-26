package com.xenoamess.cyan_potion.laevateinn.codex;

import java.io.IOException;
import java.io.Serial;

/**
 * A local protocol failure. The stage and reason are safe to log. None authorizes a replay.
 * Keep the original request reservation until its disposition has been reconciled.
 */
public final class CodexExchangeException extends IOException {
    @Serial private static final long serialVersionUID = 1L;

    /** Which operation could not be confirmed. A write may have reached the peer in part. */
    public enum Stage { WRITE, REPLY, COMPLETION }

    /** Only a matching JSON-RPC error is an explicit rejection. No server text is retained. */
    public enum Reason { CLOSED, DISCONNECTED, DEADLINE, WRITE_FAILED, MALFORMED, OVERFLOW, MISMATCH, REJECTED }

    private final Stage stage;
    private final Reason reason;

    CodexExchangeException(Stage stage, Reason reason) {
        super("Codex " + stage + " " + reason);
        this.stage = stage;
        this.reason = reason;
    }

    /** Operation awaiting evidence. */
    public Stage stage() { return stage; }

    /** Sanitized diagnostic category. */
    public Reason reason() { return reason; }
}
