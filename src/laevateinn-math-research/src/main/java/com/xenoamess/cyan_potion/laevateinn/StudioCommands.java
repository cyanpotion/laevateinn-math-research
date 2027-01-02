package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.mcp.AutomationTarget.Command;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;

/** Shared argument rules for local input and the automation catalog. */
final class StudioCommands {
    // JSON Schema tests a substring. Java's $ can also match before a final line terminator.
    private static final String END = "(?![\\s\\S])";
    private static final Pattern ID = Pattern.compile("^[a-z0-9_]+" + END);
    // Allow paragraphs and tabs, reject whitespace-only values and control characters. Some clients
    // run the schema regex on UTF-16 units, so reject just unpaired surrogates, not mathematical letters.
    private static final Pattern TEXT = Pattern.compile(
            "^(?![\\s\\u00a0\\u1680\\u2000-\\u200b\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]*" + END + ")"
            + "(?![\\s\\S]*[\\ud800-\\udbff](?![\\udc00-\\udfff]))"
            + "(?!(?:[\\s\\S]*[^\\ud800-\\udbff])?[\\udc00-\\udfff])"
            + "[^\\u0000-\\u0008\\u000b\\u000c\\u000e-\\u001f\\u007f-\\u009f]+" + END);
    private static final List<String> KEYS = java.util.stream.Stream.concat(
            java.util.stream.Stream.of("TAB", "ESCAPE", "SPACE", "ENTER", "UP", "DOWN", "LEFT", "RIGHT", "CTRL+V",
                    "HOME", "END", "PAGE_UP", "PAGE_DOWN", "ZOOM_IN", "ZOOM_OUT"),
            StudioKeymap.choices().stream()).toList();
    private static final String EDITABLE = " Requires state.screen=DESK, state.kind=NOTES and "
            + "state.edition=state.versions (both zero before the first save) and state.autoResearch=false.";
    private static final String TEST_DATA = " Use synthetic text. Successful automation events retain arguments.";
    private static final String DESK = "On a topic card, remote start only creates or opens a local paper. "
            + "Desktop start begins research after sign-in. Desktop-only queue_start schedules the batch without a second confirmation. "
            + "In DESK with state.deskConversation=true, desk_graph toggles the graph. "
            + "desk_step_0..7 selects a node without changing state.step. state.deskStep is the selected node or -1 to follow progress. "
            + "desk_latest returns to the newest entry. Use desk_toggle_<row> to expand or collapse an entry, "
            + "desk_reply_<row> to locate its reply and desk_version_<edition> to open that PDF. "
            + "Read exact ids from state.controls after each action. State omits conversation text. "
            + "reader opens the paper PDF (READER, state.deskPdf=true), even before the first draft. "
            + "reader_whole fits the page. older and newer switch readable editions. reader_close returns to the conversation. "
            + "paper_tools opens version tools and research_record opens research history. "
            + "From PAPER_TOOLS, manuscript opens manual tools (DESK, state.deskConversation=false). "
            + "manuscript_back in tools restores the original paper view, in manual mode returns to the conversation. edit, compile_article, discuss and codex require desktop input. During manual, submission and preprint conversations, desktop steer targets only the live turn. next_message edits the next question. "
            + "Desktop-only desk controls include desk_input, desk_uncite, desk_send, desk_cite, desk_recall (withdraw queued text), desk_change and desk_decline (review or decline suggested changes), "
            + "desk_attach, desk_files and desk_attach_* (add, inspect, remove and clear paper attachments), "
            + "project_zip, project_status, project_dismiss (private ZIP export and status), "
            + "desk_resume, desk_retry, desk_receipt, desk_decide, auto_start and pause. "
            + "When state.deskReferenceChoice=true, only the player can use desk_reference_retry to retry, "
            + "desk_reference_next to proceed with unverified citations or desk_send to give new instructions.";
    private static final List<Spec> COMMANDS = List.of(
            new Spec("ui_click", "Click a logical position in the 1440×900 room. Use x and y from "
                    + "state.controls with nativeOnly=false. A click outside a control can have no effect.",
                    coordinate("x", 1439), coordinate("y", 899)),
            new Spec("ui_key", "Press a shortcut on the current screen. See state.shortcuts for assigned navigation keys. Check state.screen afterwards. "
                    + "In ROOM, RIGHT and LEFT cycle available face, clip, greenbook and bookmark controls. "
                    + "ENTER taps the focused spot, ESCAPE clears focus. TAB opens the pool. "
                    + "In CARD_SKINS arrows select, TAB or SPACE cycles samples, ENTER applies and ESCAPE cancels. "
                    + "In LIBRARY with state.bookshelf.active, TAB changes sections and arrows browse books. "
                    + "ENTER reads a local edition. During reading use LEFT/RIGHT for pages, UP/DOWN for scrolling, "
                    + "ZOOM_IN/ZOOM_OUT for zoom, HOME/END for first/last page and ESCAPE to return. "
                    + "On the research calendar LEFT/RIGHT change months and UP/DOWN page through the agenda. "
                    + "In DESK with state.deskConversation=true, UP/DOWN scroll, PAGE_UP/PAGE_DOWN scroll farther "
                    + "and END returns to the newest entry (state.deskStep=-1). "
                    + "In CHAT, ESCAPE closes the history panel first, then returns to the previous screen. UP and DOWN scroll the conversation. "
                    + "Chat text entry, clipboard access and sending are desktop-only. CTRL+V cannot open desktop editors remotely. "
                    + "Use add_topic or save_draft for local topics or drafts.",
                    new Field("key", type("string").set("enum", JSON.valueToTree(KEYS)),
                            value -> value.isTextual() && KEYS.contains(value.textValue()))),
            new Spec("press", "Use an exact id from state.controls with nativeOnly set to false. "
                    + "From pool, browse the complete card list. From a card, deck_open returns to that list. deck_tab_all, deck_tab_pool, deck_tab_pending, deck_tab_f, deck_tab_trash select a section. "
                    + "Use deck_prev, deck_next, deck_row_0..5, card_detail and card_close. Use deck_draw, draw_pool_prev, draw_pool_next and draw_pool_back. Check drawPoolOpen, drawPool and drawSubjects. Draw requests require the desktop. filter_topics applies to this list while open, deck_clear clears it. "
                    + "Check deckOpen, deckPage (one-based), deckPages, deckCount, deckTab and deckFiltered. "
                    + "Use library to open LIBRARY and a visible book_<index> to open a paper. "
                    + "For separate reading, bookshelf_open shows bookshelf_notes, bookshelf_itch, bookshelf_local, "
                    + "bookshelf_favorites and bookshelf_recent. Use bookshelf_prev/next and bookshelf_row_0..5, "
                    + "bookshelf_favorite, bookshelf_edition_prev/next, bookshelf_read or a local bookshelf_open_0..5. "
                    + "Check state.bookshelf.busy, tab, count, listPage, listPages, edition, editions, favorite, reading, "
                    + "page, pages, zoom and offset. Pages and editions are one-based when available. "
                    + "Use bookshelf_page_prev/next, bookshelf_up/down, bookshelf_zoom_in/out, bookshelf_fit, "
                    + "bookshelf_whole, bookshelf_close and bookshelf_papers. File selection, searches, account actions, "
                    + "cloud sync, downloads, external links and rescanning require the desktop. "
                    + "Desktop-only import opens the system picker for one or more PDFs. "
                    + "Desktop-only import_legacy scans an old workspace before copying selected papers. "
                    + "Desktop-only paper_rename changes the shelf label for all editions of the open paper. "
                    + DESK
                    + "In CAREER, career_basics, career_research and career_results select achievement pages. "
                    + "In MORE, post opens POST, moment opens a bookmark in REPORT and calendar opens REPORT. "
                    + "moment_left and moment_right answer locally, moment_again reopens the choices and moment_next turns a page. "
                    + "room_options, voice_options and reminder edits are desktop-only. calendar_prev, calendar_next and calendar_today navigate. "
                    + "calendar_cell_0..41 count from state.calendarFirst (Monday). Check state.calendarDate, "
                    + "calendarView (day/all/summary), calendarPage and calendarPages. calendar_day, calendar_all, "
                    + "calendar_up, calendar_down and calendar_jump_<row> browse the agenda. calendar_summary opens "
                    + "the text report, calendar_back restores the grid, report_close returns. "
                    + "In ROOM when signed out, press chat for an offline preview. Reading attachments are private. "
                    + "In state.screen=CHAT, chat_input focuses the editor, chat_new starts an empty session while previous replies continue, "
                    + "chat_history opens history and chat_close returns. Only desktop chat_send can steer or queue, chat_recall returns the last queued message to the draft. Check state.chatQueued, state.chatRunning, state.chatCurrentRunning and state.chatSessions (includes pending replies and nonblank drafts), state.chatTurns, "
                    + "state.chatContext and state.chatHistory. Desktop-only chat_temporary toggles state.chatTemporary before the first reply. "
                    + "Desktop-only chat_attachments manages local files and bookshelf selections. With attachments, chat_example_0 and chat_example_1 draft an intuitive explanation request or a walkthrough without sending. "
                    + "Desktop-only chat_search toggles state.chatAutoSearch per conversation. "
                    + "state.chatSearching reports an active search. Source links and per-turn activities require desktop input. No message text is exposed. Model and effort pickers, private chat history, editable forms, login, sending, copying "
                    + "and deletion require desktop input. "
                    + "In STORY, state.story reports unlocked reading progress. In READER ZOOM_IN/ZOOM_OUT or reader_zoom_in/reader_zoom_out change state.readZoom "
                    + "as a percentage of page width. reader_fit resets to 100%. UP/DOWN scroll 40 display pixels. "
                    + "Use reader_hit_next, "
                    + "reader_hit_prev or reader_mark_next when visible. Check state.page, bookmarkCount, bookmarked "
                    + "and matchingPages. Chinese companion reading (reading_open and all reading_* actions) is desktop-only. "
                    + "While opening or using it, screenshots are masked and only quit is available through automation. "
                    + "Only desktop users can use help_submit, submit_note, submit_copy, submit_original, preprint_open, preprint_edit, zenodo_credentials and zenodo_publish. "
                    + "Publication conversations (submit_ask, preprint_talk, preprint_ask, steer), preprint_draft, preprint_path, "
                    + "preprint_report, the local draft export (preprint_export), browser actions and receipts are private. While either conversation is open, "
                    + "screenshots are masked and only quit is available through automation. "
                    + "In SETTINGS or PROLOGUE press language to switch state.language between en and zh-CN for this profile. "
                    + "In SETTINGS or PAPER_TOOLS, literature_watch opens LITERATURE_WATCH and watch_back returns. "
                    + "Only the desktop can use watch_settings, watch_history, watch_check, the SETTINGS controls "
                    + "capabilities and execution_settings, or the CHAT controls chat_threads and realtime. "
                    + "In SETTINGS press network to inspect connection modes. Only desktop users "
                    + "may change network routes or run a plan check. Topic and account change approvals "
                    + "are private to the desktop. While pending only quit is available through automation. "
                    + "Check state.drawing, state.drawBackground and state.drawResultReady. "
                    + "Desktop-only draw_progress filters the live draw timeline to public model summaries and notes only. "
                    + "The draw animation, draw_events full timeline, draw_text answer, draw_latest and draw_transcript replay are desktop only. "
                    + "HOME, END, PAGE_UP and PAGE_DOWN scroll the desktop timeline. In POOL, press reveal_skip while state.revealing=true. "
                    + "The badge and filtered match count are hidden until the reveal ends. "
                    + "Use discard_view to enter or leave pending reviews and F cards (state.discards). Use previous, next or card_detail to inspect. "
                    + "Only a player on the desktop can start topic_recheck for a pending card after previewing a new request. "
                    + "Only discard_rescue adds the current rejected idea to the pool, keeping its F warning. "
                    + "Press card_skins to preview. In CARD_SKINS "
                    + "use skin_pick_<key>, skin_view_<a|b|c|d|f|x|back>, skin_apply or skin_cancel. "
                    + "Check state.cardSkin, skinPreview and skinView.", controlId()),
            new Spec("add_topic", "Add a handwritten question with state.screen=POOL, state.drawPoolOpen=false, state.discards=false, state.trash=false, "
                    + "state.poolQueueOpen=false and state.revealing=false. "
                    + "Length limits apply before trimming both fields." + TEST_DATA,
                    text("title", 240, TEXT), text("question", 8192, TEXT)),
            new Spec("filter_topics", "Filter local cards in state.screen=POOL with state.drawPoolOpen=false, state.discards=false, state.poolQueueOpen=false "
                    + "and state.revealing=false. One condition per line: "
                    + "关键词=text, 领域=field, 评级=A/B/C/D/F/待评/冻结, 来源=手录/抽取, 批次=batch prefix, "
                    + "复评=是/否, 开题=是/否. Read state.cards, state.poolTotal and state.poolFiltered. "
                    + "When deckOpen, read deckCount and deckFiltered and use deck_clear. Otherwise press clear_topic_filter to reset." + TEST_DATA, text("conditions", 4096, TEXT)),
            new Spec("save_draft", "Archive local notes and a plain-text PDF preview without compiling TeX."
                    + EDITABLE + " Requires state.busy=false, state.formalArticle=false and no pending request."
                    + " Only the title is trimmed after validation." + TEST_DATA,
                    text("title", 512, TEXT), text("body", 200_000, TEXT)),
            new Spec("instruct", "Record an instruction locally without sending it to a model." + EDITABLE
                    + " The research run must be open. Check state.status." + TEST_DATA, text("text", 8192, TEXT)),
            new Spec("quit", "Request exit from the research room. Check state.quitting."));

