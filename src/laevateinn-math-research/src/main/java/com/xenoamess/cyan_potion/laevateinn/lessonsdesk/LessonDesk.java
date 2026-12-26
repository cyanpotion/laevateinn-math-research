package com.xenoamess.cyan_potion.laevateinn.lessonsdesk;

import com.xenoamess.cyan_potion.laevateinn.lesson.Lesson;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Player-facing local retrospective. Does not dispatch work, change the paper or grant progress. */
public final class LessonDesk {
    private static final String[] LABELS = {"当时判断", "后来发现", "证据位置", "适用边界", "下次先查什么"};
    private static final String NOTICE = "逐行填写，证据写章节或记录编号。移除姓名、账号、路径及私密原文后，将末行的「否」改为「是」。";
    private static final String CONSENT = "【确认已去标识并存入本机共享经验库】";
    private static final String VERSION = "【稿件版本】";
    private static final String OLD = "历史版本仅供查阅。请切换到最新版后再填写。";
    private static final String MISSING = "请先在研究桌选择已保存的稿件版本。";
    private static final String UNAVAILABLE = "无法核对稿件存档或本篇经验。请检查原存档、经验文件及目录权限。";
    private static final String BAD_FORM = "未保存。请保留版本行、说明和五个标签，每项填写一行，删去身份、路径和凭据信息。";

    private LessonDesk() { }

    /** Read only this edition's lessons, with a count of other associations and the shared-file status. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return MISSING;
        try {
            var view = new LessonBook(gameHome).inspect(notebook.store(), paperId, edition);
            var lessons = view.lessons();
            var out = new StringBuilder("研究经验  ·  第 ").append(edition).append(" 版\n")
                    .append("本版关联 ").append(lessons.size()).append(" 条。");
            if (view.otherEntries() > 0) {
                out.append("另有 ").append(view.otherEntries()).append(" 条属于其他稿件版本或摘要，未在这里展示。");
            }
            if (lessons.isEmpty()) {
                out.append("\n在最新版点「写下经验」，只记录可复用的判断和做法。证据用章节或记录编号定位。");
            }
            if (!lessons.isEmpty() || view.otherEntries() > 0 || view.indexed()) {
                out.append("\n本篇索引").append(view.indexed() ? "已关联" : "缺项")
                        .append("  ·  下一篇检查表").append(view.checklistReady() ? "已关联" : "缺项");
                if (view.indexed() && lessons.isEmpty() && view.otherEntries() == 0) {
                    out.append("\n索引对应的经验文件缺失，请先检查备份。");
                } else if (!view.indexed() || !view.checklistReady()) {
                    out.append("\n请核对经验文件，重新保存同一条经验可补齐缺项。");
                }
            }
            out.append("\n本机共享目录 paper_lessons_learned。不会自动发送给模型，也不改变研究步骤或上架状态。");
            for (int i = lessons.size() - 1; i >= 0; i--) {
                Lesson lesson = lessons.get(i);
                out.append("\n\n经验 ").append(i + 1);
                List<String> fields = List.of(lesson.judgment(), lesson.discovery(), lesson.evidence(),
                        lesson.scope(), lesson.nextCheck());
                for (int j = 0; j < fields.size(); j++) {
                    String value = fields.get(j);
                    out.append('\n').append(LABELS[j]).append("　");
                    if (value.codePointCount(0, value.length()) > 100) {
                        out.append(value, 0, value.offsetByCodePoints(0, 100)).append('…');
                    } else {
                        out.append(value);
                    }
                }
            }
            return out.toString();
        } catch (IOException | SecurityException failure) {
            return UNAVAILABLE;
        }
    }

    /** Open a blank form pinned to the selected archive. Sharing defaults to no. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return MISSING;
        try {
            if (edition != notebook.store().open(paperId).versions().size()) return OLD;
            String revision = LessonBook.archivedRevision(notebook.store(), paperId, edition);
            var form = new StringBuilder(VERSION).append(revision).append('\n').append(NOTICE);
            for (String label : LABELS) form.append("\n【").append(label).append('】');
            return form.append('\n').append(CONSENT).append('否').toString();
        } catch (IOException | SecurityException failure) {
            return UNAVAILABLE;
        }
    }

    /** Commit only a complete, explicitly confirmed, still-current form to the shared local notebook. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (edition < 1) return MISSING;
        if (form == null || form.length() > 12_000) return BAD_FORM;
        var rows = form.lines().toList();
        if (rows.size() != LABELS.length + 3 || !rows.get(1).equals(NOTICE)) return BAD_FORM;
        if (!rows.getLast().equals(CONSENT + "是")) {
            return "未保存。请先核对去标识内容，并在末行明确选择「是」后再提交。";
        }
        String[] fields = new String[LABELS.length];
        for (int i = 0; i < LABELS.length; i++) {
            String prefix = "【" + LABELS[i] + "】";
            String row = rows.get(i + 2);
            if (!row.startsWith(prefix)) return BAD_FORM;
            fields[i] = row.substring(prefix.length());
        }
        try {
            if (edition != notebook.store().open(paperId).versions().size()) return "未保存。" + OLD;
            String revision = LessonBook.archivedRevision(notebook.store(), paperId, edition);
            if (!rows.getFirst().equals(VERSION + revision)) return "未保存。表单与本版存档不符，请重新打开并核对稿件。";
            var lesson = new Lesson(fields[0], fields[1], fields[2], fields[3], fields[4]);
            new LessonBook(gameHome).saveManual(notebook.store(), paperId, edition, revision, lesson);
        } catch (IllegalArgumentException invalid) {
            return BAD_FORM;
        } catch (IOException | SecurityException failure) {
            return "未能确认保存。请保留填写内容，核对稿件存档、经验文件和写入权限后重试。";
        }
        return "已回读本篇经验、索引和检查表。同版相同内容只保留一条。\n\n"
                + report(notebook, paperId, edition, gameHome, profile);
    }
}
