package com.xenoamess.cyan_potion.laevateinn.lessonsdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.lesson.Lesson;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Player-facing local retrospective. Does not dispatch work, change the paper or grant progress. */
public final class LessonDesk {
    private static final String[] LABELS = {"当时判断", "后来发现", "证据位置", "适用边界", "下次先查什么"};
    private static final String NOTICE = "证据写章节或记录编号。移除姓名、账号、路径和私密原文。末行改为「暂存」仅留本机个人草稿，可留空项。改为「是」共享完整经验，适用边界和下次检查进入共享检查表。共享写入失败时会尝试保留个人草稿。";
    private static final String CONSENT = "【确认已核对适用边界、去标识并同意本机各论文集合共用】";
    private static final String VERSION = "【稿件版本】";
    private static final String OLD = "历史版本仅供查阅。请切换到最新版后再填写。";
    private static final String MISSING = "请先在研究桌选择已保存的稿件版本。";
    private static final String LOST = "本篇索引仍在，但经验文件缺失或为空。请先核对备份，恢复本篇完整记录后再打开。";
    private static final String UNAVAILABLE = "无法核对稿件存档或本篇经验。请检查原存档、经验文件及目录权限。";
    private static final String BAD_FORM = "未保存。请保留版本行、说明和五个标签，每项填写一行，删去身份、路径和凭据信息。";
    private static final String DRAFT_SAVED = "已暂存本版个人草稿。重开「写下经验」可继续填写，共享前需重新确认。";
    private static final String DRAFT_FAILED = "未能确认暂存。请保留填写内容，核对个人档案、稿件版本和写入权限。";
    private static final String RULES_BLOCKED = "无法核对第 7 步规范，请检查所选规范及摘录核准，再重新打开。";
    private static final String HIDDEN_SUMMARY = "\n\n未能通过本机记录或隐私核对，已隐藏收尾摘要。";
    private static final String CHECKLIST = "docs/paper_lessons_learned/paper_checklist.md";
    private static final Pattern UNSAFE_ITEM = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}<>@/\\\\]");

    private LessonDesk() { }

    // The draft token also binds the player's profile, installation, paper copy and source digest.
    private static String binding(String revision, LessonDraft draft, Guidance guidance) {
        var rules = guidance.snapshot();
        String scope = draft.version() + "\0" + (rules == null ? "-" : rules.digest())
                + "\0" + guidance.selectionRevision();
        return VERSION + revision + "  ·  " + hash(scope.getBytes(UTF_8)) + "  ·  " + ruleLabel(rules);
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    // A missing public bundle permits a manual entry. A failed private approval must never
    // become such a form. Pin the selection too, even when two libraries have identical bytes.
    private record Guidance(RuleLoader.Snapshot snapshot, String selectionRevision) {}

    private static Guidance rules(Notebook notebook) {
        RuleLoader loader = notebook.rules();
        try {
            String revision = loader.selectionRevision();
            RuleLoader.Snapshot snapshot = null;
            try {
                snapshot = loader.snapshot(7, RuleLoader.Role.COORDINATOR);
            } catch (IOException | SecurityException unavailable) {
                if (loader.isPrivate()) return null;
            }
            return revision.equals(loader.selectionRevision()) ? new Guidance(snapshot, revision) : null;
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    private static String ruleLabel(RuleLoader.Snapshot rules) {
        if (rules == null) return reportText("第 7 步公共规范不可用，仍可手工记录");
        if (rules.privateSource()) return reportText("第 7 步私人规范（已核准摘录）");
        return reportText("第 7 步公共规范  ·  ") + rules.digest().substring(0, 12);
    }

    // Only the bundled checklist can provide prompts. Never quote another paper's lessons or
    // arbitrary Markdown from the rest of the rules snapshot, even if a dependency links to it.
    private static String checklist(Path home, RuleLoader.Snapshot rules) {
        if (rules == null || rules.privateSource() || !rules.hashes().containsKey(CHECKLIST)) return "";
        try {
            byte[] bytes = RecoveryFiles.read(home.toAbsolutePath().normalize().resolve("math_research_public")
                    .resolve(CHECKLIST), 128 * 1024);
            if (!hash(bytes).equals(rules.hashes().get(CHECKLIST))) return reportText("\n检查表已变更，请重新打开。");
            // A manifest may have selected one heading only. Its hash still covers the entire file.
            String source = new String(bytes, UTF_8).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
            if (!rules.text().contains("\n--- " + CHECKLIST + " ---\n" + source + "\n")) return "";
            var items = new StringBuilder();
            int count = 0;
            for (String line : source.lines().toList()) {
                if (!line.startsWith("- ") || line.length() > 220 || Lesson.privateField(line)
                        || UNSAFE_ITEM.matcher(Normalizer.normalize(line, Normalizer.Form.NFKC)).find()) continue;
                OutboundMaterial.check(line, true);
                items.append("\n").append(reportText(line));
                if (++count == 8) break;
            }
            return items.isEmpty() ? "" : reportText("\n\n公共检查表选读  ·  供复盘时参考") + items;
        } catch (IOException | SecurityException invalid) {
            return reportText("\n未能安全预览公共检查表，请核对本机规范包。");
        }
    }

    // A different edition can legitimately have no lessons. A surviving link with no entries
    // in any edition is a recovery case, not an invitation to recreate the history from one form.
    private static boolean lostHistory(LessonBook.Inspection view) {
        return view.indexed() && view.lessons().isEmpty() && view.otherEntries() == 0;
    }

    private static List<String> lessonFields(Lesson lesson) {
        return List.of(lesson.judgment(), lesson.discovery(), lesson.evidence(), lesson.scope(), lesson.nextCheck());
    }

    // The shared links can exist for an older edition or for entries in need of repair.
    // Require the same selection checks that a later paper would encounter.
    private static boolean reusable(LessonBook book, String id, LessonBook.Inspection view) {
        if (view.lessons().isEmpty() || !view.indexed() || !view.checklistReady()) return false;
        try {
            return Set.copyOf(book.select(List.of(id))).containsAll(view.lessons());
        } catch (IOException | SecurityException changed) {
            return false;
        }
    }

    private static String reuseSummary(boolean ready, int count) {
        return reportText("本版可供下一篇在本机复用 ") + (ready ? count : 0) + reportText(" 条。复用前仍需核对证据和适用边界。");
    }

    /**
     * Local sharing consent does not authorize quoting free text in a discussion. Summarize only
     * this edition's counts and unresolved fields using fixed labels, even for older entries.
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return "";
        LessonBook.Inspection view;
        var book = new LessonBook(gameHome);
        try {
            view = book.inspect(notebook.store(), paperId, edition);
        } catch (IOException | SecurityException unavailable) {
            return "";
        }
        if (view.lessons().isEmpty()) return "";
        int[] gaps = new int[LABELS.length];
        for (Lesson lesson : view.lessons()) {
            var values = lessonFields(lesson);
            for (int i = 0; i < gaps.length; i++) {
                String value = values.get(i);
                if (Lesson.privateField(value) || Lesson.missingAnswer(value)) gaps[i]++;
            }
        }
        var out = new StringBuilder("第 ").append(edition).append(" 版研究经验共 ")
                .append(view.lessons().size()).append(" 条。仅统计登记情况，未提供原文或核验证据。")
                .append("\n本篇索引").append(view.indexed() ? "已关联" : "缺项")
                .append("，下一篇检查表").append(view.checklistReady() ? "已关联" : "关联待核对").append('。')
                .append('\n').append(reuseSummary(reusable(book, paperId, view), view.lessons().size()));
        for (int i = 0; i < gaps.length; i++) {
            if (gaps[i] > 0) out.append('\n').append(LABELS[i]).append("待核对 ").append(gaps[i]).append(" 条。");
        }
        return out.toString();
    }

    /** Read this edition's lessons and the local closing summary. Excerpts never read the summary. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return reportText(MISSING);
        return report(notebook, paperId, edition, gameHome, profile, null) + closingSummary(notebook, paperId, edition);
    }

    // A completed paper can end in RESUME after the verified reply arrived during a pause.
    // A skipped step or an older unbound report cannot supply a coordinator's closing summary.
    private static String closingSummary(Notebook notebook, String id, int edition) {
        try {
            var run = notebook.run(id).orElse(null);
            if (run == null || run.status() != ResearchRun.Status.SHELVED || run.skipped().contains(7)
                    || notebook.store().open(id).versions().size() != edition) return "";
            var pass = run.history().reversed().stream().filter(e -> e.action() == ResearchRun.Action.PASS)
                    .findFirst().orElse(null);
            if (pass == null || pass.step() != 7 || pass.attempt() == null || pass.report() == null) return "";
            var report = pass.report();
            if (!report.revision().equals(pass.attempt().revision()) || !report.gaps(7).isEmpty()
                    || report.receipts().stream().anyMatch(r -> !"lesson-book".equals(r.source()))
                    || !report.receipts().getLast().location().startsWith(
                            "paper_lessons_learned/paper_checklist.md#coordinator-v1:7:")
                    || !report.revision().equals(LessonBook.revision(notebook.store(), id))
                    || notebook.store().readCommittedEvidence(id, "research/workflow/state.json").isEmpty()) return "";
            String summary = report.reply();
            if (Lesson.privateField(summary)) return reportText(HIDDEN_SUMMARY);
            OutboundMaterial.check(summary, true);
            return reportText("\n\n第 7 步收尾摘要  ·  仅供本机查阅，不纳入共享经验\n本机上架不代表适合投稿。\n") + summary;
        } catch (IOException | SecurityException unavailable) {
            return reportText(HIDDEN_SUMMARY);
        }
    }

    // A save receipt describes the same confirmed selection that justified clearing the draft.
    private static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile,
                                 LessonBook.Inspection saved) {
        var out = new StringBuilder(reportText("研究经验  ·  第 ")).append(edition).append(reportText(" 版\n"));
        try {
            if (edition == notebook.store().open(paperId).versions().size()
                    && !LessonDraft.open(notebook, paperId, edition, gameHome, profile).fields().isEmpty()) {
                out.append(reportText("本版有个人草稿。点「写下经验」继续，草稿不计入共享条数。\n"));
            }
        } catch (IOException | SecurityException unavailable) {
            out.append(reportText("未能核对个人草稿，请检查本机档案。\n"));
        }
        try {
            var book = new LessonBook(gameHome);
            var view = saved == null ? book.inspect(notebook.store(), paperId, edition) : saved;
            var lessons = view.lessons();
            if (lostHistory(view)) return out.append(reportText(LOST)).toString();
            out.append(reportText("本版关联 ")).append(lessons.size()).append(reportText(" 条。"));
            if (view.otherEntries() > 0) {
                out.append(reportText("另有 ")).append(view.otherEntries()).append(reportText(" 条属于其他稿件版本或摘要，未在这里展示。"));
            }
            if (lessons.isEmpty()) {
                out.append(reportText("\n在最新版点「写下经验」，只记录可复用的判断和做法。证据用章节或记录编号定位。"));
            }
            boolean ready = saved != null || reusable(book, paperId, view);
            if (!lessons.isEmpty()) {
                out.append(reportText("\n本篇索引")).append(view.indexed() ? reportText("已关联") : reportText("缺项"))
                        .append(reportText("  ·  下一篇检查表")).append(view.checklistReady() ? reportText("已关联") : reportText("缺项"));
                out.append('\n').append(reuseSummary(ready, lessons.size()));
                if (!view.indexed() || !view.checklistReady()) {
                    out.append(reportText("\n请核对经验文件，重新保存同一条经验可补齐缺项。"));
                } else if (!ready) {
                    out.append(reportText("\n请先核对本篇各版经验的五项内容、去标识情况及共享目录。"));
                }
            } else if (view.otherEntries() > 0) {
                out.append(reportText("\n本版没有可复用记录，其他版本的关联不计入本版。"));
            }
            out.append(reportText("\n本机共享目录 paper_lessons_learned。不会自动发送给模型，也不改变研究步骤或上架状态。"));
            for (int i = lessons.size() - 1; i >= 0; i--) {
                Lesson lesson = lessons.get(i);
                out.append(reportText("\n\n经验 ")).append(i + 1).append(ready ? reportText("  ·  本机可复用") : reportText("  ·  复用待核对"));
                List<String> fields = lessonFields(lesson);
                if (fields.stream().anyMatch(Lesson::privateField)) {
                    out.append(reportText("  ·  可能包含身份信息，已隐藏，请核对本机记录。"));
                    continue;
                }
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
            var current = rules(notebook);
            if (current == null) return out.append("\n\n").append(RULES_BLOCKED).toString();
            return out.append("\n\n").append(ruleLabel(current.snapshot()))
                    .append(checklist(gameHome, current.snapshot())).toString();
        } catch (IOException | SecurityException failure) {
            return out.append(UNAVAILABLE).append(reportText("可在「写下经验」选择「暂存」，仅保留本版个人草稿。")).toString();
        }
    }

    /** Reopen any private draft pinned to the selected archive. Sharing always defaults to no. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return MISSING;
        try {
            if (edition != notebook.store().open(paperId).versions().size()) return OLD;
            String revision = LessonBook.archivedRevision(notebook.store(), paperId, edition);
            var draft = LessonDraft.open(notebook, paperId, edition, gameHome, profile);
            var current = rules(notebook);
            if (current == null) return RULES_BLOCKED;
            var form = new StringBuilder(binding(revision, draft, current)).append('\n').append(NOTICE);
            try {
                if (lostHistory(new LessonBook(gameHome).inspect(notebook.store(), paperId, edition))) form.append(LOST);
            } catch (IOException | SecurityException unavailable) {
                form.append(UNAVAILABLE);
            }
            for (int i = 0; i < LABELS.length; i++) {
                form.append("\n【").append(LABELS[i]).append('】');
                if (!draft.fields().isEmpty()) form.append(draft.fields().get(i));
            }
            return form.append('\n').append(CONSENT).append('否').toString();
        } catch (IOException | SecurityException failure) {
            return UNAVAILABLE;
        }
    }

    /** Save privately on request. Only an explicitly approved complete form enters the shared notebook. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (edition < 1) return MISSING;
        if (form == null) return BAD_FORM;
        int expectedRows = LABELS.length + 3;
        var rows = form.lines().limit(expectedRows + 1L).toList();
        if (rows.size() != expectedRows
                || !List.of(NOTICE, NOTICE + LOST, NOTICE + UNAVAILABLE).contains(rows.get(1))) return BAD_FORM;
        boolean onlyDraft = rows.getLast().equals(CONSENT + "暂存");
        if (!onlyDraft && !rows.getLast().equals(CONSENT + "是")) {
            return "未保存。请核对去标识内容，末行改为「暂存」保留个人草稿，或改为「是」确认共享。";
        }
        String[] fields = new String[LABELS.length];
        for (int i = 0; i < LABELS.length; i++) {
            String prefix = "【" + LABELS[i] + "】";
            String row = rows.get(i + 2);
            if (!row.startsWith(prefix)) return BAD_FORM;
            fields[i] = row.substring(prefix.length());
            if (Lesson.privateField(fields[i])) return BAD_FORM;
            if (!onlyDraft && Lesson.missingAnswer(fields[i])) {
                return "未保存。请明确填写「" + LABELS[i] + "」，不要使用占位文字。";
            }
        }
        String warning = "";
        LessonBook.Inspection saved;
        try {
            if (edition != notebook.store().open(paperId).versions().size()) return "未保存。" + OLD;
            String revision = LessonBook.archivedRevision(notebook.store(), paperId, edition);
            var draft = LessonDraft.open(notebook, paperId, edition, gameHome, profile);
            var current = rules(notebook);
            if (current == null) return "未保存。" + RULES_BLOCKED;
            if (!rows.getFirst().equals(binding(revision, draft, current))) {
                return "未保存。表单与本版存档不符，或个人草稿、第 7 步规范有变化，请重开核对。";
            }
            if (onlyDraft) return keep(draft, fields);
            var lesson = new Lesson(fields[0], fields[1], fields[2], fields[3], fields[4]);
            var book = new LessonBook(gameHome);
            try {
                if (lostHistory(book.inspect(notebook.store(), paperId, edition))) return "未保存。" + LOST;
                book.saveManual(notebook.store(), paperId, edition, revision, lesson);
                saved = book.inspect(notebook.store(), paperId, edition);
                if (!saved.lessons().contains(lesson) || !reusable(book, paperId, saved)
                        || edition != notebook.store().open(paperId).versions().size()
                        || !revision.equals(LessonBook.archivedRevision(notebook.store(), paperId, edition))) {
                    return "未能确认本版经验与索引、检查表一致，请重开核对。" + keep(draft, fields);
                }
            } catch (IOException | SecurityException failure) {
                return "未能确认保存到共享经验库。请核对经验文件和写入权限，重试相同记录可补齐缺项。" + keep(draft, fields);
            }
            if (!draft.fields().isEmpty()) {
                try {
                    draft.clear(draft.version());
                } catch (IOException | SecurityException failed) {
                    warning = "未能清除个人草稿，可能另有新编辑，请重新核对。";
                }
            }
        } catch (IllegalArgumentException invalid) {
            return BAD_FORM;
        } catch (IOException | SecurityException failure) {
            return "未能确认保存。请保留填写内容，核对稿件存档、经验文件和写入权限后重试。";
        }
        return "已回读本篇经验、索引和检查表。同版相同内容只保留一条。" + warning + "\n\n"
                + report(notebook, paperId, edition, gameHome, profile, saved);
    }

    private static String keep(LessonDraft draft, String[] fields) {
        try {
            draft.save(draft.version(), List.of(fields));
            return DRAFT_SAVED;
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            return DRAFT_FAILED;
        }
    }
}
