package com.xenoamess.cyan_potion.laevateinn.codex;

import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Immutable opt-ins for one owner and conversation. An expired grant cannot start or continue a turn. */
public record CodexCapabilities(CodexAddons.Selection addons, boolean multiAgent, CodexMedia media,
                                BooleanSupplier authorized) {
    public static final CodexCapabilities NONE =
            new CodexCapabilities(CodexAddons.Selection.NONE, false, null, () -> true);

    public CodexCapabilities {
        Objects.requireNonNull(addons);
        Objects.requireNonNull(authorized);
    }

    public boolean enabled() {
        return multiAgent || media != null || !CodexAddons.Selection.NONE.equals(addons);
    }

    /** Whether this selection requires a separate native device login. */
    public boolean deviceLogin() { return CodexProcess.requiresLogin(this); }

    public boolean valid() {
        try {
            return authorized.getAsBoolean() && addons.valid();
        } catch (RuntimeException revoked) {
            return false;
        }
    }

    public void requireValid() throws IOException {
        if (!valid()) throw new IOException("The Codex extension grant has expired");
    }

    @Override public String toString() { return "CodexCapabilities[local]"; }
}
