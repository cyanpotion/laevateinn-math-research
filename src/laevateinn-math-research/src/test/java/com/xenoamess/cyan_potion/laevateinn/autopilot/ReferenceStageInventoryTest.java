package com.xenoamess.cyan_potion.laevateinn.autopilot;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceStageInventoryTest {
    private static final String BODY = "Trees are connected [1].\n# References\n[1] A. Example. Trees. 2025. ";

    @Test void revisionPromptsKeepAlternateSourcesAndTheSamePrimaryLinkRule() throws IOException {
        for (Stage writer : List.of(new OptimizeStage(), new ReviewStage())) {
            String instructions = writer.format(false);
            assertTrue(instructions.contains("多个链接和 DOI"));
            assertTrue(instructions.contains("最后一个链接"));
            assertFalse(instructions.contains("唯一公开 HTTPS 来源"));
        }
    }

    @Test void candidatesPreserveOneNumberAndOneRegistrationAcrossRevisionAndPdfInventory() throws IOException {
        String body = BODY + "doi:10.1234/published. https://author.example/trees.pdf "
                + "https://doi.org/10.48550/arXiv.2401.12345";
        ReferenceStageInventory.checkStructure(body);
        var index = ReferenceStageInventory.scan("draft", "pdf", body, "[1]\f[1]");
        assertEquals(List.of("https://doi.org/10.48550/arXiv.2401.12345"), index.origins());
        assertEquals(List.of(index.origins().getFirst(), "https://author.example/trees.pdf",
                "https://doi.org/10.1234/published"), index.candidates(0));
        assertEquals(List.of("10.1234/published", "10.48550/arXiv.2401.12345"), index.works().getFirst().dois());
        assertEquals(index.candidates(0), ReferenceStageInventory.forRevision(body).candidates(0));
        assertEquals(Set.of("C1", "R1"), ReferenceStageInventory.checkEditIds(body, Set.of("R1")));
        assertTrue(index.material().contains("R1 3:1 P2 " + index.origins().getFirst()));
        assertTrue(index.material().contains("候选 https://author.example/trees.pdf"));
        assertThrows(IOException.class, () -> ReferenceStageInventory.scan("", "", body, "[1][1][1]"));
    }

    @Test void privateAlternatesStayOutOfMaterialAndNeverHideBadSources() throws IOException {
        String primary = "https://example.org/published";
        String body = BODY + "https://example.org/a?token=private https://localhost/private " + primary;
        var index = ReferenceStageInventory.scan("", "", body, body);
        assertFalse(index.material().contains("private"));
        assertTrue(index.material().contains(primary));
        for (String bad : List.of("https://example.org:0/x", "https://me@example.org/x", "http://example.org/x",
                "[2] B. 2023. https://example.org/other")) {
            assertThrows(IOException.class, () -> ReferenceStageInventory.checkStructure(BODY + bad + " " + primary));
        }
        String repeated = BODY.replace("[1].", "[1][2].") + "https://example.org/a " + primary
                + "\n[2] B. 2023. https://example.org/a";
        assertThrows(IOException.class, () -> ReferenceStageInventory.checkStructure(repeated));
    }

    @Test void onlyOpeningCanHaveAnExplicitlyEmptyBibliographyAndNoCitations() throws IOException {
        String empty = "No prior match.\n# References";
        ReferenceStageInventory.checkOpeningStructure(empty);
        assertThrows(IOException.class, () -> ReferenceStageInventory.checkStructure(empty));
        assertThrows(IOException.class, () -> ReferenceStageInventory.scan("", "", empty, empty));
        for (String invalid : List.of("No section.", "[1]\n" + empty, "[?]\n" + empty,
                empty + "\n[1] A. Trees. 2025. doi:10.1234/example")) {
            assertThrows(IOException.class, () -> ReferenceStageInventory.checkOpeningStructure(invalid));
        }
    }
}
