package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class StudioLectureTest {
    @Test void changingLevelKeepsTheOriginalCounterexampleAndReplacementClaimTogether() {
        var titles = List.of("高中直观", "本科严格", "研究生推导", "同行讨论");
        for (int index = 0; index < titles.size(); index++) {
            assertEquals(titles.get(index), StudioLecture.title(index));
            String page = StudioLecture.page(index);
            assertTrue(page.contains("一棵有限树的任意两条最长简单路径总有一条公共边"));
            assertTrue(page.contains("A—O—B 和 C—O—D 都长 2"));
            assertTrue(page.contains("OA、OB，另一条用 OC、OD"));
            int refutation = page.indexOf("没有公共边。原句不成立");
            int revised = page.indexOf("在非空有限无权树中，任意两条最长简单路径至少有一个公共顶点");
            assertTrue(refutation > 0 && revised > refutation && page.indexOf(titles.get(index)) > revised);
        }
    }

    @Test void fourLevelsRevealTheirOwnAnswerOnlyAfterTheProof() {
        var answers = List.of("4 + 1 + 3 = 8", "a = b = D/2", "A—X—B 和 C—Y—D", "{A,B}、{B,C}、{C,A}");
        var example = StudioLecture.page(0).lines().limit(16).toList();
        for (int i = 0; i < answers.size(); i++) {
            var lines = StudioLecture.page(i).lines().toList();
            assertEquals(example, lines.subList(0, 16));
            assertTrue(lines.get(16).startsWith(StudioLecture.title(i)));
            assertTrue(lines.size() <= 48);
            String answer = answers.get(i);
            assertTrue(lines.stream().limit(32).noneMatch(line -> line.contains(answer)));
            assertTrue(lines.stream().skip(32).anyMatch(line -> line.contains(answer)));
        }
    }

    @Test void readOnlyBlackboardPagesFollowTheVisibleRoomControls(@TempDir Path home) throws IOException {
        var json = JsonNodeFactory.instance;
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            double affection = s.career.affection();
            s.execute("press", json.objectNode().put("id", "daily"));
            s.execute("press", json.objectNode().put("id", "lecture"));
            for (int i = 0; i < 4; i++) {
                s.execute("press", json.objectNode().put("id", "lecture_" + i));
                assertEquals(ResearchSession.Screen.REPORT, s.screen);
                assertEquals(StudioLecture.page(i), s.report);
                assertEquals(0, s.reportPage);
                s.execute("ui_key", json.objectNode().put("key", "RIGHT"));
                assertEquals(1, s.reportPage);
                s.execute("press", json.objectNode().put("id", "report_next"));
                assertEquals(2, s.reportPage);
                for (var control : s.state().path("controls")) {
                    assertNotEquals("report_next", control.path("id").asText());
                }
                s.execute("ui_key", json.objectNode().put("key", "LEFT"));
                assertEquals(1, s.reportPage);
                s.execute("ui_key", json.objectNode().put("key", "ESCAPE"));
                assertEquals(ResearchSession.Screen.LECTURE, s.screen);
            }
            s.career.refresh(s.notebook);
            assertEquals(affection, s.career.affection());
            assertTrue(s.notebook.store().list().isEmpty());
        }
    }

    @Test void deeperLevelsKeepTheIntegerBoundAndTheLimitOfEachArgumentExplicit() {
        assertTrue(StudioLecture.page(0).contains("中间的连接线"));
        assertTrue(StudioLecture.page(1).contains("max(a, D−a) + r + max(b, D−b) ≥ D/2 + r + D/2 > D"));
        assertTrue(StudioLecture.page(2).contains("⌈p/2⌉ + r + ⌈q/2⌉"));
        assertTrue(StudioLecture.page(2).contains("D 为奇数且 r = 1"));
        assertTrue(StudioLecture.page(2).contains("此时没有矛盾"));
        assertTrue(StudioLecture.page(3).contains("非空有限连通无向图"));
        assertTrue(StudioLecture.page(3).contains("交点可以随这两条路而变"));
        assertTrue(StudioLecture.page(3).contains("只给出了前一个结论"));
    }

    @Test void bothDisplayedRoutesAreDiametersOfTheFourLeafStarWithOnlyTheCentreInCommon() {
        var names = "OABCD";
        var star = new boolean[5][5];
        for (int leaf = 1; leaf <= 4; leaf++) star[0][leaf] = star[leaf][0] = true;
        var paths = paths(star);
        int diameter = paths.stream().mapToInt(p -> p.size() - 1).max().orElseThrow();
        var example = Pattern.compile("([A-Z]—[A-Z]—[A-Z]) 和 ([A-Z]—[A-Z]—[A-Z]) 都长 (\\d+)");
        for (int level = 0; level < 4; level++) {
            var shown = example.matcher(StudioLecture.page(level));
            assertTrue(shown.find(), StudioLecture.title(level));
            assertEquals(diameter, Integer.parseInt(shown.group(3)));
            var common = new ArrayList<>(List.of(0, 1, 2, 3, 4));
            for (int i = 1; i <= 2; i++) {
                var route = shown.group(i).chars().filter(c -> c != '—').map(names::indexOf).boxed().toList();
                assertTrue(paths.contains(route) || paths.contains(route.reversed()));
                assertEquals(diameter, route.size() - 1);
                common.retainAll(route);
            }
            assertEquals(List.of(0), common); // A common edge would require two common endpoints.
        }
    }

    @Test void everyLabelledTreeThroughSixVerticesSatisfiesTheSpliceBoundAndPairwiseIntersection() {
        boolean tightForShorterPaths = false;
        int[] counts = new int[7];
        for (int n = 1; n <= 6; n++) {
            // Enumerate all simple graphs with n - 1 edges, retaining precisely the connected ones.
            for (int mask = 0; mask < 1 << (n * (n - 1) / 2); mask++) {
                if (Integer.bitCount(mask) != n - 1) continue;
                var edges = new boolean[n][n];
                int bit = 1;
                for (int i = 0; i < n; i++) {
                    for (int j = i + 1; j < n; j++, bit <<= 1) {
                        edges[i][j] = edges[j][i] = (mask & bit) != 0;
                    }
                }
                var paths = paths(edges);
                if (paths.stream().filter(p -> p.getFirst() == 0).map(List::getLast).distinct().count() < n) continue;
                counts[n]++;
                int diameter = paths.stream().mapToInt(p -> p.size() - 1).max().orElseThrow();
                for (int i = 0; i < paths.size(); i++) {
                    var left = paths.get(i);
                    for (var right : paths.subList(i + 1, paths.size())) {
                        if (!Collections.disjoint(left, right)) continue;
                        int p = left.size() - 1, q = right.size() - 1;
                        assertFalse(p == diameter && q == diameter);
                        int r = checkSplice(paths, left, right, diameter);
                        if (diameter >= 3 && diameter % 2 == 1 && r == 1 && p == diameter - 1 && q == p) {
                            assertEquals(diameter, Math.ceilDiv(p, 2) + r + Math.ceilDiv(q, 2));
                            tightForShorterPaths = true;
                        }
                    }
                }
            }
        }
        assertArrayEquals(new int[]{0, 1, 1, 3, 16, 125, 1296}, counts);
        assertTrue(tightForShorterPaths, "Two disjoint paths of length D - 1 can attain the bound");
    }

    private static int checkSplice(List<List<Integer>> paths, List<Integer> left, List<Integer> right, int diameter) {
        var link = paths.stream().filter(p -> left.contains(p.getFirst()) && right.contains(p.getLast())
                || left.contains(p.getLast()) && right.contains(p.getFirst()))
                .min(Comparator.comparingInt(List::size)).orElseThrow();
        if (left.contains(link.getLast())) link = link.reversed();
        int r = link.size() - 1;
        assertTrue(r >= 1);
        var interior = link.subList(1, r);
        assertTrue(Collections.disjoint(interior, left) && Collections.disjoint(interior, right));
        int p = left.size() - 1, q = right.size() - 1;
        int a = left.indexOf(link.getFirst()), b = right.indexOf(link.getLast());
        var joined = new ArrayList<>(a >= p - a ? left.subList(0, a + 1) : left.subList(a, p + 1).reversed());
        joined.addAll(interior);
        joined.addAll(b >= q - b ? right.subList(0, b + 1).reversed() : right.subList(b, q + 1));
        assertTrue(paths.contains(joined) || paths.contains(joined.reversed()));
        int length = joined.size() - 1;
        assertEquals(Math.max(a, p - a) + r + Math.max(b, q - b), length);
        assertTrue(Math.ceilDiv(p, 2) + r + Math.ceilDiv(q, 2) <= length && length <= diameter);
        return r;
    }

    // Include singleton paths and count the two orientations only once.
    private static List<List<Integer>> paths(boolean[][] edges) {
        var paths = new ArrayList<List<Integer>>();
        for (int i = 0; i < edges.length; i++) walk(edges, new ArrayList<>(List.of(i)), paths);
        return paths;
    }

    private static void walk(boolean[][] edges, List<Integer> prefix, List<List<Integer>> paths) {
        int last = prefix.getLast();
        if (prefix.getFirst() <= last) paths.add(List.copyOf(prefix));
        for (int next = 0; next < edges.length; next++) {
            if (!edges[last][next] || prefix.contains(next)) continue;
            prefix.add(next);
            walk(edges, prefix, paths);
            prefix.removeLast();
        }
    }
}
