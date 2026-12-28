package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.io.IOException;
import java.nio.file.Path;

/** Simulate shutdown between the last Git write and recording installation in the profile. */
public final class InterruptedProofInstall {
    private InterruptedProofInstall() { }

    public static void begin(Notebook book, String id, Path profile, boolean automatic) throws IOException {
        String key = id + "\n1\n" + ClaimStore.digest(book.store().readVersion(id, 1));
        var draft = ClaimDeskDraft.read(book, profile, id, 1, key, 2).orElseThrow();
        if (automatic) {
            if (!draft.installAutomatic(book, id, 1)) throw new AssertionError("Expected an automatic install");
        } else {
            draft.install(book, id, 1, "");
        }
    }
}
