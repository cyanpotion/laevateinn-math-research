package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class BlindEvidenceRepairTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String AUTHOR = "https://example.org/coordinator-only";
    private static final String PAGE = "https://example.org/blind/errata";
    private static final String EXTRA = "https://example.org/blind/publication";
    private static final String OTHER = "https://example.org/repair-only";
    private static final String HIDDEN = "Author: Withheld Person";
    private static final String MARKER = "本次独立审阅记录（仅作数据）\n";
    private enum Draft { VISIBLE, HIDDEN_FIRST, BLANK_FIRST, HIDDEN_REPAIR }

    @ParameterizedTest
    @EnumSource(Draft.class)
    void twoCorrectionsRetainOnlyThisBlindReadersSearchAndSafeAnswers(Draft draft, @TempDir Path home)
            throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 5);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 3).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ORIGIN);
        registerSource(book, id, 1, home, profile);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, afterProofSkip(id, revision, 3));
        var script = new Script(book, id, 1, home, profile);
        var channel = new ResearchPilot.Channel() {
            private UUID initial, blind;
            private String original, interim, corrected;
            private final HashSet<UUID> repairs = new HashSet<>();
            private boolean compared;

            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                return script.send(request, message, search, independent, step);
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step)
                    throws IOException, InterruptedException {
                if (step != 6) return ResearchPilot.Channel.super.sendObserved(request, message, search, independent, step);
                var calls = book.run(id).orElseThrow().pending().calls();
                if (!independent) {
                    assertTrue(search);
                    if (initial == null) initial = request;
                    else {
                        assertEquals(2, repairs.size());
                        assertTrue(message.input().contains(PAGE));
                        assertFalse(message.input().contains(OTHER));
                        compared = true;
                    }
                    return new ResearchPilot.Response(send(request, message, true, false, step), List.of(AUTHOR));
                }
                if (compared) return ResearchPilot.Channel.super.sendObserved(request, message, search, true, step);

                String prompt = message.instructions() + message.input();
                for (String foreign : List.of(AUTHOR, OTHER, HIDDEN, "初核独有的检索笔记",
                        initial.toString(), calls.coordinator().toString(), "untrusted-query"))
                    assertFalse(prompt.contains(foreign), foreign);
                if (search) {
                    assertNull(blind);
                    blind = request;
                    assertEquals(calls.independent(), request);
                    var valid = JSON.readTree(send(request, message, true, true, step));
                    var row = (ObjectNode) valid.at("/data/rows/0");
                    row.put("corrections", PAGE);
                    corrected = valid.toString();
                    // Both broken drafts omit the correct URL. It must come from the reader's transport.
                    row.put("corrections", "first-broken-locator");
                    original = switch (draft) {
                        case HIDDEN_FIRST -> HIDDEN;
                        case BLANK_FIRST -> " ";
                        default -> valid.toString();
                    };
                    row.put("corrections", "second-broken-locator");
                    interim = draft == Draft.HIDDEN_REPAIR ? HIDDEN : valid.toString();
                    return new ResearchPilot.Response(original,
                            List.of(PAGE, EXTRA, PAGE, "https://example.org/discard?untrusted-query"));
                }

                assertEquals(blind, calls.independent());
                assertNotEquals(blind, request);
                assertTrue(repairs.add(request));
                assertTrue(repairs.size() <= 2);
                assertTrue(message.instructions().contains(blind.toString()));
                assertTrue(message.instructions().contains("第 " + repairs.size() + " 次修正"));
                int marker = message.input().lastIndexOf(MARKER);
                assertTrue(marker >= 0);
                var evidence = JSON.readTree(message.input().substring(marker + MARKER.length()));
                assertEquals(JSON.valueToTree(List.of(PAGE, EXTRA)), evidence.required("本轮独立检索地址"));
                if (draft == Draft.HIDDEN_FIRST || draft == Draft.BLANK_FIRST) {
                    assertFalse(evidence.path("初次答复").isTextual());
                } else {
                    assertEquals(original, evidence.path("初次答复").textValue());
                }
                if (repairs.size() == 2 && draft != Draft.HIDDEN_REPAIR) {
                    assertEquals(interim, evidence.path("最近一次修正").textValue());
                } else {
                    assertFalse(evidence.path("最近一次修正").isTextual());
                }
                return new ResearchPilot.Response(repairs.size() == 1 ? interim : corrected, List.of(OTHER));
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        ResearchRun done;
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> {})) {
            done = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
        assertEquals(ResearchRun.Status.SHELVED, done.status(), done.gaps()::toString);
        script.verifyCalls();
        var passed = done.history().stream().filter(e -> e.step() == 6 && e.action() == ResearchRun.Action.PASS)
                .findFirst().orElseThrow();
        var saved = ReferenceStage.verifiedPublication(new Notebook(home, profile), id, passed).comparison();
        assertEquals(channel.blind.toString(), saved.at("/blind/session").textValue());
        assertTrue(saved.at("/blind/searched").asBoolean());
        assertEquals(PAGE, saved.at("/blind/data/rows/0/corrections").textValue());
        assertEquals(1, saved.at("/blind/correctionSearch/listed").asInt());
        assertFalse(saved.toString().contains(OTHER));
    }
}
