package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.RenderingHints;
import java.awt.datatransfer.Clipboard;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.lwjgl.glfw.GLFW.*;

/** Private editor. Only the ORCID iD is sent for public name lookup. */
final class StudioIdentityEditor {
    private static final Color INK = new Color(0x103F38), JADE = new Color(0x186B5E),
            PAPER = new Color(0xFFFCF4), GOLD = new Color(0x966525), FOIL = new Color(0xFFDF9F),
            RULE = new Color(0xD9C7A7), MUTED = new Color(0x596E62), RED = new Color(0x963F2A);
    private static final String[] TABS = {"基本资料", "机构与职务", "联系方式", "称呼偏好"};
    private static final String[] HINTS = {
            "更改别名会另存一张卡，原卡保留。",
            "更换机构后，原院系、实验室、职务与机构地址会自动清空。",
            "邮箱与地址可留空。保存身份卡不会自动署名或上传。",
            "称呼可留空。清空英文署名时，称呼会保留。"};
    private static final List<String> OPTIONS = List.of("", "是", "否");
    private record Field(String key, String id, String label, String example, int page, int row, int col) {
        boolean choice() { return key.equals("独立研究者") || key.equals("通信作者"); }
        String control() { return "form_" + id; }
    }
    // col 0 and 1 share a row, -1 uses the entire writing width.
    private static final List<Field> FIELDS = List.of(
            new Field("别名", "alias", "卡片别名", "留空使用默认卡", 0, 0, 0),
            new Field("原文姓名", "name", "原文姓名", "例如  林星", 0, 0, 1),
            new Field("英文署名", "byline", "英文署名", "按论文中的写法填写，例如  Xing Lin", 0, 1, -1),
            new Field("名", "given", "名  ·  Given name", "Xing", 0, 2, 0),
            new Field("姓", "family", "姓  ·  Family name", "Lin", 0, 2, 1),
            new Field("Title", "title", "称谓  ·  Title", "例如  Dr.", 0, 3, 0),
            new Field("署名顺序", "order", "署名顺序", "例如  名在前，姓在后", 0, 3, 1),
            new Field("ORCID", "orcid", "ORCID", "0000-0000-0000-0000", 0, 4, -1),
            new Field("机构", "institution", "机构", "大学或研究机构全称", 1, 0, -1),
            new Field("院系", "department", "院系", "学院或系", 1, 1, 0),
            new Field("实验室", "lab", "实验室", "实验室名称", 1, 1, 1),
            new Field("职务", "position", "职务", "职务或职称", 1, 2, 0),
            new Field("其他机构", "other", "其他机构", "其他任职单位", 1, 2, 1),
            new Field("机构地址", "office", "机构地址", "机构所在地址", 1, 3, -1),
            new Field("独立研究者", "independent", "独立研究者", "", 1, 4, 0),
            new Field("通信作者", "corresponding", "通信作者", "", 1, 4, 1),
            new Field("邮箱", "email", "电子邮箱", "name@example.org", 2, 0, -1),
            new Field("地址", "address", "通信地址", "街道、门牌和其他详细地址", 2, 1, -1),
            new Field("城市", "city", "城市", "", 2, 2, 0),
            new Field("州省", "province", "省或州", "", 2, 2, 1),
            new Field("邮编", "postcode", "邮编", "", 2, 3, 0),
            new Field("国家或地区", "country", "国家或地区", "", 2, 3, 1),
            new Field("昵称", "nickname", "昵称", "日常使用的名字", 3, 0, -1),
            new Field("莱雯婷专用称呼", "private_name", "莱雯婷专用称呼", "希望莱雯婷怎么称呼你", 3, 1, -1),
            new Field("英文称呼", "english_name", "英文称呼", "英文交流时的称呼", 3, 2, -1));
    private enum View { EDIT, SWITCH, DELETE, DISCARD }
    private final StudioIdentityFields fields;
    private final StudioOrcid orcid;
    private final Clipboard clipboard;
    private final Runnable changed, close, refocus;
    private final BiConsumer<BufferedImage, Consumer<String>> export;
    private final Map<Field, StudioChatInput> inputs = new LinkedHashMap<>();
    private Field field;
    private StudioChatInput dragging;
    private int page, first;
    private boolean email, qr, exporting;
    private View view;
    private String note = "", pending = "";
    private BufferedImage card, small;

