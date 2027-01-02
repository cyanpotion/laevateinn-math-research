package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.mcp.AutomationTarget.Command;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioCommandsTest {
    @Test void commandDiscoveryDocumentsDesktopOnlyWatchAndConversationActions() {
        String controls = StudioCommands.catalog().stream().filter(command -> command.name().equals("press"))
                .findFirst().orElseThrow().description();
        for (var id : List.of("literature_watch", "watch_back", "watch_settings", "watch_history",
                "watch_check", "capabilities", "execution_settings", "chat_threads", "realtime")) {
            assertTrue(controls.contains(id), id);
        }
    }

    @Test void catalogIsStrictAndDetached() {
        var commands = StudioCommands.catalog();
        assertEquals(List.of("ui_click", "ui_key", "press", "add_topic", "filter_topics", "save_draft", "instruct", "quit"),
                commands.stream().map(Command::name).toList());
        for (Command entry : commands) {
            JsonNode schema = entry.inputSchema();
            assertEquals("object", schema.get("type").textValue());
            assertFalse(schema.get("additionalProperties").booleanValue());
            var fields = schema.get("properties");
            assertEquals(fields.size(), schema.get("required").size());
            for (JsonNode field : schema.get("required")) assertTrue(fields.has(field.textValue()));
            reject(entry.name(), JSON.createObjectNode().put("extra", "ignored"));
            if (fields.size() > 0) reject(entry.name(), JSON.createObjectNode());
        }
        ((ObjectNode) commands.getFirst().inputSchema().at("/properties/x")).put("maximum", 0);
        assertEquals(1439, schema("ui_click", "x").get("maximum").intValue());
        StudioCommands.check("quit", JSON.createObjectNode());
        reject("quit", null);
        reject("quit", JSON.createArrayNode());
        reject(null, JSON.createObjectNode());
        reject("unknown", JSON.createObjectNode());
    }

    @Test void commandDiscoveryMatchesTheLocalWorkflowAndDoesNotTriggerModelRequests(@TempDir Path home)
            throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var commands = session.commands().stream()
                    .collect(java.util.stream.Collectors.toMap(Command::name, Command::description));
            var topic = JSON.createObjectNode().put("title", "Test topic").put("question", "Synthetic question?");
            assertThrows(IllegalArgumentException.class, () -> session.execute("add_topic", topic));
            session.execute("press", JSON.createObjectNode().put("id", "pool"));
            var pool = session.state();
            assertEquals("POOL", pool.path("screen").asText());
            assertTrue(pool.required("deckOpen").asBoolean());
            assertEquals(0, pool.required("deckCount").asInt());
            for (String id : List.of("deck_open", "deck_draw", "draw_pool_back", "deck_row_", "card_detail", "card_close")) {
                assertTrue(commands.get("press").contains(id), id);
            }
            assertFalse(commands.get("press").contains("deck_back"));
            assertFalse(pool.path("trash").booleanValue());
            assertTrue(commands.get("add_topic").contains("state.screen=" + pool.get("screen").asText()));
            assertTrue(commands.get("add_topic").contains("state.trash=" + pool.get("trash").asBoolean()));
            session.execute("add_topic", topic);
            assertFalse(session.state().required("deckOpen").asBoolean());
            assertEquals("Test topic", session.cards.get(session.selected).title());
            session.execute("press", JSON.createObjectNode().put("id", "start"));
            var desk = session.state();
            assertEquals(0, desk.get("edition").intValue());
            assertEquals(0, desk.get("versions").intValue());
            assertTrue(desk.required("deskConversation").booleanValue());
            assertFalse(desk.required("deskPdf").booleanValue());
            assertEquals(-1, desk.required("deskStep").intValue());
            assertFalse(desk.required("autoResearch").booleanValue());
            for (String action : List.of("save_draft", "instruct")) {
                String description = commands.get(action);
                assertTrue(description.contains("state.screen=" + desk.get("screen").asText()));
                assertTrue(description.contains("state.kind=" + desk.get("kind").asText()));
                assertTrue(description.contains("state.edition=state.versions"));
            }
            session.execute("instruct", JSON.createObjectNode().put("text", "Synthetic instruction"));
            assertFalse(session.state().get("busy").asBoolean());
            assertFalse(session.state().toString().contains("Synthetic instruction"));
            assertEquals(desk.get("status"), session.state().get("status"));
            session.execute("save_draft", JSON.createObjectNode().put("title", "Example").put("body", "Sample."));
            var saved = session.state();
            assertEquals(1, saved.get("edition").intValue());
            assertEquals(saved.get("edition"), saved.get("versions"));
            assertFalse(saved.toString().contains("Sample."));
            for (var button : saved.get("controls")) {
                if (button.get("nativeOnly").booleanValue()) continue;
                StudioCommands.check("press", JSON.createObjectNode().set("id", button.get("id")));
                StudioCommands.check("ui_click", JSON.createObjectNode().put("x", button.get("x").intValue())
                        .put("y", button.get("y").intValue()));
            }
            session.execute("press", JSON.createObjectNode().put("id", "reader"));
            session.execute("press", JSON.createObjectNode().put("id", "reader_whole"));
            assertEquals(0, session.state().required("readOffset").intValue());
            assertThrows(IllegalArgumentException.class, () -> session.execute("press",
                    JSON.createObjectNode().put("id", "desk_cite")));
            session.execute("quit", JSON.createObjectNode());
            assertTrue(session.state().get("quitting").asBoolean());
        }
    }

    @Test void deskDiscoveryUsesLiveControlIdsAndExistingNavigationKeys() {
        var descriptions = StudioCommands.catalog().stream()
                .collect(java.util.stream.Collectors.toMap(Command::name, Command::description));
        var press = descriptions.get("press");
        assertTrue(schema("press", "id").required("description").textValue().contains("state.controls"));
        for (String term : List.of("remote start", "local paper", "queue_start", "state.deskConversation", "state.deskPdf",
                "state.deskStep", "desk_graph", "desk_step_0..7", "desk_latest", "desk_toggle_<row>", "desk_reply_<row>",
                "desk_version_<edition>", "paper_tools", "manuscript", "manuscript_back", "research_record", "reader_close", "reader_whole", "older",
                "newer", "desk_input", "desk_uncite", "desk_send", "desk_cite", "desk_resume", "desk_retry",
                "desk_attach", "desk_files", "project_zip", "project_status", "project_dismiss",
                "desk_receipt", "desk_decide", "auto_start", "pause")) {
            assertTrue(press.contains(term), term);
        }
        for (String key : List.of("UP", "DOWN", "PAGE_UP", "PAGE_DOWN", "END")) {
            assertTrue(descriptions.get("ui_key").contains(key), key);
            StudioCommands.check("ui_key", JSON.createObjectNode().put("key", key));
        }
        for (String id : List.of("desk_step_7", "desk_toggle_12", "desk_reply_12", "desk_version_42")) {
            assertTrue(allowed("press", "id", id));
            StudioCommands.check("press", JSON.createObjectNode().put("id", id));
        }
        reject("press", JSON.createObjectNode().put("id", "desk_send").put("text", "private"));
    }

    @Test void browsingAnEmptyDeskCannotAdvanceResearchOrSendMessages(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Synthetic question"));
            room.execute("press", JSON.createObjectNode().put("id", "start"));
            var desk = room.state();
            assertFalse(desk.toString().contains("Synthetic question"));
            for (String id : List.of("desk_input", "auto_start")) {
                var button = desk.required("controls").valueStream()
                        .filter(item -> id.equals(item.path("id").asText())).findFirst().orElseThrow();
                assertTrue(button.required("nativeOnly").booleanValue(), id);
                assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
                assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", JSON.createObjectNode()
                        .put("x", button.required("x").intValue()).put("y", button.required("y").intValue())));
            }
            room.execute("press", JSON.createObjectNode().put("id", "desk_step_0"));
            assertEquals(0, room.state().required("deskStep").intValue());
            assertEquals(desk.required("step"), room.state().required("step"));
            room.execute("press", JSON.createObjectNode().put("id", "desk_graph"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "desk_step_0")));
            room.execute("ui_key", JSON.createObjectNode().put("key", "END"));
            assertEquals(-1, room.state().required("deskStep").intValue());
            room.execute("press", JSON.createObjectNode().put("id", "reader"));
            var pdf = room.state();
            assertEquals("READER", pdf.required("screen").textValue());
            assertFalse(pdf.required("deskConversation").booleanValue());
            assertTrue(pdf.required("deskPdf").booleanValue());
            assertEquals(0, pdf.required("pages").intValue());
            room.execute("press", JSON.createObjectNode().put("id", "reader_close"));
            var back = room.state();
            assertTrue(back.required("deskConversation").booleanValue());
            assertFalse(back.required("autoResearch").booleanValue());
            assertEquals(desk.required("status"), back.required("status"));
            assertEquals(desk.required("step"), back.required("step"));
        }
    }

    @Test void localFilterKeepsCardIdentityThroughTrashAndDoesNotExportSearchText(@TempDir Path home)
            throws Exception {
        var conditions = JSON.createObjectNode().put("conditions", "关键词=primes\n来源=手录\n开题=否");
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            assertThrows(IllegalArgumentException.class, () -> room.execute("filter_topics", conditions));
            reject("filter_topics", JSON.createObjectNode().put("conditions", "x".repeat(4097)));
            reject("filter_topics", JSON.createObjectNode().put("conditions", true));
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("add_topic", JSON.createObjectNode().put("title", "Primes").put("question", "Count primes"));
            room.execute("add_topic", JSON.createObjectNode().put("title", "Leaves").put("question", "Count leaves"));
            room.execute("filter_topics", conditions);
            assertTrue(room.state().path("poolFiltered").asBoolean());
            assertEquals(2, room.state().path("poolTotal").asInt());
            assertEquals(1, room.state().path("cards").asInt());
            assertFalse(room.state().toString().contains("primes"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("filter_topics",
                    JSON.createObjectNode().put("conditions", "开题=maybe")));
            assertTrue(room.state().path("poolFiltered").asBoolean());
            assertEquals("Primes", room.cards.getFirst().title());
            room.execute("press", JSON.createObjectNode().put("id", "trash"));
            assertEquals(0, room.state().path("cards").asInt());
            assertEquals(1, room.state().path("poolTotal").asInt());
            assertThrows(IllegalArgumentException.class, () ->
                    room.execute("press", JSON.createObjectNode().put("id", "start")));
            room.execute("press", JSON.createObjectNode().put("id", "trash_view"));
            assertEquals("Primes", room.cards.getFirst().title());
            room.execute("press", JSON.createObjectNode().put("id", "restore"));
            room.execute("press", JSON.createObjectNode().put("id", "trash_view"));
            room.execute("press", JSON.createObjectNode().put("id", "clear_topic_filter"));
            assertFalse(room.state().path("poolFiltered").asBoolean());
            assertEquals(2, room.cards.size());
            assertEquals("Primes", room.cards.get(room.selected).title());
            room.execute("filter_topics", conditions);
            room.execute("add_topic", JSON.createObjectNode().put("title", "Cycles").put("question", "Count cycles"));
            assertEquals("Cycles", room.cards.get(room.selected).title());
            assertFalse(room.state().path("poolFiltered").asBoolean());
            assertEquals(3, room.cards.size());
            assertEquals(0, room.state().path("papers").asInt());
            assertFalse(room.state().path("busy").asBoolean());
        }
    }

    @Test void discoveryMarksShelfChangesAndTheModelProgressFilterAsDesktopOnly() {
        var press = StudioCommands.catalog().stream().filter(command -> command.name().equals("press"))
                .findFirst().orElseThrow().description();
        for (String id : List.of("import", "import_legacy", "paper_rename", "draw_progress")) {
            assertTrue(press.contains("Desktop-only " + id + " "), id);
        }
        assertTrue(press.contains("system picker for one or more PDFs"));
        assertTrue(press.contains("shelf label for all editions"));
        assertTrue(press.contains("public model summaries and notes only"));
        reject("press", JSON.createObjectNode().put("id", "import").put("path", "private.pdf"));
        reject("press", JSON.createObjectNode().put("id", "paper_rename").put("title", "Private label"));
    }

    @Test void networkDiscoveryDescribesProxySettingsWithoutAdvertisingAProviderChoice() {
        var press = StudioCommands.catalog().stream().filter(command -> command.name().equals("press"))
                .findFirst().orElseThrow().description();
        assertTrue(press.contains("In SETTINGS press network"));
        assertTrue(press.contains("Only desktop users may change network routes or run a plan check"));
        assertFalse(press.contains("Responses"));
    }

    @Test void chatDiscoveryOnlyDescribesNavigationAndAcceptsNoMessageParameters() {
        var commands = StudioCommands.catalog().stream()
                .collect(java.util.stream.Collectors.toMap(Command::name, Command::description));
        for (String term : List.of("ROOM", "signed out", "state.screen=CHAT", "chat_input", "chat_new",
                "chat_history", "chat_close", "state.chatSessions", "state.chatTurns", "state.chatContext",
                "state.chatHistory", "desktop input")) {
            assertTrue(commands.get("press").contains(term), term);
        }
        for (String term : List.of("CHAT", "ESCAPE", "history", "UP", "DOWN", "desktop-only")) {
            assertTrue(commands.get("ui_key").contains(term), term);
        }
        reject("press", JSON.createObjectNode().put("id", "chat_input").put("text", "private"));
        reject("ui_key", JSON.createObjectNode().put("key", "ENTER").put("text", "private"));
        reject("ui_click", JSON.createObjectNode().put("x", 1200).put("y", 800).put("text", "private"));
        for (String id : List.of("chat", "chat_input", "chat_new", "chat_history", "chat_close")) {
            StudioCommands.check("press", JSON.createObjectNode().put("id", id));
            assertFalse(commands.containsKey(id));
        }
    }

    @Test void offlineChatUsesExistingControlsWithoutRevealingOrSendingMessages(@TempDir Path home)
            throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            assertFalse(chatButton(room, "chat").get("nativeOnly").booleanValue());
            room.execute("press", JSON.createObjectNode().put("id", "chat"));
            assertOfflineChat(room, 0, false);
            room.execute("press", JSON.createObjectNode().put("id", "chat_input"));
            assertOfflineChat(room, 0, false);
            var login = chatButton(room, "chat_login");
            assertTrue(login.get("nativeOnly").booleanValue());
            var point = JSON.createObjectNode().put("x", login.get("x").intValue()).put("y", login.get("y").intValue());
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
            for (String id : List.of("chat_login", "chat_send", "chat_copy_0", "chat_search", "chat_sources_0")) {
                assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                        JSON.createObjectNode().put("id", id)), id);
            }
            for (String key : List.of("ENTER", "CTRL+V", "ALT+3")) {
                assertThrows(IllegalArgumentException.class, () -> room.execute("ui_key",
                        JSON.createObjectNode().put("key", key)), key);
            }
            assertOfflineChat(room, 0, false);
            room.execute("press", JSON.createObjectNode().put("id", "chat_new"));
            assertOfflineChat(room, 0, false);
            room.execute("press", JSON.createObjectNode().put("id", "chat_history"));
            assertOfflineChat(room, 0, true);
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "chat_delete")));
            assertOfflineChat(room, 0, true);
            var escape = JSON.createObjectNode().put("key", "ESCAPE");
            room.execute("ui_key", escape);
            assertOfflineChat(room, 0, false);
            room.execute("ui_key", escape);
            assertEquals("ROOM", room.state().get("screen").textValue());
            room.execute("press", JSON.createObjectNode().put("id", "chat"));
            assertOfflineChat(room, 0, false);
            room.execute("press", JSON.createObjectNode().put("id", "chat_close"));
            assertEquals("ROOM", room.state().get("screen").textValue());
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            assertTrue(chatButton(room, "chat").get("nativeOnly").booleanValue());
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "chat")));
            assertEquals("POOL", room.state().get("screen").textValue());
            assertFalse(room.state().get("busy").booleanValue());
        }
    }

    private static JsonNode chatButton(ResearchSession room, String id) {
        return room.state().path("controls").valueStream()
                .filter(button -> id.equals(button.path("id").asText())).findFirst().orElseThrow();
    }

    private static void assertOfflineChat(ResearchSession room, int sessions, boolean history) {
        var state = room.state();
        assertEquals("CHAT", state.get("screen").textValue());
        assertTrue(state.get("shortcuts").isEmpty());
        assertTrue(state.path("chatAutoSearch").asBoolean());
        assertFalse(state.path("chatSearching").asBoolean(true));
        assertEquals(0, state.get("chatQueued").intValue());
        assertEquals(0, state.get("chatRunning").intValue());
        assertFalse(state.get("chatCurrentRunning").booleanValue());
        assertEquals(List.of("chatAutoSearch", "chatContext", "chatCurrentRunning", "chatHistory", "chatQueued", "chatRunning",
                        "chatSearching", "chatSessions", "chatTemporary", "chatTurns"),
                state.properties().stream().map(java.util.Map.Entry::getKey)
                        .filter(key -> key.startsWith("chat")).sorted().toList());
        assertEquals(0, state.get("chatTurns").intValue());
        assertEquals(0, state.get("chatContext").intValue());
        assertEquals(sessions, state.get("chatSessions").intValue());
        assertEquals(history, state.get("chatHistory").booleanValue());
        for (String flag : List.of("busy", "shellEnabled", "autoResearch", "quitting")) {
            assertFalse(state.get(flag).booleanValue(), flag);
        }
        assertEquals(0, state.get("papers").intValue());
        assertEquals(0, state.get("cards").intValue());
    }

    @Test void clickRequiresIntegerCoordinatesOnTheLogicalCanvas() {
        var click = JSON.createObjectNode().put("x", 0).put("y", 0);
        StudioCommands.check("ui_click", click);
        StudioCommands.check("ui_click", click.put("x", 1439).put("y", 899));
        reject("ui_click", click.put("x", 1440));
        reject("ui_click", click.put("x", -1));
        reject("ui_click", click.put("x", BigInteger.ONE.shiftLeft(64)));
        reject("ui_click", click.put("x", "1"));
        reject("ui_click", click.put("x", 1).put("y", 900));
        reject("ui_click", click.put("y", -1));
        reject("ui_click", click.put("y", 0.5));
        reject("ui_click", click.putNull("y"));
        reject("ui_click", click.put("y", 3).put("z", 9));
    }

    @Test void keyAndControlNamesAreExact() {
        var arg = JSON.createObjectNode();
        var keys = schema("ui_key", "key").get("enum");
        assertEquals(36, keys.size());
        for (String key : List.of("HOME", "END", "PAGE_UP", "PAGE_DOWN", "ZOOM_IN", "ZOOM_OUT")) {
            assertTrue(keys.valueStream().anyMatch(it -> key.equals(it.asText())), key);
            StudioCommands.check("ui_key", arg.put("key", key));
        }
        for (JsonNode key : keys) StudioCommands.check("ui_key", arg.set("key", key));
        for (String key : List.of("enter", "ALT+0", "F13", "ALT+F4", "CTRL+V ")) reject("ui_key", arg.put("key", key));
        arg.removeAll();
        StudioCommands.check("press", arg.put("id", "book_12"));
        StudioCommands.check("press", arg.put("id", "a".repeat(40)));
        for (String id : List.of("a".repeat(41), "A", "next\n", "back/next", "", "a b")) {
            reject("press", arg.put("id", id));
        }
    }

    @Test void unicodeLengthAndMultilineTextFollowTheAdvertisedLimits() {
        var topic = JSON.createObjectNode().put("title", "𝑥".repeat(240)).put("question", "题".repeat(8192));
        StudioCommands.check("add_topic", topic);
        reject("add_topic", topic.put("title", "𝑥".repeat(241)));
        reject("add_topic", topic.put("title", "题").put("question", "问".repeat(8193)));
        var draft = JSON.createObjectNode().put("title", "名".repeat(512)).put("body", "a".repeat(200_000));
        StudioCommands.check("save_draft", draft);
        reject("save_draft", draft.put("title", "名".repeat(513)));
        reject("save_draft", draft.put("title", "稿").put("body", "a".repeat(200_001)));
        assertEquals(200_000, schema("save_draft", "body").get("maxLength").intValue());
        var instruction = JSON.createObjectNode().put("text", "一行\r\n\t第二行");
        StudioCommands.check("instruct", instruction);
        StudioCommands.check("instruct", instruction.put("text", "x".repeat(8192)));
        reject("instruct", instruction.put("text", "x".repeat(8193)));
    }

    @Test void invalidContentNeverAppearsInValidationErrors() {
        var arg = JSON.createObjectNode();
        for (String invalid : List.of("", " \t\n", "\u00a0\u3000", "private\0", "\ud800", "abc\u001f")) {
            reject("instruct", arg.put("text", invalid));
        }
        reject("instruct", arg.put("text", true));
        reject("instruct", arg.putNull("text"));
        reject("private", JSON.createObjectNode());
        reject("instruct", JSON.createObjectNode().put("private", "private"));
    }

    @Test void schemaSubstringSearchAndCommandValidationAgreeOnControlIds() {
        var arg = JSON.createObjectNode();
        for (String id : List.of("book_0", "book_2147483647", "helper_revisiondesk", "help_prev", "proof_status")) {
            assertTrue(allowed("press", "id", id));
            StudioCommands.check("press", arg.put("id", id));
        }
        for (String id : List.of("next\n", "back\r\n", "pool\u2028", " room", "room ", "helper-claims")) {
            assertFalse(allowed("press", "id", id));
            reject("press", arg.put("id", id));
        }
    }

    @Test void rawLengthIncludesWhitespaceAndCountsSupplementaryCharactersOnce() {
        String max = "\t" + "𝑥".repeat(199_998) + "\n";
        var draft = JSON.createObjectNode().put("title", "  A  ").put("body", max);
        assertTrue(allowed("save_draft", "body", max));
        StudioCommands.check("save_draft", draft);
        assertFalse(allowed("save_draft", "body", max + " "));
        reject("save_draft", draft.put("body", max + " "));
        var topic = JSON.createObjectNode().put("title", "  " + "题".repeat(238)).put("question", " x ");
        StudioCommands.check("add_topic", topic);
        reject("add_topic", topic.put("title", "  " + "题".repeat(238) + "\t"));
        for (String bad : List.of("x\u0085", "\ud800x", "𝑥\ud800", "\udfff𝑥", "𝑥\udfff",
                "\n\u3000\u00a0", "\u200b\ufeff", " ".repeat(200_000))) {
            assertFalse(allowed("save_draft", "body", bad));
            reject("save_draft", draft.put("body", bad));
        }
    }

    private static boolean allowed(String command, String field, String value) {
        var rule = schema(command, field);
        int length = value.codePointCount(0, value.length());
        return length >= rule.get("minLength").intValue() && length <= rule.get("maxLength").intValue()
                && Pattern.compile(rule.get("pattern").textValue()).matcher(value).find();
    }

    private static JsonNode schema(String command, String field) {
        return StudioCommands.catalog().stream().filter(c -> c.name().equals(command)).findFirst().orElseThrow()
                .inputSchema().get("properties").get(field);
    }

    private static void reject(String command, JsonNode input) {
        var error = assertThrows(IllegalArgumentException.class, () -> StudioCommands.check(command, input));
        assertFalse(error.getMessage().contains("private"));
    }
}
