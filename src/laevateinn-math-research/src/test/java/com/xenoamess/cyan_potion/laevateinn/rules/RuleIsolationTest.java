package com.xenoamess.cyan_potion.laevateinn.rules;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.INDEPENDENT;
import static org.junit.jupiter.api.Assertions.*;

class RuleIsolationTest {
    @TempDir Path root;

    private Path audit(String editing, String blind) throws IOException {
        var library = Files.createDirectory(root.resolve("library"));
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],
                 "steps":{"6":["REFERENCE_AUDIT_PROMPT.md","REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                 "sections":{"6":{"use":"%s","independent":"%s"}}}
                """.formatted(editing, blind));
        Files.writeString(library.resolve("REFERENCE_AUDIT_PROMPT.md"), """
                ## 自动修订并复核至通过
                coordinator-only
                ## 仅核验
                blind-only
                """);
        Files.writeString(library.resolve("REFERENCE_AUDIT.md"), "rules");
        Files.writeString(library.resolve("REFERENCE_AUDIT_TEMPLATE.md"), "empty form");
        return library;
    }

    @Test void nestedInstructionDiscoveryAlsoRemovesPromptSelectors() throws IOException {
        Path library = audit("自动修订并复核至通过", "仅核验");
        Files.writeString(library.resolve("AGENTS.md"),
                "shared rule\n[edit instruction](REFERENCE_AUDIT_PROMPT.md#自动修订并复核至通过)");
        var loader = new RuleLoader(library);
        var edit = loader.snapshot(6, COORDINATOR);
        var blind = loader.snapshot(6, INDEPENDENT);
        assertEquals(edit.digest(), blind.digest());
        assertTrue(blind.text().contains("shared rule"));
        assertTrue(blind.text().contains("blind-only"));
        assertFalse(blind.text().contains("自动修订并复核至通过"));
        assertFalse(edit.text().contains("blind-only"));
    }

    @Test void rejectReversedStandardRoles() throws IOException {
        var loader = new RuleLoader(audit("仅核验", "自动修订并复核至通过"));
        assertThrows(IOException.class, () -> loader.snapshot(6, INDEPENDENT));
        assertThrows(IOException.class, () -> loader.snapshot(6, COORDINATOR));
    }

    @Test void aPromptAliasCannotBeDiscoveredAsACommonRule() throws IOException {
        Path library = audit("自动修订并复核至通过", "仅核验");
        var loader = new RuleLoader(library);
        var before = loader.snapshot(6, INDEPENDENT);
        Files.createLink(library.resolve("AGENTS.md"), library.resolve("REFERENCE_AUDIT_PROMPT.md"));
        assertThrows(IOException.class, () -> loader.snapshot(6, INDEPENDENT));
        assertFalse(before.text().contains("coordinator-only"));
    }

    @Test void rejectRetargetedLibraryRoot() throws Exception {
        Path library = audit("自动修订并复核至通过", "仅核验");
        Path link = root.resolve("current");
        if (File.separatorChar == '\\') {
            var process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    link.toString(), library.toString()).start();
            assertEquals(0, process.waitFor());
        } else {
            Files.createSymbolicLink(link, library);
        }
        try {
            var loader = new RuleLoader(link);
            assertThrows(IOException.class, () -> loader.snapshot(6, INDEPENDENT));
        } finally {
            Files.delete(link);
        }
    }

    @Test void privateConsentIsBoundToEachSourceFile() throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"5":["a.md","b.md"]}}
                """);
        for (String file : List.of("a.md", "b.md")) {
            Files.writeString(root.resolve(file), "local-only\none\ntwo\nthree");
        }
        var first = RuleLoader.privateLibrary(root,
                Map.of("a.md", List.of("one"), "b.md", List.of("two", "three")));
        var changed = RuleLoader.privateLibrary(root,
                Map.of("a.md", List.of("one", "two"), "b.md", List.of("three")));
        var initial = first.snapshot(5, COORDINATOR);
        var second = changed.snapshot(5, COORDINATOR);
        assertEquals(initial.hashes(), second.hashes());
        assertNotEquals(initial.text(), second.text());
        assertNotEquals(initial.digest(), second.digest());
        assertEquals(second.digest(), changed.snapshot(5, INDEPENDENT).digest());
    }
}
