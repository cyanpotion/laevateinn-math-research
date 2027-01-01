package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static org.lwjgl.glfw.GLFW.*;

/** A local shelf query. Only the visible filters are submitted, and only on explicit confirmation. */
final class StudioKnowledgeFilters {
    private static final List<String> TYPES = List.of("全文", "定理", "标题", "结论卡");
    private static final List<String> VERSIONS = List.of("最新", "旧版", "全部", "指定版号");
    private static final List<String> STATUSES = List.of("不限状态", "已证", "猜想", "实验观察", "已反驳", "已过期", "待核");
    private static final int LEFT = 80, WIDTH = 768;
    private static final Color INK = new Color(0x143E37), MUTED = new Color(0x52695F), GOLD = new Color(0xFFDD95),
            RULE = new Color(0xC7A66C), PAPER = new Color(0xFFFDF5), ACTIVE = new Color(0x30806D);

    private enum Field {
        QUERY("form_input"), IDS("knowledge_ids"), RANGE("knowledge_range"), SECTION("knowledge_section"),
        DOMAIN("knowledge_domain"), PREMISE("knowledge_premise");

        final String id;
        Field(String id) { this.id = id; }
    }

    private final EnumMap<Field, StudioChatInput> inputs = new EnumMap<>(Field.class);
    private final Set<String> statuses = new LinkedHashSet<>();
    private final List<String> scopes = new ArrayList<>();
    private final List<String> paperIds = new ArrayList<>();
    private int generation = -200_000_000;
    private int selection, version, type;
    private String warning;
    private Field field;
    private boolean dragging;
    private StudioChoiceMenu picker;
    private Consumer<String> submit;

    void open(List<Paper> papers, StudioChoiceMenu picker, Consumer<String> submit) {
        if (showing()) return;
        this.picker = picker;
        this.submit = submit;
        scopes.add("当前书架");
        scopes.add("指定论文编号");
        for (int i = 0; i < papers.size(); i++) {
            var paper = papers.get(i);
            if (!paper.versions().isEmpty()) {
                scopes.add((i + 1) + " · " + paper.title());
                paperIds.add(paper.id());
            }
        }
        reset();
    }

    boolean showing() { return submit != null; }

    void clear() {
        if (showing()) picker.clear();
        submit = null;
        picker = null;
        inputs.clear();
        scopes.clear();
        paperIds.clear();
        statuses.clear();
        dragging = false;
    }

    private void reset() {
        selection = version = type = 0;
        statuses.clear();
        for (var item : Field.values()) {
            if (item != Field.QUERY || !inputs.containsKey(item)) inputs.put(item, new StudioChatInput(null, Integer.MAX_VALUE));
        }
        focus(Field.QUERY);
    }

    private void focus(Field next) {
        generation = generation <= Integer.MIN_VALUE + 2 ? -200_000_000 : generation - 2;
        field = next;
        warning = "";
        dragging = false;
    }

    int scope() { return picker.showing() ? generation - 1 : generation; }
    private boolean claims() { return type == 3; }
    private boolean range() { return !claims() && version == 3; }

    private List<Field> visible() {
        var fields = new ArrayList<Field>();
        fields.add(Field.QUERY);
        if (selection == 1) fields.add(Field.IDS);
        if (range()) fields.add(Field.RANGE);
        if (claims()) {
            fields.add(Field.DOMAIN);
            fields.add(Field.PREMISE);
        } else fields.add(Field.SECTION);
        return fields;
    }

    void type(String text) {
        if (picker.showing()) return;
        warning = "";
        inputs.get(field).type(text);
    }

