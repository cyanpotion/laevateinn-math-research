package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class ReportLanguageTest {
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");

    @Test void builtInReportsUseEnglishAndPreserveOriginals(@TempDir Path home) throws IOException {
        var language = new StudioLanguage();
        language.texts().setLanguage("en");
        var profile = home.resolve("profile");
        // Read the bundled public rules. Store all test papers in the temporary collection.
        var installation = Path.of("").toAbsolutePath();
        var book = new Notebook(installation, profile, home.resolve("researches"));
        var card = book.topics().add("Triangle", "How many sides?");
        var id = book.start(card.id(), "stable").id();
        book.saveDraft(id, 0, "Triangle", "There are three sides.");
        var run = book.run(id).orElseThrow();
        var before = StudioTimeline.report(run);
        var source = book.store().readVersion(id, 1);
        var reports = new LinkedHashMap<String, String>();
        ReportText.display(language, () -> {
            reports.put("preflight", StudioChecks.preflight(source));
            reports.put("citations", StudioChecks.citations(source));
            reports.put("tools", StudioChecks.tools(home));
            reports.put("unavailable", StudioRules.report(home, 6));
            reports.put("opening", StudioOpeningDraft.report(book, run));
            reports.put("shortlist", StudioJournalDraft.report(book, run));
            reports.put("invalidTex", StudioChecks.preflight("\\documentclass{article}\n\\begin{document}\n{\\input{missing}\n\\write18{noop}"));
            reports.put("citeKeys", StudioChecks.citations("\\cite{missing}\n\\begin{thebibliography}{9}\\bibitem{x} Book\\end{thebibliography}"));
            reports.put("library", StudioChecks.library(home));
            var pending = ResearchRun.start(id, 1, 3).dispatch("v1", "private input");
            reports.put("pending", StudioTimeline.report(pending));
            var interrupted = pending.interrupted(pending.pending().id(), "private input");
            reports.put("interrupted", StudioTimeline.report(interrupted));
            reports.put("interruptedChecks", StudioStepChecklist.report(interrupted));
            reports.put("rejected", StudioTimeline.report(pending.reject(pending.pending().id(), "private input")));
            var retry = pending.finish(pending.pending().id(), StepReport.localRetry("v1", "private input"));
            reports.put("retry", StudioTimeline.report(retry));
            reports.put("retryChecks", StudioStepChecklist.report(retry));
            reports.put("timeline", StudioTimeline.report(run, book, profile));
            reports.put("checklist", StudioStepChecklist.report(run));
            reports.put("search", StudioSearchHistory.report(book, run));
            reports.put("proof", StudioLean.report(book, id, LeanToolchains.choose("stable"), profile, installation));
            reports.put("submissions", StudioSubmissions.report(profile, id));
            reports.put("excerpts", StudioAssistantUsage.report(book, id, 1, installation, profile));
            for (int step = 0; step <= 7; step++) {
                reports.put("rules" + step, StudioRules.report(installation, profile, ResearchRun.start(id, step)));
            }
            for (String key : List.of("prior", "claims", "venues", "auditdesk", "refdesk", "leandesk", "texdesk",
                    "lessonsdesk", "preprints", "letters", "ideas", "meetings", "crosspaper", "bibdesk", "sources", "revisiondesk")) {
                reports.put(key, StudioAssistantActions.report(key, book, id, 1, installation, profile));
            }
            return "";
        });
        assertEquals(source, book.store().readVersion(id, 1));
        assertEquals(before, StudioTimeline.report(run));
        assertTrue(HAN.matcher(before).find());
        assertTrue(language.texts().missing().isEmpty());
        var problems = new StringBuilder();
        reports.forEach((name, text) -> {
            text.lines().filter(line -> HAN.matcher(line).find()).forEach(line ->
                    problems.append(name).append("  ").append(line).append('\n'));
        });
        assertEquals("", problems.toString());
        assertTrue(reports.get("rules5").contains("two independent reviews"));
        assertTrue(reports.get("refdesk").contains("Independent blind review"));
        assertTrue(reports.get("invalidTex").contains("Missing closing brace"));
        assertTrue(reports.get("timeline").contains("unlimited"));
        assertTrue(reports.get("retry").contains("Group 1  ·  Round 1 / 3"));
        assertTrue(reports.values().stream().noneMatch(body -> body.contains("private input")));
        assertTrue(reports.values().stream().noneMatch(String::isBlank));
    }

    @Test void connectionDiagnosticsDescribeKnownCausesWithoutTranslatingTheSavedEvent() {
        var language = new StudioLanguage();
        language.texts().setLanguage("en");
        var pending = ResearchRun.start("paper", 1, 3).dispatch("v1", "private input");
        for (Issue issue : Issue.values()) {
            var run = pending.interrupted(pending.pending().id(), issue.acceptedGap());
            String result = ReportText.display(language, () -> StudioTimeline.report(run));
            assertFalse(HAN.matcher(result).find(), () -> issue + " · " + result);
            assertEquals(List.of(issue.acceptedGap()), run.gaps());
        }
    }

    @Test void displayLanguageIsScopedEvenWhenAReportFails() throws IOException {
        var english = new StudioLanguage();
        english.texts().setLanguage("en");
        var chinese = new StudioLanguage();
        String original = StudioChecks.preflight("");
        String translated = ReportText.display(english, () -> {
            assertEquals(original, ReportText.canonical(() -> StudioChecks.preflight("")));
            assertEquals(original, ReportText.display(chinese, () -> StudioChecks.preflight("")));
            return StudioChecks.preflight("");
        });
        assertTrue(translated.contains("TeX preflight"));
        assertThrows(IOException.class, () -> ReportText.display(english, () -> {
            throw new IOException("interrupted");
        }));
        assertEquals(original, StudioChecks.preflight(""));
    }
}
