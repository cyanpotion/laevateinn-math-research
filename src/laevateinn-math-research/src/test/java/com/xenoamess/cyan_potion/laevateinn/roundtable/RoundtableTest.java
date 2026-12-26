package com.xenoamess.cyan_potion.laevateinn.roundtable;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.*;
import static com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Role.*;
import static org.junit.jupiter.api.Assertions.*;

class RoundtableTest {
    private static final RuleLoader RULES = new RuleLoader(Path.of("math_research_public"));
    private static final Revision REV = new Revision("paper-1", "draft-1");
    private static final Revision NEW = new Revision("paper-1", "draft-2");
    private static final Question QUESTION = new Question(REV, 1, "T-1", "任意两条最长路径有公共边",
            "无向树", "核对共边");
    private static final Set<Role> PAIR = Set.of(RESEARCHER, SKEPTIC);
    private static final Excerpt CLAIM = new Excerpt(REV, "T-1", "Anonymous manuscript, theorem 1.");
    private static final Grant SHARED = new Grant(CLAIM, EnumSet.allOf(Role.class));
    private static final Opinion YES = new Opinion(Stance.SUPPORT, "都经过中心点", Set.of("T-1"), "仅核对中心");
    private static final Opinion NO = new Opinion(Stance.COUNTEREXAMPLE, "四叶星形树可取两条边不交的路径",
            Set.of("T-1"), "需核对定义");

    private static Roundtable table() throws IOException {
        return new Roundtable(RULES, QUESTION, PAIR, List.of(SHARED), 2);
    }

    @Test void replyOrderNeverLeaksCurrentRoundAndCounterexamplesSurviveConsensus() throws IOException {
        var table = table();
        Packet author = table.claim(RESEARCHER, REV);
        table.submit(author, REV, "same-model", YES);
        assertThrows(IllegalStateException.class, () -> table.cross(REV));
        assertThrows(IllegalStateException.class, () -> table.chair(REV));
        assertThrows(IllegalStateException.class, () -> table.claim(CHAIR, REV));
        assertEquals(Set.of(SKEPTIC), table.missing());
        Packet critic = table.claim(SKEPTIC, REV);
        assertTrue(critic.previous().isEmpty());
        assertNotEquals(author.session(), critic.session());
        table.submit(critic, REV, "same-model", NO);
        table.cross(REV);
        var second = table.claim(SKEPTIC, REV);
        assertEquals(List.of(YES, NO), second.previous().stream().map(Contribution::opinion).toList());
        table.submit(second, REV, "same-model", YES);
        Packet other = table.claim(RESEARCHER, REV);
        assertEquals(second.previous(), other.previous());
        table.submit(other, REV, "same-model", YES);
        assertThrows(IllegalStateException.class, () -> table.cross(REV));
        Packet chair = table.chair(REV);
        assertTrue(chair.previous().stream().anyMatch(entry -> entry.opinion().equals(NO)));
        table.submit(chair, REV, "same-model", new Opinion(Stance.UNCERTAIN, "仍待验算反例", Set.of(), "需原文"));
        assertEquals(Phase.FINISHED, table.phase());
        assertEquals(5, table.journal().size());
        assertThrows(IllegalStateException.class, () -> table.chair(REV));
    }

