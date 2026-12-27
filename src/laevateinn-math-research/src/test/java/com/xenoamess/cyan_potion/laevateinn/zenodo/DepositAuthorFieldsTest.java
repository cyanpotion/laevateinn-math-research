package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Author;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Metadata;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DepositAuthorFieldsTest {
    @Test void nonBreakingSpacesCannotStandInForEitherNameOrARequiredDisclosure() {
        for (String blank : List.of("\u00a0", "\u2007", "\u202f")) {
            assertThrows(IllegalArgumentException.class, () -> new Author(blank + ", Test", "", ""));
            assertThrows(IllegalArgumentException.class, () -> new Author("Test, " + blank, "", ""));
            var author = new Author("Test, A", blank, blank);
            assertThrows(IllegalArgumentException.class, () -> new Metadata("Title", "Abstract", blank,
                    List.of(author), List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0"));
            var data = new Metadata("Title", "Abstract", "Editing only.", List.of(author), List.of(),
                    LocalDate.of(2026, 1, 1), "cc-by-4.0");
            var row = DepositMetadata.encode(data).at("/creators/0");
            assertEquals("Test, A", row.path("name").textValue());
            assertEquals(1, row.size());
        }
    }

    @Test void publicFieldsKeepInternalSpacesAndUseTheSameOrcidUrlFormatAsCards() {
        var author = new Author("\u00a0García-López, Zoë\u202fA.\u2007", "\u202fLab\u00a0B ",
                " HTTPS://ORCID.ORG/0000-0000-0000-001X\u00a0");
        assertEquals("García-López, Zoë\u202fA.", author.name());
        assertEquals("Lab\u00a0B", author.affiliation());
        assertEquals("0000-0000-0000-001X", author.orcid());
        for (String invalid : List.of("0000-0000-0000-001x", "0000-0000-0000-0011",
                "https://example.invalid/0000-0000-0000-001X")) {
            assertThrows(IllegalArgumentException.class, () -> new Author("Test, A", "", invalid));
        }
    }

    @Test void structuredReadbackAllowsSpacingAtTheNameSeparatorOnly() throws IOException {
        var author = new Author("Example,\u00a0Zoë", null, null);
        var approved = DepositMetadata.encode(new Metadata("Title", "Abstract", "Editing only.",
                List.of(author), List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0"));
        var remote = approved.deepCopy();
        var person = remote.putArray("creators").addObject().putObject("person_or_org")
                .put("type", "personal").put("name", author.name())
                .put("family_name", "Example").put("given_name", "Zoë");
        DepositMetadata.checkPublic(remote, approved);
        person.put("given_name", "Zoe");
        assertThrows(IOException.class, () -> DepositMetadata.checkPublic(remote, approved));
    }
}
