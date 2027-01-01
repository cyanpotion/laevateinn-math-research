package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.letters.LetterDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionPackage;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** Only a local desktop dialog can authorize file access or release draft material. */
final class StudioSubmissionExport {
    private StudioSubmissionExport() {}

    @FunctionalInterface
    interface Current { boolean check() throws IOException; }

    static String suggestedJournal(Notebook book, Path home, Path profile, ResearchRun run, String id, int edition) {
        if (run != null) {
            try {
                var context = new Stage.Context(book, home, profile, run, edition,
                        StudioGoal.target(profile, id), Stage.revisionOf(book, id));
                return JournalStage.submissionChoice(context).journal();
            } catch (IOException | IllegalArgumentException unavailable) {
                // A stale selection must not prevent preparing a different journal.
            }
        }
        return "";
    }

    /** A standalone local export cannot create ledger events, even if a player pastes a registration. */
    static void latest(ResearchSession s, Path profile, StudioDecisions.Dialog dialog, Current current) {
        var book = s.notebook;
        var home = s.installation();
        var run = s.run;
        String id = s.paper.id();
        int edition = s.edition;
        boolean imported = s.kind == Notebook.Kind.IMPORTED;
        boolean pdf = s.paper.versions().get(edition - 1).pdf().isPresent();
        local(s, "正在读取本版的期刊和附信…", () -> {
            var target = StudioSubmissions.defaults(profile, id);
            String journal = target.journal();
            if (journal.isEmpty()) journal = suggestedJournal(book, home, profile, run, id, edition);
            String letter = "";
            try {
                letter = LetterDesk.saved(book, id, edition, home, profile).map(LetterDesk.SavedLetter::text).orElse("");
            } catch (IOException | IllegalArgumentException unavailable) {
                // Never substitute a template or another edition for an unavailable private draft.
            }
            String initial = "# 请核对期刊和稿型。取第 " + edition + " 版存档原件，不含另存的署名稿。\n"
                    + "期刊=" + journal + "\n稿型=" + target.type() + "\n"
                    + SubmissionPackage.template(imported, pdf, letter);
            return () -> {
                if (!current.check()) return;
                if (!StudioSubmissions.current(profile, id, target.stamp())) {
                    s.message = "投稿记录已变化，请重新准备投稿包。";
                    return;
                }
                prepare(s, profile, dialog, current, target.stamp(), "", initial,
                        body -> SubmissionPackage.preview(book, profile, id, edition, body), null);
            };
        });
    }

    static void handle(ResearchSession s, Path profile, StudioDecisions.Dialog dialog, String input,
                       Current current) throws IOException {
        try {
            var form = StudioSubmissions.parse(input);
            String action = form.get("事件");
            boolean prepare = action.equals("准备投稿包");
            if (!prepare && form.get("附件文件").isEmpty()) {
                register(s, profile, input, null);
                return;
            }
            if (!StudioSubmissions.current(profile, s.paper.id(), form.get("绑定"))) {
                s.message = "稿件或历史已变化，请重新打开登记表。";
                return;
            }
            String journal = StudioSubmissions.required(form, "期刊");
            String type = StudioSubmissions.required(form, "稿型");
            if (!form.get("版本").matches("[1-9][0-9]{0,8}") || Integer.parseInt(form.get("版本")) > s.edition)
                throw new StudioSubmissions.FormError("请核对存档版号。");
            int edition = Integer.parseInt(form.get("版本"));
            String heading = action + "  ·  " + journal + "  ·  " + type + "  ·  第 " + edition + " 版";
            if (prepare) {
                checkDraftFields(form);
                var book = s.notebook;
                String id = s.paper.id();
                String header = "# " + heading + "  ·  保留本行  " + form.get("绑定") + "\n";
                String initial = header + SubmissionPackage.template(s.kind == Notebook.Kind.IMPORTED,
                        s.paper.versions().get(edition - 1).pdf().isPresent());
                prepare(s, profile, dialog, current, form.get("绑定"), header, initial,
                        body -> SubmissionPackage.preview(book, profile, id, edition, journal, type, body), null);
            } else if (action.equals("投稿") || action.equals("修回")) {
                attachments(s, profile, dialog, current, form.get("附件文件"), input, heading);
            } else {
                s.message = "未登记。仅投稿和修回能核对实际递交的附件文件。";
            }
        } catch (StudioSubmissions.FormError invalid) {
            s.message = "未登记。" + invalid.getMessage();
        }
    }

    private static void checkDraftFields(Map<String, String> form) {
        var basic = Set.of("事件", "期刊", "稿型", "版本", "绑定");
        form.forEach((key, value) -> {
            if (basic.contains(key) || value.isEmpty()) return;
            if ((key.equals("已核对") || key.equals("分区已核对")) && value.equals("否")) return;
            throw new StudioSubmissions.FormError("准备投稿包时只填期刊、稿型和版本，其他事件资料请另行登记。");
        });
    }

    @FunctionalInterface private interface Preview { SubmissionPackage read(String body) throws IOException; }

