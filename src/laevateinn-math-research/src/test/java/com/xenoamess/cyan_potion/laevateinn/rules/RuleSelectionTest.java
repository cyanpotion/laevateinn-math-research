package com.xenoamess.cyan_potion.laevateinn.rules;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.INDEPENDENT;
import static org.junit.jupiter.api.Assertions.*;

class RuleSelectionTest {
    private static final String MANIFEST = """
            {"format":1,"name":"math_research_public","common":[],"steps":{"3":["MEMORY.md"]},
             "optional":{"publication_watch":["MEMORY.md"]}}
            """;
    private static final String DOCUMENT = "\uFEFFlocal-only\r\n检查 𝒜\r\nother-local\r\n确认依据。\r\n";
    @TempDir Path root;
    private Path home, profile, bundled, library;
    private RuleSelection choice;
    private RuleLoader loader;

    @BeforeEach void setup() throws IOException {
        home = root.resolve("game");
        profile = root.resolve("player");
        bundled = Files.createDirectories(home.resolve("math_research_public"));
        library = Files.createDirectory(root.resolve("sensitive-root"));
        write(bundled, "rules.json", MANIFEST);
        write(bundled, "MEMORY.md", "Bundled public instructions.");
        write(library, "rules.json", MANIFEST);
        write(library, "MEMORY.md", DOCUMENT);
        choice = new RuleSelection(home, profile);
        loader = RuleLoader.selected(home, profile);
    }

    private void write(Path directory, String file, String content) throws IOException {
        Path target = directory.resolve(file);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }

    private void approve(String file, String ranges) throws IOException {
        choice.approve(choice.preview(file, ranges));
    }

    @Test void identicalSelectionsKeepTheAuthorizationButNeverRestoreARevokedRevision() throws IOException {
        choice.useBundled();
        assertEquals("", loader.selectionRevision());
        choice.choosePrivate(library);
        approve("MEMORY.md", "2,4");
        String first = loader.selectionRevision();
        approve("MEMORY.md", "2,4");
        assertEquals(first, loader.selectionRevision());
        choice.revoke("MEMORY.md");
        approve("MEMORY.md", "2,4");
        assertNotEquals(first, loader.selectionRevision());
        choice.useBundled();
        String reset = loader.selectionRevision();
        assertFalse(reset.isEmpty());
        choice.useBundled();
        assertEquals(reset, loader.selectionRevision());
    }

    @Test void unselectedEditsKeepOnlyTheApprovedBlocksAndStillInvalidatePinnedEvidence() throws IOException {
        choice.choosePrivate(library);
        approve("MEMORY.md", "2,4");
        var old = loader.snapshot(3, COORDINATOR);
        String revision = loader.selectionRevision();
        String updated = DOCUMENT.replace("local-only", "new local note").replace("other-local", "other note");
        write(library, "MEMORY.md", updated);

        var reopened = RuleLoader.selected(home, profile);
        var current = reopened.snapshot(3, COORDINATOR);
        assertEquals(old.text(), current.text());
        assertNotEquals(old.hashes(), current.hashes());
        assertNotEquals(old.digest(), current.digest());
        assertThrows(IOException.class, () -> loader.requiringDigest(old.digest()).snapshot(3, COORDINATOR));
        assertEquals(revision, reopened.selectionRevision());
        approve("MEMORY.md", "2,4");
        assertEquals(revision, loader.selectionRevision());

        for (String invalid : List.of(updated.replace("确认", "公开"), "inserted\n" + updated,
                "\n检查 𝒜\n\n确认依据。", updated.replace("检查 𝒜", "contact＠example.invalid"))) {
            write(library, "MEMORY.md", invalid);
            assertThrows(IOException.class, () -> reopened.snapshot(3, COORDINATOR));
        }
    }