    void key(int key, int mods) {
        if ((mods & (GLFW_MOD_ALT | GLFW_MOD_SUPER)) != 0) return;
        cancelDrag();
        if (picker.showing()) {
            picker.key(switch (key) {
                case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> "ENTER";
                case GLFW_KEY_ESCAPE -> "ESCAPE";
                case GLFW_KEY_UP -> "UP";
                case GLFW_KEY_DOWN -> "DOWN";
                case GLFW_KEY_LEFT -> "LEFT";
                case GLFW_KEY_RIGHT -> "RIGHT";
                default -> "";
            });
        } else if (key == GLFW_KEY_ESCAPE) clear();
        else if (key == GLFW_KEY_TAB) {
            var fields = visible();
            int step = (mods & GLFW_MOD_SHIFT) == 0 ? 1 : -1;
            focus(fields.get(Math.floorMod(fields.indexOf(field) + step, fields.size())));
        } else if ((key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER) && (mods & GLFW_MOD_SHIFT) == 0) confirm();
        else {
            warning = "";
            inputs.get(field).key(key, mods);
        }
    }

    void scroll(double offset) { inputs.get(field).scroll(offset); }

    boolean drag(int x, int y) {
        if (!dragging) return false;
        inputs.get(field).drag(x, y);
        return true;
    }

    void cancelDrag() { dragging = false; }

    void click(StudioCanvas.Control control, int x, int y) {
        cancelDrag();
        if (control == null) return;
        switch (control.id()) {
            case "form_cancel" -> clear();
            case "form_confirm" -> confirm();
            case "knowledge_reset" -> reset();
            case "knowledge_scope" -> choose(control, "检索范围", scopes, selection, index -> {
                selection = index;
                if (selection == 1) focus(Field.IDS);
            });
            case "knowledge_version" -> choose(control, "版本", VERSIONS, version, index -> {
                version = index;
                if (range()) focus(Field.RANGE);
            });
            case "knowledge_type" -> choose(control, "检索类型", TYPES, type, index -> type = index);
            case "knowledge_status" -> {
                var labels = STATUSES.stream().map(name -> statuses.contains(name) ? name + "   ·   已选" : name).toList();
                choose(control, "状态可多选，再点一次取消", labels, statuses.isEmpty() ? 0 : -1, index -> {
                    String status = STATUSES.get(index);
                    if (index == 0) statuses.clear();
                    else if (!statuses.add(status)) statuses.remove(status);
                });
            }
            default -> {
                for (var item : visible()) {
                    if (control.id().equals(item.id)) {
                        focus(item);
                        dragging = true;
                        inputs.get(field).clickInComposer(x, y);
                        return;
                    }
                }
            }
        }
    }

    private void choose(StudioCanvas.Control anchor, String title, List<String> labels, int selected, IntConsumer apply) {
        focus(field);
        picker.dropdown(title, labels, selected, anchor, index -> {
            apply.accept(index);
            if (!visible().contains(field)) focus(Field.QUERY);
        });
    }

    // A pasted line break is part of the phrase. It must never introduce another SearchDesk option.
    private String value(Field field) {
        return inputs.get(field).text().replace('\n', ' ').replace('\r', ' ').strip();
    }

    private void warn(Field field, String text) {
        focus(field);
        warning = text;
    }

    private void confirm() {
        for (var item : visible()) {
            if (inputs.get(item).overflowed()) {
                warn(item, "文本超出编辑器的可用空间，请检查输入。");
                return;
            }
        }
        String query = value(Field.QUERY);
        if (query.isBlank() && (!claims() || statuses.isEmpty() && value(Field.DOMAIN).isEmpty()
                && value(Field.PREMISE).isEmpty())) {
            warn(Field.QUERY, claims() ? "请填写词句或至少一个结论筛选条件。" : "请先填写检索词句。");
            return;
        }
        String scope = switch (selection) {
            case 0 -> "书架";
            case 1 -> value(Field.IDS);
            default -> paperIds.get(selection - 2);
        };
        if (selection != 0) {
            for (String id : scope.split("[,，]", -1)) {
                if (!id.strip().matches("[A-Za-z0-9_-]{1,96}")) {
                    warn(Field.IDS, "请填写论文编号，多个编号用逗号分隔。");
                    return;
                }
            }
        }
        String edition = claims() ? "最新" : range() ? value(Field.RANGE) : VERSIONS.get(version);
        if (range() && !validRange(edition)) {
            warn(Field.RANGE, "请填写版号或从小到大的范围，例如 2 或 1-3。");
            return;
        }
        String form = "范围=" + scope + "\n版本=" + edition + "\n类型=" + TYPES.get(type) + "\n词句=" + query
                + (claims() ? "\n领域=" + value(Field.DOMAIN) + "\n状态=" + String.join(",", statuses)
                + "\n前提=" + value(Field.PREMISE) : "\n章节=" + value(Field.SECTION));
        var accept = submit;
        clear();
        accept.accept(form);
    }

