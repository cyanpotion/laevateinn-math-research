package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchTarget;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class LiteratureWatchFormTest {
    private static final WatchTarget FIRST = new WatchTarget(Kind.PUBLISHED, "first", "10.1234/one", "Mathematics");
    private static final WatchTarget SECOND = new WatchTarget(Kind.PUBLISHED, "second", "10.1234/two", "P=NP");
    private static final WatchTarget OTHER_DOI = new WatchTarget(Kind.PUBLISHED, "second", "10.1234/three", "P=NP");

    private static LiteratureWatchForm form(WatchSettings settings) {
        return new LiteratureWatchForm(settings, List.of(FIRST, SECOND, OTHER_DOI), List.of("second"), "second");
    }

    @Test void defaultIsOfflineAndAPaperCanHaveMoreThanOneVerifiedDoi() {
        var form = form(WatchSettings.disabled());
        var template = form.template();
        assertEquals(WatchSettings.disabled(), form.parse(template));
        assertTrue(template.indexOf("# 当前论文  second") < template.indexOf(FIRST.term()));
        assertTrue(template.contains(SECOND.term()));
        assertTrue(template.contains(OTHER_DOI.term()));
        assertEquals(1, template.lines().filter("订阅 second=否"::equals).count());
        var selected = form.parse(template.replace("范围=关闭", "范围=指定论文")
                .replace("订阅 second=否", "订阅 second=是")
                .replace("在研 second=", "在研 second=trees n=3")
                .replace("周期=每周", "周期=自定义").replace("天数=7", "天数=4")
                .replace("来源=crossref", "来源=Crossref，OpenCitations")
                .replace("预算=10", "预算=６").replace("时段=0-0", "时段=22-7")
                .replace("\n", "\r\n"));
        assertEquals(new WatchSettings(WatchSettings.Scope.PAPERS, Set.of("second"), Set.of(),
                Map.of("second", "trees n=3"), WatchSettings.Cadence.CUSTOM, 4, Set.of("crossref", "opencitations"),
                6, 22, 7), selected);
        assertTrue(selected.includes(SECOND));
        assertTrue(selected.includes(OTHER_DOI));
        assertFalse(selected.includes(FIRST));
        var edited = form(selected);
        assertEquals(selected, edited.parse(edited.template()));
    }

    @Test void subjectIncludesNewWorksAndPausingOnePaperDoesNotAlterTheRest() {
        var view = form(WatchSettings.disabled());
        var chosen = view.parse(view.template().replace("范围=关闭", "范围=指定学科")
                .replace("学科 P=NP=否", "学科 P=NP=是").replace("暂停 second=否", "暂停 second=是")
                .replace("在研 second=", "在研 second=trees"));
        var later = new WatchTarget(Kind.PUBLISHED, "later", "10.1234/later", "P=NP");
        assertTrue(chosen.includes(later));
        assertFalse(chosen.includes(SECOND));
        var active = WatchTarget.active("second", "trees");
        assertFalse(chosen.includes(active));
        // A missing collection must still permit the player to revoke every old permission.
        var unmatched = new LiteratureWatchForm(chosen, List.of(), List.of(), null);
        String template = unmatched.template();
        assertEquals(chosen, unmatched.parse(template));
        var off = unmatched.parse(template.replace("范围=指定学科", "范围=关闭").replace("暂停 second=是", "暂停 second=否"));
        assertTrue(off.includes(active));
        assertFalse(off.includes(later));
        assertEquals(WatchSettings.disabled(), unmatched.parse(template.replace("范围=指定学科", "范围=关闭")
                .replace("暂停 second=是", "暂停 second=否").replace("在研 second=trees", "在研 second=")));
    }

    @Test void canRevokeOneDormantTermWithoutReEnablingItsSource() {
        var original = new WatchSettings(WatchSettings.Scope.ALL, Set.of(), Set.of(),
                Map.of("first", "trees", "second", "graphs"), WatchSettings.Cadence.MONTHLY, 7,
                Set.of("opencitations"), 1, 0, 0);
        var view = form(original);
        var revoked = view.parse(view.template().replace("在研 first=trees", "在研 first="));
        assertEquals(Map.of("second", "graphs"), revoked.activeTerms());
        assertEquals(Set.of("opencitations"), revoked.sources());
        assertThrows(IllegalArgumentException.class, () -> view.parse(view.template().replace("trees", "paths")));
    }

    @Test void malformedOrUnshownPermissionsAndPrivateTermsFailWithoutEcho() {
        var form = form(WatchSettings.disabled());
        String base = form.template();
        for (String input : List.of(base + "在研 extra=unknown", base + "发表范围=全部",
                base.replace("在研 second=", "在研 other=trees"), base.replace("在研 second=", "在研 second=private@example.org"),
                base.replace("在研 second=", "在研 second=trees\u2028#hidden"),
                base.replace("单轮预算=10", "单轮预算=0"), base.replace("范围=关闭", "范围=是"),
                base.replace("暂停 first=否", ""), base.replace("0-0", "0-24"),
                base.replace("来源=crossref", "来源=crossref,crossref"),
                base.replace("来源=crossref", "来源=unknown"))) {
            var problem = assertThrows(IllegalArgumentException.class, () -> form.parse(input));
            assertFalse(problem.getMessage().contains("private"));
        }
    }
}
