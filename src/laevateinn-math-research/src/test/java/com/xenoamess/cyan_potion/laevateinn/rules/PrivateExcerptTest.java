package com.xenoamess.cyan_potion.laevateinn.rules;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static org.junit.jupiter.api.Assertions.*;

class PrivateExcerptTest {
    @TempDir Path root;

    @Test void privateExcerptsCannotCarryPastedIdentityFieldsIntoAProposal() throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"3":["MEMORY.md"]}}
                """);
        var document = root.resolve("MEMORY.md");
        for (String field : List.of("\\author{Local Author}", "\\address{Private Road}",
                "contact＠example.invalid", "Ｄ：＼home＼local", "ＡＰＩ＿ＫＥＹ=sample",
                "api\u200b_key=sample", "\"author\": \"Local Author\"", "作者＝甲")) {
            String block = "请核对前提。\n" + field;
            Files.writeString(document, "local only\n" + block);
            var loader = RuleLoader.privateLibrary(root, Map.of("MEMORY.md", List.of(block)));
            var failure = assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR), field);
            assertFalse(failure.getMessage().contains(field));
            assertFalse(failure.getMessage().contains(root.toString()));
        }
    }

    @Test void compatibilityNormalizationNeverChangesMathOrExtendsApproval() throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"3":["MEMORY.md"]}}
                """);
        String approved = "检查 𝒜、Ａ 与 A 的区分。";
        Path document = root.resolve("MEMORY.md");
        Files.writeString(document, "private only\n" + approved);
        var loader = RuleLoader.privateLibrary(root, Map.of("MEMORY.md", List.of(approved)));
        var original = loader.snapshot(3, COORDINATOR);
        assertTrue(original.text().contains(approved));
        Files.writeString(document, "private only\n" + approved.replace("Ａ", "A"));
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        Files.writeString(document, "private only\n" + approved);
        assertEquals(original, loader.snapshot(3, COORDINATOR));
    }
}
