package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioReaderWrapTest {
    @Test void wrapsWithinAndBetweenWordsAreIndependentOnTheSamePage() throws IOException {
        byte[] pdf = PaperPdf.draft("Notes", "Co\nhomology\nA[0]+\nB.*\nCo\nhomology\nA[0]+B.*");
        var result = StudioReaderIndex.find(pdf, "COHOMOLOGY\tA[0]+B.*");
        assertEquals(List.of(0), result.pages());
        assertTrue(StudioReaderIndex.find(pdf, "cohomology A0B").pages().isEmpty());
    }

    @Test void joiningWrappedWordsNeverRemovesAnInteriorSpace() throws IOException {
        byte[] pdf = PaperPdf.draft("Notes", "Co homology\nA[0]+\nB.*");
        assertTrue(StudioReaderIndex.find(pdf, "cohomology A[0]+B.*").pages().isEmpty());
        assertEquals(List.of(0), StudioReaderIndex.find(pdf, "co homology A[0]+B.*").pages());
    }

    @Test void aWrappedTexCommandAndRegexDelimitersRemainLiteral() throws IOException {
        byte[] pdf = PaperPdf.draft("Notes", "Value\n\\E\nxpectation{X}");
        assertEquals(List.of(0), StudioReaderIndex.find(pdf, "value \\Expectation{X}").pages());
        assertTrue(StudioReaderIndex.find(pdf, "value .*{X}").pages().isEmpty());
    }
}
