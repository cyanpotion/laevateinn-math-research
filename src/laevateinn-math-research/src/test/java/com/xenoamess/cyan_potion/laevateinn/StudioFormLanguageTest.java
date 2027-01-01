package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.crosspaper.SearchDesk;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioFormLanguageTest {
    @TempDir Path profile;

    private static StudioFormLanguage view(String template) {
        var language = new StudioLanguage();
        assertTrue(language.texts().setLanguage("en"));
        var view = new StudioFormLanguage(language, template);
        assertEquals(template, view.canonical(view.display()));
        assertFalse(view.display().matches("(?s).*\\p{IsHan}.*"), view::display);
        return view;
    }

    @Test void editsInEnglishReloadThroughExistingReaders() throws Exception {
        var options = view(new StudioRoomOptions().template());
        String changed = options.canonical(options.display().replace("Music volume=28", "Music volume=17")
                .replace("Season=Auto", "Season=Winter"));
        StudioRoomOptions.save(profile, changed);
        String reopened = StudioRoomOptions.load(profile).template();
        assertTrue(reopened.contains("音乐音量=17"));
        assertTrue(reopened.contains("季节窗景=冬"));
        var schedule = view(StudioSchedule.INITIAL.template());
        StudioSchedule.INITIAL.save(profile, schedule.canonical(schedule.display()
                .replace("Concurrent papers=Unlimited", "Concurrent papers=2")));
        assertEquals(2, StudioSchedule.load(profile).parallel());
        var shortcuts = StudioKeymap.load(profile);
        var keys = view(shortcuts.template());
        assertEquals("恢复默认", keys.canonical("Reset defaults"));
        shortcuts.save(profile, keys.canonical(keys.display().replace("Guide=None", "Guide=F10")));
        assertEquals("F10", StudioKeymap.load(profile).keys("guide"));
    }

    @Test void budgetStillChecksTheSnapshotAndSource() throws Exception {
        var budget = new StudioBudget(profile);
        var form = view(budget.template("paper-id"));
        String edited = form.display().replace("Paper total requests=Unlimited", "Paper total requests=30");
        budget.save("paper-id", form.canonical(edited));
        assertTrue(budget.template("paper-id").contains("本篇累计请求=30"));
        assertThrows(IOException.class, () -> budget.save("paper-id", form.canonical(edited)));
        assertThrows(IOException.class, () -> budget.save("other", form.canonical(edited)));
    }

    @Test void freeTextIsNeverInterpretedAsAChoice() {
        var form = view(StudioTopicFilter.ALL.template());
        String edited = form.display().replace("Keywords=", "Keywords=On=Off 最新")
                .replace("Source=", "Source=Drawn").replace("Started=", "Started=no");
        var saved = StudioTopicFilter.parse(form.canonical(edited)).template();
        assertTrue(saved.contains("关键词=On=Off 最新"));
        assertTrue(saved.contains("来源=抽取"));
        assertTrue(saved.contains("开题=否"));
        var search = view(SearchDesk.shelfTemplate());
        assertTrue(search.canonical(search.display().replace("Phrase=", "Phrase=Latest")).contains("词句=Latest"));
        var reading = new LiteratureWatchForm(WatchSettings.disabled(), List.of(), List.of("paper"), "paper");
        var watch = view(reading.template());
        assertEquals(WatchSettings.disabled(), reading.parse(watch.canonical(watch.display())));
        String mixed = watch.canonical(watch.display().replace("Research query paper=", "Research query paper=All"));
        assertTrue(mixed.contains("在研 paper=All"));
        var actions = view("站点=沙盒\n本机账号=Live\n绑定=On");
        assertEquals("站点=正式站\n本机账号=Live\n绑定=On",
                actions.canonical(actions.display().replace("Site=Sandbox", "Site=Live")));
    }

    @Test void chineseAndUnrecognizedInputAreLeftAlone() {
        String fields = "标题=On\n关键词=是\n# 个人记录";
        var zh = new StudioFormLanguage(new StudioLanguage(), fields);
        assertEquals(fields, zh.display());
        assertEquals(fields, zh.canonical(fields));
        var en = view(StudioSchedule.INITIAL.template());
        assertEquals("New field=Yes", en.canonical("New field=Yes"));
        assertThrows(IOException.class, () -> StudioSchedule.INITIAL.save(profile, en.canonical("New field=Yes")));
    }
}
