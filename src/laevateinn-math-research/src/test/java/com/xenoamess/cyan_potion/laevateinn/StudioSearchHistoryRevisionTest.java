package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioSearchHistoryRevisionTest {
    @TempDir Path profile;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCollisionSurveyBelongsOnlyToTheDispatchedRevision(boolean relabel) throws Exception {
        var home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add("Trees", "Is a path unique?").id(), "stable", 1).id();
        String original = Stage.revisionOf(book, id);
        var pending = book.saveRun(id, book.run(id).orElseThrow().dispatch(original, "opening"));
        var context = new Stage.Context(book, home, profile, pending, 0, 70, original);
        var data = new JsonMapper().createObjectNode().put("channels", "合成期刊目录")
                .put("terms", "unique paths").put("limits", "只查英文文献");
        data.putArray("prior").addObject().put("reference", "A. Example, Trees (2024).")
                .put("url", "https://example.org/trees").put("locator", "p. 2")
                .put("assumptions", "有限树").put("result", "路径唯一")
                .put("relation", "covered").put("comparison", "覆盖全部有限树");
        var answer = new Stage.Answer(data, "request", true, Instant.now(), Instant.now(),
                false, StepReport.Meaning.COLLISION, List.of("https://example.org/trees"));
        var evidence = new OpeningStage().apply(context, answer, null);
        var receipt = evidence.receipts().getFirst();

        // Keep the original committed comparison and its digest, but try attaching it to a later edit.
        if (relabel) {
            book.store().saveDraft(id, "A different question.", null);
            receipt = new StepReport.Receipt(receipt.check(), Stage.revisionOf(book, id),
                    receipt.source(), receipt.location());
        }
        var report = new StepReport(receipt.revision(), "已覆盖", StepReport.Meaning.COLLISION,
                "已覆盖", List.of(), List.of(receipt));
        var saved = book.saveRun(id, pending.finish(pending.pending().id(), receipt.revision(), report));
        if (!relabel) book.store().saveDraft(id, "A different question.", null);
        String view = StudioSearchHistory.report(book, saved);
        if (relabel) {
            assertTrue(view.contains("开题回执与本机存档无法核对"), view);
            assertFalse(view.contains("example.org"));
        } else {
            assertTrue(view.contains("开题前（旧版，当前第 1 版）"), view);
            assertTrue(view.contains("https://example.org/trees"));
        }
    }
}
