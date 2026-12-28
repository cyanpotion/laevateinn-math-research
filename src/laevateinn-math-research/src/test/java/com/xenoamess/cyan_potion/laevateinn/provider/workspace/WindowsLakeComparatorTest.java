package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WindowsLakeComparatorTest {
    private static final List<String> AXIOMS = List.of("propext", "Quot.sound", "Classical.choice");

    private static byte[] config(List<String> targets, List<String> allowed) throws IOException {
        return new JsonMapper().writeValueAsBytes(Map.of("theorem_names", targets, "permitted_axioms", allowed,
                "definition_names", List.of(), "challenge_module", "Challenge", "solution_module", "Solution"));
    }

    @Test void fixedLibraryCallsUseCompleteFileListsInsteadOfArgumentsOrGeneratedSource() throws Exception {
        var small = WindowsLakeComparator.files(config(List.of("T.first"), List.of()));
        assertArrayEquals(new byte[0], small.get("Axioms.txt"));
        var targets = IntStream.range(0, 50000).mapToObj(i -> "T.number_" + i).toList();
        var files = WindowsLakeComparator.files(config(targets, AXIOMS.reversed()));
        assertEquals(Set.of("Driver.lean", "Theorems.txt", "Axioms.txt"), files.keySet());
        assertEquals(List.of("lean.exe", "--plugin=tools/bin/libLake_shared.dll=initialize_Lake",
                "--run", "Driver.lean"), WindowsLakeComparator.command());
        assertArrayEquals(small.get("Driver.lean"), files.get("Driver.lean"));
        String source = new String(files.get("Driver.lean"), UTF_8);
        assertTrue(source.contains("Lean.versionString == \"4.37.1\""));
        assertTrue(source.contains("Lake.Check.compareAt challenge solution (targets ++ axioms)"));
        assertTrue(source.contains("Lake.Check.checkAxioms solution targets"));
        assertFalse(source.contains("IO.Process"));
        String names = String.join(" ", targets), permitted = String.join(" ", AXIOMS);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((names + "\n" + permitted).getBytes(UTF_8)));
        assertEquals(hash + "\n" + names, new String(files.get("Theorems.txt"), UTF_8));
        assertEquals(permitted, new String(files.get("Axioms.txt"), UTF_8));
        WindowsLakeComparator.verify("Lake.Check v4.37.1 compareAt=ok checkAxioms=ok theorems=50000 axioms=3 binds="
                + hash, targets, Set.copyOf(AXIOMS));
    }

    @Test void preservesLongDeclarationNamesInFull() throws Exception {
        var targets = List.of("T".repeat(241), "_A'.".repeat(20_000) + "last");
        var files = WindowsLakeComparator.files(config(targets, AXIOMS));
        String theorems = new String(files.get("Theorems.txt"), UTF_8);
        assertEquals(String.join(" ", targets), theorems.substring(theorems.indexOf('\n') + 1));
    }

    @Test void rejectsUntrustedConfigurationAndDuplicateTargets() throws Exception {
        for (var targets : List.of(List.<String>of(), List.of("x", "x"), List.of("a\nb"),
                List.of("abc..def"), List.of("Quot.sound"), List.of("Nat.add"), List.of("X.".repeat(20_000) + ".bad"))) {
            assertThrows(IOException.class, () -> WindowsLakeComparator.files(config(targets, AXIOMS)));
        }
        for (var axioms : List.of(List.of("sorryAx"), List.of("propext", "propext"))) {
            assertThrows(IOException.class, () -> WindowsLakeComparator.files(config(List.of("T.one"), axioms)));
        }
        String good = new String(config(List.of("T.one"), AXIOMS), UTF_8);
        for (String bad : List.of(good + "{}", good.replace("Challenge", "Untrusted"),
                good.replace("[]", "[\"def\"]"), "{\"cmd\":\"shell\"," + good.substring(1),
                "{\"challenge_module\":\"Challenge\"," + good.substring(1))) {
            assertThrows(IOException.class, () -> WindowsLakeComparator.files(bad.getBytes(UTF_8)));
        }
    }

    @Test void successBindsBothListsAndRejectsExtraDiagnostics() throws Exception {
        var names = List.of("trial");
        var allowed = Set.copyOf(AXIOMS);
        String line = "Lake.Check v4.37.1 compareAt=ok checkAxioms=ok theorems=1 axioms=3 binds="
                + "edec161e5de21571f9f61e541bfc484d970356228c47a3a3da3b0913ca9a15ea";
        WindowsLakeComparator.verify(line + "\r\n", names, allowed);
        assertThrows(IOException.class, () -> WindowsLakeComparator.verify(line, List.of("different"), allowed));
        assertThrows(IOException.class, () -> WindowsLakeComparator.verify(line, names, Set.of("propext")));
        for (var bad : List.of(line.replace("4.37.1", "4.37.0"), line.replace("ok", "failed"),
                line + "\nwarning", line + "\n" + line, line.replace("theorems=1", "theorems=2"))) {
            assertThrows(IOException.class, () -> WindowsLakeComparator.verify(bad, names, allowed));
        }
    }
}
