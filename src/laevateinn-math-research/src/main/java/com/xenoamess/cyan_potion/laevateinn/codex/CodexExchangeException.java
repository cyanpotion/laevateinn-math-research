package com.xenoamess.cyan_potion.laevateinn.codex;

import java.io.IOException;
import java.io.Serial;

/**
 * A local protocol failure. The stage and reason are safe to log. None authorizes a replay.
 * Keep the original request reservation until its disposition has been reconciled.
 */
public final class CodexExchangeException extends IOException {
    @Serial private static final long serialVersionUID = 1L;

    /** BEFORE_WRITE is local to turn/start. Once WRITE begins the peer may have received data. */
    public enum Stage { BEFORE_WRITE, WRITE, REPLY, COMPLETION }

    /** Only a matching JSON-RPC error is an explicit rejection. No server text is retained. */
    public enum Reason {
        CLOSED, DISCONNECTED, PROCESS_EXITED, DEADLINE, WRITE_FAILED, MALFORMED, OVERFLOW, MISMATCH, REJECTED
    }

    private final Stage stage;
    private final Reason reason;
    private final CodexRpcError rpcError;
    private final boolean completedTool;

    CodexExchangeException(Stage stage, Reason reason) {
        this(stage, reason, CodexRpcError.NONE, false);
    }

    CodexExchangeException(CodexRpcError error) {
        this(Stage.REPLY, Reason.REJECTED, error, false);
    }

    private CodexExchangeException(Stage stage, Reason reason, CodexRpcError error, boolean completedTool) {
        super("Codex " + stage + " " + reason);
        this.stage = stage;
        this.reason = reason;
        this.rpcError = error;
        this.completedTool = completedTool;
    }

    CodexExchangeException afterCompletedTool() {
        return new CodexExchangeException(stage, reason, rpcError, true);
    }

    /** Verified execution in this attempt can settle acceptance without authorizing any answer. */
    public boolean completedTool() { return completedTool; }

    /** Operation awaiting evidence. */
    public Stage stage() { return stage; }

    /** Sanitized diagnostic category. */
    public Reason reason() { return reason; }

    /** Never retain the original RPC payload. */
    public CodexRpcError rpcError() { return rpcError; }

    /** The native app-server explicitly refused an oversized turn/start or turn/steer input. */
    public boolean inputTooLong() { return rpcError == CodexRpcError.INPUT_TOO_LONG; }
}