    StudioIdentityEditor(StudioIdentityFields fields, Clipboard clipboard, Runnable changed, Runnable close,
                         Runnable refocus, BiConsumer<BufferedImage, Consumer<String>> export) {
        this(fields, clipboard, changed, close, refocus, export, new StudioOrcid());
    }

    StudioIdentityEditor(StudioIdentityFields fields, Clipboard clipboard, Runnable changed, Runnable close,
                         Runnable refocus, BiConsumer<BufferedImage, Consumer<String>> export, StudioOrcid orcid) {
        this.orcid = orcid;
        this.fields = fields;
        this.clipboard = clipboard;
        this.changed = changed;
        this.close = close;
        this.refocus = refocus;
        this.export = export;
        reset();
    }

    private void reset() {
        orcid.reset();
        inputs.clear();
        for (var f : FIELDS) {
            if (f.choice()) continue;
            var input = new StudioChatInput(clipboard, 4096);
            input.replace(fields.get(f.key));
            inputs.put(f, input);
        }
        email = false;
        qr = true;
        view = View.EDIT;
        first = 0;
        invalidate();
        focus(FIELDS.getFirst());
    }

    private void invalidate() {
        note = "";
        small = card = null;
    }

    private void focus(Field f) {
        if (field != null) inputs.get(field).deselect();
        field = editable(f) ? f : null;
        page = f.page;
        refocus.run();
    }

    private boolean editable(Field f) {
        return f != null && !f.choice() && fields.enabled(f.key);
    }

    private Field firstOnPage(int index) {
        return FIELDS.stream().filter(item -> item.page == index).findFirst().orElseThrow();
    }

    void key(int key, int mods) {
        cancelDrag();
        if ((mods & (GLFW_MOD_ALT | GLFW_MOD_SUPER)) != 0) return;
        if (key == GLFW_KEY_ESCAPE) {
            click(view == View.EDIT ? "form_cancel" : "form_back", 0, 0);
            return;
        }
        if (view != View.EDIT) return;
        boolean enter = key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER;
        if (enter && (mods & GLFW_MOD_CONTROL) != 0) {
            click("form_confirm", 0, 0);
        } else if (enter || key == GLFW_KEY_TAB) {
            int i = FIELDS.indexOf(field == null ? firstOnPage(page) : field);
            int step = (mods & GLFW_MOD_SHIFT) == 0 ? 1 : -1;
            do { i = Math.floorMod(i + step, FIELDS.size()); } while (!editable(FIELDS.get(i)));
            focus(FIELDS.get(i));
        } else if (editable(field)) {
            inputs.get(field).key(key, mods);
            edited();
        }
    }

    void type(String text) {
        if (view != View.EDIT || !editable(field)) return;
        inputs.get(field).type(text);
        edited();
    }

    private void edited() {
        var input = inputs.get(field);
        String prior = fields.get(field.key);
        if (input.overflowed()) {
            note = "这一栏内容过长，请缩短后重试。";
        } else if (!prior.equals(input.text())) {
            try {
                fields.set(field.key, input.text());
                orcid.changed(field.key, input.text(), this::fill);
                invalidate();
            } catch (IllegalArgumentException invalid) {
                input.replace(prior);
                note = "请一次只填一栏，不要粘贴换行或控制字符。";
            }
        }
    }

    private void fill(String key, String value) {
        for (var f : FIELDS) if (f.key.equals(key)) {
            fields.set(key, value);
            inputs.get(f).replace(value);
            if (f == field) {
                cancelDrag();
                refocus.run();
            }
            small = card = null;
            return;
        }
    }

    boolean tick() {
        return view == View.EDIT && orcid.tick(fields, this::fill);
    }

    void close() { orcid.reset(); }

