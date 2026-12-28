package com.xenoamess.cyan_potion.laevateinn.autopilot;

import java.util.Objects;

/** Files collected locally from the delegated copy. Neither a verification nor part of the reply JSON. */
public record ProofSources(String challenge, String solution) {
    public ProofSources {
        Objects.requireNonNull(challenge);
        Objects.requireNonNull(solution);
    }

    @Override public String toString() { return "Lean source proposal"; }
}
