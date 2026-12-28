package com.xenoamess.cyan_potion.laevateinn.autopilot;

import java.util.Objects;

/** Files collected locally from the delegated copy. Neither a verification nor part of the reply JSON. */
public record ProofSources(String challenge, String solution, String claims) {
    public ProofSources(String challenge, String solution) { this(challenge, solution, ""); }

    public ProofSources {
        Objects.requireNonNull(challenge);
        Objects.requireNonNull(solution);
        Objects.requireNonNull(claims);
    }

    @Override public String toString() { return "Lean source proposal"; }
}