    void cancelDrag() { dragging = null; }
    boolean drag(int x, int y) {
        if (dragging == null) return false;
        dragging.drag(x, y);
        return true;
    }
    void scroll(double dy) {
        if (view == View.EDIT && editable(field)) inputs.get(field).scroll(dy);
        else if (view == View.SWITCH) move(dy < 0 ? 1 : -1);
    }
    private void move(int delta) {
        first = Math.clamp(first + delta, 0, Math.max(0, fields.aliases().size() - 6));
    }

    void click(String id, int x, int y) {
        cancelDrag();
        try {
            if (view != View.EDIT) {
                modalClick(id);
                return;
            }
            switch (id) {
                case "form_cancel", "form_new", "form_switch" -> {
                    if (fields.dirty()) {
                        pending = id;
                        modal(View.DISCARD);
                    } else leave(id);
                }
                case "form_delete" -> modal(View.DELETE);
                case "form_confirm" -> {
                    fields.save();
                    changed.run();
                    close.run();
                }
                case "form_include_email" -> { email = !email; invalidate(); }
                case "form_include_qr" -> { qr = !qr; invalidate(); }
                case "form_orcid_open" -> {
                    if (page == 0) {
                        focusKey("ORCID");
                        orcid.browse();
                    }
                }
                case "form_export" -> exportCard();
                default -> selectField(id, x, y);
            }
        } catch (IOException error) {
            modal(View.EDIT);
            String reason = error.getMessage();
            if (reason != null && reason.contains("ORCID")) focusKey("ORCID");
            if (reason != null && reason.contains("邮箱")) focusKey("邮箱");
            note = error instanceof java.nio.file.FileSystemException || reason == null
                    ? "无法更新身份卡，请检查本机档案。" : reason;
        }
    }

    void focusKey(String name) {
        for (var f : FIELDS) if (f.key.equals(name)) focus(f);
    }

    private void selectField(String id, int x, int y) {
        for (int i = 0; i < TABS.length; i++) {
            if (id.equals("form_tab_" + i)) {
                focus(firstOnPage(i));
                return;
            }
        }
        for (var f : FIELDS) if (f.page == page) {
            if (f.choice()) {
                for (int i = 0; i < OPTIONS.size(); i++) if (id.equals(f.control() + "_" + i)) {
                    fields.set(f.key, OPTIONS.get(i));
                    if (f.key.equals("独立研究者")) focus(firstOnPage(page));
                    invalidate();
                    return;
                }
            } else if (id.equals(f.control()) && editable(f)) {
                if (field != f) focus(f);
                dragging = inputs.get(f);
                dragging.clickInComposer(x, y);
                return;
            }
        }
    }

    private void modal(View next) {
        view = next;
        refocus.run();
    }

    private void leave(String id) {
        switch (id) {
            case "form_cancel" -> close.run();
            case "form_new" -> { fields.blank(); reset(); }
            case "form_switch" -> { first = 0; modal(View.SWITCH); }
        }
    }

    private String fallback() {
        return fields.aliases().stream().filter(a -> !a.equals(fields.alias())).findFirst().orElse("");
    }

    private void modalClick(String id) throws IOException {
        if (id.equals("form_back")) modal(View.EDIT);
        else if (view == View.DISCARD && id.equals("form_discard")) leave(pending);
        else if (view == View.DELETE && id.equals("form_proceed")) {
            fields.delete(fallback());
            changed.run();
            reset();
            note = "已删除本机卡片。已署名的文件和旧版署名保持不变。";
        } else if (view == View.SWITCH) {
            if (id.equals("form_prev")) move(-6);
            if (id.equals("form_next")) move(6);
            for (int i = first; i < Math.min(first + 6, fields.aliases().size()); i++) {
                if (id.equals("form_pick_" + i)) {
                    fields.select(fields.aliases().get(i));
                    changed.run();
                    reset();
                    return;
                }
            }
        }
    }

    private void exportCard() {
        if (exporting) return;
        prepareCard();
        if (card == null) return;
        exporting = true;
        note = "正在选择图片保存位置…";
        export.accept(card, result -> {
            exporting = false;
            note = result;
        });
    }

