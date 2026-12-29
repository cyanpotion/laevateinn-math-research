package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ReviewResumeKeyTest {
    @Test void resumingRequiresIdenticalBlindInputsAndEvidenceRegardlessOfMapOrder() {
        var files = new LinkedHashMap<String, String>();
        files.put("Solution.lean", "proof");
        files.put("article.txt", "paper");
        var request = new Message("role", "blind");
        var original = new ReviewMaterials("revision", files, "review");
        var key = original.resumeKey(request, "rules", "model");
        assertEquals(key, new ReviewMaterials("revision", files.reversed(), "review")
                .resumeKey(request, "rules", "model"));
        assertNotEquals(key, original.resumeKey(request, "rules", "different"));
        assertNotEquals(key, original.resumeKey(request, "changed", "model"));
        assertNotEquals(key, original.resumeKey(new Message("roleb", "lind"), "rules", "model"));
        for (var other : new ReviewMaterials[]{
                new ReviewMaterials("next", files, "review"),
                new ReviewMaterials("revision", files, "updated"),
                new ReviewMaterials("revision", Map.of("article.txt", "paper"), "review"),
                new ReviewMaterials("revision", Map.of("article.txt", "paper", "Solution.lean", "new"), "review")}) {
            assertNotEquals(key, other.resumeKey(request, "rules", "model"));
        }
    }
}