    @Test void legacyApprovalsStillRequireTheExactOriginalFileUntilAnExplicitPreview() throws IOException {
        choice.choosePrivate(library);
        var entry = new RuleSelectionStore.Entry(choice.preview("MEMORY.md", "2").digest(), "2");
        RuleSelectionStore.save(profile, choice.state(), Map.of("MEMORY.md", entry));
        var old = loader.snapshot(3, COORDINATOR);
        write(library, "MEMORY.md", DOCUMENT + "local edit");
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        approve("MEMORY.md", "2");
        write(library, "MEMORY.md", DOCUMENT + "another local edit");
        assertEquals(old.text(), loader.snapshot(3, COORDINATOR).text());
    }

    @Test void liveAndReopenedReadersRespectPerProfileConsentAndExplicitReset() throws IOException {
        assertFalse(choice.status().isPrivate());
        assertEquals("", loader.selectionRevision());
        var original = loader.snapshot(3, COORDINATOR);
        assertEquals(new RuleLoader(bundled).snapshot(3, COORDINATOR), original);
        assertFalse(Files.exists(profile));
        choice.choosePrivate(library);
        var open = loader.selectionRevision();
        assertTrue(loader.isPrivate());
        var preview = choice.preview("MEMORY.md", "2,4");
        assertEquals("检查 𝒜\n\n确认依据。", preview.text());
        assertFalse(preview.toString().contains("检查"));
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        choice.approve(preview);
        assertNotEquals(open, loader.selectionRevision());
        assertEquals(Map.of("MEMORY.md", "2,4"), new RuleSelection(home, profile).status().approvals());
        var selected = loader.snapshot(3, COORDINATOR);
        assertTrue(selected.privateSource());
        assertTrue(selected.text().contains(preview.text()));
        assertTrue(loader.snapshot("publication_watch", COORDINATOR).text().contains(preview.text()));
        for (String privateText : List.of("sensitive-root", "MEMORY.md", "local-only", "other-local")) {
            assertFalse(selected.text().contains(privateText));
        }
        String stored = Files.readString(profile.resolve("rules/selection.json"));
        for (String fragment : List.of("检查", "确认依据", "local-only", "other-local")) assertFalse(stored.contains(fragment));
        assertEquals(selected, RuleLoader.selected(home, profile).snapshot(3, COORDINATOR));
        assertEquals(original, RuleLoader.selected(home, root.resolve("second")).snapshot(3, COORDINATOR));
        var pin = loader.requiringDigest(selected.digest());
        approve("MEMORY.md", "4");
        assertFalse(loader.snapshot(3, COORDINATOR).text().contains("检查"));
        assertThrows(IOException.class, () -> pin.snapshot(3, COORDINATOR));
        choice.revoke("MEMORY.md");
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        choice.useBundled();
        assertEquals(original, loader.snapshot(3, COORDINATOR));
        assertFalse(choice.status().isPrivate());
        assertFalse(Files.readString(profile.resolve("rules/selection.json")).contains("sensitive-root"));
        assertEquals(DOCUMENT, Files.readString(library.resolve("MEMORY.md")));
    }

    @Test void previewAndConsentCannotCrossAnEditOrDirectoryChange() throws IOException {
        choice.choosePrivate(library);
        var pending = choice.preview("MEMORY.md", "2");
        var document = library.resolve("MEMORY.md");
        var timestamp = Files.getLastModifiedTime(document);
        Files.writeString(document, DOCUMENT.replace("检查", "复核"));
        Files.setLastModifiedTime(document, timestamp);
        assertThrows(IOException.class, () -> choice.approve(pending));
        approve("MEMORY.md", "2");
        Files.writeString(document, DOCUMENT);
        Files.setLastModifiedTime(document, timestamp);
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        approve("MEMORY.md", "2");
        var previous = loader.snapshot(3, COORDINATOR);
        var stale = choice.preview("MEMORY.md", "4");
        Files.move(library, root.resolve("old-library"));
        write(library, "MEMORY.md", DOCUMENT);
        write(library, "rules.json", MANIFEST);
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        choice.choosePrivate(library);
        assertTrue(choice.status().approvals().isEmpty());
        assertThrows(IOException.class, () -> choice.approve(stale));
        approve("MEMORY.md", "2");
        assertThrows(IOException.class, () -> loader.requiringDigest(previous.digest()).snapshot(3, COORDINATOR));
        Files.writeString(profile.resolve("rules/selection.json"), "broken");
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        choice.useBundled();
        assertFalse(loader.snapshot(3, COORDINATOR).privateSource());
    }

