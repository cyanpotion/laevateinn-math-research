package com.xenoamess.cyan_potion.laevateinn.sources;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BibliographySourcesTest {
    @Test void explicitLinksAndBareIdentifiersKeepOnePrimaryAddressAndEveryDistinctDoi() throws IOException {
        String description = "Trees. 2025. doi:10.1234/Tree. (https://author.example/tree.pdf); "
                + "doi:10.4567/s(12). Publisher";
        var row = BibliographySources.parse(description + " https://doi.org/10.1234/tree");
        assertEquals(description, row.description());
        assertTrue(row.dated());
        assertEquals(List.of("10.1234/Tree", "10.4567/s(12)"), row.dois());
        assertEquals(List.of("https://doi.org/10.1234/tree", "https://author.example/tree.pdf",
                "https://doi.org/10.4567/s(12)"), row.candidates());
    }

    @Test void doiOnlyEntriesUseTheFirstIdentifierAndCannotBorrowAYearFromIt() throws IOException {
        var row = BibliographySources.parse("Trees. doi:10.2025/A; 10.2024/B.");
        assertFalse(row.dated());
        assertEquals(List.of("https://doi.org/10.2025/A", "https://doi.org/10.2024/B"), row.candidates());
        assertFalse(BibliographySources.parse("Trees. https://example.org/2025/tree.pdf").dated());
    }

    @Test void noPrivateOrQueryTextIsTurnedIntoAnIndependentResolverLink() throws IOException {
        var row = BibliographySources.parse("Trees. 2025. https://localhost/10.1234/private "
                + "https://example.org/history?value=10.1234/private "
                + "https://doi.org/10.1234/tree?token=private");
        assertTrue(row.dois().isEmpty());
        assertEquals(3, row.candidates().size());
        assertFalse(row.toString().contains("10.1234"));
        for (String bad : List.of("10.1234/p?sig=private", "10.1234/p#private", "10.1234/user@example.org")) {
            assertThrows(IOException.class, () -> BibliographySources.parse("Trees. 2025. " + bad + " https://example.org/a"));
        }
    }

    @Test void everyExplicitUrlMustBeHttpsWithoutAccountInformation() {
        for (String link : List.of("http://example.org/x", "ftp://example.org/x", "https://me@example.org/x",
                "https:///bad", "https://example.org/x%")) {
            var error = assertThrows(IOException.class,
                    () -> BibliographySources.parse("2025. " + link + " https://example.org/tree"));
            assertFalse(error.getMessage().contains(link));
        }
        assertThrows(IOException.class, () -> BibliographySources.parse("Trees. 2025."));
    }
}
