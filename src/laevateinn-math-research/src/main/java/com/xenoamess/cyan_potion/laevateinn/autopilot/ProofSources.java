package com.xenoamess.cyan_potion.laevateinn.autopilot;

import java.util.List;
import java.util.Objects;

/** Files collected locally from the delegated copy. Neither a verification nor part of the reply JSON. */
public record ProofSources(String challenge, String solution, String claims, List<ProofExperiment> experiments) {
    public ProofSources(String challenge, String solution, String claims) { this(challenge, solution, claims, List.of()); }
    public ProofSources(String challenge, String solution) { this(challenge, solution, ""); }

    public ProofSources {
        Objects.requireNonNull(challenge);
        Objects.requireNonNull(solution);
        Objects.requireNonNull(claims);
        experiments = List.copyOf(experiments);
    }

    @Override public String toString() { return "Lean source proposal"; }
}
