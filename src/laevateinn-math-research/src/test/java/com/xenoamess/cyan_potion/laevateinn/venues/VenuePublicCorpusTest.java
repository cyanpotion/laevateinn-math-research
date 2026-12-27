package com.xenoamess.cyan_potion.laevateinn.venues;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

final class VenuePublicCorpusTest {
    private static final Pattern SOURCE = Pattern.compile("\\[([^]]+)]\\((https?://\\S+)\\)\\s+(.+)");
    private static final List<String> COLUMNS = List.of("指南", "费用", "AI");

    @Test void allPublishedFindingsPassTheSurveyAndSourceChecks() throws IOException {
        var journals = new ArrayList<String>();
        var evidence = new ArrayList<String>();
        var checks = new ArrayList<Executable>();
        for (String line : Files.readAllLines(Path.of("math_research_public/docs/research/JOURNAL_POOL.md"))) {
            if (!line.startsWith("|") || line.startsWith("| ---") || line.startsWith("| 检索方向 |")
                    || line.startsWith("| ISSN |")) continue;
            String[] cells = line.split("\\|", -1);
            if (cells.length == 6) {
                String issn = cells[4].strip();
                assertTrue(issn.matches("[0-9]{4}-[0-9]{3}[0-9X]"), issn);
                assertTrue(VenueSources.safe(cells[2].strip()), issn + " 刊名");
                journals.add(issn);
                continue;
            }
            assertEquals(7, cells.length, "逐刊证据应含刊号、刊名和三项来源");
            String issn = cells[1].strip();
            evidence.add(issn);
            for (int i = 0; i < COLUMNS.size(); i++) {
                String column = COLUMNS.get(i);
                String cell = cells[i + 3].strip();
                checks.add(() -> checkSource(issn, column, cell));
            }
        }
        assertFalse(journals.isEmpty());
        assertEquals(journals, evidence, "逐刊证据须与期刊表的 ISSN 一一对应");
        assertAll(checks);
    }

    private static void checkSource(String issn, String column, String cell) {
        String context = issn + " " + column;
        var match = SOURCE.matcher(cell);
        assertTrue(match.matches(), context);
        assertEquals(column, match.group(1), context);
        String url = match.group(2);
        String finding = match.group(3);
        assertTrue(VenueSources.safe(url), context + "网址");
        assertTrue(VenueSources.safe(finding), context + "条款");
        // Fixed dates exercise the four-column parser without claiming a fresh verification.
        String source = url + " | " + finding + " | 2026-12-27 | 2026-12-28";
        assertTrue(VenueSources.safe(source), context + "完整来源");
        assertDoesNotThrow(() -> VenueSources.from(Map.of("来源", source)), context);
    }
}
