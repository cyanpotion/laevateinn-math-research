package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.base.game_window_components.controllable_game_window_components.InputBox;
import com.xenoamess.cyan_potion.base.io.ClipboardUtil;
import com.xenoamess.cyan_potion.base.io.input.keyboard.KeyboardEvent;
import com.xenoamess.cyan_potion.base.io.input.keyboard.TextEvent;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.TextHitInfo;
import java.awt.font.TextLayout;
import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Supplier;

import static org.lwjgl.glfw.GLFW.*;

/** A local InputBox on the account page. Only the game thread routes native input here. */
final class StudioAccountInput {
    @FunctionalInterface
    interface Save {
        /** Return an empty string on success, or a player-facing message to keep the draft open. */
        String save(String value) throws IOException;
    }

    private static final int LEFT = 96, TOP = 405, WIDTH = 730, HEIGHT = 64, PAD = 18;
    private static final int LIMIT = 4096, HISTORY = 64;
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e),
            MUTED = new Color(0x51645b), RULE = new Color(0xcfb985), ALERT = new Color(0x963f2a);
    private static final Font FONT = new Font(Font.DIALOG, Font.PLAIN, 25);
    private record Draft(String text, int caret, int start, int end) {}

    private final Supplier<String> paste;
    private final Deque<Draft> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private InputBox box;
    private Save save;
    private int generation, anchor = -1;
    private boolean logout, caret;
    private long blink;
    private String title, error = "";
    private TextLayout layout;
    private float scroll;

    StudioAccountInput() { this(ClipboardUtil::getText); }

    StudioAccountInput(Supplier<String> paste) { this.paste = paste; }

    void bind(GameWindow window) {
        cancel();
        box = new InputBox(window);
        box.setAllowMultiLine(false);
    }

    boolean active() { return save != null; }
    int scope() { return active() ? generation : 0; }
    String text() { return active() ? box.getContentString() : ""; }

    void open(String initial, Save save) {
        begin("修改账号别名", initial, false, save);
    }

    void openLogout(String title, Save save) { begin(title, "", true, save); }

    private void begin(String title, String initial, boolean logout, Save save) {
        if (box == null || active()) throw new IllegalStateException();
        generation = generation == Integer.MIN_VALUE ? -1 : generation - 1;
        this.title = title;
        this.logout = logout;
        this.save = save;
        box.setInFocusNow(true);
        // Legacy names hidden on the account card should stay hidden during a rename.
        if (tooLong(initial, LIMIT) || !validLine(initial) || visible(initial).contains("@")) {
            initial = "";
            error = "原别名已隐藏，请填写新的本机别名。";
        }
        box.setContentString(initial);
        select(0, initial.length());
    }

    void cancel() {
        if (!active()) return;
        save = null;
        box.setInFocusNow(false);
        box.setContentString("");
        cancelDrag();
        undo.clear();
        redo.clear();
        layout = null;
        scroll = 0;
        error = "";
    }

    private static String visible(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).strip();
    }

    private static boolean validLine(String value) {
        return value.codePoints().allMatch(cp -> TextEvent.isUnicodeScalarValue(cp)
                && !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT
                && cp != '\u2028' && cp != '\u2029');
    }

    private static boolean tooLong(String value, int remaining) {
        return value.length() > remaining * 2 || value.codePointCount(0, value.length()) > remaining;
    }

    private void submit() {
        String value = text().strip();
        String label = visible(value);
        if (!logout && label.isEmpty()) {
            error = "请先填写一个本机别名。";
            return;
        }
        if (!logout && label.contains("@")) {
            error = "请使用不含 @ 的别名，不要填写邮箱。";
            return;
        }
        try {
            error = save.save(value);
            if (error.isEmpty()) cancel();
        } catch (IOException | RuntimeException failure) {
            error = "操作未完成，请核对账号后重试。";
        }
    }

    void type(String committed) {
        if (!active() || committed.isEmpty()) return;
        cancelDrag();
        // InputBox's length limit truncates the resulting string, including an existing suffix.
        // Bound the entire edit before dispatch, counting Unicode characters just as in chat.
        Draft before = snapshot();
        int selected = before.start() < 0 ? 0 : before.text().codePointCount(before.start(), before.end());
        int remaining = LIMIT - before.text().codePointCount(0, before.text().length()) + selected;
        if (tooLong(committed, remaining)) {
            error = "没有插入文字，输入框最多容纳 " + LIMIT + " 个字符。";
            return;
        }
        // InputBox would join lines in single-line mode. Reject the entire paste instead,
        // especially when the field is used to confirm a logout.
        if (!validLine(committed)) {
            error = "没有插入文字，请使用单行文本并去掉不可见字符。";
            return;
        }
        box.process(new TextEvent(box.getGameWindow().getWindow(), committed));
        edited(before);
    }

    void key(int key, int mods) {
        if (!active() || (mods & GLFW_MOD_ALT) != 0) return;
        cancelDrag();
        int chord = mods & (GLFW_MOD_CONTROL | GLFW_MOD_SHIFT | GLFW_MOD_SUPER);
        if (key == GLFW_KEY_ESCAPE) {
            cancel();
            return;
        }
        if (key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER) {
            if (chord == 0 || chord == GLFW_MOD_CONTROL) submit();
            return;
        }
        boolean command = chord == GLFW_MOD_CONTROL
                || chord == GLFW_MOD_SUPER && System.getProperty("os.name", "").startsWith("Mac");
        if (command && key == GLFW_KEY_V) {
            type(paste.get());
            return;
        }
        if (command && (key == GLFW_KEY_Z || key == GLFW_KEY_Y)
                || chord == (GLFW_MOD_CONTROL | GLFW_MOD_SHIFT) && key == GLFW_KEY_Z) {
            restore(key == GLFW_KEY_Y || (chord & GLFW_MOD_SHIFT) != 0);
            return;
        }
        // Vertical navigation uses the engine's OpenGL font layout. This field has only one row.
        switch (key) {
            case GLFW_KEY_A, GLFW_KEY_C, GLFW_KEY_X, GLFW_KEY_HOME, GLFW_KEY_END, GLFW_KEY_LEFT,
                 GLFW_KEY_RIGHT, GLFW_KEY_BACKSPACE, GLFW_KEY_DELETE -> {
                Draft before = snapshot();
                box.process(new KeyboardEvent(box.getGameWindow().getWindow(), key, 0, GLFW_PRESS, mods));
                edited(before);
            }
        }
    }

    private Draft snapshot() {
        return new Draft(text(), box.getNowInsertPos(), box.getNowSelectStartPos(), box.getNowSelectEndPos());
    }

    private void edited(Draft before) {
        if (!text().equals(before.text())) {
            if (undo.size() == HISTORY) undo.removeFirst();
            undo.addLast(before);
            redo.clear();
            error = "";
            layout = null;
        }
        wake();
    }

    private void restore(boolean forward) {
        Draft state = (forward ? redo : undo).pollLast();
        if (state == null) return;
        (forward ? undo : redo).addLast(snapshot());
        box.setContentString(state.text());
        box.setNowInsertPos(state.caret());
        box.setNowSelectStartPos(state.start());
        box.setNowSelectEndPos(state.end());
        layout = null;
        error = "";
        wake();
    }

    boolean blink(boolean attentive) {
        if (!active() || !attentive || System.nanoTime() < blink) return false;
        blink = System.nanoTime() + 550_000_000L;
        caret = !caret;
        return true;
    }

    private void wake() {
        caret = true;
        blink = System.nanoTime() + 550_000_000L;
    }

    void press(String id, int x, int y) {
        if (!active()) return;
        cancelDrag();
        switch (id) {
            case "account_alias_input" -> {
                anchor = hit(x);
                select(anchor, anchor);
            }
            case "account_alias_save" -> submit();
            case "account_alias_cancel" -> cancel();
        }
    }

    boolean drag(int x, int y) {
        if (anchor < 0) return false;
        int end = hit(x);
        if (end == box.getNowInsertPos()) return false;
        select(anchor, end);
        return true;
    }

    void cancelDrag() { anchor = -1; }

    private void select(int start, int end) {
        box.setNowSelectStartPos(start == end ? -1 : Math.min(start, end));
        box.setNowSelectEndPos(start == end ? -1 : Math.max(start, end));
        box.setNowInsertPos(end);
        wake();
    }

    private int hit(int x) {
        if (layout == null) return text().length();
        int at = layout.hitTestChar(x - LEFT - PAD + scroll, 0).getInsertionIndex();
        return at < text().length() && Character.isLowSurrogate(text().charAt(at)) ? at - 1 : at;
    }

    void paint(StudioCanvas c) {
        c.accountPanel();
        Graphics2D g = c.g;
        c.text(c.tr("ui.accountInput.chatgptAccountManagement"), LEFT, 233, 19, GOLD);
        g.setColor(RULE);
        g.drawLine(LEFT + c.width(c.tr("ui.accountInput.chatgptAccountManagement"), 19) + 18, 226, LEFT + WIDTH, 226);
        c.boundedTitle(c.caption(title), LEFT - 2, 302, 38, WIDTH, INK);
        c.boundedText(logout ? c.tr("ui.accountActions.signOutEffect")
                : c.tr("ui.accountActions.renameHelp"), LEFT, 345, 20, WIDTH, MUTED);
        c.text(logout ? c.tr("ui.accountActions.signOutConfirm") : c.tr("ui.accountInput.localMachineAlias"), LEFT, 391, 20, logout ? ALERT : INK);
        field(c);
        if (error.isEmpty()) {
            c.boundedText(logout ? c.tr("ui.accountInput.afterCancellationTheSignIn") : c.tr("ui.accountInput.pleaseUseASingleLine"), LEFT, 508, 18, WIDTH, MUTED);
        } else c.lines(c.caption(error), LEFT, 508, WIDTH, 18, 2, ALERT);
        g.setColor(RULE);
        g.drawLine(LEFT, 575, LEFT + WIDTH, 575);
        c.text(c.tr("ui.accountInput.enterConfirmEscCancel"), LEFT, 651, 18, GOLD);
        c.button("account_alias_cancel", c.tr("ui.accountInput.cancel"), 476, 616, 166, 54, false, true);
        c.button("account_alias_save", logout ? c.tr("ui.accounts.signOut") : c.tr("ui.accountInput.saveTheAlias"), 660, 616, 166, 54, true, true);
    }

    /** The scene is a single Java2D texture. Share one layout for its selection, caret and pointer. */
    private void field(StudioCanvas c) {
        c.area("account_alias_input", LEFT, TOP, WIDTH, HEIGHT, true);
        c.g.setColor(new Color(0xfffef8));
        c.g.fillRoundRect(LEFT, TOP, WIDTH, HEIGHT, 12, 12);
        c.g.setColor(error.isEmpty() ? INK : ALERT);
        c.g.drawRoundRect(LEFT, TOP, WIDTH, HEIGHT, 12, 12);
        int width = WIDTH - PAD * 2;
        Graphics2D g = (Graphics2D) c.g.create(LEFT + PAD, TOP, width, HEIGHT);
        try {
            g.setFont(FONT);
            var metrics = g.getFontMetrics();
            int baseline = (HEIGHT + metrics.getAscent() - metrics.getDescent()) / 2;
            float x = 0;
            if (text().isEmpty()) {
                scroll = 0;
                g.setColor(new Color(0x83938a));
                g.drawString(logout ? c.tr("ui.accountInput.pleaseEnterTheConfirmationText") : c.tr("ui.accountInput.forExampleIndividualResearchLaboratory"), 4, baseline);
            } else {
                if (layout == null) layout = new TextLayout(text(), FONT, g.getFontRenderContext());
                x = layout.getCaretInfo(TextHitInfo.afterOffset(box.getNowInsertPos()))[0];
                float right = Math.max(0, layout.getAdvance() - width + 2);
                scroll = Math.max(0, Math.max(x - width + 2, Math.min(scroll, Math.min(x, right))));
                g.translate(-scroll, baseline);
                int from = box.getNowSelectStartPos(), to = box.getNowSelectEndPos();
                if (from >= 0 && from < to) {
                    g.setColor(new Color(0x9bd6c0));
                    g.fill(layout.getLogicalHighlightShape(from, to));
                }
                g.setColor(INK);
                layout.draw(g, 0, 0);
                g.translate(scroll, -baseline);
            }
            if (caret) {
                g.setColor(INK);
                g.fillRect(Math.round(x - scroll), 15, 2, HEIGHT - 30);
            }
        } finally {
            g.dispose();
        }
    }
}