    @Test void approvalsDoNotReachPapersIdentityFilesAliasesOrTools() throws IOException {
        for (Path invalid : List.of(bundled, root, profile, home, Path.of("relative"), library.resolve("../game"))) {
            assertThrows(IOException.class, () -> choice.choosePrivate(invalid));
        }
        choice.choosePrivate(library);
        for (String file : List.of("papers/draft.md", "docs/papers/draft.md", "docs/AUTHOR_PROFILE.md",
                "docs/author-card.md", "docs/author-profile.md", "docs/AUTHORS.md", "ACKNOWLEDGEMENTS.md",
                "ACKNOWLEDGMENTS.md", "analysis/review_topics.py", "analysis/render_review_zh.py", "rules.json")) {
            write(library, file, "keep-private\nnot-a-rule");
            assertThrows(IOException.class, () -> choice.preview(file, "2"), file);
        }
        assertThrows(IOException.class, () -> choice.preview("../outside.md", "2"));
        assertThrows(IOException.class, () -> choice.preview("MEMORY.md", "1-4"));
        write(library, "notes.md", "keep-private\ncontact＠example.invalid");
        assertThrows(IOException.class, () -> choice.preview("notes.md", "2"));
        Files.createLink(library.resolve("alias.md"), library.resolve("notes.md"));
        assertThrows(IOException.class, () -> choice.preview("alias.md", "1"));
    }

    @Test void directoryInstructionsForAnIndexOrToolAreApprovableButNotNewManifestTargets() throws IOException {
        write(library, "rules.json", """
                {"format":1,"common":[],"steps":{"0":["papers/INDEX.md","analysis/review_topics.py"]}}
                """);
        write(library, "analysis/review_topics.py", "raise RuntimeError('never-run-topic')");
        choice.choosePrivate(library);
        for (String name : List.of("papers/INDEX.md", "papers/AGENTS.md", "analysis/AGENTS.override.md")) {
            write(library, name, "本地\n检查索引前提");
            approve(name, "2");
        }
        assertFalse(loader.snapshot(0, COORDINATOR).text().contains("never-run"));
        write(library, "rules.json", MANIFEST.replace("MEMORY.md", "papers/AGENTS.md"));
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
    }

    @Test void onlyActiveFilesAreReopenedAndNewInstructionsOrLinkedFilesRequireSeparateConsent() throws IOException {
        choice.choosePrivate(library);
        write(library, "docs/extra.md", "local\n依据");
        write(library, "unused.md", "local\nunused");
        approve("unused.md", "2");
        Files.delete(library.resolve("unused.md"));
        write(library, "MEMORY.md", "local\n[细则](docs/extra.md)");
        approve("MEMORY.md", "2");
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        approve("docs/extra.md", "2");
        assertTrue(loader.snapshot(3, COORDINATOR).text().contains("依据"));
        write(library, "docs/AGENTS.override.md", "local\n核查原文");
        assertThrows(IOException.class, () -> loader.snapshot(3, COORDINATOR));
        approve("docs/AGENTS.override.md", "2");
        assertTrue(loader.snapshot(3, COORDINATOR).text().contains("核查原文"));
    }

