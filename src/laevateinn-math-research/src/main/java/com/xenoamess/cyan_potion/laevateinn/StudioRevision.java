package com.xenoamess.cyan_potion.laevateinn;

import java.util.List;
import java.util.function.Consumer;

/** Native-only review. The only exit carrying text is the explicit request to inspect the final draft. */
final class StudioRevision {
    private final ResearchSession room;
    private final StudioCanvas.Control anchor;
    private final StudioRevisionPlan plan;
    private final Consumer<String> review;

    private StudioRevision(ResearchSession room, StudioCanvas.Control anchor, StudioRevisionPlan plan,
                           Consumer<String> review) {
        this.room = room;
        this.anchor = anchor;
        this.plan = plan;
        this.review = review;
    }

    static void open(ResearchSession room, StudioCanvas.Control anchor, String saved, String proposed,
                     Consumer<String> review) {
        StudioRevisionPlan plan;
        try {
            plan = new StudioRevisionPlan(saved, proposed);
        } catch (IllegalArgumentException tooMany) {
            room.message = "段落过多，请直接载入待修稿。";
            return;
        }
        if (plan.size() == 0) {
            room.message = "标题和各段文字相同。要核对段间空行，请直接载入待修稿。";
            return;
        }
        new StudioRevision(room, anchor, plan, review).inspect(plan.input());
    }

    private void inspect(String text) {
        var change = plan.current();
        String detail;
        if (change.proposed() == null) {
            detail = "建议删除原稿" + change.saved().name() + "。框内是原文，修改只用于保留本段。";
        } else {
            detail = "框内是待修稿" + change.proposed().name() + "，可修改后接受。";
            detail += change.saved() == null ? "本段为新增。" :
                    "\n原稿" + change.saved().name() + "（可翻页）\n" + change.saved().text();
        }
        String title = "逐段核对  ·  第 " + (plan.done() + 1) + " / " + plan.size() + " 处　确认后选择取舍。"
                + "取消退出本轮，不改原稿。\n" + detail;
        room.editor.request(title, text, this::options);
    }

    private void options(String text) {
        if (plan.current().slot() == 0 && (text.isBlank() || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0)) {
            room.editor.request("请保留单行标题  ·  正文请在核对全文时编辑。", text, this::options);
            return;
        }
        if (!plan.remember(text)) {
            room.editor.request("本轮改写过长  ·  请缩短本段后再确认，或复制文字后取消核对。", text, this::options);
            return;
        }
        boolean deletion = plan.current().proposed() == null;
        String yes = deletion ? "接受删除" : "接受改动";
        String no = deletion ? "保留本段" : "拒绝改动";
        var choices = plan.done() > 0 ? List.of(yes, no, "再看本处", "撤销上一处") : List.of(yes, no, "再看本处");
        room.picker.open("第 " + (plan.done() + 1) + " 处", choices, 0,
                anchor.x(), anchor.y(), anchor.w(), anchor.h(), index -> {
            if (index == 2) {
                inspect(text);
                return;
            }
            if (index == 3) plan.undo();
            else plan.choose(index == 0);
            if (plan.done() == plan.size()) finish();
            else inspect(plan.input());
        });
    }

    private void finish() {
        room.picker.open("逐段核对完成", List.of("核对全文", "撤销上一处"), 0,
                anchor.x(), anchor.y(), anchor.w(), anchor.h(), index -> {
            if (index == 0) review.accept(plan.merged());
            else {
                plan.undo();
                inspect(plan.input());
            }
        });
    }
}