    private static void prepare(ResearchSession s, Path profile, StudioDecisions.Dialog dialog,
                                Current current, String stamp, String header, String initial,
                                Preview source, String correction) {
        String id = s.paper.id();
        dialog.editPath(correction != null ? correction : "准备投稿包  ·  只保存在本机", initial,
                StudioPathPicker.Kind.PACKAGE_DIRECTORY, text -> {
            if (text == null || !current.check()) return;
            if (!text.startsWith(header) || !StudioSubmissions.current(profile, id, stamp)) {
                s.message = "稿件、投稿历史或表头已变化，请重新打开表单。";
                return;
            }
            String body = text.substring(header.length());
            local(s, "正在核对存档及材料去向…", () -> {
                SubmissionPackage preview;
                try {
                    preview = source.read(body);
                } catch (IOException | IllegalArgumentException invalid) {
                    return () -> {
                        if (!current.check() || !StudioSubmissions.current(profile, id, stamp)) return;
                        s.message = invalid instanceof SubmissionPackage.Notice ? invalid.getMessage()
                                : "未分包，请核对存档、匿名性、敏感信息和目录权限。";
                        prepare(s, profile, dialog, current, stamp, header, text, source, s.message);
                    };
                }
                return () -> {
                    if (!current.check()) return;
                    dialog.edit("本机分包授权  ·  核对文件和去向后原样确认", preview.confirmation(), approved -> {
                        if (approved == null || !current.check()) return;
                        if (!preview.confirmation().equals(approved) || !StudioSubmissions.current(profile, id, stamp)) {
                            s.message = "确认内容或投稿历史已改变，未导出。";
                            return;
                        }
                        local(s, "正在复核并写入本机草稿…", () -> {
                            var latest = source.read(body);
                            preview.export(latest, approved);
                            return () -> s.message = "本机草稿已分包，请查看作者清单。未签发交付通过，未登记或投稿。";
                        });
                    });
                };
            });
        });
    }

    private static void attachments(ResearchSession s, Path profile, StudioDecisions.Dialog dialog, Current current,
                                    String files, String input, String heading) {
        Path collection = s.notebook.collection();
        local(s, "正在读取指定附件的摘要…", () -> {
            var receipt = SubmissionPackage.attachments(files, profile, collection);
            String preview = heading + "\n仅保存本机登记，不上传。请原样确认。\n" + receipt.confirmation();
            return () -> {
                if (!current.check()) return;
                dialog.edit("核对实际递交的附件  ·  确认后登记", preview, accepted -> {
                    if (accepted == null || !current.check()) return;
                    if (!preview.equals(accepted)) {
                        s.message = "确认内容已变，未登记附件。";
                        return;
                    }
                    local(s, "正在复核附件内容…", () -> {
                        var latest = SubmissionPackage.attachments(files, profile, collection);
                        return () -> {
                            if (!current.check()) return;
                            if (!receipt.equals(latest)) s.message = "附件已变化，未登记。";
                            else register(s, profile, input, receipt.digest());
                        };
                    });
                });
            };
        });
    }

    private static void register(ResearchSession s, Path profile, String input, String digest) {
        String status;
        try {
            status = StudioSubmissions.record(profile, s.paper.id(), input, digest);
        } catch (IOException | RuntimeException unavailable) {
            s.message = "无法确认投稿主账是否已登记，未写工作区副本。请先核对「投稿记录」，勿重复登记。";
            return;
        }
        if (status.startsWith("已在本机登记")) {
            try {
                boolean receipt = StudioSubmissionReceipt.copy(s, profile, StudioSubmissions.parse(input));
                status += receipt ? "已同步本版投稿回执。" : "已同步工作区记录。";
                if (s.submissionOpen()) s.submission.receiptSaved();
                if (s.screen == ResearchSession.Screen.REPORT) s.reportPage = Integer.MAX_VALUE;
            } catch (IOException | RuntimeException unavailable) {
                status = "投稿主账已登记，工作区副本待确认。请到「帮我投稿」点「同步记录」，勿重复登记。";
            }
            if (s.screen != ResearchSession.Screen.REPORT) {
                try {
                    s.reportFromHere(ReportText.display(s.language, () -> StudioSubmissions.report(profile, s.paper.id())));
                } catch (IOException | RuntimeException unavailable) {
                    status += "未能刷新投稿记录，请稍后重新查看。";
                }
            }
        }
        s.message = status;
    }

    @FunctionalInterface private interface Done { void apply() throws IOException; }
    @FunctionalInterface private interface Work { Done run() throws IOException; }

    private static void local(ResearchSession s, String status, Work work) {
        String failed = "未完成。请核对存档、材料中的敏感信息、文件大小、路径及权限。";
        s.async(status, () -> {
            try {
                var done = work.run();
                return () -> {
                    try { done.apply(); }
                    catch (IOException | RuntimeException failure) { s.message = failed; }
                };
            } catch (SubmissionPackage.Notice notice) {
                return () -> s.message = notice.getMessage();
            } catch (IOException | RuntimeException failure) {
                return () -> s.message = failed;
            }
        });
    }
}