    private StudioCommands() { }

    static List<Command> catalog() {
        return COMMANDS.stream().map(Spec::command).toList();
    }

    static void check(String command, JsonNode args) {
        for (Spec spec : COMMANDS) {
            if (!spec.name.equals(command)) continue;
            if (args == null || !args.isObject() || args.size() != spec.fields.length) {
                throw new IllegalArgumentException("Expected an object containing exactly the required fields");
            }
            for (Field field : spec.fields) {
                if (!field.accepts.test(args.path(field.name))) {
                    throw new IllegalArgumentException("Invalid or missing field " + field.name);
                }
            }
            return;
        }
        throw new IllegalArgumentException("Unknown research room command");
    }

    private record Spec(String name, String description, Field... fields) {
        Command command() {
            var schema = type("object").put("additionalProperties", false);
            var properties = schema.putObject("properties");
            var required = schema.putArray("required");
            for (Field field : fields) {
                properties.set(field.name, field.schema.deepCopy());
                required.add(field.name);
            }
            return new Command(name, description, schema);
        }
    }

    private record Field(String name, ObjectNode schema, Predicate<JsonNode> accepts) { }

    private static ObjectNode type(String type) {
        return JSON.createObjectNode().put("type", type);
    }

    private static Field coordinate(String name, int max) {
        return new Field(name, type("integer").put("minimum", 0).put("maximum", max),
                value -> value.isIntegralNumber() && value.canConvertToInt()
                        && value.intValue() >= 0 && value.intValue() <= max);
    }

    private static Field controlId() {
        var field = text("id", 40, ID);
        field.schema.put("description", "Exact id from the latest state.controls with nativeOnly=false. "
                + "Row and edition suffixes depend on the current view. In LIBRARY use bookshelf_open, "
                + "then visible bookshelf_* controls. Never pass book titles, credentials or paths.");
        return field;
    }

    private static Field text(String name, int max, Pattern pattern) {
        var schema = type("string").put("minLength", 1).put("maxLength", max).put("pattern", pattern.pattern());
        return new Field(name, schema, value -> {
            if (!value.isTextual()) return false;
            String text = value.textValue();
            return text.codePointCount(0, text.length()) <= max && pattern.matcher(text).matches();
        });
    }
}
