package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.window.PdfFilePicker;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.datatransfer.Clipboard;
import java.util.List;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.function.Consumer;

import static org.lwjgl.glfw.GLFW.*;

/** One local, editable form. Captions and line numbers never become part of the answer. */
final class StudioForm implements ResearchSession.Prompt {
    private static final int LEFT = 78, WIDTH = 766, LINE_HEIGHT = 30, TITLE_ROWS = 4;
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), ALERT = new Color(0x963F2A);
    private final Clipboard clipboard;
    private final StudioChatInput number;
    private StudioIdentityEditor identity;
    private StudioChatInput body;
    private StudioChatInput dragging;
    private Consumer<String> submit, enqueue;

    // Scope the conversation shortcuts to message inputs. Document editors keep their own keys.
    void conversation(Consumer<String> nextTurn) {
        if (submit != null) enqueue = nextTurn;
    }
    private Consumer<PdfFilePicker.FilesReply> pdfPicker;
    private StudioPathPicker.Kind pathKind;
    private DeclarationChoice declaration;
    private int pendingPick, articleLine;
    private String heading, instructions, original, hint;
    private List<String> notes;
    private int generation, page;
    private boolean expanded, skip, jumping, discard;

    StudioForm() { this(null); }

    StudioForm(Clipboard clipboard) {
        this.clipboard = clipboard;
        number = new StudioChatInput(clipboard, 10);
    }

    @Override public void request(String title, String initial, Consumer<String> accept) {
        // A delayed preflight can finish while another draft is open. Preserve the active draft.
        if (showing()) return;
        Objects.requireNonNull(initial);
        Objects.requireNonNull(title);
        submit = Objects.requireNonNull(accept);
        nextScope();
        String[] parts = title.strip().split("\\h+·\\h+|\\R", 2);
        if (!parts[0].isEmpty() && parts[0].length() <= 13) {
            heading = parts[0];
            instructions = parts.length > 1 ? parts[1] : "";
        } else {
            heading = "编辑内容";
            instructions = title;
        }
        body = new StudioChatInput(clipboard, Integer.MAX_VALUE);
        original = initial;
        body.replace(original);
        body.start();
        hint = "";
    }

    void identity(StudioIdentityFields fields, Runnable changed,
                  java.util.function.BiConsumer<java.awt.image.BufferedImage, Consumer<String>> exporter) {
        if (!showing()) identity = new StudioIdentityEditor(fields, clipboard, changed, this::clear, this::nextScope, exporter);
    }

    void focusNickname() {
        if (identity != null) identity.focusKey("昵称");
    }

    boolean showing() { return submit != null || identity != null; }
    int scope() { return showing() ? generation : 0; }

    private void nextScope() {
        generation = generation == Integer.MIN_VALUE ? -1 : generation - 1;
    }

    private void focusLineNumber(boolean active) {
        if (jumping != active) nextScope();
        jumping = active;
        hint = "";
    }

    /** Shared only by retries of one local declaration-number prompt. */
    static final class DeclarationChoice {
        private boolean enabled;
        boolean enabled() { return enabled; }
    }

    void declarationChoice(DeclarationChoice choice) {
        if (showing() && pdfPicker == null && articleLine == 0) declaration = choice;
    }

    /** A submission copy always uses the single-file dialog. */
    void pdfPicker(Consumer<PdfFilePicker.Reply> picker) {
        pdfFiles(reply -> picker.accept((path, warning) ->
                reply.complete(path == null ? List.of() : List.of(path), warning)));
    }

    void pdfFiles(Consumer<PdfFilePicker.FilesReply> picker) {
        pathPicker(null, picker);
    }

    void pathPicker(StudioPathPicker.Kind kind, Consumer<PdfFilePicker.FilesReply> picker) {
        if (!showing()) return;
        pdfPicker = picker;
        pathKind = kind;
        pendingPick = 0;
    }

    /** The failed manuscript is restored verbatim. Any later edit invalidates its line number. */
    void articleError(Consumer<String> owner, int editorLine) {
        if (!showing() || submit != owner || pdfPicker != null || !body.jump(editorLine)) return;
        articleLine = editorLine;
        skip = true;
        focusLineNumber(false);
    }

    private void choosePath() {
        if (pdfPicker == null || pendingPick != 0) return;
        String before = body.text();
        nextScope();
        int ticket = pendingPick = scope();
        try {
            pdfPicker.accept((paths, warning) -> {
                if (pendingPick != ticket) return;
                pendingPick = 0;
                if (scope() != ticket) return;
                nextScope();
                if (!before.equals(body.text())) return;
                if (paths.isEmpty()) {
                    hint = warning;
                    return;
                }
                if (pathKind != null) {
                    try {
                        String filled = StudioPathPicker.fill(pathKind, before, paths);
                        focusLineNumber(false);
                        body.select(0, before.length());
                        type(filled);
                        hint = warning;
                    } catch (java.io.IOException | RuntimeException failed) {
                        hint = "无法填入所选路径，请核对目录、文件名和原有内容。";
                    }
                    return;
                }
                var lines = new StringJoiner("\n");
                for (var path : paths) {
                    String absolute = path.toAbsolutePath().toString();
                    if (absolute.codePoints().anyMatch(Character::isISOControl)) {
                        hint = "路径含无效字符，请重新选择。";
                        return;
                    }
                    lines.add(absolute);
                }
                focusLineNumber(false);
                body.select(0, before.length());
                type(lines.toString());
                hint = warning;
            });
        } catch (RuntimeException unavailable) {
            if (pendingPick != ticket) return;
            pendingPick = 0;
            hint = pathKind == null ? "无法打开文件选择器，请填写 PDF 的绝对路径。"
                    : "无法打开系统选择器，仍可手动填写路径。";
        }
    }

    boolean tickIdentity() {
        return identity != null && identity.tick();
    }

    void clear() {
        if (identity != null) identity.close();
        identity = null;
        submit = enqueue = null;
        articleLine = 0;
        pdfPicker = null;
        pathKind = null;
        declaration = null;
        pendingPick = 0;
        dragging = null;
        body = null;
        number.replace("");
        heading = instructions = original = hint = "";
        notes = null;
        page = 0;
        expanded = skip = jumping = discard = false;
    }

    private void cancel() {
        if (!discard && !original.equals(body.text())) {
            // Keep the picker busy until its reply, but never replace a draft awaiting discard.
            if (pendingPick != 0) nextScope();
            discard = true;
            hint = "尚有未保存的修改。继续编辑或点「放弃修改」。";
        } else clear();
    }

    private void confirm() { confirm(false); }

    private void confirm(boolean queue) {
        if (pendingPick != 0 || body.overflowed()) return;
        String value = body.text();
        boolean blank = true;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            if (Character.getType(cp) == Character.SURROGATE
                    || Character.isISOControl(cp) && cp != '\t' && cp != '\n' && cp != '\r') {
                body.select(i, i + 1);
                hint = "第 " + body.lineNumber() + " 行含无效字符，请替换选中内容。";
                return;
            }
            blank &= Character.isWhitespace(cp) || Character.isSpaceChar(cp) || Character.getType(cp) == Character.FORMAT;
            i += Character.charCount(cp);
        }
        if (blank && (!value.isEmpty() || original.isEmpty())) {
            hint = "请输入有效内容，或取消本次编辑。";
            return;
        }
        // A successful answer can open another form synchronously.
        var accepted = queue ? enqueue : submit;
        clear();
        accepted.accept(value);
    }

    private void startJump() {
        if (!jumping) number.replace(Integer.toString(Math.max(1, body.lineNumber() - offset())));
        number.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
        focusLineNumber(true);
    }

    private int offset() { return skip ? 1 : 0; }

    private void jump() {
        int max = body.lineCount() - offset();
        String digits = number.text().strip();
        long target = digits.matches("[0-9]{1,10}") ? Long.parseLong(digits) : 0;
        if (number.overflowed() || target < 1 || target > max) {
            number.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
            hint = max == 0 ? "首行下方还没有正文。" : "请输入 1 至 " + max + " 之间的行号。";
            return;
        }
        body.jump((int) target + offset());
        focusLineNumber(false);
    }

    private StudioChatInput focused() { return jumping ? number : body; }

    private void edited(String before) {
        if (!before.equals(focused().text())) {
            hint = "";
            if (!jumping) {
                discard = false;
                articleLine = 0;
            }
        }
    }

    void key(int key, int mods) {
        if (identity != null) { identity.key(key, mods); return; }
        if (!showing() || (mods & (GLFW_MOD_ALT | GLFW_MOD_SUPER)) != 0) return;
        cancelDrag();
        if (key == GLFW_KEY_ESCAPE) {
            if (jumping) focusLineNumber(false);
            else if (!discard) cancel();
            return;
        }
        boolean ctrl = (mods & GLFW_MOD_CONTROL) != 0;
        if (ctrl && key == GLFW_KEY_G) {
            startJump();
            return;
        }
        if (enqueue != null && !jumping && (key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER)
                && (mods & GLFW_MOD_SHIFT) == 0) {
            confirm(ctrl);
            return;
        }
        if ((key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER) && (jumping || ctrl)) {
            if (jumping) jump();
            else if ((mods & GLFW_MOD_SHIFT) == 0) confirm();
            return;
        }
        if (!jumping || key != GLFW_KEY_TAB) editKey(key, mods);
    }

    private void editKey(int key, int mods) {
        String before = focused().text();
        focused().key(key, mods);
        edited(before);
    }

    void type(String committed) {
        if (identity != null) { identity.type(committed); return; }
        if (!showing()) return;
        String before = focused().text();
        focused().type(committed);
        edited(before);
    }

    void scroll(double dy) {
        if (identity != null) { identity.scroll(dy); return; }
        if (showing()) body.scroll(dy);
    }

    void click(String id, int x, int y) {
        if (identity != null) { identity.click(id, x, y); return; }
        cancelDrag();
        if (!showing()) return;
        if (id.equals("form_cancel")) {
            cancel();
            return;
        }
        if (id.equals("form_back") || id.equals("form_next")) {
            page = Math.clamp(page + (id.equals("form_back") ? -1 : 1), 0, pages() - 1);
            return;
        }
        switch (id) {
            case "form_input", "form_line" -> {
                focusLineNumber(id.equals("form_line"));
                dragging = focused();
                dragging.clickInComposer(x, y);
            }
            case "form_choose_pdf", "form_choose_directory", "form_choose_file" -> choosePath();
            case "form_declaration" -> { if (declaration != null) declaration.enabled = !declaration.enabled; }
            case "form_article_error" -> { if (articleLine > 0) articleError(submit, articleLine); }
            case "form_jump" -> startJump();
            case "form_go" -> jump();
            case "form_return" -> focusLineNumber(false);
            case "form_skip" -> { skip = !skip; hint = ""; }
            case "form_undo" -> editKey(GLFW_KEY_Z, GLFW_MOD_CONTROL);
            case "form_redo" -> editKey(GLFW_KEY_Y, GLFW_MOD_CONTROL);
            case "form_confirm" -> { if (!jumping) confirm(); }
            default -> { }
        }
    }

    boolean drag(int x, int y) {
        if (identity != null) return identity.drag(x, y);
        if (dragging == null) return false;
        dragging.drag(x, y);
        return true;
    }

    void cancelDrag() {
        if (identity != null) identity.cancelDrag();
        dragging = null;
    }

    private int pages() { return notes == null ? 1 : Math.max(1, Math.ceilDiv(notes.size(), TITLE_ROWS)); }

    void paint(StudioCanvas c) {
        if (identity != null) { identity.paint(c); return; }
        if (!showing()) return;
        c.controls.clear();
        if (notes == null) notes = StudioTransferPanel.wrap(c.metrics(18), c.caption(instructions), WIDTH);
        // Grow once when a short answer becomes a draft. Deleting a selection must not move its controls.
        expanded |= body.text().length() > 90 || body.lineCount() > 3;
        int rows = expanded ? 12 : 3;
        int caption = Math.min(notes.size(), TITLE_ROWS) * 25;
        int fieldHeight = rows * LINE_HEIGHT + 24;
        int height = 88 + caption + fieldHeight + 148;
        // A repeated click must miss both authorization buttons on the following preview.
        int top = expanded ? 806 - height : 440 - height / 2;
        var g = c.g;
        g.setColor(new Color(5, 23, 19, 49));
        g.fillRect(0, 0, 1440, 900);
        g.setColor(new Color(18, 10, 6, 104));
        g.fillRoundRect(39, top + 9, 852, height, 25, 25);
        g.setPaint(new GradientPaint(35, top, new Color(0xFFFBEC), 585, top + height, new Color(0xF4E5C8)));
        g.fillRoundRect(35, top, 852, height, 25, 25);
        g.setColor(new Color(0xC39A62));
        g.drawRoundRect(42, top + 7, 838, height - 14, 20, 20);
        header(c, top);
        int fieldTop = top + 88 + caption;
        field(c, fieldTop, fieldHeight, rows);
        tools(c, fieldTop + fieldHeight + 14);
        footer(c, top + height - 76);
    }

    private void header(StudioCanvas c, int top) {
        int inset = pdfPicker == null && articleLine == 0 && declaration == null ? 0 : 146;
        int limit = pages() > 1 ? 556 - inset : inset == 0 ? LEFT + WIDTH : 700;
        c.boundedTitle(c.caption(heading), LEFT, top + 54, 32, limit - LEFT, INK);
        if (articleLine > 0) {
            c.button("form_article_error", c.tr("ui.form.incorrectPositioning"), 710, top + 21, 134, 40, false, true);
        } else if (pdfPicker != null) {
            String id = pathKind == null ? "form_choose_pdf" : switch (pathKind) {
                case DIRECTORY, COPY_DIRECTORY, PACKAGE_DIRECTORY -> "form_choose_directory";
                case SOURCE_PDF -> "form_choose_pdf";
                default -> "form_choose_file";
            };
            String label = pathKind == null ? c.tr("ui.form.selectTheFile") : c.caption(StudioPathPicker.label(pathKind));
            if (pendingPick == 0) c.button(id, label, 710, top + 21, 134, 40, true, true);
            else c.disabledButton(c.tr("ui.form.selected"), 710, top + 21, 134, 40);
        } else if (declaration != null)
            checkbox(c, "form_declaration", c.tr("ui.form.modificationStatement"), 710, top + 21, 134, declaration.enabled);
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, top + 69, LEFT + WIDTH, top + 69);
        if (pages() > 1) {
            if (page > 0) c.button("form_back", c.tr("ui.form.prev"), 566 - inset, top + 23, 80, 36, false, true);
            if (page + 1 < pages()) c.button("form_next", c.tr("ui.form.next"), 764 - inset, top + 23, 80, 36, false, true);
            String count = (page + 1) + " / " + pages();
            int size = 17;
            while (size > 10 && c.width(count, size) > 112) size--;
            c.text(count, 705 - inset - c.width(count, size) / 2, top + 48, size, MUTED);
        }
        int first = page * TITLE_ROWS;
        for (int i = 0; i < TITLE_ROWS && first + i < notes.size(); i++) {
            c.text(notes.get(first + i), LEFT, top + 96 + i * 25, 18, MUTED);
        }
    }

    private void field(StudioCanvas c, int y, int height, int visible) {
        var g = c.g;
        g.setColor(new Color(0xFFFCF2));
        g.fillRoundRect(LEFT, y, WIDTH, height, 14, 14);
        g.setColor(jumping ? RULE : new Color(0x579184));
        g.drawRoundRect(LEFT, y, WIDTH, height, 14, 14);
        c.area("form_input", LEFT, y, WIDTH, height, true);
        body.paint(c, LEFT + 14, y + 12, WIDTH - 34, height - 24, !jumping, true);
        int total = body.rows();
        if (total > visible) {
            int track = height - 24;
            int thumb = Math.max(15, track * visible / total);
            StudioScrollBar.paint(c, body, LEFT + WIDTH - 13, y + 12, track, thumb,
                    body.firstRow(), total - visible, body::scrollTo);
        }
    }

    private void tools(StudioCanvas c, int y) {
        int line = body.lineNumber() - offset();
        String position = line == 0 ? c.tr("ui.form.firstLine") : (skip ? c.tr("ui.form.mainText") : c.tr("caption.accountActions.line")) + line + " / " + (body.lineCount() - offset()) + c.tr("ui.diff.lines");
        if (jumping) {
            c.text(c.tr("ui.form.rowNumber"), LEFT, y + 26, 18, MUTED);
            c.g.setColor(Color.WHITE);
            c.g.fillRoundRect(128, y, 158, 38, 9, 9);
            c.area("form_line", 128, y, 158, 38, true);
            number.paint(c, 137, y + 4, 140, 30, true, true);
            c.button("form_go", c.tr("ui.form.jump"), 297, y, 86, 38, true, true);
            c.button("form_return", c.tr("ui.form.back"), 392, y, 86, 38, false, true);
            c.text(position, 501, y + 26, 15, MUTED);
        } else {
            c.text(position, LEFT, y + 26, 18, MUTED);
            if (body.canUndo()) c.button("form_undo", c.tr("ui.form.revoke"), 328, y, 90, 38, false, true);
            else c.disabledButton(c.tr("ui.form.revoke"), 328, y, 90, 38);
            if (body.canRedo()) c.button("form_redo", c.tr("ui.form.redo"), 430, y, 90, 38, false, true);
            else c.disabledButton(c.tr("ui.form.redo"), 430, y, 90, 38);
            c.button("form_jump", c.tr("ui.form.jumpToTheNextLine"), 532, y, 140, 38, false, true);
        }
        checkbox(c, "form_skip", c.tr("ui.form.skipTheFirstLineIn"), 684, y, 160, skip);
    }

    private static void checkbox(StudioCanvas c, String id, String label, int x, int y, int width, boolean checked) {
        c.area(id, x, y, width, 38, true);
        c.g.setColor(checked ? GOLD : MUTED);
        c.g.drawRoundRect(x + 8, y + 10, 17, 17, 4, 4);
        if (checked) c.g.fillRoundRect(x + 11, y + 13, 12, 12, 3, 3);
        c.boundedText(label, x + 35, y + 26, 18, width - 40, checked ? GOLD : MUTED);
    }

    private void footer(StudioCanvas c, int y) {
        String warning = body.overflowed() ? c.tr("ui.form.theTextExceedsTheAvailable") : hint;
        String guide = jumping ? c.tr("ui.form.enterNavigateToTheNext")
                : enqueue != null ? c.tr("ui.form.enterSendMessagesCtrlEnter")
                : c.tr("ui.form.enterNewlineCtrlEnterConfirm");
        c.boundedText(c.caption(warning.isEmpty() ? guide : warning), LEFT, y + 30, 17,
                544 - LEFT, warning.isEmpty() ? MUTED : ALERT);
        c.button("form_cancel", discard ? c.tr("ui.form.giveUpModifying") : c.tr("ui.accountInput.cancel"), 554, y, 134, 46, false, true);
        if (jumping || pendingPick != 0 || body.overflowed() || body.text().isEmpty() && original.isEmpty()) {
            c.disabledButton(c.tr("ui.form.confirm"), 704, y, 140, 46);
        } else {
            c.button("form_confirm", body.text().isEmpty() ? c.tr("ui.form.confirmToClearTheCache") : c.tr("ui.form.confirm"), 704, y, 140, 46, true, true);
        }
    }
}
