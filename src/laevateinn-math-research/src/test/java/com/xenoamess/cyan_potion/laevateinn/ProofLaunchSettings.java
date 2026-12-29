package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Start each synthetic settings or inventory test without the suite's choice of proof backend. */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
abstract class ProofLaunchSettings {
    static final String WSL = "laevateinn.proof.wsl";
    static final String TOOLCHAIN = "laevateinn.proof.toolchain";
    private final Map<String, String> original = new HashMap<>();

    @BeforeEach final void isolateLaunch() {
        for (String key : List.of(StudioProofSettings.NATIVE_ROOT, WSL, TOOLCHAIN)) {
            original.put(key, System.clearProperty(key));
        }
    }

    @AfterEach final void restoreLaunch() {
        original.forEach((key, value) -> {
            if (value == null) System.clearProperty(key);
            else System.setProperty(key, value);
        });
    }
}
