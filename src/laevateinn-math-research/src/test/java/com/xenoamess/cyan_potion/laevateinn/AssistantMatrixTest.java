package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/** Reports are automation-visible. Exercise the desktop dispatch on both a historical and a current manuscript. */
final class AssistantMatrixTest {
    private static final List<String> KEYS = List.of(
            "prior", "claims", "venues", "auditdesk", "refdesk", "leandesk", "texdesk", "lessonsdesk",
            "preprints", "letters", "ideas", "meetings", "crosspaper", "bibdesk", "sources", "revisiondesk");

    @TempDir Path root;

    @TestFactory List<DynamicTest> reportsAreLocalReadOnlyAndDoNotDisclosePaths() throws Exception {
        Path home = Files.createDirectory(root.resolve("private-install"));
        copyPublicRules(home);
        Path profile = Files.createDirectory(root.resolve("private-profile"));
        Path collection = Files.createDirectory(root.resolve("private-library"));
        var notebook = new Notebook(home, profile, collection);
        var topic = notebook.topics().add("Paths", "How many edges does a path have?");
        String id = notebook.start(topic.id(), "stable").id();
        notebook.saveDraft(id, 0, "Paths", "Conjecture 1. Every path on n vertices has n - 1 edges.");
        notebook.saveDraft(id, 1, "Edges of paths", "Theorem 1. A path on n vertices has n - 1 edges.\n"
                + "Proof. Count the pairs of consecutive vertices.");
        var baseline = snapshot();
        var tests = new ArrayList<DynamicTest>();
        for (String key : KEYS) {
            for (int edition : List.of(1, 2)) {
                tests.add(dynamicTest(key + " v" + edition, () -> {
                    String report = StudioAssistantActions.report(key, notebook, id, edition, home, profile);
                    if (edition == 1) {
                        assertThrows(IOException.class,
                                () -> StudioAssistantActions.template(key, notebook, id, edition, home, profile));
                        assertThrows(IOException.class,
                                () -> StudioAssistantActions.save(key, notebook, id, edition, home, profile, ""));
                    } else {
                        // Opening the native form alone must not modify the paper or the player's local profile.
                        StudioAssistantActions.template(key, notebook, id, edition, home, profile);
                    }
                    var after = snapshot();
                    assertEquals(baseline.keySet(), after.keySet(), "Opening a report or form added or removed files");
                    baseline.forEach((path, hash) -> assertEquals(hash, after.get(path), path::toString));
                    assertTrue(report.codePoints().anyMatch(c ->
                                    Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN),
                            "Expected a Chinese report or a Chinese explanation of missing materials");
                    String lower = report.toLowerCase(Locale.ROOT);
                    for (Path directory : List.of(root, home, profile, collection)) {
                        assertFalse(lower.contains(directory.getFileName().toString().toLowerCase(Locale.ROOT)),
                                "Report exposed a local directory");
                    }
                }));
            }
        }
        return tests;
    }

    private static void copyPublicRules(Path home) throws IOException {
        Path rules = Path.of("math_research_public");
        if (!Files.isDirectory(rules)) rules = Path.of("src/laevateinn-math-research").resolve(rules);
        try (var paths = Files.walk(rules)) {
            for (Path file : paths.toList()) {
                if (!Files.isSymbolicLink(file)) {
                    Files.copy(file, home.resolve("math_research_public").resolve(rules.relativize(file)));
                }
            }
        }
    }

    // Include the profile, current and archived drafts, evidence, and the paper's Git history.
    private Map<Path, String> snapshot() throws Exception {
        var entries = new TreeMap<Path, String>();
        var digest = MessageDigest.getInstance("SHA-256");
        try (var paths = Files.walk(root)) {
            for (Path path : paths.toList()) {
                entries.put(root.relativize(path), Files.isDirectory(path) ? "directory"
                        : HexFormat.of().formatHex(digest.digest(Files.readAllBytes(path))));
            }
        }
        return entries;
    }
}
