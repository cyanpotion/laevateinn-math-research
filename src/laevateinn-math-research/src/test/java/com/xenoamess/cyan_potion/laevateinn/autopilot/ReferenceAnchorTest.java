package com.xenoamess.cyan_potion.laevateinn.autopilot;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceAnchorTest {
    private static final String REFERENCES = "\n# References\n[1] A. Example, Trees (2024) https://example.org/trees";

    @Test void shortFormulasAreLocatedOutsideTheCitationNumber() throws IOException {
        String body = "$x=0$ [1]." + REFERENCES;
        ReferenceStageInventory.checkStructure(body);
        var site = ReferenceStageInventory.scan("", "", body, body).uses().getFirst();
        assertTrue(site.supportsClaim("x=0"));
        assertTrue(site.overlap("x=0", "x"));
        for (String fragment : List.of("", "[1]", "1", "1]", "=", "x=1")) {
            assertFalse(site.supportsClaim(fragment), fragment);
            assertFalse(site.overlap(site.text(), fragment), fragment);
        }
    }

    @Test void authorAbbreviationBeforeTheMarkerKeepsTheClaimAndItsPage() throws IOException {
        for (String authors : List.of("Smith et al.", "Smith et\u00a0al.")) {
            String claim = "The bound follows from " + authors;
            String body = "Other results hold. " + claim + " [1]. Next case." + REFERENCES;
            ReferenceStageInventory.checkStructure(body);
            var index = ReferenceStageInventory.scan("", "", body, "\f[1]\f[1]");
            var site = index.uses().getFirst();
            assertTrue(site.supportsClaim(claim));
            assertTrue(site.overlap(claim, "The bound"));
            assertFalse(site.supportsClaim("Other results"));
            assertFalse(site.supportsClaim("Next case"));
            assertFalse(site.supportsClaim("[1]"));
            assertEquals(2, index.sites().get("C1").page());
            assertEquals(body.indexOf("[1]") + 1, site.column());
        }
    }

    @Test void anAbbreviationAtTheEndOfThePreviousSentenceCannotSupplyTheClaim() throws IOException {
        String body = "This was proved by Smith et al. A different result holds [1]." + REFERENCES;
        var site = ReferenceStageInventory.scan("", "", body, body).uses().getFirst();
        assertTrue(site.supportsClaim("A different result holds"));
        assertFalse(site.supportsClaim("This was proved"));
    }

    @Test void detachedMarkersFailBeforeSavingButRemainAddressableForRepair() throws IOException {
        for (String suffix : List.of(". [1]", ".\n[1]", ".\r\n[1][1].", "; [1]", ". [1]. Another result follows.")) {
            String body = "Paths are finite [1]. Trees are connected" + suffix + REFERENCES;
            var old = ReferenceStageInventory.scan("", "", body, body);
            var detached = old.uses().get(1);
            assertFalse(detached.supportsClaim(detached.text()));
            assertTrue(old.sites().containsKey("C2"));
            var gap = assertThrows(IOException.class, () -> ReferenceStageInventory.checkStructure(body));
            assertTrue(gap.getMessage().contains("C2"));
        }
    }

    @Test void inlineClaimsAndFormulaIndicesUseTheSameGrammarAsTheAudit() throws IOException {
        for (String line : List.of("Trees are connected [1].", "The theorem in [1] applies to paths.",
                "For $a[2]$ we use the bound [1][1].", "For $x \\in [0,1]$ the estimate holds [1].",
                "A path is finite. [1] also proves this for trees.", "An example follows. $a[3] = 7$ [1].")) {
            String body = line + REFERENCES;
            ReferenceStageInventory.checkStructure(body);
            var old = ReferenceStageInventory.scan("", "", body, body);
            assertTrue(old.uses().stream().allMatch(use -> use.supportsClaim(use.text())));
        }
    }

    @Test void aSentenceAfterANumberedCitationHasItsOwnClaim() throws IOException {
        String first = "See Fig. 3 for the example";
        for (String next : List.of("3 edges suffice", "x is fixed", "(A) is immediate")) {
            String body = first + " [1]. " + next + " [1]." + REFERENCES;
            var index = ReferenceStageInventory.scan("", "", body, "[1]\f[1]\f[1]");
            var a = index.uses().getFirst();
            var b = index.uses().getLast();
            assertTrue(a.supportsClaim(first));
            assertFalse(a.supportsClaim(next));
            assertTrue(b.supportsClaim(next));
            assertFalse(b.supportsClaim(first));
            assertEquals(2, index.sites().get("C2").page());
        }
    }
}
