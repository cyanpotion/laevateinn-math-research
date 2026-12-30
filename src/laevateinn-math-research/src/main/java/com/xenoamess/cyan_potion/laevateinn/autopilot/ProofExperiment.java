package com.xenoamess.cyan_potion.laevateinn.autopilot;

import java.util.Objects;

/** One explicitly shared computation, captured by the host during this proof turn. */
public record ProofExperiment(String command, String sourcePath, String source, String result) {
    public ProofExperiment {
        Objects.requireNonNull(command);
        Objects.requireNonNull(sourcePath);
        Objects.requireNonNull(source);
        Objects.requireNonNull(result);
    }

    @Override public String toString() { return "ProofExperiment[private]"; }
}
