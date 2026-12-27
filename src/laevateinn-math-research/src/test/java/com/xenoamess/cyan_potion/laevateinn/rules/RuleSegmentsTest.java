package com.xenoamess.cyan_potion.laevateinn.rules;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleSegmentsTest {
    private static final String DOCUMENT = "检查 𝒜 与 Ａ\n留在本地\n## 标题\n  保留缩进\n\n正文\n\n末行\n";
    private static final String EDIT = "## 修订\n核对后修订。\n### 细则\n同时核对标题。";
    private static final String VERIFY = "## 复核\n独立核对。";
    private static final String PROMPT = EDIT + "\n\n" + VERIFY + "\n";
    private static final RuleManifest MANIFEST = new RuleManifest(List.of(), "修订", "复核");

    @Test void oneBasedInclusiveRangesPreserveInternalWhitespaceAndUnicode() throws IOException {
        var expected = List.of("检查 𝒜 与 Ａ", "## 标题\n  保留缩进\n\n正文", "末行");
        var selected = RuleSegments.select("README.md", DOCUMENT, "1,3-6,8", null);
        assertEquals(expected, selected);
        assertThrows(UnsupportedOperationException.class, selected::clear);
        assertEquals(expected, RuleSegments.select("README.md", DOCUMENT.stripTrailing(), "1,3-7,8", null));
        assertEquals(List.of("a\u2028b"), RuleSegments.select("README.md", "a\u2028b\nprivate", "1", null));
    }

    @Test void ambiguousInvalidOrOutOfBoundsRangesNeverIncludeTheInputInDiagnostics() {
        for (String ranges : List.of("", ",", "1,", ",1", "1,,3", "1-2-3", "-1", "+1", "01", "0", "1-03",
                " 1", "1 ", "1, 3", "1\n", "1，3", "１", "1–2", "3-2", "1-3,3-6", "3,1", "3,3", "9", "8-9",
                "2147483647", "2147483648", "1-4294967299", "5", "7", "private-invalid-input")) {
            var error = assertThrows(IOException.class, () -> RuleSegments.select("README.md", DOCUMENT, ranges, null),
                    ranges);
            assertFalse(error.getMessage().contains("private-invalid-input"));
            assertFalse(error.getMessage().contains("留在本地"));
        }
    }

    @Test void ordinaryExcerptsCannotDuplicateContentExposeIdentityOrCollectivelyApproveTheWholeFile() {
        for (String ranges : List.of("1-8", "1,2,3-6,8")) {
            assertThrows(IOException.class, () -> RuleSegments.select("README.md", DOCUMENT, ranges, null));
        }
        assertThrows(IOException.class, () -> RuleSegments.select("README.md", "same\nsame\nlocal", "1,2", null));
        var error = assertThrows(IOException.class, () -> RuleSegments.select("README.md",
                "local\nsafe\ncontact＠example.invalid", "2,3", null));
        assertFalse(error.getMessage().contains("example.invalid"));
    }

    @Test void onlyCompleteNamedSectionsPassAndOnlyUnderThePromptFilename() throws IOException {
        String path = "docs/research/reference_audit_prompt.MD";
        assertEquals(List.of(EDIT), RuleSegments.select(path, PROMPT, "1-4", MANIFEST));
        assertEquals(List.of(VERIFY), RuleSegments.select(path, PROMPT, "6-7", MANIFEST));
        assertEquals(List.of(EDIT, VERIFY), RuleSegments.select(path, PROMPT, "1-4,6-7", MANIFEST));
        for (String ranges : List.of("1-2", "1-7", "2-4", "6", "7")) {
            assertThrows(IOException.class, () -> RuleSegments.select(path, PROMPT, ranges, MANIFEST));
        }
        assertThrows(IOException.class, () -> RuleSegments.select(path, PROMPT, "2", null));
        assertThrows(IOException.class, () -> RuleSegments.select("other_" + RuleManifest.PROMPT, PROMPT, "1-4", MANIFEST));
        assertThrows(IOException.class, () -> RuleSegments.select(path, PROMPT + EDIT, "1-4", MANIFEST));
        assertThrows(IOException.class, () -> RuleSegments.select(path,
                PROMPT.replace("独立核对。", "contact＠example.invalid"), "1-4,6-7", MANIFEST));
    }

    @Test void separatelyApprovedSectionsRemainIsolatedWhenThePrivateLoaderReadsThem(@TempDir Path root)
            throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"6":["REFERENCE_AUDIT_PROMPT.md",
                "REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                "sections":{"6":{"use":"修订","independent":"复核"}}}
                """);
        Files.writeString(root.resolve(RuleManifest.PROMPT), PROMPT);
        for (String name : List.of("REFERENCE_AUDIT.md", "REFERENCE_AUDIT_TEMPLATE.md")) {
            Files.writeString(root.resolve(name), "公共条款\n留在本地");
        }
        var loader = RuleLoader.privateLibrary(root, Map.of(
                RuleManifest.PROMPT, RuleSegments.select(RuleManifest.PROMPT, PROMPT, "1-4,6-7", MANIFEST),
                "REFERENCE_AUDIT.md", List.of("公共条款"), "REFERENCE_AUDIT_TEMPLATE.md", List.of("公共条款")));
        String coordinator = loader.snapshot(6, RuleLoader.Role.COORDINATOR).text();
        String independent = loader.snapshot(6, RuleLoader.Role.INDEPENDENT).text();
        assertTrue(coordinator.contains(EDIT));
        assertFalse(coordinator.contains(VERIFY));
        assertTrue(independent.contains(VERIFY));
        assertFalse(independent.contains(EDIT));
    }
}
