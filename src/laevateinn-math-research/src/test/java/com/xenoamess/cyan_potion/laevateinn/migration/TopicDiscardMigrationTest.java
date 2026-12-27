package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class TopicDiscardMigrationTest {
    private static final Path GAME = Path.of(".");
    private static final String RESPONSE = """
            {"cutoff":"2026-01-01","candidates":[
              {"title":"Tree paths","question":"How long is a path?","field":"Graphs",
               "source":"https://example.invalid/paths","overlap":"duplicate","confidence":"中",
               "localDecision":true,"points":[4,4,4,4,4,4,4,4],
               "evidence":"Path lemma","condition":"Check the bound","reason":"Review cases"},
              {"title":"UnclaimedTrees","question":"PrivateQuestionMarker","field":"Graphs",
               "source":"https://example.invalid/unclaimed","overlap":"duplicate","confidence":"中",
               "localDecision":true,"points":[4,4,4,4,4,4,4,4],
               "evidence":"PrivateEvidenceMarker","condition":"PrivateConditionMarker","reason":"PrivateReasonMarker"},
              {"title":"PendingTrees","question":"PendingQuestionMarker","field":"Graphs",
               "source":"https://example.invalid/pending","overlap":"uncertain","confidence":"中",
               "localDecision":true,"points":[4,4,4,4,4,4,4,4],
               "evidence":"PendingEvidenceMarker","condition":"PendingConditionMarker","reason":"PendingReasonMarker"}
            ]}
            """;

    @Test void onlyTheRescuedOriginTravelsWithThePaperAndEntersTheNextRequest(@TempDir Path root)
            throws Exception {
        Path profile = root.resolve("player"), source = root.resolve("original"), target = root.resolve("copy");
        var author = new Notebook(GAME, profile, source);
        var batch = author.topics().accept(1, "graphs", List.of(), RESPONSE);
        assertEquals(2, batch.rejectedCount());
        assertEquals(1, batch.pendingCount());
        var rescued = author.topics().rescue(batch.discards().getFirst().id());
        var hidden = batch.discards().get(1);
        var pending = batch.discards().getLast();
        assertEquals("F", rescued.grade());
        assertEquals("F", hidden.grade());
        assertTrue(pending.pendingReview());
        var withheld = List.of(hidden, pending);
        var paper = author.start(rescued.id(), "stable");
        String id = paper.id();
        author.saveDraft(id, "Paths", "A path with three vertices has two edges.");
        byte[] pool = Files.readAllBytes(profile.resolve("topics/pool.json"));

        var copy = CollectionMigration.preview(source, target, profile).copy();
        assertEquals(target, copy.verifyForSwitch());
        var shelfOnly = new Notebook(GAME, root.resolve("new-player"), target);
        assertEquals(rescued, shelfOnly.origin(id).orElseThrow());
        assertTrue(shelfOnly.topics().batches().isEmpty());
        assertTrue(shelfOnly.topics().discards().isEmpty());
        var workflow = shelfOnly.store().readCommittedEvidence(id, "research/workflow/state.json", 65536).orElseThrow();
        assertPrivate(withheld, new String(workflow, UTF_8));

        var switched = new Notebook(GAME, profile, target);
        assertEquals(batch, switched.topics().latestReveal().orElseThrow());
        assertEquals(withheld, switched.topics().discards());
        assertThrows(IllegalArgumentException.class, () -> switched.topics().rescue(pending.id()));
        assertEquals(id, switched.topics().cards().getFirst().paperId());
        assertArrayEquals(pool, Files.readAllBytes(profile.resolve("topics/pool.json")));

        var preview = ReproductionBundle.preview(switched.store(), id, 1, Set.of(ReproductionBundle.Material.SOURCE));
        Path archive = root.resolve("manuscript.zip");
        var approval = new ReproductionBundle.Approval(preview.receipt().archiveSha256(), true);
        assertEquals(preview.export(archive, approval), ReproductionBundle.verify(archive));
        try (var zip = new ZipFile(archive.toFile(), UTF_8)) {
            assertEquals(List.of("manifest.json", "README.md", "paper/main.tex"),
                    zip.stream().map(ZipEntry::getName).toList());
            for (var entry : zip.stream().toList()) {
                assertPrivate(withheld, new String(zip.getInputStream(entry).readAllBytes(), UTF_8));
            }
        }

        var sent = new ArrayList<String>();
        var next = new TopicDraw(switched.topics(), UUID.randomUUID(), target, 1, "graphs", Map.of(),
                switched.topicShelf(), () -> true, request -> {
                    sent.add(request);
                    return "{\"cutoff\":\"2026-01-01\",\"candidates\":[]}";
                });
        var result = next.run(next.preview(), ignored -> {});
        assertEquals(List.of(next.preview()), sent, result::message);
        assertTrue(sent.getFirst().contains(rescued.title()));
        assertPrivate(withheld, sent.getFirst());
        assertEquals(withheld, switched.topics().discards());
        assertEquals(hidden, switched.topics().rescue(hidden.id()));
        var reopened = new Notebook(GAME, profile, source).topics();
        assertEquals(List.of(pending), reopened.discards());
        assertThrows(IllegalArgumentException.class, () -> reopened.rescue(pending.id()));
        assertEquals(List.of(rescued.id(), hidden.id()), reopened.cards().stream().map(Card::id).toList());
    }

    private static void assertPrivate(List<Card> withheld, String contents) {
        for (var card : withheld) {
            for (String value : List.of(card.id(), card.title(), card.question(), card.source(),
                    card.evidence(), card.condition())) {
                assertFalse(contents.contains(value));
            }
        }
        assertFalse(contents.contains("PrivateReasonMarker"));
        assertFalse(contents.contains("PendingReasonMarker"));
    }
}
