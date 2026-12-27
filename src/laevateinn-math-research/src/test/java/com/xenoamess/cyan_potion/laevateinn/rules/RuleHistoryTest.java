package com.xenoamess.cyan_potion.laevateinn.rules;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RuleHistoryTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String FIRST = "a".repeat(64);
    private static final String SECOND = "b".repeat(64);
    @TempDir Path root;

    private Path file(String digest) {
        return root.resolve("rules-history").resolve(digest + ".json");
    }

    private static LinkedHashMap<String, String> hashes(String source) {
        var files = new LinkedHashMap<String, String>();
        files.put("rules.json", FIRST);
        files.put(source, SECOND);
        return files;
    }

    private static RuleLoader.Snapshot snapshot(Map<String, String> files) throws Exception {
        var version = new StringBuilder("public/3");
        files.forEach((path, hash) -> version.append('\n').append(path).append('=').append(hash));
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(version.toString().getBytes(UTF_8)));
        return new RuleLoader.Snapshot("body never persisted", digest, files);
    }

    @Test void preservesPublicLoaderOrderIncludingToolsAndIndirectDependenciesWithoutAnyText() throws Exception {
        var library = Files.createDirectory(root.resolve("library"));
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["guide.md"],
                 "steps":{"0":["papers/INDEX.md","analysis/review_topics.py"]}}
                """);
        Files.writeString(library.resolve("guide.md"), "[Required](docs/核对.md)");
        var indirect = Files.createDirectory(library.resolve("docs")).resolve("核对.md");
        Files.writeString(indirect, "Unique source sentence.");
        Files.writeString(Files.createDirectory(library.resolve("papers")).resolve("INDEX.md"), "Index only");
        var tools = Files.createDirectory(library.resolve("analysis"));
        Files.writeString(tools.resolve("AGENTS.override.md"), "Tool instructions");
        Files.writeString(tools.resolve("review_topics.py"), "raise AssertionError()");
        var loader = new RuleLoader(library);
        var original = loader.snapshot(0, COORDINATOR);
        assertTrue(original.paths().containsAll(List.of("docs/核对.md", "analysis/AGENTS.override.md")));
        assertTrue(RuleHistory.sources(root, 0, original.digest()).isEmpty());
        assertFalse(Files.exists(root.resolve("rules-history")));
        RuleHistory.remember(root, 0, original);
        String stored = Files.readString(file(original.digest()));
        assertEquals(JSON.writeValueAsString(original.hashes()), stored);
        assertFalse(stored.contains("Unique source sentence"));
        assertFalse(stored.contains(library.toString()));

        Files.writeString(indirect, "Changed instruction.");
        var next = loader.snapshot(0, COORDINATOR);
        assertNotEquals(original.digest(), next.digest());
        RuleHistory.remember(root, 0, next);
        var first = RuleHistory.sources(root, 0, original.digest()).orElseThrow();
        assertEquals(original.hashes(), first);
        assertEquals(original.paths(), List.copyOf(first.keySet()));
        assertThrows(UnsupportedOperationException.class, first::clear);
        assertEquals(next.hashes(), RuleHistory.sources(root, 0, next.digest()).orElseThrow());
        assertThrows(IOException.class, () -> RuleHistory.sources(root, 1, original.digest()));
        assertThrows(IOException.class, () -> RuleHistory.remember(root, 1, original));
    }

    @Test void privateExcerptsAndForgedDigestsCannotCreateHistory() throws Exception {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"3":["policy.md"]}}
                """);
        Files.writeString(root.resolve("policy.md"), "Other notes.\nCheck prerequisites.");
        var privateView = RuleLoader.privateLibrary(root, Map.of("policy.md", List.of("Check prerequisites.")))
                .snapshot(3, COORDINATOR);
        var publicView = new RuleLoader(root).snapshot(3, COORDINATOR);
        assertEquals(privateView.hashes(), publicView.hashes());
        assertThrows(IOException.class, () -> RuleHistory.remember(root, 3, privateView));
        var forged = new RuleLoader.Snapshot("text", SECOND, publicView.hashes());
        assertThrows(IOException.class, () -> RuleHistory.remember(root, 3, forged));
        for (String digest : List.of("", "../other", FIRST.toUpperCase(), FIRST + "0", FIRST + ".json")) {
            assertThrows(IOException.class, () -> RuleHistory.sources(root, 3, digest));
        }
        assertThrows(IOException.class, () -> RuleHistory.sources(root, -1, FIRST));
        assertThrows(IOException.class, () -> RuleHistory.sources(root, 8, FIRST));
        assertFalse(Files.exists(root.resolve("rules-history")));
    }

    @Test void eachNumberedStepHasItsOwnHistoryAndBothReviewersCanShareStepSix() throws Exception {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],
                 "steps":{"0":["guide.md"],"1":["guide.md"],"2":["guide.md"],"3":["guide.md"],
                          "4":["guide.md"],"5":["guide.md"],"7":["guide.md"],
                          "6":["REFERENCE_AUDIT_PROMPT.md","REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                 "sections":{"6":{"use":"Revise","independent":"Check"}}}
                """);
        Files.writeString(root.resolve("guide.md"), "Shared instructions.");
        Files.writeString(root.resolve("REFERENCE_AUDIT.md"), "Rules.");
        Files.writeString(root.resolve("REFERENCE_AUDIT_TEMPLATE.md"), "Form.");
        Files.writeString(root.resolve("REFERENCE_AUDIT_PROMPT.md"),
                "## Revise\n[Revise](edit.md)\n## Check\n[Check](review.md)");
        Files.writeString(root.resolve("edit.md"), "Coordinator material.");
        Files.writeString(root.resolve("review.md"), "Independent material.");
        var library = new RuleLoader(root);
        var revisions = new java.util.HashSet<String>();
        for (int step = 0; step <= 7; step++) {
            var view = library.snapshot(step, COORDINATOR);
            assertTrue(revisions.add(view.digest()));
            RuleHistory.remember(root, step, view);
            assertEquals(view.hashes(), RuleHistory.sources(root, step, view.digest()).orElseThrow());
        }
        var reviewer = library.snapshot(6, RuleLoader.Role.INDEPENDENT);
        assertTrue(revisions.contains(reviewer.digest()));
        assertTrue(reviewer.paths().containsAll(List.of("edit.md", "review.md")));
        RuleHistory.remember(root, 6, reviewer);
    }

    @Test void aFullRecordWithMultibyteNamesRemainsReadable() throws Exception {
        var files = hashes("docs/" + "规".repeat(190) + ".md");
        for (int i = 0; i < 254; i++) files.put("docs/" + i + ".md", SECOND);
        var revision = snapshot(files);
        RuleHistory.remember(root, 3, revision);
        assertEquals(files, RuleHistory.sources(root, 3, revision.digest()).orElseThrow());
    }

    @Test void matchingChecksumAloneCannotAdmitUnsafePathsHashesOrExcessiveData() throws Exception {
        Files.createDirectory(root.resolve("rules-history"));
        for (String source : List.of("../notes.md", "/notes.md", "C:/private.md", "docs/../notes.md",
                "docs/./notes.md", "docs//notes.md", "docs/notes.md#1", "docs/aux.md", "docs/term./a.md",
                "docs/a\\b.md", "docs/a\nb.md", "docs/author_profile.md", "papers/draft.md", "analysis/run.py",
                "accounts.json", "docs/" + "a".repeat(512) + ".md")) {
            rejectEvenWithMatchingDigest(hashes(source));
        }
        var aliases = hashes("docs/Review.md");
        aliases.put("docs/review.md", SECOND);
        rejectEvenWithMatchingDigest(aliases);
        for (String hash : List.of("", FIRST + "0", FIRST.toUpperCase(), "g".repeat(64))) {
            var invalid = hashes("guide.md");
            invalid.put("guide.md", hash);
            rejectEvenWithMatchingDigest(invalid);
        }
        var many = hashes("guide.md");
        for (int i = 0; i < 256; i++) many.put("docs/" + i + ".md", SECOND);
        rejectEvenWithMatchingDigest(many);
        var large = hashes("guide.md");
        for (int i = 0; i < 200; i++) large.put("docs/" + "文".repeat(120) + i + ".md", SECOND);
        rejectEvenWithMatchingDigest(large);
    }

    private void rejectEvenWithMatchingDigest(Map<String, String> entries) throws Exception {
        var forged = snapshot(entries);
        assertThrows(IOException.class, () -> RuleHistory.remember(root, 3, forged));
        assertFalse(Files.exists(file(forged.digest())));
        Files.write(file(forged.digest()), JSON.writeValueAsBytes(entries));
        assertThrows(IOException.class, () -> RuleHistory.sources(root, 3, forged.digest()));
    }

    @Test void malformedOrReorderedRecordsAreNeverDisplayedOrOverwritten() throws Exception {
        var entries = hashes("first.md");
        entries.put("second.md", FIRST);
        var snapshot = snapshot(entries);
        RuleHistory.remember(root, 3, snapshot);
        var file = file(snapshot.digest());
        String valid = Files.readString(file);
        var reversed = hashes("second.md");
        reversed.put("second.md", FIRST);
        reversed.put("first.md", SECOND);
        for (String bad : List.of("", "[]", "null", valid + "{}", valid.replace(SECOND, FIRST),
                valid.replace("\"" + SECOND + "\"", "null"), JSON.writeValueAsString(reversed),
                "{\"rules.json\":\"" + FIRST + "\"," + valid.substring(1), "{\"private-input\":")) {
            Files.writeString(file, bad);
            var error = assertThrows(IOException.class, () -> RuleHistory.sources(root, 3, snapshot.digest()));
            assertFalse(error.getMessage().contains("private-input"));
            assertFalse(error.getMessage().contains(root.toString()));
            assertThrows(IOException.class, () -> RuleHistory.remember(root, 3, snapshot));
            assertEquals(bad, Files.readString(file));
        }
    }

    @Test void repeatedConcurrentRoundsShareOneIntactRecord() throws Exception {
        var revision = snapshot(hashes("docs/policy.md"));
        try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = IntStream.range(0, 8).mapToObj(i -> tasks.submit(() -> {
                RuleHistory.remember(root, 3, revision);
                return RuleHistory.sources(root, 3, revision.digest()).orElseThrow();
            })).toList();
            for (var task : requests) assertEquals(revision.hashes(), task.get());
        }
        assertFalse(Files.readString(file(revision.digest())).contains(revision.text()));
    }
}
