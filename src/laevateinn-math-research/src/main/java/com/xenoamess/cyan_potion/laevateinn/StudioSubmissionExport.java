package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionPackage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** Only the native registration dialog can authorize file access or release draft material. */
final class StudioSubmissionExport {
    private StudioSubmissionExport() {}

    @FunctionalInterface
    interface Current { boolean check() throws IOException; }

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
                prepare(s, profile, dialog, current, form.get("绑定"), journal, type, edition, heading, null);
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

    private static void prepare(ResearchSession s, Path profile, StudioDecisions.Dialog dialog,
                                Current current, String stamp, String journal, String type, int edition, String heading,
                                String correction) {
        var book = s.notebook;
        String id = s.paper.id();
        String header = "# " + heading + "  ·  保留本行  " + stamp + "\n";
        String initial = correction != null ? correction : header + SubmissionPackage.template(s.kind == Notebook.Kind.IMPORTED,
                s.paper.versions().get(edition - 1).pdf().isPresent());
        dialog.edit(correction != null ? s.message : "准备投稿包  ·  作者核对的本机草稿", initial, text -> {
            if (text == null || !current.check()) return;
            if (!text.startsWith(header) || !StudioSubmissions.current(profile, id, stamp)) {
                s.message = "稿件、投稿历史或表头已变化，请重新打开表单。";
                return;
            }
            String body = text.substring(header.length());
            local(s, "正在核对存档及材料去向…", () -> {
                SubmissionPackage preview;
                try {
                    preview = SubmissionPackage.preview(book, profile, id, edition, journal, type, body);
                } catch (IOException | IllegalArgumentException invalid) {
                    return () -> {
                        if (!current.check() || !StudioSubmissions.current(profile, id, stamp)) return;
                        s.message = invalid instanceof SubmissionPackage.Notice ? invalid.getMessage()
                                : "未分包，请核对存档、匿名性、敏感信息和目录权限。";
                        prepare(s, profile, dialog, current, stamp, journal, type, edition, heading, text);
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
                            var latest = SubmissionPackage.preview(book, profile, id, edition, journal, type, body);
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

    private static void register(ResearchSession s, Path profile, String input, String digest) throws IOException {
        String status = StudioSubmissions.record(profile, s.paper.id(), input, digest);
        if (status.startsWith("已在本机登记")) s.reportFromHere(StudioSubmissions.report(profile, s.paper.id()));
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
