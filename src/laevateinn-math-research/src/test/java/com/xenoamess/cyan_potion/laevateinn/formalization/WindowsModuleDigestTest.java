package com.xenoamess.cyan_potion.laevateinn.formalization;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.formalization.WindowsProofReplay.moduleDigest;
import static org.junit.jupiter.api.Assertions.*;

class WindowsModuleDigestTest {
    @Test void singleFileReceiptsStayCompatibleAndModuleRegionsAreBoundToTheirNamesAndOrder() throws Exception {
        String name = "Solution.olean";
        byte[] main = {1}, server = {2}, hidden = {3};
        var simple = Map.of(name, main);
        assertEquals(ProofInputs.sha256(main), moduleDigest(name, simple));
        var parts = Map.of(name, main, name + ".server", server, name + ".private", hidden);
        String digest = moduleDigest(name, parts);
        assertNotEquals(moduleDigest(name, simple), digest);
        for (var part : parts.keySet()) {
            var changed = new HashMap<>(parts);
            changed.remove(part);
            assertThrows(IOException.class, () -> moduleDigest(name, changed));
            changed.put(part, new byte[0]);
            assertThrows(IOException.class, () -> moduleDigest(name, changed));
            changed.put(part, new byte[]{4});
            assertNotEquals(digest, moduleDigest(name, changed));
        }
        assertNotEquals(digest, moduleDigest(name, Map.of(name, main, name + ".server", hidden, name + ".private", server)));
        var renamed = new HashMap<String, byte[]>();
        for (var suffix : List.of("", ".server", ".private"))
            renamed.put("Challenge.olean" + suffix, parts.get(name + suffix));
        assertNotEquals(digest, moduleDigest("Challenge.olean", renamed));
    }
}