    @Test void privateContextDoesNotEscapeThroughAnUncitedOpinion() throws IOException {
        var readers = EnumSet.of(SKEPTIC);
        Grant privateData = new Grant(new Excerpt(REV, "ONLY", "restricted-experiment"), readers);
        readers.add(RESEARCHER);
        var table = new Roundtable(RULES, QUESTION, PAIR, List.of(SHARED, privateData), 2);
        var author = table.claim(RESEARCHER, REV);
        var critic = table.claim(SKEPTIC, REV);
        assertEquals(Set.of("T-1"), author.evidence().keySet());
        assertEquals("restricted-experiment", critic.evidence().get("ONLY"));
        assertFalse(critic.toString().contains("restricted-experiment"));
        assertThrows(UnsupportedOperationException.class, () -> author.evidence().put("ONLY", "spoof"));
        assertThrows(IllegalArgumentException.class, () -> table.submit(author, REV, "model",
                new Opinion(Stance.SUPPORT, "超出范围", Set.of("ONLY"), "未核实")));
        table.submit(author, REV, "model", YES);
        table.submit(critic, REV, "model", new Opinion(Stance.OBJECT, "restricted-experiment",
                Set.of("T-1"), "未引用私有材料"));
        table.cross(REV);
        var second = table.claim(RESEARCHER, REV);
        var other = table.claim(SKEPTIC, REV);
        assertEquals(List.of(RESEARCHER), second.previous().stream().map(Contribution::role).toList());
        assertEquals(2, other.previous().size());
        table.submit(second, REV, "model", YES);
        table.submit(other, REV, "model", NO);
        assertTrue(table.chair(REV).previous().stream().noneMatch(e -> e.role() == SKEPTIC));
    }

    @Test void withdrawalBlocksQueuedAndInFlightContextsUntilFreshAuthorization() throws IOException {
        var table = table();
        var author = table.claim(RESEARCHER, REV);
        assertSame(author, table.forDispatch(author, REV));
        table.submit(author, REV, "model", YES);
        assertThrows(IllegalStateException.class, () -> table.forDispatch(author, REV));
        var pending = table.claim(SKEPTIC, REV);
        table.pause(true);
        assertThrows(IllegalStateException.class, () -> table.forDispatch(pending, REV));
        table.revoke(RESEARCHER, CLAIM.key());
        table.pause(false);
        assertEquals(Phase.CANCELLED, table.phase());
        assertThrows(IllegalStateException.class, () -> table.forDispatch(pending, REV));
        assertThrows(IllegalStateException.class, () -> table.submit(pending, REV, "model", NO));
        assertThrows(IllegalStateException.class, () -> table.chair(REV));
        assertEquals(Set.of(SKEPTIC), table.missing());
        assertEquals(List.of(YES), table.journal().stream().map(Entry::opinion).toList());
        var fresh = new Roundtable(RULES, QUESTION, PAIR, List.of(new Grant(CLAIM, Set.of(SKEPTIC))), 1);
        assertThrows(IllegalStateException.class, () -> fresh.forDispatch(pending, REV));
        var revised = fresh.claim(RESEARCHER, REV);
        assertTrue(revised.evidence().isEmpty());
        assertTrue(revised.previous().isEmpty());
    }

