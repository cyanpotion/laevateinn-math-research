package com.xenoamess.cyan_potion.laevateinn.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PaperStoreDeliveryTest {
    private static final String REVIEW = "research/reviews/auto-04cb128a-23e6-389d-aae4-639895abdc54.json";
    @TempDir Path shelf;

    @Test void onlyKnownDeliveriesUseTheFullStorageBudget() {
        String digest = "e".repeat(64);
        for (String path : List.of("research/workflow/state.json",
                "manuscript/main.tex", "manuscript/main.pdf", "editions/v001/main.tex",
                "editions/v010/main.pdf", "editions/v100/build.json", "editions/v1000/main.pdf",
                "research/opening/attempt-1-prior.txt", "research/opening/attempt-21-partial.txt",
                "research/journal/attempt-42-draft.json", "research/journal/first-choice.json",
                "research/journal/search-sources.md", "research/optimization/round-1.json",
                "research/optimization/round-31-sources.md", "research/claims.json",
                "research/proofs/" + digest + ".json", "research/proofs/candidates/v32.json",
                "lean/Challenge.lean", "lean/Solution.lean", "lean/comparator.json",
                REVIEW, "references/audit-" + digest + ".json")) {
            assertEquals(Integer.MAX_VALUE - 8, PaperStore.committedLimit(path), path);
        }
        for (String path : List.of("research/notes.json", "editions/v000/main.tex", "manuscript/build.json",
                "research/opening/attempt-0-prior.txt", "research/journal/archive/first-choice.json",
                "research/optimization/round-1-sourcesXmd", "research/reviews/auto-invalid.json",
                REVIEW + ".bak", "references/audit-123.json", "experiments/" + REVIEW, "../" + REVIEW)) {
            assertEquals(64 << 20, PaperStore.committedLimit(path), path);
        }
    }

    @Test void largeReviewStillRequiresTheExactCommittedBytesAndHonorsTheCallerBudget() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("paper", "Weighted paths").directory();
        byte[] start = "{\"edition\":1,\"issues\":\"".getBytes(UTF_8);
        byte[] issue = "Check nonnegative edge weights in the path lemma.\\n".repeat(32).getBytes(UTF_8);
        byte[] end = "\"}".getBytes(UTF_8);
        int blocks = (64 << 20) / issue.length + 1;
        var buffer = ByteBuffer.allocate(start.length + blocks * issue.length + end.length).put(start);
        for (int n = 0; n < blocks; n++) buffer.put(issue);
        byte[] bytes = buffer.put(end).array();
        assertTrue(bytes.length > 64 << 20);
        store.saveEvidence("paper", REVIEW, Optional.empty(), bytes);

        var reopened = new PaperStore(shelf);
        assertThrows(IOException.class, () -> reopened.readCommittedEvidence("paper", REVIEW, bytes.length - 1));
        assertArrayEquals(bytes, reopened.readCommittedEvidence("paper", REVIEW, bytes.length).orElseThrow());
        assertArrayEquals(bytes, reopened.readCommittedEvidence("paper", REVIEW).orElseThrow());
        bytes[start.length] = 'X';
        Files.write(root.resolve(REVIEW), bytes);
        assertThrows(IOException.class, () -> reopened.readCommittedEvidence("paper", REVIEW));
    }

    @Test void completeEditionReadsCheckBudgetsAndRejectFileAliases() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("paper", "Paths").directory();
        byte[] pdf = "%PDF-1.7\n%%EOF\n".getBytes(UTF_8);
        store.saveDraft("paper", "Paths", pdf);
        assertArrayEquals(pdf, store.readPdf("paper", 1));
        assertEquals("Paths", store.readVersion("paper", 1));
        assertThrows(IOException.class, () -> store.readPdf("paper", 1, pdf.length - 1));
        assertThrows(IOException.class, () -> store.readVersion("paper", 1, 4));
        assertThrows(IOException.class, () -> store.readCommittedEvidence("paper", "research/../" + REVIEW));
        Files.createLink(shelf.resolve("outside.pdf"), root.resolve("editions/v001/main.pdf"));
        Files.createLink(shelf.resolve("outside.tex"), root.resolve("editions/v001/main.tex"));
        assertThrows(IOException.class, () -> store.readPdf("paper", 1));
        assertThrows(IOException.class, () -> store.readVersion("paper", 1));
    }
}
