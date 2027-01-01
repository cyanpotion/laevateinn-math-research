package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;

/** Only the local report worker opens manuscript text. Painting consults the in-memory journal. */
final class StudioOpeningDraft {
    static final String TITLE = "开题阶段稿 · 只读";
    private static final String UNAVAILABLE = "无法核对最近的阶段稿，请重新打开本篇研究记录。";

    private StudioOpeningDraft() { }

    static boolean available(ResearchRun run) {
        return OpeningDraft.latestIndex(run) >= 0;
    }

    static String report(Notebook book, ResearchRun run) {
        int index = OpeningDraft.latestIndex(run);
        if (index < 0) return reportText(UNAVAILABLE);
        try {
            var result = OpeningDraft.read(book, run, index);
            if (result.isEmpty()) return reportText(UNAVAILABLE);
            var draft = result.orElseThrow();
            var event = run.history().get(index);
            String status = event.report().meaning() == StepReport.Meaning.COMPLETE ? reportText("本机核验未通过") : reportText("未完成");
            return reportText("第 1 步 · 第 ") + event.group() + reportText(" 组 · 第 ") + event.attempt().number() + reportText(" 轮 · ") + status + "\n"
                    + reportText("此稿仅供本机查看，未计入正式版本，不随研究请求发送。\n\n")
                    + (draft.title().isBlank() ? "" : draft.title() + "\n\n") + draft.body();
        } catch (IOException | SecurityException unavailable) {
            return reportText(UNAVAILABLE);
        }
    }
}
