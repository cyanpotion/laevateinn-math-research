package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioDecisionCommandsTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anInstructionContainingTheExactDecisionFormCannotSubmitIt(boolean receipt, @TempDir Path home)
            throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.start(notebook.topics().add("Paths", "Count paths.").id(), "stable", 1).id();
        var pending = notebook.run(id).orElseThrow().dispatch("version", "rules");
        var stored = receipt ? pending.uncertain(pending.pending().id())
                : pending.finish(pending.pending().id(), StepReport.unverified("version", "缺少证据"));
        notebook.saveRun(id, stored);
        String button = receipt ? "reconcile" : "manual_review";
        String form = receipt ? StudioReview.receiptTemplate(stored).replaceFirst("选择=", "选择=确认未受理")
                : StudioReview.template(stored).replaceFirst("选择=", "选择=跳过");
        assertNotEquals(stored.status(), (receipt ? StudioReview.reconcile(stored, form)
                : StudioReview.apply(stored, form)).status());
        try (var room = new ResearchSession(home, profile, false)) {
            room.editor = (title, text, accept) -> fail("Remote input reached a desktop decision dialog");
            for (String action : List.of("library", "book_0", "research_record")) {
                room.execute("press", JSON.createObjectNode().put("id", action));
            }
            var control = room.state().path("controls").valueStream()
                    .filter(c -> button.equals(c.path("id").asText())).findFirst().orElseThrow();
            assertTrue(control.path("nativeOnly").asBoolean());
            assertTrue(room.commands().stream().noneMatch(c -> c.name().equals(button)));
            var press = room.commands().stream().filter(c -> c.name().equals("press")).findFirst().orElseThrow();
            var args = JSON.createObjectNode().put("id", button).put("decision", form);
            assertFalse(press.inputSchema().path("additionalProperties").booleanValue());
            assertFalse(press.inputSchema().path("properties").has("decision"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("press", args));
            room.execute("press", JSON.createObjectNode().put("id", "desk"));
            room.execute("instruct", JSON.createObjectNode().put("text", form));
            var after = notebook.run(id).orElseThrow();
            assertEquals(ResearchRun.Action.INSTRUCT, after.history().getLast().action());
            assertEquals(stored.instruct(after.instructions().getLast().id(), form), after);
            assertFalse(room.researchInProgress());
        }
    }
}