    @Test void oneQueuedPacketAuthorizesAtMostOneRequestBeforeTheReplyArrives() throws Exception {
        var table = table();
        var packet = table.claim(RESEARCHER, REV);
        table.pause(true);
        assertThrows(IllegalStateException.class, () -> table.forDispatch(packet, REV));
        table.pause(false);
        assertThrows(IllegalStateException.class, () -> table.forDispatch(packet, NEW));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var deliveries = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 8; i++) {
                deliveries.add(executor.submit(() -> {
                    try {
                        return table.forDispatch(packet, REV) == packet;
                    } catch (IllegalStateException duplicate) {
                        return false;
                    }
                }));
            }
            int requests = 0;
            for (var delivery : deliveries) if (delivery.get()) requests++;
            assertEquals(1, requests);
        }
        assertEquals(PAIR, table.missing());
        assertTrue(table.journal().isEmpty());
        table.pause(true);
        table.pause(false);
        assertThrows(IllegalStateException.class, () -> table.forDispatch(packet, REV));
        table.submit(packet, REV, "model", YES);
        table.submit(table.forDispatch(table.claim(SKEPTIC, REV), REV), REV, "model", NO);
        table.cross(REV);
        var next = table.forDispatch(table.claim(RESEARCHER, REV), REV);
        assertNotEquals(packet.session(), next.session());
        table.cancel();
        assertThrows(IllegalStateException.class, () -> table.submit(next, REV, "model", YES));
    }

    @Test void failedSummaryCanRetryWithoutCountingSilenceOrAcceptingTheLateReply() throws IOException {
        var table = table();
        table.submit(table.claim(RESEARCHER, REV), REV, "model", YES);
        table.submit(table.claim(SKEPTIC, REV), REV, "model", NO);
        var expired = table.forDispatch(table.chair(REV), REV);
        table.abandon(expired, REV);
        assertEquals(Phase.CHAIR, table.phase());
        assertEquals(Set.of(CHAIR), table.missing());
        assertEquals(2, table.journal().size());
        var retry = table.forDispatch(table.claim(CHAIR, REV), REV);
        assertNotEquals(expired.session(), retry.session());
        assertEquals(expired.previous(), retry.previous());
        assertThrows(IllegalStateException.class, () -> table.abandon(expired, REV));
        assertThrows(IllegalStateException.class, () -> table.submit(expired, REV, "model", YES));
        assertThrows(IllegalStateException.class, () -> table.forDispatch(retry, REV));
        table.submit(retry, REV, "model", NO);
        assertEquals(Phase.FINISHED, table.phase());
        assertEquals(retry.session(), table.journal().getLast().session());
    }

    @Test void repeatedQuoteCannotLaunderAnUnsharedSourceThroughAnotherSeatOrChair() throws IOException {
        Grant restricted = new Grant(new Excerpt(REV, "PRIVATE", "reserved argument"),
                Set.of(RESEARCHER, SKEPTIC));
        var table = new Roundtable(RULES, QUESTION, Set.of(RESEARCHER, SKEPTIC, REVIEWER),
                List.of(SHARED, restricted), 2);
        table.submit(table.claim(RESEARCHER, REV), REV, "model",
                new Opinion(Stance.OBJECT, "reserved argument", Set.of("PRIVATE"), "未独立重放"));
        table.submit(table.claim(SKEPTIC, REV), REV, "model", NO);
        table.submit(table.claim(REVIEWER, REV), REV, "model", YES);
        table.cross(REV);
        var critic = table.claim(SKEPTIC, REV);
        assertTrue(critic.previous().stream().anyMatch(c -> c.opinion().sources().contains("PRIVATE")));
        table.submit(critic, REV, "model",
                new Opinion(Stance.UNCERTAIN, "转述其他席位", Set.of(), "reserved argument"));
        var reviewer = table.claim(REVIEWER, REV);
        assertEquals(List.of(REVIEWER), reviewer.previous().stream().map(Contribution::role).toList());
        assertThrows(IllegalArgumentException.class, () -> table.submit(reviewer, REV, "model",
                new Opinion(Stance.OBJECT, "跨席引用", Set.of("PRIVATE", "T-1"), "待核")));
        table.submit(reviewer, REV, "model", YES);
        table.submit(table.claim(RESEARCHER, REV), REV, "model", YES);
        var chair = table.chair(REV);
        assertEquals(List.of(REVIEWER, REVIEWER), chair.previous().stream().map(Contribution::role).toList());
        table.revoke(CHAIR, CLAIM.key());
        assertThrows(IllegalStateException.class, () -> table.forDispatch(chair, REV));
    }

    @Test void blindUsesOnlyTheApprovedAnonymousMaterialsAndReadOnlyRules() throws IOException {
        var table = new Roundtable(RULES, QUESTION, Set.of(REVIEWER, FORMALIST), List.of(SHARED), 1);
        var review = table.claim(REVIEWER, REV);
        assertEquals(List.of(1, 5, 0), review.rules().stream().map(RuleText::step).toList());
        assertTrue(review.rules().getLast().text().contains("TOPIC_REVIEW.md"));
        table.submit(review, REV, "model", YES);
        var lean = table.claim(FORMALIST, REV);
        assertEquals(List.of(1, 4), lean.rules().stream().map(RuleText::step).toList());
        assertTrue(lean.rules().getLast().text().contains("PALOMAR_RELEASE_GUIDE"));
        var audit = blind(RULES, REV, 6, List.of(CLAIM));
        assertNotEquals(review.session(), audit.session());
        assertEquals(review.evidence(), audit.materials());
        assertEquals(REV.revision(), audit.revision());
        assertTrue(audit.rules().text().contains("## 仅核验"));
        assertTrue(audit.rules().text().contains("REFERENCE_AUDIT_TEMPLATE"));
        assertFalse(audit.rules().text().contains("自动修订并复核至通过"));
        assertFalse(audit.rules().text().contains(QUESTION.instruction()));
        assertFalse(audit.rules().text().contains(YES.argument()));
        assertThrows(UnsupportedOperationException.class, () -> audit.materials().clear());
        table.cancel();
        assertNotEquals(audit.session(), blind(RULES, REV, 5, List.of(CLAIM)).session());
        assertThrows(IllegalArgumentException.class, () -> blind(RULES, REV, 4, List.of(CLAIM)));
        assertThrows(IllegalArgumentException.class, () -> blind(RULES, NEW, 6, List.of(CLAIM)));
    }

    @Test void rejectsStaleOrForeignEvidenceAndLateOrForgedPackets() throws IOException {
        for (Revision bad : List.of(NEW, new Revision("paper-2", REV.revision()))) {
            Grant mismatch = new Grant(new Excerpt(bad, "T-2", "wrong revision"), PAIR);
            assertThrows(IllegalArgumentException.class,
                    () -> new Roundtable(RULES, QUESTION, PAIR, List.of(mismatch), 1));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new Roundtable(RULES, QUESTION, PAIR, List.of(SHARED, SHARED), 1));
        var table = table();
        var packet = table.claim(RESEARCHER, REV);
        var copy = new Packet(packet.session(), 1, RESEARCHER, QUESTION, packet.rules(), packet.evidence(),
                packet.previous());
        assertThrows(IllegalStateException.class, () -> table.submit(copy, REV, "model", YES));
        assertThrows(IllegalStateException.class, () -> table.submit(packet, NEW, "model", YES));
        assertThrows(IllegalStateException.class, () -> table.submit(table().claim(RESEARCHER, REV), REV, "model", YES));
        table.submit(packet, REV, "model", YES);
        assertThrows(IllegalStateException.class, () -> table.submit(packet, REV, "model", YES));
        var pending = table.claim(SKEPTIC, REV);
        table.cancel();
        assertThrows(IllegalStateException.class, () -> table.submit(pending, REV, "model", NO));
        assertEquals(List.of(YES), table.journal().stream().map(Entry::opinion).toList());
        assertEquals(Set.of(SKEPTIC), table.missing());
    }

    @Test void pausePreservesInflightRepliesAndConsensusDoesNotGenerateAResult() throws IOException {
        var table = table();
        var packet = table.claim(RESEARCHER, REV);
        table.pause(true);
        table.submit(packet, REV, "model", YES);
        assertThrows(IllegalStateException.class, () -> table.claim(SKEPTIC, REV));
        table.pause(false);
        table.submit(table.claim(SKEPTIC, REV), REV, "model", YES);
        assertThrows(IllegalStateException.class, () -> table.cross(REV));
        assertEquals(Phase.INDEPENDENT, table.phase());
        assertThrows(IllegalArgumentException.class, () -> new Opinion(Stance.SUPPORT, "一致同意", Set.of(), "待核"));
    }

    @Test void concurrentClaimsAndSubmissionsCannotDuplicateSeats() throws Exception {
        var table = table();
        AtomicInteger accepted = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var work = new ArrayList<Future<?>>();
            for (int i = 0; i < 32; i++) {
                Role role = i % 2 == 0 ? RESEARCHER : SKEPTIC;
                work.add(executor.submit(() -> {
                    try {
                        Packet ticket = table.claim(role, REV);
                        assertTrue(ticket.previous().isEmpty());
                        table.submit(ticket, REV, "model", role == RESEARCHER ? YES : NO);
                        accepted.incrementAndGet();
                    } catch (IllegalStateException duplicate) {
                        // The role was already assigned.
                    }
                }));
            }
            for (var result : work) result.get();
        }
        assertEquals(2, accepted.get());
        assertEquals(2, table.journal().size());
        assertTrue(table.missing().isEmpty());
        table.cross(REV);
        assertEquals(Phase.CROSS, table.phase());
    }

    @Test void oneRoundLimitStillAllowsAdvisorySummaryAndNewAssumptionsStaySeparate() throws IOException {
        var first = new Roundtable(RULES, QUESTION, PAIR, List.of(SHARED), 1);
        first.submit(first.claim(RESEARCHER, REV), REV, "model", YES);
        first.submit(first.claim(SKEPTIC, REV), REV, "model", NO);
        assertThrows(IllegalStateException.class, () -> first.cross(REV));
        assertEquals(2, first.chair(REV).previous().size());
        var narrower = new Question(REV, 1, "T-2", QUESTION.claim(), "无向树，直径为奇数", "重查奇数情形");
        var second = new Roundtable(RULES, narrower, PAIR, List.of(SHARED), 2);
        var updated = second.claim(SKEPTIC, REV);
        assertTrue(updated.previous().isEmpty());
        assertEquals(narrower, updated.question());
        assertEquals(NO, first.journal().getLast().opinion());
        assertEquals(PAIR, second.missing());
    }

    @Test void openingReviewerReadsCurrentTopicRubricWithoutChangingOtherSeats(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],
                "steps":{"0":["topics.md"],"1":["opening.md"],"3":["revise.md"],"5":["review.md"]}}
                """);
        for (String name : List.of("opening", "revise", "review")) {
            Files.writeString(root.resolve(name + ".md"), name);
        }
        var loader = new RuleLoader(root);
        var pair = Set.of(REVIEWER, SKEPTIC);
        // A proof-only discussion has no need to read the topic rubric.
        var proof = new Roundtable(loader, QUESTION, PAIR, List.of(SHARED), 1);
        assertEquals(List.of(1, 3), proof.claim(SKEPTIC, REV).rules().stream().map(RuleText::step).toList());
        assertThrows(IOException.class, () -> new Roundtable(loader, QUESTION, pair, List.of(SHARED), 1));
        Files.writeString(root.resolve("topics.md"), "First novelty criterion");
        var frozen = new Roundtable(loader, QUESTION, pair, List.of(SHARED), 1);
        Files.writeString(root.resolve("topics.md"), "Revised novelty criterion");
        var fresh = new Roundtable(loader, QUESTION, pair, List.of(SHARED), 1);
        var before = frozen.claim(REVIEWER, REV).rules();
        var after = fresh.claim(REVIEWER, REV).rules();
        assertEquals(before.subList(0, 2), after.subList(0, 2));
        assertTrue(before.getLast().text().contains("First novelty criterion"));
        assertTrue(after.getLast().text().contains("Revised novelty criterion"));
        assertNotEquals(before.getLast().digest(), after.getLast().digest());
        assertEquals(frozen.claim(SKEPTIC, REV).rules(), fresh.claim(SKEPTIC, REV).rules());
    }

    @Test void changingRulesRequiresANewTable(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],
                "steps":{"1":["docs/note.md"],"3":["docs/note.md"]}}
                """);
        var file = Files.createDirectories(root.resolve("docs")).resolve("note.md");
        Files.writeString(file, "Original policy.");
        var loader = new RuleLoader(root);
        Roundtable first = new Roundtable(loader, QUESTION, PAIR, List.of(SHARED), 1);
        Files.writeString(file, "Updated policy.");
        Roundtable next = new Roundtable(loader, QUESTION, PAIR, List.of(SHARED), 1);
        var original = first.claim(SKEPTIC, REV);
        var updated = next.claim(SKEPTIC, REV);
        assertTrue(original.rules().stream().allMatch(rule -> rule.text().contains("Original policy.")));
        assertTrue(updated.rules().stream().allMatch(rule -> rule.text().contains("Updated policy.")));
        assertNotEquals(original.rules().getFirst().digest(), updated.rules().getFirst().digest());
    }
}