    @Test void twoApprovalRangesAreSeparateGrantsForTheTwoRoles() throws IOException {
        write(library, "rules.json", """
                {"format":1,"common":[],"steps":{"6":["REFERENCE_AUDIT_PROMPT.md",
                "REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                "sections":{"6":{"use":"修订","independent":"复核"}}}
                """);
        choice.choosePrivate(library);
        write(library, RuleManifest.PROMPT, "## 修订\n编辑正文\n## 复核\n独立盲核");
        for (String name : List.of("REFERENCE_AUDIT.md", "REFERENCE_AUDIT_TEMPLATE.md")) {
            write(library, name, "本地\n注意证据");
            approve(name, "2");
        }
        assertThrows(IOException.class, () -> choice.preview(RuleManifest.PROMPT, "2"));
        approve(RuleManifest.PROMPT, "1-2");
        assertFalse(loader.snapshot(6, COORDINATOR).text().contains("独立盲核"));
        assertThrows(IOException.class, () -> loader.snapshot(6, INDEPENDENT));
        approve(RuleManifest.PROMPT, "1-2,3-4");
        var first = loader.snapshot(6, COORDINATOR);
        var second = loader.requiringDigest(first.digest()).snapshot(6, INDEPENDENT);
        assertFalse(first.text().contains("独立盲核"));
        assertFalse(second.text().contains("编辑正文"));
        assertTrue(second.text().contains("独立盲核"));
        String manifest = Files.readString(library.resolve("rules.json"));
        write(library, "rules.json", manifest.replace("\"use\":\"修订\",\"independent\":\"复核\"",
                "\"use\":\"复核\",\"independent\":\"修订\""));
        assertThrows(IOException.class, () -> loader.snapshot(6, COORDINATOR));
        assertThrows(IOException.class, () -> loader.snapshot(6, INDEPENDENT));
    }

    @Test void privateScoresRequireMatchingLocalScriptRubricAndPolicyBytes() throws IOException {
        String topic = "docs/research/TOPIC_REVIEW.md", topicScript = "analysis/review_topics.py";
        String rubric = "docs/research/REVIEW_RUBRIC.md", auditScript = "analysis/render_review_zh.py";
        String policy = "docs/research/RESEARCH_REVIEW_V2.json";
        String json = """
                {
                "schema_version":2,"rubric_version":"v1",
                "foundation":[{"key":"a","label_zh":"a","description_zh":"a"}],
                "composite":[{"key":"b","label_zh":"b","description_zh":"b","weights":{"a":100}}]}
                """;
        write(library, "rules.json", """
                {"format":1,"common":[],"steps":{
                "0":["docs/research/TOPIC_REVIEW.md","analysis/review_topics.py"],
                "5":["docs/research/REVIEW_RUBRIC.md","docs/research/RESEARCH_REVIEW_V2.json","analysis/render_review_zh.py"]}}
                """);
        choice.choosePrivate(library);
        var files = Map.of(topic, "local\n选题依据", rubric, "local\n审计依据", policy, json,
                topicScript, "raise RuntimeError('never-run-topic')", auditScript, "raise RuntimeError('never-run-review')");
        for (var entry : files.entrySet()) {
            write(library, entry.getKey(), entry.getValue());
            write(bundled, entry.getKey(), entry.getValue());
            if (!entry.getKey().endsWith(".py")) approve(entry.getKey(), "2");
        }
        for (var entry : files.entrySet()) {
            int step = entry.getKey().equals(topic) || entry.getKey().equals(topicScript) ? 0 : 5;
            var snapshot = loader.scoringSnapshot(step, COORDINATOR);
            assertEquals(loader.snapshot(step, COORDINATOR), snapshot);
            assertFalse(snapshot.text().contains("never-run"));
            write(bundled, entry.getKey(), entry.getValue() + "\n");
            assertThrows(IOException.class, () -> loader.scoringSnapshot(step, COORDINATOR));
            write(bundled, entry.getKey(), entry.getValue());
        }
        write(library, "rules.json", MANIFEST.replace("\"3\"", "\"0\""));
        approve("MEMORY.md", "2");
        assertThrows(IOException.class, () -> loader.scoringSnapshot(0, COORDINATOR));
        assertThrows(IOException.class, () -> loader.scoringSnapshot(4, INDEPENDENT));
    }
}
