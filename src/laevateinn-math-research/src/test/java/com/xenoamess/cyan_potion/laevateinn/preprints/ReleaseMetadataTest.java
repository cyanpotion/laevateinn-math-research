package com.xenoamess.cyan_potion.laevateinn.preprints;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReleaseMetadataTest {
    private static final String SAMPLE = """
            英文题名=Finite trees
            摘要=Let n = 3.
            |A second paragraph.
            作者=Example, Alice|Test Institute|https://orcid.org/0000-0002-1694-233X
            作者=Sample, Bob
            AI 披露=ChatGPT assisted with English copyediting.
            |The authors checked the edits.
            关键词=trees ; graphs； cycles
            日期=2024-02-29
            许可=cc-by-4.0
            """;

    @Test
    void partialInputStaysEditableWithoutInventingAReleaseOrAnAuthor() {
        String blank = ReleaseMetadata.blank();
        var empty = ReleaseMetadata.parse(blank);
        assertFalse(empty.complete());
        assertTrue(empty.authors().isEmpty());
        assertEquals(blank, empty.form());
        var partial = ReleaseMetadata.parse(blank.replace("英文题名=", "英文题名=Unreviewed"));
        assertTrue(partial.form().contains("Unreviewed"));
        assertTrue(partial.metadata().isEmpty());
        assertTrue(partial.summary().contains("AI 披露"));
        assertFalse(partial.summary().contains("英文题名"));
        assertFalse(partial.summary().contains("Unreviewed"));
    }

    @Test
    void canonicalFormPreservesOrderParagraphsAndOnlyExplicitFields() {
        var draft = ReleaseMetadata.parse(SAMPLE.replace("\n", "\r\n"));
        var data = draft.metadata().orElseThrow();
        assertEquals("Finite trees", data.title());
        assertEquals("Let n = 3.\nA second paragraph.", data.abstractText());
        assertTrue(data.aiDisclosure().endsWith("\nThe authors checked the edits."));
        assertEquals(LocalDate.of(2024, 2, 29), data.date());
        assertEquals("cc-by-4.0", data.license());
        assertEquals(List.of("trees", "graphs", "cycles"), data.keywords());
        assertEquals("0000-0002-1694-233X", draft.authors().getFirst().orcid());
        assertEquals("Sample, Bob", draft.authors().getLast().name());
        assertEquals(data, ReleaseMetadata.parse(draft.form()).metadata().orElseThrow());
        assertTrue(draft.complete());
        for (String original : List.of("Finite trees", "Test Institute", "Example", "0000", "copyediting")) {
            assertFalse(draft.summary().contains(original));
            assertFalse(draft.toString().contains(original));
        }
    }

    @Test
    void noDefaultDisclosureLicenseOrDateAndKeywordsRemainOptional() {
        for (String key : List.of("AI 披露", "许可", "日期", "摘要", "英文题名", "作者", "关键词")) {
            String without = SAMPLE.replaceAll("(?m)^" + key + "=.*\\R(\\|.*\\R)*", "");
            var partial = ReleaseMetadata.parse(without);
            assertEquals(key.equals("关键词"), partial.complete());
        }
    }

    @Test
    void refusesMalformedFieldsBeforeTheyCanBeSaved() {
        for (String form : List.of("摘要=a\n摘要=b", "日期=2025-02-29", "许可=bad license",
                "作者=sample", "作者=Unit, Name||0000-0002-1694-2330", "作者=ChatGPT, Tool",
                "作者=Sample, Name|Org||unapproved", "标题=extra", "|line", "摘要=x\u202Ey",
                SAMPLE + "作者=Other, Name||0000-0002-1694-233X")) {
            assertThrows(IllegalArgumentException.class, () -> ReleaseMetadata.parse(form));
        }
    }

    @Test
    void multipleAffiliationsStayWithTheRightAuthorInTheOriginalOrder() {
        var draft = ReleaseMetadata.parse(SAMPLE.replace("Test Institute", "North Lab ； South Institute")
                .replace("Sample, Bob", "Sample, Bob|East Lab"));
        var people = draft.metadata().orElseThrow().authors();
        assertEquals("North Lab; South Institute", people.getFirst().affiliation());
        assertEquals("East Lab", people.getLast().affiliation());
        assertEquals("", people.getLast().orcid());
        assertEquals(people, ReleaseMetadata.parse(draft.form()).authors());
        assertTrue(draft.summary().contains("2 位填写单位，1 位填写 ORCID"));
        assertFalse(draft.summary().contains("North Lab"));
    }

    @Test
    void authorErrorsLocateTheProblemWithoutReturningIdentifiersOrAffiliations() {
        for (String field : List.of("Example, Bob|Lab|0000-0002-1694-2330", "Example, Bob|Lab|0000-0002-1694-233X",
                "Example, Bob|0000-0002-1694-233X", "Example, Bob|One Lab;;Other Lab", "Bob|Lab")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> ReleaseMetadata.parse(SAMPLE.replace("Sample, Bob", field)));
            assertTrue(error.getMessage().contains("第 2 位作者"));
            assertFalse(error.getMessage().contains("Bob"));
            assertFalse(error.getMessage().contains("0000"));
            assertFalse(error.getMessage().contains("Lab"));
            if (field.contains("0000")) assertTrue(error.getMessage().contains("ORCID"));
            if (field.contains("Lab|0000-0002-1694-233X")) assertTrue(error.getMessage().contains("第 1 位作者"));
        }
    }

    @Test
    void likelySecretsAndPrivateContactNeverAppearInDiagnostics() {
        for (String secret : List.of("person@example.invalid", "person＠example.invalid", "api_key=test",
                "access_token=test", "Bearer sample", "F:\\test\\notes", "x".repeat(60), "密码：fake")) {
            var error = assertThrows(IllegalArgumentException.class, () -> ReleaseMetadata.parse("摘要=ok\n|" + secret));
            assertFalse(error.getMessage().contains(secret));
        }
    }
}