    private static boolean validRange(String value) {
        if (!value.matches("[1-9][0-9]*+(-[1-9][0-9]*+)?")) return false;
        String[] ends = value.split("-");
        try {
            return Integer.parseInt(ends[0]) <= Integer.parseInt(ends[ends.length - 1]);
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    void paint(StudioCanvas c) {
        boolean custom = selection == 1 || range();
        int height = 544 + (custom ? 100 : 0) + (claims() ? 100 : 0);
        int top = (900 - height) / 2;
        panel(c, top, height);
        input(c, Field.QUERY, c.tr("ui.knowledgeFilters.searchForKeywordsAndPhrases"), claims() ? c.tr("ui.knowledgeFilters.canBeLeftEmptyFilter") : c.tr("ui.knowledgeFilters.enterTheSentencePhraseTheorem"),
                LEFT, top + 126, WIDTH, 82);
        int y = top + 254;
        menu(c, "knowledge_scope", c.tr("caption.knowledgeFilters.searchRange"), scopes.get(selection), LEFT, y, 308, true);
        menu(c, "knowledge_version", c.tr("caption.knowledgeFilters.version"), claims() ? c.tr("ui.knowledgeFilters.onlyTheLatestVersionIs") : VERSIONS.get(version), 408, y, 204, !claims());
        menu(c, "knowledge_type", c.tr("caption.knowledgeFilters.retrievalType"), TYPES.get(type), 632, y, 216, true);
        y += 100;
        if (selection == 1) input(c, Field.IDS, c.tr("ui.knowledgeFilters.paperNumber"), c.tr("ui.knowledgeFilters.multipleNumbersCanBeSeparated"), LEFT, y, range() ? 410 : WIDTH, 50);
        if (range()) input(c, Field.RANGE, c.tr("caption.knowledgeFilters.specifyTheVersionNumber"), c.tr("ui.knowledgeFilters.forExample2Or1"), selection == 1 ? 510 : LEFT, y,
                selection == 1 ? 338 : WIDTH, 50);
        if (custom) y += 100;
        if (claims()) {
            input(c, Field.DOMAIN, c.tr("ui.knowledgeFilters.fieldDomain"), c.tr("ui.knowledgeFilters.enterTheFullDomainName"), LEFT, y, 330, 50);
            menu(c, "knowledge_status", c.tr("ui.knowledgeFilters.proofStatusMultipleSelectionsAre"),
                    statuses.isEmpty() ? c.tr("caption.knowledgeFilters.regardlessOfTheStatus") : String.join("、", statuses), 430, y, 418, true);
            input(c, Field.PREMISE, c.tr("ui.knowledgeFilters.applicablePrerequisites"), c.tr("ui.knowledgeFilters.enterTheWordsOrPhrases"), LEFT, y + 100, WIDTH, 50);
        } else {
            input(c, Field.SECTION, c.tr("ui.knowledgeFilters.chapters"), c.tr("ui.knowledgeFilters.enterTheWordsInThe"), LEFT, y, WIDTH, 50);
        }
        int bottom = top + height;
        String help = claims() ? c.tr("ui.knowledgeFilters.theConclusionCardOnlyChecks") : c.tr("ui.knowledgeFilters.chineseAndEnglishCanBe");
        c.text(warning.isEmpty() ? help : warning, LEFT, bottom - 102, 17, warning.isEmpty() ? MUTED : new Color(0x9A3826));
        c.button("knowledge_reset", c.tr("ui.knowledgeFilters.resetFilteringRules"), LEFT, bottom - 77, 132, 46, false, true);
        c.text(c.tr("ui.knowledgeFilters.enterSearchEscCancel"), 240, bottom - 46, 16, MUTED);
        c.button("form_cancel", c.tr("ui.accountInput.cancel"), 546, bottom - 77, 128, 46, false, true);
        c.button("form_confirm", c.tr("ui.knowledgeFilters.startingTheSearchProcess"), 690, bottom - 77, 158, 46, true, true);
    }

    private static void panel(StudioCanvas c, int top, int height) {
        var g = c.g;
        g.setColor(new Color(5, 23, 19, 65));
        g.fillRect(0, 0, 1440, 900);
        g.setColor(new Color(28, 16, 6, 94));
        g.fillRoundRect(44, top + 9, 848, height, 26, 26);
        g.setPaint(new GradientPaint(40, top, new Color(0xFFFBEC), 660, top + height, new Color(0xF4E6CA)));
        g.fillRoundRect(40, top, 848, height, 26, 26);
        g.setPaint(new GradientPaint(40, top, INK, 888, top + 72, new Color(0x28594C)));
        g.fillRoundRect(40, top, 848, 72, 26, 26);
        g.fillRect(40, top + 45, 848, 27);
        g.setColor(RULE);
        g.drawRoundRect(46, top + 6, 836, height - 12, 20, 20);
        g.drawLine(40, top + 72, 887, top + 72);
        var stroke = g.getStroke();
        g.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(GOLD);
        g.drawOval(LEFT, top + 25, 19, 19);
        g.drawLine(LEFT + 17, top + 42, LEFT + 26, top + 51);
        g.setStroke(stroke);
        c.title(c.tr("ui.knowledgeFilters.knowledgeBase"), LEFT + 42, top + 49, 29, PAPER);
        String privacy = c.tr("ui.knowledgeFilters.onlyTheLocalBookshelfIs");
        c.text(privacy, LEFT + WIDTH - c.width(privacy, 17), top + 46, 17, GOLD);
    }

    private static void box(StudioCanvas c, String id, String label, int x, int y, int w, int h,
                            boolean enabled, boolean active) {
        c.text(label, x, y - 12, 18, INK);
        if (enabled) c.area(id, x, y, w, h, true);
        var g = c.g;
        g.setColor(enabled ? PAPER : new Color(0xE7E4D7));
        g.fillRoundRect(x, y, w, h, 12, 12);
        g.setColor(active || enabled && c.hovered(id) ? ACTIVE : RULE);
        g.drawRoundRect(x, y, w, h, 12, 12);
        if (active) g.drawRoundRect(x + 1, y + 1, w - 2, h - 2, 10, 10);
    }

    private void input(StudioCanvas c, Field item, String label, String placeholder, int x, int y, int w, int h) {
        var input = inputs.get(item);
        boolean active = field == item && !picker.showing();
        box(c, item.id, label, x, y, w, h, true, active);
        if (input.text().isEmpty()) c.text(placeholder, x + 16, y + 32, 17, new Color(0x77877E));
        input.paint(c, x + 13, y + 10, w - 26, h - 20, active, true);
    }

    private static void menu(StudioCanvas c, String id, String label, String value, int x, int y, int w, boolean enabled) {
        box(c, id, label, x, y, w, 50, enabled, false);
        c.lines(value, x + 15, y + 32, w - 56, 19, 1, enabled ? INK : MUTED);
        if (!enabled) return;
        var g = c.g;
        g.setColor(INK);
        int right = x + w - 24;
        g.fillPolygon(new int[]{right - 7, right + 7, right}, new int[]{y + 22, y + 22, y + 30}, 3);
    }
}
