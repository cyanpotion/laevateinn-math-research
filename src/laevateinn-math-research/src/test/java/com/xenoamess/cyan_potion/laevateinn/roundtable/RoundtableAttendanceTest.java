package com.xenoamess.cyan_potion.laevateinn.roundtable;

import com.xenoamess.cyan_potion.laevateinn.meetings.MeetingDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.*;
import static com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Role.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RoundtableAttendanceTest {
    private static final Path HOME = Path.of(".");
    private static final Revision REV = new Revision("paper", "v1");
    private static final Set<Role> SEATS = Set.of(RESEARCHER, SKEPTIC);
    private static final Opinion SUPPORT = new Opinion(Stance.SUPPORT, "两端均满足条件", Set.of("A"), "仅核对端点");

    @Test void invisibleRepliesCannotFillAMissingSeatAndRetryStillCountsOnce() throws IOException {
        var question = new Question(REV, 3, "A", "端点成立", "", "");
        var table = new Roundtable(new RuleLoader(HOME.resolve("math_research_public")), question, SEATS,
                List.of(new Grant(new Excerpt(REV, "A", "First claim."), SEATS)), 2);
        table.submit(table.claim(RESEARCHER, REV), REV, "model", SUPPORT);
        var packet = table.forDispatch(table.claim(SKEPTIC, REV), REV);
        assertTrue(packet.previous().isEmpty());
        for (String empty : List.of("\u00a0", "\u202f", "\ufeff\u200b", "\u2060 \u0000", "\ufe0f", "\uDB40\uDD00")) {
            assertThrows(IllegalArgumentException.class, () -> table.submit(packet, REV, "model",
                    new Opinion(Stance.SUPPORT, empty, Set.of("A"), "仅核对端点")));
            assertThrows(IllegalArgumentException.class, () -> table.submit(packet, REV, "model",
                    new Opinion(Stance.SUPPORT, "端点成立", Set.of("A"), empty)));
            assertThrows(IllegalArgumentException.class, () -> table.submit(packet, REV, empty, SUPPORT));
        }
        assertEquals(Set.of(SKEPTIC), table.missing());
        assertEquals(1, table.journal().size());
        assertThrows(IllegalStateException.class, () -> table.chair(REV));
        assertThrows(IllegalStateException.class, () -> table.cross(REV));

        table.abandon(packet, REV);
        var retry = table.forDispatch(table.claim(SKEPTIC, REV), REV);
        assertThrows(IllegalStateException.class, () -> table.submit(packet, REV, "model", SUPPORT));
        table.submit(retry, REV, "model", SUPPORT);
        assertThrows(IllegalStateException.class, () -> table.submit(retry, REV, "model", SUPPORT));
        assertTrue(table.missing().isEmpty());
        assertEquals(List.of(RESEARCHER, SKEPTIC), table.journal().stream().map(Entry::role).toList());
    }

    @Test void emptyLookingManualSupportCannotRevealTheFirstNoteOrCreateAgreement(@TempDir Path root)
            throws Exception {
        Path profile = root.resolve("profile");
        Path shelf = root.resolve("shelf");
        Path paper = shelf.resolve("paper-one");
        var edition = Files.createDirectories(paper.resolve("editions/v001"));
        byte[] source = "Synthetic claim".getBytes(UTF_8);
        Files.write(edition.resolve("main.tex"), source);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"one","title":"Example","versions":[
                 {"number":1,"created":"2026-12-01T00:00:00Z","sourceSha256":"%s"}]}
                """.formatted(hash));
        var notebook = new Notebook(HOME, profile, shelf);
        String open = MeetingDesk.template(notebook, "one", 1, HOME, profile)
                .replace("议题=", "议题=端点成立").replace("位置=", "位置=引理一");
        MeetingDesk.save(notebook, "one", 1, HOME, profile, open);
        String first = MeetingDesk.template(notebook, "one", 1, HOME, profile)
                .replace("立场=待核", "立场=支持").replace("批注=", "批注=代入端点\u00a0成立").replace("复核=", "复核=重算左端点");
        MeetingDesk.save(notebook, "one", 1, HOME, profile, first);
        String second = MeetingDesk.template(notebook, "one", 1, HOME, profile)
                .replace("立场=待核", "立场=支持").replace("复核=", "复核=核对右端点");
        assertThrows(IOException.class, () -> MeetingDesk.save(notebook, "one", 1, HOME, profile,
                second.replace("批注=", "批注=\u00a0\u202f")));
        String report = MeetingDesk.report(new Notebook(HOME, profile, shelf), "one", 1, HOME, profile);
        assertTrue(report.contains("缺少怀疑者"));
        assertFalse(report.contains("代入端点\u00a0成立"));
        assertFalse(report.contains("意见一致"));
        String accepted = MeetingDesk.save(notebook, "one", 1, HOME, profile, second.replace("批注=", "批注=x\u00a0≥ 0"));
        assertTrue(accepted.contains("意见一致"));
        assertTrue(accepted.contains("代入端点\u00a0成立"));
        assertTrue(accepted.contains("x\u00a0≥ 0"));
    }
}
