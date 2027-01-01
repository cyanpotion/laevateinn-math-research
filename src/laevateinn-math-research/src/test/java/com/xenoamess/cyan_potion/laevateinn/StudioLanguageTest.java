package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.i18n.I18n;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioLanguageTest {
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");

    @Test void shippedPacksHaveMatchingKeysAndFormats() {
        var language = new StudioLanguage();
        var texts = language.texts();
        var en = texts.catalog().entries("en");
        var zh = texts.catalog().entries("zh-CN");
        assertEquals(zh.keySet(), en.keySet());
        assertEquals(List.of(), texts.audit());
        var captions = new java.util.HashSet<String>();
        var reports = new java.util.HashSet<String>();
        zh.forEach((key, line) -> {
            if (key.startsWith("caption.")) assertTrue(captions.add(line.text()), key);
            if (key.startsWith("report.")) assertTrue(reports.add(line.text()), key);
        });
        en.forEach((key, line) -> {
            if (!key.equals("settings.switchLanguage")) assertFalse(HAN.matcher(line.text()).find(), key);
        });
        assertTrue(texts.setLanguage("en"));
        assertEquals("1 card", texts.format("deck.count", "count", 1));
        assertEquals("2 cards", texts.format("deck.count", "count", 2));
        assertEquals("1 item", texts.format("queue.count", "count", 1));
        assertEquals("2 events", texts.format("calendar.count", "count", 2));
        assertEquals("Settings", language.caption("研究设置"));
        for (var chapter : StoryBook.chapters()) {
            assertFalse(HAN.matcher(language.caption(chapter.title())).find());
            for (var page : chapter.pages()) {
                assertFalse(HAN.matcher(language.caption(page.text())).find(), page::text);
            }
        }
        assertTrue(texts.missing().isEmpty());
    }

    @Test void languageChangesRedrawTheSameScreenAndFollowOnlyThisPlayer(@TempDir Path home) throws IOException {
        Path profile = home.resolve("player");
        I18n engine = new StudioLanguage().texts();
        try (var session = new ResearchSession(home, profile, false)) {
            session.bindLanguage(engine);
            assertEquals("zh-CN", session.state().path("language").asText());
            assertTrue(Preference.LANGUAGE.read(profile).isEmpty());
            press(session, "settings");
            var before = session.revision();
            String original = session.message;
            press(session, "language");
            assertTrue(session.revision() > before);
            assertEquals("en", engine.language());
            assertEquals("en", session.state().path("language").asText());
            assertEquals("SETTINGS", session.state().path("screen").asText());
            assertEquals(original, session.message);
            assertFalse(HAN.matcher(session.displayMessage()).find());
            assertEquals("en", Preference.LANGUAGE.read(profile).orElseThrow());
            press(session, "room");
            assertThrows(IllegalArgumentException.class, () -> press(session, "language"));
            press(session, "chat");
            assertFalse(HAN.matcher(session.chat.examples(session.language).getFirst()).find());
            session.chatText("研究设置");
            assertEquals("研究设置", session.chat.input.text());
            assertTrue(engine.missing().isEmpty());
        }
        try (var reopened = new ResearchSession(home, profile, false)) {
            var newEngine = new StudioLanguage().texts();
            reopened.bindLanguage(newEngine);
            assertEquals("en", newEngine.language());
            press(reopened, "settings");
            press(reopened, "language");
            assertEquals("zh-CN", newEngine.language());
            assertEquals("en", engine.language());
            assertEquals("zh-CN", Preference.LANGUAGE.read(profile).orElseThrow());
        }
    }

    @Test void prologueAndFailedSaveKeepTheCurrentPage(@TempDir Path home) throws IOException {
        Path profile = home.resolve("new");
        try (var session = StudioPrologue.openDesktop(home, profile)) {
            session.bindLanguage(new StudioLanguage().texts());
            press(session, "prologue_next");
            press(session, "language");
            assertEquals("PROLOGUE", session.state().path("screen").asText());
            assertEquals("en", session.language.texts().language());
            assertTrue(session.language.texts().missing().isEmpty());
        }
        var language = new StudioLanguage();
        var file = Files.createFile(home.resolve("not-a-directory"));
        assertThrows(IOException.class, () -> language.switchLanguage(file));
        assertFalse(language.english());
    }

    @Test void reportLanguageFollowsTheRoomWithoutChangingPaperOrPassage() {
        var language = new StudioLanguage();
        String chinese = language.researchInstructions("schema");
        assertTrue(chinese.contains("简体中文"));
        language.texts().setLanguage("en");
        String english = language.researchInstructions("schema");
        assertTrue(english.startsWith("schema\nPrefer English"));
        for (String prompt : java.util.List.of(chinese, english)) assertTrue(prompt.contains("英文稿件"));
        var passage = "中文伴读。接受英文。";
        var translation = StudioTranslation.prompt(1, 2, passage, true);
        assertTrue(translation.contains("英文讲解"));
        assertTrue(translation.endsWith("{\"original\":\"" + passage + "\"}"));
    }

    @Test void bothChatRoutesKeepTheSameToolRulesInEnglish() {
        for (boolean search : List.of(true, false)) {
            for (boolean attachments : List.of(true, false)) {
                String chinese = Advisor.chatInstructions(search, attachments);
                String english = Advisor.chatInstructions(search, attachments, true);
                assertTrue(english.contains("in English"));
                assertFalse(english.contains("说简体中文"));
                assertEquals(attachments, english.contains("research_tools.read_attachment"));
                assertEquals(chinese.substring(chinese.indexOf("顺着给出的对话")),
                        english.substring(english.indexOf("顺着给出的对话")));
            }
        }
    }

    private static void press(ResearchSession session, String id) {
        session.execute("press", JSON.createObjectNode().put("id", id));
    }
}