    private void prepareCard() {
        if (small != null) return;
        try {
            card = StudioIdentityCard.render(fields.preview(), email, qr);
        } catch (IllegalArgumentException unavailable) {
            card = null;
            note = "资料过长或二维码无法读回。请精简资料，或关闭二维码再导出。";
        }
        small = new BufferedImage(520, 325, BufferedImage.TYPE_INT_RGB);
        if (card == null) return;
        var g = small.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(card, 0, 0, 520, 325, null);
        } finally {
            g.dispose();
        }
    }

    void paint(StudioCanvas c) {
        c.controls.clear();
        var g = c.g;
        g.setColor(new Color(5, 23, 19, 111));
        g.fillRect(0, 0, 1440, 900);
        g.setColor(new Color(14, 22, 17, 145));
        g.fillRoundRect(46, 58, 1358, 802, 32, 32);
        g.setPaint(new GradientPaint(40, 46, PAPER, 1270, 843, new Color(0xF6EAD3)));
        g.fillRoundRect(40, 46, 1360, 800, 32, 32);
        g.setPaint(new GradientPaint(40, 46, INK, 1390, 130, new Color(0x236357)));
        g.fillRoundRect(40, 46, 1360, 81, 32, 32);
        g.fillRect(40, 95, 1360, 32);
        g.setColor(new Color(0xC39A62));
        g.drawRoundRect(47, 53, 1346, 786, 23, 23);
        g.drawLine(48, 127, 1392, 127);
        crest(c);
        c.title(c.tr("ui.identityEditor.myProfile"), 138, 99, 34, PAPER);
        c.text(fields.dirty() ? c.tr("ui.identityEditor.nothingHasBeenSavedYet") : fields.alias().isEmpty() ? c.tr("ui.identityEditor.newCards") : c.tr("ui.identityEditor.localProfile"), 339, 96, 18, FOIL);
        if (!fields.aliases().isEmpty()) control(c, "form_switch", c.tr("ui.identityEditor.switchCards"), 945, 66, 150, 41, false);
        control(c, "form_new", c.tr("ui.identityEditor.createNew"), 1110, 66, 113, 41, false);
        if (!fields.alias().isEmpty()) control(c, "form_delete", c.tr("ui.identityEditor.delete"), 1238, 66, 113, 41, false);
        g.setColor(RULE);
        g.drawLine(790, 155, 790, 732);
        g.drawLine(83, 750, 1355, 750);
        for (int i = 0; i < TABS.length; i++)
            segment(c, "form_tab_" + i, c.caption(TABS[i]), 84 + i * 168, 155, 160, 46, page == i);
        for (var f : FIELDS) if (f.page == page) drawField(c, f);
        String hint = page == 0 ? orcid.hint() : page == 1 && fields.independent()
                ? c.tr("ui.identityEditor.independentResearchersDoNotNeed") : HINTS[page];
        c.lines(c.caption(hint), 86, 717, 662, 17, 1, MUTED);
        preview(c);
        if (!note.isEmpty()) c.lines(c.caption(note), 85, 790, 875, 17, 2, GOLD);
        else if (page == 0 && !fields.alias().isEmpty() && !fields.alias().equals(fields.get("别名")))
            c.text(c.caption(HINTS[0]), 85, 801, 18, GOLD);
        else c.text(c.tr("ui.identityEditor.tabToSwitchTheInput"), 85, 801, 18, MUTED);
        control(c, "form_cancel", c.tr("ui.accountInput.cancel"), 989, 770, 146, 50, false);
        control(c, "form_confirm", c.tr("ui.identityEditor.saveTheIdentityCard"), 1150, 770, 202, 50, true);
        if (view != View.EDIT) dialog(c);
    }

    private static void crest(StudioCanvas c) {
        var g = c.g;
        g.setColor(FOIL);
        g.drawOval(75, 63, 46, 46);
        var transform = g.getTransform();
        g.translate(98, 86);
        for (int i = 0; i < 3; i++) {
            g.drawOval(-17, -7, 34, 14);
            g.rotate(Math.PI / 3);
        }
        g.fillOval(-3, -3, 6, 6);
        g.setTransform(transform);
    }

    private void drawField(StudioCanvas c, Field f) {
        int x = f.col == 1 ? 428 : 84, y = 239 + f.row * 94, w = f.col == -1 ? 664 : 320;
        if (f.key.equals("ORCID")) {
            w -= 196;
            control(c, "form_orcid_open", c.caption(orcid.label()), x + w + 14, y + 10, 182, 45, false);
        }
        if (!fields.enabled(f.key)) {
            c.text(c.caption(f.label), x, y, 20, MUTED);
            c.g.setColor(new Color(0xE5E6E1));
            c.g.fillRoundRect(x, y + 10, w, 45, 12, 12);
            c.g.setColor(new Color(0xCDD1CB));
            c.g.drawRoundRect(x, y + 10, w, 45, 12, 12);
            c.text(c.tr("ui.identityEditor.notApplicable"), x + 16, y + 39, 18, new Color(0x727B75));
            return;
        }
        boolean active = field == f && view == View.EDIT;
        c.text(c.caption(f.label), x, y, 20, active ? JADE : INK);
        y += 10;
        if (f.choice()) {
            for (int i = 0; i < 3; i++) {
                String option = OPTIONS.get(i);
                segment(c, f.control() + "_" + i, i == 0 ? c.tr("ui.identityEditor.notFilledIn") : c.caption(option),
                        x + i * 108, y, 104, 45, option.equals(fields.get(f.key)));
            }
            return;
        }
        var g = c.g;
        var input = inputs.get(f);
        if (active) {
            g.setColor(new Color(0xB7D6C8));
            g.fillRoundRect(x - 2, y - 2, w + 4, 49, 15, 15);
        }
        g.setColor(Color.WHITE);
        g.fillRoundRect(x, y, w, 45, 12, 12);
        g.setColor(active || c.hovered(f.control()) ? JADE : RULE);
        g.drawRoundRect(x, y, w, 45, 12, 12);
        c.area(f.control(), x, y, w, 45, true);
        if (input.text().isEmpty()) c.text(c.caption(f.example), x + 16, y + 29, 18, new Color(0x78867F));
        input.paint(c, x + 12, y + 7, w - 27, 30, active, true);
        if (input.rows() > 1) {
            String row = (input.firstRow() + 1) + " / " + input.rows();
            c.text(row, x + w - c.width(row, 16), y - 10, 16, GOLD);
        }
    }

    private void preview(StudioCanvas c) {
        prepareCard();
        c.title(c.caption("卡面预览"), 832, 187, 27, INK);
        c.text("PNG   1600 × 1000", 1174, 185, 18, GOLD);
        var g = c.g;
        g.setColor(new Color(97, 68, 26, 36));
        g.fillRoundRect(832, 226, 525, 328, 12, 12);
        if (card != null) g.drawImage(small, 832, 222, null);
        else {
            g.setColor(PAPER);
            g.fillRect(832, 222, 520, 325);
            c.title(c.caption("无法生成完整二维码"), 881, 366, 26, RED);
            c.text(c.caption("请精简资料，或关闭二维码再导出。"), 881, 408, 20, MUTED);
        }
        toggle(c, "form_include_qr", c.caption("附带资料二维码"), 832, qr);
        toggle(c, "form_include_email", c.caption("卡面印上邮箱"), 1118, email);
        c.lines(qr ? c.caption("扫码可读全部资料，包括别名、邮箱、地址和莱雯婷专用称呼。")
                : c.caption("仅导出上方卡面，隐藏别名、地址和称呼偏好。"),
                832, 631, 520, 18, 2, qr ? RED : MUTED);
        if (exporting || card == null) c.disabledButton(exporting ? c.caption("正在导出…") : c.caption("导出身份卡图片"), 832, 678, 520, 52);
        else control(c, "form_export", c.caption("导出身份卡图片"), 832, 678, 520, 52, false);
    }

    private static void toggle(StudioCanvas c, String id, String text, int x, boolean on) {
        var g = c.g;
        c.area(id, x, 566, 232, 43, true);
        g.setColor(on ? JADE : new Color(0xA6ACA4));
        g.fillRoundRect(x, 575, 43, 24, 24, 24);
        g.setColor(PAPER);
        g.fillOval(x + (on ? 22 : 3), 578, 18, 18);
        c.text(text, x + 54, 594, 19, INK);
    }

    private static void segment(StudioCanvas c, String id, String label, int x, int y, int w, int h, boolean active) {
        c.area(id, x, y, w, h, true);
        c.g.setColor(active ? INK : c.hovered(id) ? new Color(0xF3E5C5) : PAPER);
        c.g.fillRoundRect(x, y, w, h, 12, 12);
        c.g.setColor(active ? INK : RULE);
        c.g.drawRoundRect(x, y, w, h, 12, 12);
        c.text(label, x + (w - c.width(label, 20)) / 2, y + 30, 20, active ? PAPER : INK);
    }

    private static void control(StudioCanvas c, String id, String text, int x, int y, int w, int h, boolean gold) {
        c.button(id, text, x, y, w, h, gold, true);
    }

    private void dialog(StudioCanvas c) {
        c.controls.clear();
        var g = c.g;
        g.setColor(new Color(0, 20, 14, 137));
        g.fillRect(0, 0, 1440, 900);
        boolean picker = view == View.SWITCH;
        int y = picker ? 176 : 300, h = picker ? 550 : 300;
        g.setColor(PAPER);
        g.fillRoundRect(380, y, 680, h, 29, 29);
        g.setColor(RULE);
        g.drawRoundRect(388, y + 8, 664, h - 16, 22, 22);
        c.title(picker ? c.tr("ui.identityEditor.switchingIdentityCard") : view == View.DELETE ? c.tr("ui.identityEditor.deleteTheLocalIdentityCard") : c.tr("ui.identityEditor.thereAreSomeChangesThat"),
                426, y + 60, 29, INK);
        if (picker) {
            for (int i = first; i < Math.min(first + 6, fields.aliases().size()); i++) {
                String id = "form_pick_" + i;
                String alias = fields.aliases().get(i);
                int top = y + 85 + (i - first) * 60;
                c.area(id, 425, top, 590, 51, true);
                g.setColor(c.hovered(id) ? new Color(0xE7F0E8) : new Color(0xF3EBD9));
                g.fillRoundRect(425, top, 590, 51, 10, 10);
                c.lines(alias, 442, top + 33, 461, 20, 1, INK);
                if (alias.equals(fields.alias())) c.text(c.tr("ui.chatPage.current"), 940, top + 33, 18, GOLD);
            }
            if (first > 0) control(c, "form_prev", c.tr("ui.accounts.prev"), 425, y + 460, 125, 46, false);
            if (first + 6 < fields.aliases().size()) control(c, "form_next", c.tr("ui.accounts.next"), 562, y + 460, 125, 46, false);
            control(c, "form_back", c.tr("ui.form.back"), 846, y + 460, 165, 46, false);
        } else {
            boolean delete = view == View.DELETE;
            if (delete) {
                c.lines(c.tr("ui.identityEditor.deletingTheWillBePerformed") + fields.alias() + c.tr("ui.identityEditor.andAllThoseUnsavedChanges"), 426, y + 106, 580, 19, 2, RED);
                c.lines(fallback().isEmpty() ? c.tr("ui.identityEditor.afterDeletionThereWillBe")
                        : c.tr("ui.identityEditor.afterDeletionSwitchTo") + fallback() + "」。", 426, y + 164, 580, 19, 2, MUTED);
            } else c.lines(c.tr("ui.identityEditor.onceYouGiveUpAll"), 426, y + 124, 580, 20, 2, MUTED);
            control(c, "form_back", c.tr("ui.identityEditor.continueEditing"), 606, y + 211, 184, 48, true);
            control(c, delete ? "form_proceed" : "form_discard", delete ? c.tr("ui.chatPage.confirmDeletion") : c.tr("ui.form.giveUpModifying"),
                    805, y + 211, 203, 48, false);
        }
    }
}
